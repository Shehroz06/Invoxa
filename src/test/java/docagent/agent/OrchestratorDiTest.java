package docagent.agent;

import docagent.TestDocs;
import docagent.config.PlatformConfig;
import docagent.event.DocumentPayload;
import docagent.event.EventProcessingRecord;
import docagent.event.EventStatus;
import docagent.event.EventType;
import docagent.event.FilePayload;
import docagent.event.PlatformEvent;
import docagent.extract.KeywordTool;
import docagent.extract.LayoutTool;
import docagent.extract.RegexTool;
import docagent.extract.ToolRegistry;
import docagent.model.AuditEvent;
import docagent.model.DocumentRecord;
import docagent.model.Status;
import org.junit.Test;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests {@link Orchestrator} dependency injection and event-driven {@link PipelineSession}
 * including duplicate document protection and configurable tools/factories.
 */
public class OrchestratorDiTest {

    @Test
    public void orchestratorAcceptsInjectedToolsFactoryAndClock() throws InterruptedException {
        AtomicInteger agentCreations = new AtomicInteger();
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC);
        ToolRegistry customTools = new ToolRegistry(List.of(new RegexTool(), new KeywordTool(), new LayoutTool()));

        OrchestratorDependencies deps = OrchestratorDependencies.builder()
                .config(PlatformConfig.defaults())
                .tools(customTools)
                .clock(fixedClock)
                .agentFactory((policies, ledger, audit, reviews, results) -> {
                    agentCreations.incrementAndGet();
                    return OrchestratorDependencies.builder()
                            .tools(customTools)
                            .build()
                            .agentFactory()
                            .create(policies, ledger, audit, reviews, results);
                })
                .build();

        Orchestrator orchestrator = new Orchestrator(deps);
        RunConfig cfg = new RunConfig(TestDocs.SOURCES, 2, 500_000L, 4, 0, 2, 11L);
        RunReport report = orchestrator.run(cfg, new PolicySet(TestDocs.realPolicies()), e -> { });

        assertEquals(1, agentCreations.get());
        assertTrue(report.results().size() > 0);
        for (AuditEvent event : report.audit()) {
            assertEquals(fixedClock.instant(), event.time());
        }
    }

    @Test
    public void pipelineSessionRoutesEventsAndPreventsDuplicateDocumentProcessing() throws InterruptedException {
        Orchestrator orchestrator = new Orchestrator();
        PolicySet policies = new PolicySet(TestDocs.realPolicies());

        RunReport report;
        try (PipelineSession session = orchestrator.startSession(2, 500_000L, 8, policies, e -> { })) {
            DocumentRecord acme = TestDocs.sample("invoice_acme_1001.txt");
            Path contractFile = TestDocs.SOURCES.resolve("contract_service_2001.txt");

            EventProcessingRecord r1 = session.dispatch(
                    PlatformEvent.create(EventType.DOCUMENT_LOADED, "unit-test", new DocumentPayload(acme)));
            EventProcessingRecord dup = session.dispatch(
                    PlatformEvent.create(EventType.DOCUMENT_UPLOADED, "unit-test",
                            new FilePayload(TestDocs.SOURCES.resolve("invoice_acme_1001.txt"), acme.id())));
            EventProcessingRecord r2 = session.dispatch(
                    PlatformEvent.create(EventType.DOCUMENT_DISCOVERED, "unit-test",
                            new FilePayload(contractFile, "contract_service_2001")));

            assertEquals(EventStatus.COMPLETED, r1.status());
            assertEquals(EventStatus.DUPLICATE, dup.status());
            assertEquals(EventStatus.COMPLETED, r2.status());

            report = session.awaitReport();
        }

        assertEquals(2, report.results().size());
        assertEquals(Status.APPROVED, report.results().get(0).status());
        assertEquals(Status.APPROVED, report.results().get(1).status());
        List<AuditEvent> audit = report.audit();
        for (int i = 0; i < audit.size(); i++) {
            assertEquals(i + 1, audit.get(i).seq());
        }
    }
}
