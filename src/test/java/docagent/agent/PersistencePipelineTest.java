package docagent.agent;

import docagent.TestDocs;
import docagent.anomaly.AnomalySeverity;
import docagent.anomaly.AnomalyType;
import docagent.event.DocumentPayload;
import docagent.event.EventType;
import docagent.event.PlatformEvent;
import docagent.ingest.DocumentLoader;
import docagent.model.AuditEvent;
import docagent.model.DocumentRecord;
import docagent.persist.InMemoryPlatformStore;
import docagent.persist.PlatformStore;
import docagent.persist.StoreModels.ReviewTask;
import org.junit.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Phase 6: what a session writes to a durable store, and what survives a restart. */
public class PersistencePipelineTest {

    private static DocumentRecord load(String dir, String file) {
        try {
            return new DocumentLoader().load(Path.of("samples", dir, file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Orchestrator withStore(PlatformStore store) {
        return new Orchestrator(OrchestratorDependencies.builder().store(store).build());
    }

    private static RunReport session(Orchestrator o, EventType type, DocumentRecord... docs) throws InterruptedException {
        try (PipelineSession s = o.startSession(1, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { })) {
            for (DocumentRecord d : docs) {
                s.dispatch(PlatformEvent.create(type, "test", new DocumentPayload(d)));
            }
            return s.awaitReport();
        }
    }

    @Test
    public void everythingASessionProducesIsStored() throws InterruptedException {
        InMemoryPlatformStore store = new InMemoryPlatformStore();
        RunReport r = session(withStore(store), EventType.DOCUMENT_LOADED,
                load("source", "invoice_acme_1001.txt"), load("source", "contract_service_2001.txt"),
                load("source", "invoice_globex_1002.txt"));

        assertEquals(3, store.documents(10).size());
        var invoice = store.document("invoice_acme_1001").orElseThrow();
        assertEquals("APPROVED", invoice.document().status());
        assertEquals(r.results().stream().filter(x -> x.docId().equals("invoice_acme_1001")).findFirst()
                .orElseThrow().fields().size(), invoice.fields().size());
        assertEquals("DOCUMENT_LOADED", invoice.metadata().get("trigger"));
        assertTrue(store.findDocumentByContentHash(docagent.persist.ContentHash.of(load("source", "invoice_acme_1001.txt")))
                .isPresent());

        // every audit event, event status, anomaly and review ticket of the session is in the store
        assertEquals(r.audit().size(), store.audit(10_000, Optional.empty()).size());
        assertTrue(store.events(100).size() >= 3);
        assertEquals(r.anomalies().size(), store.anomalies(100).size());
        assertEquals(r.reviews().size(), store.reviewTasks(true, 100).size());
        assertTrue(store.reviewTasks(true, 100).stream().anyMatch(t -> t.docId().equals("invoice_globex_1002")));

        // the contract is under expiry monitoring
        var contract = store.contracts().get(0);
        assertEquals(Optional.of("CTR-2001"), contract.contractId());
        assertEquals(Optional.of(LocalDate.of(2027, 12, 31)), contract.endDate());
    }

    @Test
    public void duplicateInvoiceIsCaughtAcrossARestart() throws InterruptedException {
        InMemoryPlatformStore store = new InMemoryPlatformStore();
        session(withStore(store), EventType.DOCUMENT_LOADED, load("anomaly-demo", "a1_northwind_5001.txt"));
        // new process, same database
        RunReport second = session(withStore(store), EventType.DOCUMENT_LOADED,
                load("anomaly-demo", "a2_northwind_5001_resent.txt"));

        assertEquals(1, second.anomalies().size());
        assertEquals(AnomalyType.DUPLICATE_INVOICE_NUMBER, second.anomalies().get(0).type());
        assertEquals(AnomalySeverity.CRITICAL, second.anomalies().get(0).severity());
        assertTrue(second.audit().stream().anyMatch(e -> e.kind().equals("HISTORY_RESTORED")));
    }

    @Test
    public void aFileSeenBeforeARestartIsNotProcessedAgain() throws InterruptedException {
        InMemoryPlatformStore store = new InMemoryPlatformStore();
        DocumentRecord original = load("source", "invoice_acme_1001.txt");
        session(withStore(store), EventType.DOCUMENT_UPLOADED, original);

        DocumentRecord sameContentNewName = new DocumentRecord("acme_copy", "copy.txt", original.pages(), original.receivedAt());
        RunReport again = session(withStore(store), EventType.DOCUMENT_UPLOADED, sameContentNewName);

        assertTrue(again.results().isEmpty());
        List<AuditEvent> skipped = again.audit().stream().filter(e -> e.kind().equals("DUPLICATE_CONTENT_SKIPPED")).toList();
        assertEquals(1, skipped.size());
        assertTrue(skipped.get(0).detail().contains("invoice_acme_1001"));
        assertFalse(store.document("acme_copy").isPresent());
    }

    @Test
    public void expiringContractRaisesAnEventAReviewTaskAndANotification() throws InterruptedException {
        InMemoryPlatformStore store = new InMemoryPlatformStore();
        Orchestrator o = withStore(store);
        session(o, EventType.DOCUMENT_LOADED, load("source", "contract_service_2001.txt"));

        try (PipelineSession s = o.startSession(1, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { })) {
            var alerts = s.contracts().checkOn(LocalDate.of(2027, 12, 21));     // 10 days before the end
            assertEquals(1, alerts.size());
            assertEquals(15, alerts.get(0).window());
            assertTrue("same window is not repeated", s.contracts().checkOn(LocalDate.of(2027, 12, 22)).isEmpty());
            RunReport r = s.awaitReport();
            assertTrue(r.audit().stream().anyMatch(e -> e.kind().equals("CONTRACT_EXPIRING")
                    && e.detail().contains("no automatic action")));
        }
        ReviewTask task = store.reviewTasks(true, 10).stream()
                .filter(t -> t.docId().equals("contract_service_2001")).findFirst().orElseThrow();
        assertTrue(task.reasons().get(0).contains("Decide: renew, renegotiate or let it end"));
        assertTrue(store.events(100).stream().anyMatch(e -> e.type() == EventType.CONTRACT_EXPIRING));
        assertTrue(store.notifications(10).stream().anyMatch(n -> n.kind().equals("CONTRACT_EXPIRING")
                && n.outcome().equals("SENT") && n.priority().equals("NORMAL")));
        assertEquals(Optional.of(LocalDate.of(2027, 12, 31)), store.contracts().get(0).endDate());   // untouched
    }

    @Test
    public void aDatabaseOutageNeverStopsProcessing() throws InterruptedException {
        PlatformStore down = new docagent.persist.ForwardingStore(new InMemoryPlatformStore()) {
            @Override
            public void saveDocument(docagent.model.ExtractionResult r, Optional<String> h,
                                     java.util.Map<String, String> m, java.time.Instant at) {
                throw new docagent.persist.StoreException("connection refused", false, null);
            }

            @Override
            public List<docagent.anomaly.InvoiceFingerprint> invoiceHistory() {
                throw new docagent.persist.StoreException("connection refused", true, null);
            }
        };
        RunReport r = session(withStore(down), EventType.DOCUMENT_LOADED, load("source", "invoice_acme_1001.txt"));
        assertEquals(1, r.results().size());
        assertTrue(r.audit().stream().anyMatch(e -> e.kind().equals("STORE_UNAVAILABLE")));
    }
}
