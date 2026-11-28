package docagent.agent;

import docagent.TestDocs;
import docagent.adt.AuditTrail;
import docagent.adt.CostLedger;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.ai.AiAssistant;
import docagent.ai.AiUsageTracker;
import docagent.ai.GeminiAssistant;
import docagent.ai.GeminiException;
import docagent.ai.Json;
import docagent.ai.MockGeminiClient;
import docagent.config.PlatformConfig;
import docagent.dsl.Interpreter;
import docagent.event.DocumentPayload;
import docagent.event.EventType;
import docagent.event.PlatformEvent;
import docagent.extract.DocumentClassifier;
import docagent.extract.EvidenceVerifier;
import docagent.extract.ToolPlanner;
import docagent.extract.ToolRegistry;
import docagent.extract.ValueParser;
import docagent.model.DocumentRecord;
import docagent.model.Evidence;
import docagent.model.ExtractionResult;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.FieldValue;
import docagent.model.Status;
import org.junit.Test;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Integration of Gemini with the deterministic agent: AI is used only for weak fields and
 * UNKNOWN documents, every AI value goes through EvidenceVerifier, unsupported or conflicting
 * values escalate to review, failures fall back to deterministic behaviour, and the low-confidence
 * handler adds an advisory note without changing status.
 */
public class DocumentAgentGeminiTest {

    /** Invoice whose vendor line has no label the deterministic tools know. */
    private static final DocumentRecord NO_VENDOR_LABEL = new DocumentRecord("inv-globex-ai", "test",
            List.of("""
                    TAX INVOICE
                    Invoice No: INV-2001
                    Invoice Date: 2026-11-02
                    Due Date: 2026-12-02
                    Issued by: Globex Corporation
                    Subtotal: 100.00
                    Tax: 10.00
                    Total: 110.00"""), java.time.Instant.EPOCH);

    private static int lineOf(DocumentRecord doc, String text) {
        return doc.lines().indexOf(text) + 1;
    }

    private static String vendorAnswer(String raw, String quote, int line) {
        return "{\"fields\":[{\"name\":\"vendor\",\"found\":true,\"raw\":" + Json.quote(raw) + ",\"value\":" + Json.quote(raw)
                + ",\"page\":1,\"line\":" + line + ",\"quote\":" + Json.quote(quote) + ",\"confidence\":0.95}]}";
    }

    private static final class Rig {
        final AuditTrail audit = new AuditTrail();
        final ReviewQueue reviews = new ReviewQueue();
        final ResultRepository results = new ResultRepository();
        final DocumentAgent agent;

        Rig(AiAssistant ai) {
            agent = new DocumentAgent(new PolicySet(TestDocs.realPolicies()), ToolRegistry.standard(), new ToolPlanner(),
                    new EvidenceVerifier(), DocumentClassifier.standard(), new Interpreter(), new CostLedger(500_000),
                    audit, reviews, results, ai);
        }

        boolean audited(String kind) {
            return audit.snapshot().stream().anyMatch(e -> e.kind().equals(kind));
        }
    }

    @Test
    public void withoutAiTheMissingVendorEscalates() {
        ExtractionResult r = new Rig(AiAssistant.disabled()).agent.process(NO_VENDOR_LABEL, "w");
        assertEquals(Status.NEEDS_REVIEW, r.status());
        assertEquals(List.of("[R11 vendor present] Vendor not identified"), r.escalations());
    }

    @Test
    public void verifiedGeminiValueFillsTheGapAndPolicyStillDecides() {
        String line = "Issued by: Globex Corporation";
        MockGeminiClient mock = MockGeminiClient.answering(vendorAnswer("Globex Corporation", line, lineOf(NO_VENDOR_LABEL, line)));
        Rig rig = new Rig(new GeminiAssistant(mock, AiUsageTracker.unlimited()));
        ExtractionResult r = rig.agent.process(NO_VENDOR_LABEL, "w");

        FieldValue vendor = r.fields().get("vendor");
        assertEquals("gemini", vendor.tool());
        assertEquals("Globex Corporation", vendor.value().asText());
        assertEquals(line, vendor.evidence().snippet());
        assertEquals(Status.APPROVED, r.status());          // decided by DSL rule R15, not by the model
        assertEquals(1, mock.callCount());
        // only the weak field was requested
        assertTrue(mock.requests().get(0).prompt().contains("- vendor"));
        assertFalse(mock.requests().get(0).prompt().contains("- invoice_no"));
    }

    @Test
    public void hallucinatedValueIsRejectedAndEscalated() {
        MockGeminiClient mock = MockGeminiClient.answering(vendorAnswer("Initech LLC", "Issued by: Initech LLC", 5));
        Rig rig = new Rig(new GeminiAssistant(mock, AiUsageTracker.unlimited()));
        ExtractionResult r = rig.agent.process(NO_VENDOR_LABEL, "w");
        assertFalse(r.fields().containsKey("vendor"));
        assertEquals(Status.NEEDS_REVIEW, r.status());
        assertTrue(r.escalations().contains("AI suggested an unsupported value for vendor"));
        assertTrue(rig.audited("AI_REJECTED"));
        assertEquals(1, rig.reviews.size());
    }

    @Test
    public void evidenceVerifierCannotBeBypassedByAnAssistant() {
        // A buggy assistant hands back a value with fabricated evidence; the agent must still reject it.
        AiAssistant rogue = new StubAssistant(new FieldValue("vendor", FieldType.TEXT, "Wayne Enterprises",
                ValueParser.parse("Wayne Enterprises", FieldType.TEXT).orElseThrow(), 0.99,
                new Evidence(1, 5, "Issued by: Wayne Enterprises"), "gemini"));
        Rig rig = new Rig(rogue);
        ExtractionResult r = rig.agent.process(NO_VENDOR_LABEL, "w");
        assertFalse(r.fields().containsKey("vendor"));
        assertTrue(rig.audited("EVIDENCE_REJECTED"));
        assertEquals(Status.NEEDS_REVIEW, r.status());
    }

    @Test
    public void disagreementWithDeterministicValueEscalates() {
        DocumentRecord doc = new DocumentRecord("inv-disagree", "test", List.of(NO_VENDOR_LABEL.pages().get(0)
                + "\nPrevious ref INV-9999"), java.time.Instant.EPOCH);
        int line = lineOf(doc, "Previous ref INV-9999");
        AiAssistant stub = new StubAssistant(new FieldValue("invoice_no", FieldType.ID, "INV-9999",
                ValueParser.parse("INV-9999", FieldType.ID).orElseThrow(), 0.8,
                new Evidence(1, line, "Previous ref INV-9999"), "gemini"));
        Rig rig = new Rig(stub);
        ExtractionResult r = rig.agent.process(doc, "w");
        assertEquals("INV-2001", r.fields().get("invoice_no").value().asText());
        assertTrue(rig.audited("AI_DISAGREES"));
        assertTrue(r.escalations().contains("Deterministic and AI extraction disagree on invoice_no"));
    }

    @Test
    public void geminiFailureFallsBackToTheDeterministicResult() {
        for (GeminiException.Kind kind : GeminiException.Kind.values()) {
            Rig rig = new Rig(new GeminiAssistant(MockGeminiClient.failing(kind), AiUsageTracker.unlimited()));
            ExtractionResult r = rig.agent.process(NO_VENDOR_LABEL, "w");
            assertEquals(Status.NEEDS_REVIEW, r.status());
            assertEquals(List.of("[R11 vendor present] Vendor not identified"), r.escalations());
            assertTrue(rig.audited("AI_UNAVAILABLE"));
        }
    }

    @Test
    public void strongDeterministicExtractionNeverCallsGemini() {
        MockGeminiClient mock = MockGeminiClient.answering("{\"fields\":[]}");
        ExtractionResult r = new Rig(new GeminiAssistant(mock, AiUsageTracker.unlimited()))
                .agent.process(TestDocs.sample("invoice_acme_1001.txt"), "w");
        assertEquals(Status.APPROVED, r.status());
        assertEquals(0, mock.callCount());
    }

    @Test
    public void unknownDocumentCanBeClassifiedOnlyIntoAnExistingPolicyType() {
        DocumentRecord memo = TestDocs.sample("memo_staff_3001.txt");
        MockGeminiClient toInvoice = MockGeminiClient.byPurpose(p -> p.equals("classify")
                ? "{\"type\":\"INVOICE\",\"confidence\":0.6,\"reason\":\"test\"}" : "{\"fields\":[]}");
        Rig rig = new Rig(new GeminiAssistant(toInvoice, AiUsageTracker.unlimited()));
        assertEquals("INVOICE", rig.agent.process(memo, "w").docType());
        assertTrue(rig.audited("AI_CLASSIFIED"));

        MockGeminiClient toMemo = MockGeminiClient.answering("{\"type\":\"MEMO\"}");
        Rig rig2 = new Rig(new GeminiAssistant(toMemo, AiUsageTracker.unlimited()));
        ExtractionResult r = rig2.agent.process(memo, "w");
        assertEquals(DocumentClassifier.UNKNOWN, r.docType());
        assertEquals(Status.NEEDS_REVIEW, r.status());
    }

    @Test
    public void lowConfidenceReviewGetsAdvisoryAiNoteWithoutChangingStatus() throws InterruptedException {
        PlatformConfig base = PlatformConfig.defaults();
        PlatformConfig cfg = new PlatformConfig(base.pipeline(), base.server(),
                new PlatformConfig.TriggerSettings(0.85, Duration.ofMillis(100), Duration.ofSeconds(30), Duration.ofSeconds(5)),
                base.gemini(), base.googleWorkspace(), base.storage());
        MockGeminiClient mock = MockGeminiClient.byPurpose(p -> p.equals("explain")
                ? "{\"summary\":\"Invoice number read by keyword only.\",\"checks\":[\"compare with PO\"]}"
                : "{\"fields\":[]}");
        Orchestrator o = new Orchestrator(OrchestratorDependencies.builder().config(cfg).geminiClient(mock).build());
        RunReport report;
        try (PipelineSession s = o.startSession(1, 500_000L, 4, new PolicySet(TestDocs.realPolicies()), e -> { })) {
            s.dispatch(PlatformEvent.create(EventType.DOCUMENT_LOADED, "test",
                    new DocumentPayload(TestDocs.sample("invoice_acme_1001.txt"))));
            report = s.awaitReport();
        }
        assertEquals(Status.APPROVED, report.results().get(0).status());
        assertEquals(1, report.reviews().size());
        List<String> reasons = report.reviews().get(0).reasons();
        assertTrue(reasons.get(1).startsWith("AI note (advisory only): Invoice number read by keyword only."));
        assertTrue(report.audit().stream().anyMatch(e -> e.kind().equals("AI_EXPLANATION")));
        assertEquals(1, o.dependencies().aiUsage().snapshot().callsByPurpose().get("explain").longValue());
    }

    @Test
    public void defaultDependenciesWithoutKeyKeepGeminiOff() {
        OrchestratorDependencies d = OrchestratorDependencies.defaults();
        assertFalse(d.aiAssistant().enabled());
        assertTrue(d.tools().names().contains("gemini"));
        assertEquals(0, d.aiUsage().snapshot().calls());
    }

    /** Assistant that returns one fixed candidate for any request. */
    private static final class StubAssistant implements AiAssistant {
        private final FieldValue value;

        StubAssistant(FieldValue value) {
            this.value = value;
        }

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public String model() {
            return "stub";
        }

        @Override
        public FieldProposals proposeFields(DocumentRecord doc, String docType, List<FieldSpec> specs) {
            return new FieldProposals(List.of(value), List.of(), Optional.empty());
        }

        @Override
        public Optional<TypeProposal> classify(DocumentRecord doc, Set<String> types) {
            return Optional.empty();
        }

        @Override
        public Optional<String> explain(ExtractionResult result, String lowFields) {
            return Optional.empty();
        }
    }
}
