package docagent.persist;

import docagent.anomaly.AnomalyResult;
import docagent.anomaly.AnomalySeverity;
import docagent.anomaly.InvestigationStatus;
import docagent.anomaly.InvoiceFingerprint;
import docagent.event.EventProcessingRecord;
import docagent.event.EventStatus;
import docagent.event.EventType;
import docagent.model.AuditEvent;
import docagent.model.Status;
import docagent.persist.StoreModels.ContractRecord;
import docagent.persist.StoreModels.DocumentDetail;
import docagent.persist.StoreModels.NotificationRecord;
import docagent.persist.StoreModels.Overview;
import docagent.persist.StoreModels.ReviewDecision;
import docagent.persist.StoreModels.ReviewTask;
import org.junit.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behaviour every {@link PlatformStore} must have. Run against the in-memory store always and
 * against PostgreSQL when a database is configured, so both implementations stay equivalent.
 */
public abstract class PlatformStoreContract {

    static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

    /** @return an empty store */
    protected abstract PlatformStore store();

    @Test
    public void documentIsSavedWithFieldsEvidenceAndMetadata() {
        PlatformStore s = store();
        s.saveDocument(StoreFixtures.invoice("inv-1", "INV-1", "Acme", "1170.00", Status.NEEDS_REVIEW),
                Optional.of("a".repeat(64)), Map.of("trigger", "DOCUMENT_UPLOADED"), T0);

        DocumentDetail d = s.document("inv-1").orElseThrow();
        assertEquals("NEEDS_REVIEW", d.document().status());
        assertEquals(4, d.document().fieldCount());
        assertEquals(List.of("[R16] check me"), d.document().escalations());
        assertEquals(4, d.fields().size());
        assertEquals("INV-1", d.fields().get(0).value());
        assertEquals(2, d.fields().get(0).line());
        assertEquals("DOCUMENT_UPLOADED", d.metadata().get("trigger"));
        assertEquals(List.of("a note"), d.notes());
        assertEquals(Optional.of("inv-1"), s.findDocumentByContentHash("a".repeat(64)));
        assertEquals(Optional.empty(), s.findDocumentByContentHash("b".repeat(64)));
        assertTrue(s.document("nope").isEmpty());
    }

    @Test
    public void savingADocumentAgainReplacesItsFields() {
        PlatformStore s = store();
        s.saveDocument(StoreFixtures.invoice("inv-1", "INV-1", "Acme", "10", Status.NEEDS_REVIEW), Optional.empty(), Map.of(), T0);
        s.saveDocument(StoreFixtures.invoice("inv-1", "INV-1", "Acme", "20", Status.APPROVED), Optional.empty(), Map.of(),
                T0.plusSeconds(5));
        DocumentDetail d = s.document("inv-1").orElseThrow();
        assertEquals("APPROVED", d.document().status());
        assertEquals("20", d.fields().stream().filter(f -> f.name().equals("total")).findFirst().orElseThrow().value());
        assertEquals(1, s.documents(10).size());
    }

    @Test
    public void documentsAreListedNewestFirst() {
        PlatformStore s = store();
        s.saveDocument(StoreFixtures.invoice("old", "1", "A", "1", Status.APPROVED), Optional.empty(), Map.of(), T0);
        s.saveDocument(StoreFixtures.invoice("new", "2", "A", "1", Status.APPROVED), Optional.empty(), Map.of(), T0.plusSeconds(60));
        assertEquals(List.of("new", "old"), s.documents(10).stream().map(StoreModels.DocumentRow::docId).toList());
        assertEquals(1, s.documents(1).size());
    }

    @Test
    public void openingAReviewTaskTwiceKeepsOneOpenTask() {
        PlatformStore s = store();
        ReviewTask a = s.openReviewTask("doc", "doc.txt", List.of("reason 1"), T0);
        ReviewTask b = s.openReviewTask("doc", "doc.txt", List.of("reason 2"), T0.plusSeconds(1));
        assertEquals(a.id(), b.id());
        assertEquals(List.of("reason 1"), b.reasons());
        assertEquals(1, s.reviewTasks(true, 10).size());
    }

    @Test
    public void aHumanDecisionClosesTheTaskOnceOnly() {
        PlatformStore s = store();
        ReviewTask t = s.openReviewTask("doc", "doc.txt", List.of("why"), T0);
        ReviewTask decided = s.decideReview(t.id(), ReviewDecision.REJECT, "Shehroz", "duplicate", T0.plusSeconds(9));
        assertEquals("REJECTED", decided.status());
        assertEquals(Optional.of("Shehroz"), decided.reviewer());
        assertEquals(Optional.of("duplicate"), decided.comment());
        assertEquals(Optional.of(T0.plusSeconds(9)), decided.decidedAt());
        assertTrue(s.reviewTasks(true, 10).isEmpty());
        assertEquals(1, s.reviewTasks(false, 10).size());
        try {
            s.decideReview(t.id(), ReviewDecision.APPROVE, "Talha", "", T0.plusSeconds(10));
            fail("second decision must be refused");
        } catch (StoreException e) {
            assertFalse(e.isTransient());
        }
        try {
            s.decideReview(999_999, ReviewDecision.APPROVE, "Talha", "", T0);
            fail("unknown task must be refused");
        } catch (StoreException e) {
            assertFalse(e.isTransient());
        }
        // after a decision a new problem with the same document opens a new task
        assertTrue(s.openReviewTask("doc", "doc.txt", List.of("again"), T0.plusSeconds(20)).id() != t.id());
    }

    @Test
    public void anomalyUpdatesReplaceTheInvestigationStatus() {
        PlatformStore s = store();
        AnomalyResult a = StoreFixtures.anomaly("an-1", "doc", AnomalySeverity.CRITICAL);
        s.saveAnomaly(a);
        s.saveAnomaly(StoreFixtures.anomaly("an-2", "doc2", AnomalySeverity.LOW));
        s.saveAnomaly(new AnomalyResult(a.anomalyId(), a.documentId(), a.type(), a.severity(), a.description(),
                a.evidence(), a.relatedDocumentIds(), a.detectionSource(), InvestigationStatus.INVESTIGATED,
                Optional.of("checked")));
        List<AnomalyResult> all = s.anomalies(10);
        assertEquals(2, all.size());
        assertEquals("an-1", all.get(0).anomalyId());   // most severe first
        assertEquals(InvestigationStatus.INVESTIGATED, all.get(0).investigationStatus());
        assertEquals(Optional.of("checked"), all.get(0).investigationSummary());
        assertEquals(List.of("earlier-doc"), all.get(0).relatedDocumentIds());
    }

    @Test
    public void auditIsAppendOnlyAndDeduplicatedPerSession() {
        PlatformStore s = store();
        AuditEvent e1 = new AuditEvent(1, T0, "doc", "agent-1", "CLASSIFIED", "INVOICE");
        AuditEvent e2 = new AuditEvent(2, T0.plusSeconds(1), "other", "agent-1", "DONE", "ok");
        s.saveAudit("session-a", List.of(e1, e2));
        s.saveAudit("session-a", List.of(e1));                 // retried batch
        s.saveAudit("session-b", List.of(e1));                 // same seq, other session
        assertEquals(3, s.audit(10, Optional.empty()).size());
        assertEquals("DONE", s.audit(10, Optional.empty()).get(0).kind());   // newest first
        assertEquals(2, s.audit(10, Optional.of("doc")).size());
    }

    @Test
    public void eventsKeepTheirLatestStatus() {
        PlatformStore s = store();
        s.saveEvent(new EventProcessingRecord("ev-1", EventType.DOCUMENT_UPLOADED, EventStatus.PROCESSING, T0, "got it",
                Optional.of("corr")));
        s.saveEvent(new EventProcessingRecord("ev-1", EventType.DOCUMENT_UPLOADED, EventStatus.COMPLETED,
                T0.plusSeconds(2), "done", Optional.of("corr")));
        List<EventProcessingRecord> events = s.events(10);
        assertEquals(1, events.size());
        assertEquals(EventStatus.COMPLETED, events.get(0).status());
        assertEquals(Optional.of("corr"), events.get(0).correlationId());
    }

    @Test
    public void notificationsAreKept() {
        PlatformStore s = store();
        s.saveNotification(new NotificationRecord("doc", "ANOMALY", "HIGH", "email", "SENT", "subject", "key", T0));
        assertEquals("SENT", s.notifications(10).get(0).outcome());
    }

    @Test
    public void contractWarningSurvivesReprocessingButNotANewEndDate() {
        PlatformStore s = store();
        LocalDate end = LocalDate.of(2027, 1, 10);
        ContractRecord c = new ContractRecord("c-1", Optional.of("CTR-1"), "c.txt", Optional.of("A"), Optional.of("B"),
                Optional.of(LocalDate.of(2026, 1, 1)), Optional.of(end), Optional.of(30),
                Optional.of(new java.math.BigDecimal("1000.50")), Optional.empty(), Optional.empty(), T0);
        s.saveContract(c.withWarning(15, T0));
        s.saveContract(c);                                        // re-processed, same term
        assertEquals(Optional.of(15), s.contracts().get(0).lastWarningDays());
        s.saveContract(new ContractRecord("c-1", c.contractId(), c.source(), c.partyA(), c.partyB(), c.startDate(),
                Optional.of(end.plusYears(1)), c.noticeDays(), c.value(), c.renewalClause(), Optional.empty(), T0));
        assertEquals(Optional.empty(), s.contracts().get(0).lastWarningDays());   // renewed: warnings start again
        assertEquals(0, new java.math.BigDecimal("1000.50").compareTo(s.contracts().get(0).value().orElseThrow()));
    }

    @Test
    public void overviewCountsEverything() {
        PlatformStore s = store();
        s.saveDocument(StoreFixtures.invoice("a", "1", "A", "1", Status.APPROVED), Optional.empty(), Map.of(), T0);
        s.saveDocument(StoreFixtures.invoice("b", "2", "A", "1", Status.NEEDS_REVIEW), Optional.empty(), Map.of(), T0);
        s.openReviewTask("b", "b.txt", List.of("x"), T0);
        s.saveAnomaly(StoreFixtures.anomaly("an", "b", AnomalySeverity.HIGH));
        LocalDate today = LocalDate.of(2026, 12, 1);
        s.saveContract(new ContractRecord("c", Optional.empty(), "c.txt", Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.of(today.plusDays(20)), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), T0));
        Overview o = s.overview(today);
        assertEquals(2, o.documents());
        assertEquals(Long.valueOf(1), o.byStatus().get("APPROVED"));
        assertEquals(1, o.openReviews());
        assertEquals(Long.valueOf(1), o.anomaliesBySeverity().get("HIGH"));
        assertEquals(1, o.contractsExpiringIn30Days());
        assertEquals(s.kind(), o.storage());
    }

    @Test
    public void invoiceHistoryRebuildsFingerprints() {
        PlatformStore s = store();
        s.saveDocument(StoreFixtures.invoice("inv-1", "INV-5001", "Northwind", "1170.00", Status.APPROVED),
                Optional.empty(), Map.of(), T0);
        s.saveDocument(StoreFixtures.contract("k", LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1), Status.APPROVED),
                Optional.empty(), Map.of(), T0);
        List<InvoiceFingerprint> h = s.invoiceHistory();
        assertEquals(1, h.size());
        assertEquals(Optional.of("INV-5001"), h.get(0).invoiceNo());
        assertEquals(0, new java.math.BigDecimal("1170").compareTo(h.get(0).total().orElseThrow()));
        assertEquals(Optional.of(LocalDate.of(2026, 12, 1)), h.get(0).invoiceDate());
    }
}
