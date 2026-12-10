package docagent.trigger;

import docagent.TestDocs;
import docagent.agent.Orchestrator;
import docagent.agent.OrchestratorDependencies;
import docagent.agent.PipelineSession;
import docagent.agent.PolicySet;
import docagent.agent.RunReport;
import docagent.config.PlatformConfig;
import docagent.event.DocumentPayload;
import docagent.event.EventProcessingRecord;
import docagent.event.EventStatus;
import docagent.event.EventType;
import docagent.event.PlatformEvent;
import docagent.model.DocumentRecord;
import org.junit.Test;

import java.time.Duration;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests Trigger 3 ({@link LowConfidenceTrigger} and {@link LowConfidenceAnalysisHandler}):
 * preserves deterministic retry rules and emits {@code LOW_CONFIDENCE_EXTRACTION} events to
 * route unresolved low-confidence extractions into {@code ReviewQueue}.
 */
public class LowConfidenceTriggerTest {

    @Test
    public void triggersLowConfidenceEventAndRoutesApprovedWeakExtractionToReviewQueue() throws InterruptedException {
        PlatformConfig base = PlatformConfig.defaults();
        PlatformConfig highThresholdCfg = new PlatformConfig(
                base.pipeline(),
                base.server(),
                new PlatformConfig.TriggerSettings(
                        0.85, Duration.ofMillis(100), Duration.ofSeconds(30), Duration.ofSeconds(5)),
                base.gemini(),
                base.googleWorkspace(),
                base.storage()
        );

        Orchestrator orchestrator = new Orchestrator(OrchestratorDependencies.withConfig(highThresholdCfg));
        RunReport report;
        try (PipelineSession session = orchestrator.startSession(
                2, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { })) {
            // invoice_acme_1001 passes all policy rules (including R03 retry total with layout),
            // leaving invoice_no at 0.80 (< 0.85 threshold).
            DocumentRecord acme = TestDocs.sample("invoice_acme_1001.txt");
            session.dispatch(PlatformEvent.create(EventType.DOCUMENT_LOADED, "test", new DocumentPayload(acme)));
            report = session.awaitReport();
        }

        // Deterministic retry rule R03 still executed
        assertEquals("layout", report.results().get(0).fields().get("total").tool());
        // LowConfidenceTrigger analyzed it and submitted a ReviewTicket
        assertTrue(report.audit().stream().anyMatch(e -> e.kind().equals("LOW_CONFIDENCE_ANALYSIS")));
        assertTrue(report.audit().stream().anyMatch(e -> e.kind().equals("LOW_CONFIDENCE_ESCALATED")));
        assertEquals(1, report.reviews().size());
        assertTrue(report.reviews().get(0).reasons().get(0).contains("invoice_no"));
    }

    @Test
    public void doesNotTriggerWhenAllFieldsMeetConfiguredThreshold() throws InterruptedException {
        Orchestrator orchestrator = new Orchestrator(); // default threshold 0.75
        RunReport report;
        try (PipelineSession session = orchestrator.startSession(
                2, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { })) {
            DocumentRecord acme = TestDocs.sample("invoice_acme_1001.txt");
            session.dispatch(PlatformEvent.create(EventType.DOCUMENT_LOADED, "test", new DocumentPayload(acme)));
            report = session.awaitReport();
        }

        assertEquals(0, report.reviews().size());
        assertTrue(report.audit().stream().noneMatch(e -> e.kind().equals("LOW_CONFIDENCE_ANALYSIS")));
    }

    @Test
    public void alreadyEscalatedDocumentDoesNotCreateDuplicateReviewTicket() throws InterruptedException {
        PlatformConfig base = PlatformConfig.defaults();
        PlatformConfig highThresholdCfg = new PlatformConfig(
                base.pipeline(),
                base.server(),
                new PlatformConfig.TriggerSettings(
                        0.90, Duration.ofMillis(100), Duration.ofSeconds(30), Duration.ofSeconds(5)),
                base.gemini(),
                base.googleWorkspace(),
                base.storage()
        );

        Orchestrator orchestrator = new Orchestrator(OrchestratorDependencies.withConfig(highThresholdCfg));
        RunReport report;
        try (PipelineSession session = orchestrator.startSession(
                1, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { })) {
            DocumentRecord globex = TestDocs.sample("invoice_globex_1002.txt");
            session.dispatch(PlatformEvent.create(EventType.DOCUMENT_LOADED, "test", new DocumentPayload(globex)));
            report = session.awaitReport();
        }

        assertTrue(report.audit().stream().anyMatch(e -> e.kind().equals("LOW_CONFIDENCE_NOTED")));
        assertEquals(1, report.reviews().size());

        // Direct unit check on LowConfidenceTrigger return value
        try (PipelineSession s2 = orchestrator.startSession(1, 500_000L, 4, new PolicySet(TestDocs.realPolicies()), e -> { })) {
            LowConfidenceTrigger trigger = new LowConfidenceTrigger(0.90, s2.dispatcher());
            Optional<EventProcessingRecord> rec = trigger.inspect(report.results().get(0));
            assertTrue(rec.isPresent());
            assertEquals(EventStatus.COMPLETED, rec.get().status());
            s2.awaitReport();
        }
    }
}
