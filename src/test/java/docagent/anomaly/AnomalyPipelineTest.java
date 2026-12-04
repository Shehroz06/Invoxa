package docagent.anomaly;

import docagent.TestDocs;
import docagent.adt.AuditTrail;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.agent.Orchestrator;
import docagent.agent.OrchestratorDependencies;
import docagent.agent.PipelineSession;
import docagent.agent.PolicySet;
import docagent.agent.RunReport;
import docagent.ai.AiAssistant;
import docagent.ai.GeminiException;
import docagent.ai.MockGeminiClient;
import docagent.event.AttributesPayload;
import docagent.event.DocumentPayload;
import docagent.event.EventType;
import docagent.event.PlatformEvent;
import docagent.ingest.DocumentLoader;
import docagent.model.AuditEvent;
import docagent.model.DocumentRecord;
import docagent.model.ExtractionResult;
import docagent.model.Status;
import docagent.trigger.AnomalyInvestigationHandler;
import org.junit.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end Phase 4 demo as a test: two invoices with the same number are processed; the
 * duplicate is detected, an ANOMALY_DETECTED event is emitted and investigated (mock Gemini),
 * the DSL policy escalates it, it lands in the review queue, and every step is audited.
 */
public class AnomalyPipelineTest {

    private static DocumentRecord demo(String file) {
        try {
            return new DocumentLoader().load(Path.of("samples", "anomaly-demo", file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static RunReport runInOrder(Orchestrator o, String... files) throws InterruptedException {
        try (PipelineSession s = o.startSession(1, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { })) {
            for (String f : files) {
                s.dispatch(PlatformEvent.create(EventType.DOCUMENT_LOADED, "test", new DocumentPayload(demo(f))));
            }
            return s.awaitReport();
        }
    }

    private static ExtractionResult result(RunReport r, String docId) {
        return r.results().stream().filter(x -> x.docId().equals(docId)).findFirst().orElseThrow();
    }

    private static List<String> kinds(RunReport r, String docId) {
        return r.audit().stream().filter(e -> e.docId().equals(docId)).map(AuditEvent::kind).toList();
    }

    @Test
    public void duplicateInvoiceIsDetectedInvestigatedEscalatedAndAudited() throws InterruptedException {
        MockGeminiClient gemini = MockGeminiClient.byPurpose(p -> p.equals("investigate")
                ? "{\"summary\":\"Second copy of INV-5001 with identical amount.\",\"likelyCauses\":[\"resent by vendor\"],"
                  + "\"checks\":[\"confirm with vendor before paying\"],\"risk\":\"high\"}"
                : "{\"fields\":[]}");
        Orchestrator o = new Orchestrator(OrchestratorDependencies.builder().geminiClient(gemini).build());
        RunReport r = runInOrder(o, "a1_northwind_5001.txt", "a2_northwind_5001_resent.txt");

        assertEquals(Status.APPROVED, result(r, "a1_northwind_5001").status());
        ExtractionResult dup = result(r, "a2_northwind_5001_resent");
        assertEquals(Status.NEEDS_REVIEW, dup.status());
        assertTrue(dup.escalations().get(0).startsWith("[R16 anomaly review]"));
        assertTrue(dup.flags().contains("[R17 critical anomaly] Critical anomaly: possible duplicate payment"));

        AnomalyResult a = r.anomalies().stream().filter(x -> x.type() == AnomalyType.DUPLICATE_INVOICE_NUMBER)
                .findFirst().orElseThrow();
        assertEquals(AnomalySeverity.CRITICAL, a.severity());
        assertEquals("a2_northwind_5001_resent", a.documentId());
        assertEquals(List.of("a1_northwind_5001"), a.relatedDocumentIds());
        assertEquals(InvestigationStatus.INVESTIGATED, a.investigationStatus());
        assertTrue(a.investigationSummary().orElseThrow().startsWith("Risk: high. Second copy of INV-5001"));

        assertEquals(1, r.reviews().stream().filter(t -> t.docId().equals("a2_northwind_5001_resent")).count());
        List<String> trail = kinds(r, "a2_northwind_5001_resent");
        for (String k : List.of("ANOMALY", "RULE_ESCALATE", "RULE_FLAG", "EVENT_DISPATCHED","ANOMALY_INVESTIGATION",
                "AI_INVESTIGATION", "ANOMALY_QUEUED")) {
            assertTrue(k + " missing from " + trail, trail.contains(k));
        }
        assertTrue(trail.indexOf("ANOMALY") < trail.indexOf("RULE_ESCALATE"));   // detected before the policy decided
        assertEquals(1, gemini.requests().stream().filter(q -> q.purpose().equals("investigate")).count());
    }

    @Test
    public void geminiFailureStillQueuesTheAnomalyForReview() throws InterruptedException {
        Orchestrator o = new Orchestrator(OrchestratorDependencies.builder()
                .geminiClient(MockGeminiClient.failing(GeminiException.Kind.RATE_LIMITED)).build());
        RunReport r = runInOrder(o, "a1_northwind_5001.txt", "a3_contoso_5001.txt");
        AnomalyResult a = r.anomalies().stream().filter(x -> x.type() == AnomalyType.DUPLICATE_INVOICE_NUMBER)
                .findFirst().orElseThrow();
        assertEquals(AnomalySeverity.HIGH, a.severity());
        assertEquals(InvestigationStatus.INVESTIGATION_UNAVAILABLE, a.investigationStatus());
        assertEquals(Status.NEEDS_REVIEW, result(r, "a3_contoso_5001").status());
        assertTrue(kinds(r, "a3_contoso_5001").contains("AI_UNAVAILABLE"));
    }

    @Test
    public void mediumAnomalyIsNotSentToGeminiAndWithoutKeyNothingIsCalled() throws InterruptedException {
        MockGeminiClient gemini = MockGeminiClient.answering("{\"fields\":[]}");
        Orchestrator o = new Orchestrator(OrchestratorDependencies.builder().geminiClient(gemini).build());
        RunReport r = runInOrder(o, "a1_northwind_5001.txt", "a4_northwind_5002.txt");
        AnomalyResult a = r.anomalies().get(0);
        assertEquals(AnomalyType.DUPLICATE_VENDOR_AMOUNT, a.type());
        assertEquals(InvestigationStatus.QUEUED_FOR_REVIEW, a.investigationStatus());
        assertEquals(0, gemini.callCount());

        RunReport offline = runInOrder(new Orchestrator(), "a1_northwind_5001.txt", "a2_northwind_5001_resent.txt");
        assertEquals(Status.NEEDS_REVIEW, result(offline, "a2_northwind_5001_resent").status());
        assertEquals(InvestigationStatus.QUEUED_FOR_REVIEW, offline.anomalies().get(0).investigationStatus());
    }

    @Test
    public void sessionsDoNotShareInvoiceHistory() throws InterruptedException {
        Orchestrator o = new Orchestrator();
        runInOrder(o, "a1_northwind_5001.txt");
        RunReport second = runInOrder(o, "a2_northwind_5001_resent.txt");
        assertEquals(Status.APPROVED, second.results().get(0).status());
        assertTrue(second.anomalies().isEmpty());
    }

    @Test
    public void handlerSendsAnApprovedDocumentWithAnAnomalyToReview() {
        // Simulates a custom policy without rule R16: the document was approved despite a duplicate.
        AnomalyRepository repo = new AnomalyRepository();
        ResultRepository results = new ResultRepository();
        ReviewQueue reviews = new ReviewQueue();
        AuditTrail audit = new AuditTrail();
        AnomalyResult a = AnomalyResult.detected("dup", AnomalyType.DUPLICATE_INVOICE_NUMBER, AnomalySeverity.CRITICAL,
                "exact duplicate", List.of("this", "earlier"), List.of("orig"), "rule:test");
        repo.add(a);
        DocumentRecord acme = TestDocs.sample("invoice_acme_1001.txt");
        ExtractionResult approved = new docagent.agent.AgentRig(500_000).agent
                .process(new DocumentRecord("dup", acme.source(), acme.pages(), acme.receivedAt()), "w");
        assertEquals(Status.APPROVED, approved.status());
        results.add(approved);
        new AnomalyInvestigationHandler(repo, results, reviews, audit, Clock.systemUTC(), AiAssistant.disabled())
                .handle(PlatformEvent.create(EventType.ANOMALY_DETECTED, "test",
                        AttributesPayload.forDocument("dup", Map.of("anomalyId", a.anomalyId()))));
        assertEquals(1, reviews.size());
        assertTrue(reviews.snapshot().get(0).reasons().get(0).startsWith("Financial anomaly: CRITICAL"));
        assertEquals(InvestigationStatus.QUEUED_FOR_REVIEW, repo.get(a.anomalyId()).orElseThrow().investigationStatus());
        assertTrue(audit.snapshot().stream().anyMatch(e -> e.kind().equals("ANOMALY_ESCALATED")));
        assertEquals(Optional.empty(), repo.get("missing"));
    }
}
