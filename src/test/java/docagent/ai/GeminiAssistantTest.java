package docagent.ai;

import docagent.TestDocs;
import docagent.extract.EvidenceVerifier;
import docagent.model.DocumentRecord;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.FieldValue;
import org.junit.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests {@link GeminiAssistant} with {@link MockGeminiClient}: grounding of proposals in the
 * document, rejection of unsupported values, failure fallback, call cap, usage tracking, and
 * the {@link GeminiExtractionTool} adapter.
 */
public class GeminiAssistantTest {

    private static final DocumentRecord DOC = TestDocs.doc(
            "GLOBEX CORPORATION\nInvoice No: INV-2001\nIssued by: Globex Corporation\nAmount payable 1,250.00 USD\nDue on 2026-12-02");
    private static final FieldSpec VENDOR = new FieldSpec("vendor", FieldType.TEXT, List.of("Vendor"), null, List.of("keyword"));
    private static final FieldSpec TOTAL = new FieldSpec("total", FieldType.MONEY, List.of("Total"), null, List.of("keyword"));
    private static final FieldSpec DUE = new FieldSpec("due_date", FieldType.DATE, List.of("Due Date"), null, List.of("keyword"));

    private static String field(String name, String raw, String value, int line, String quote) {
        return "{\"name\":\"" + name + "\",\"found\":true,\"raw\":" + Json.quote(raw) + ",\"value\":" + Json.quote(value)
                + ",\"page\":1,\"line\":" + line + ",\"quote\":" + Json.quote(quote) + ",\"confidence\":0.99}";
    }

    private static String fields(String... entries) {
        return "{\"fields\":[" + String.join(",", entries) + "]}";
    }

    @Test
    public void groundedProposalsPassEvidenceVerifierWithFixedConfidence() {
        MockGeminiClient mock = MockGeminiClient.answering(fields(
                field("vendor", "Globex Corporation", "Globex Corporation", 3, "Issued by: Globex Corporation"),
                field("total", "1,250.00", "1250.00", 4, "Amount payable 1,250.00 USD"),
                field("due_date", "2026-12-02", "2026-12-02", 5, "Due on 2026-12-02")));
        AiUsageTracker usage = AiUsageTracker.unlimited();
        AiAssistant.FieldProposals p = new GeminiAssistant(mock, usage).proposeFields(DOC, "INVOICE", List.of(VENDOR, TOTAL, DUE));

        assertTrue(p.failure().isEmpty());
        assertEquals(3, p.candidates().size());
        EvidenceVerifier verifier = new EvidenceVerifier();
        for (FieldValue v : p.candidates()) {
            assertEquals(Optional.empty(), verifier.check(DOC, v));
            assertEquals("gemini", v.tool());
            // model said 0.99 - never used as extraction confidence
            assertEquals(GeminiAssistant.CANDIDATE_CONFIDENCE, v.confidence(), 1e-9);
        }
        assertEquals(1, usage.snapshot().successes());
        assertTrue(mock.requests().get(0).prompt().contains("[p1 L3] Issued by: Globex Corporation"));
    }

    @Test
    public void wrongLineNumberIsRelocatedOnlyWhenTheRawTextIsUnique() {
        MockGeminiClient mock = MockGeminiClient.answering(fields(
                field("vendor", "Issued by: Globex Corporation", "x", 1, "Issued by: Globex Corporation")));
        AiAssistant.FieldProposals p = new GeminiAssistant(mock, AiUsageTracker.unlimited())
                .proposeFields(DOC, "INVOICE", List.of(VENDOR));
        assertEquals(3, p.candidates().get(0).evidence().line());
    }

    @Test
    public void hallucinatedOrInconsistentValuesAreRejected() {
        MockGeminiClient mock = MockGeminiClient.answering(fields(
                field("vendor", "Initech LLC", "Initech LLC", 3, "Issued by: Initech LLC"),          // not in document
                field("total", "1,250.00", "9999.00", 4, "Amount payable 1,250.00 USD"),           // value disagrees with quote
                field("due_date", "Due on", "2026-12-02", 5, "Due on 2026-12-02")));               // raw is not a date
        AiAssistant.FieldProposals p = new GeminiAssistant(mock, AiUsageTracker.unlimited())
                .proposeFields(DOC, "INVOICE", List.of(VENDOR, TOTAL, DUE));
        assertTrue(p.candidates().isEmpty());
        assertEquals(3, p.rejected().size());
        assertTrue(p.rejected().get(0).startsWith("vendor:"));
        assertTrue(p.rejected().get(1).contains("disagrees"));
        assertTrue(p.rejected().get(2).contains("does not read as DATE"));
    }

    @Test
    public void failuresAndMalformedAnswersFallBackGracefully() {
        for (GeminiException.Kind kind : List.of(GeminiException.Kind.TIMEOUT, GeminiException.Kind.RATE_LIMITED,
                GeminiException.Kind.SERVER_ERROR, GeminiException.Kind.AUTH)) {
            AiUsageTracker usage = AiUsageTracker.unlimited();
            AiAssistant.FieldProposals p = new GeminiAssistant(MockGeminiClient.failing(kind), usage)
                    .proposeFields(DOC, "INVOICE", List.of(VENDOR));
            assertTrue(p.failure().orElseThrow().startsWith(kind.name()));
            assertEquals(Long.valueOf(1), usage.snapshot().failuresByKind().get(kind.name()));
        }
        AiUsageTracker usage = AiUsageTracker.unlimited();
        AiAssistant.FieldProposals p = new GeminiAssistant(MockGeminiClient.answering("Sure! The vendor is Globex."), usage)
                .proposeFields(DOC, "INVOICE", List.of(VENDOR));
        assertTrue(p.failure().orElseThrow().startsWith("INVALID_RESPONSE"));
        // a runtime bug inside a client is also contained
        GeminiClient broken = new MockGeminiClient(r -> {
            throw new IllegalStateException("bug");
        });
        assertTrue(new GeminiAssistant(broken, usage).proposeFields(DOC, "INVOICE", List.of(VENDOR)).failure().isPresent());
    }

    @Test
    public void unavailableClientMakesNoCalls() {
        MockGeminiClient mock = new MockGeminiClient(r -> "{}", false);
        GeminiAssistant a = new GeminiAssistant(mock, AiUsageTracker.unlimited());
        assertFalse(a.enabled());
        assertTrue(a.proposeFields(DOC, "INVOICE", List.of(VENDOR)).failure().isPresent());
        assertEquals(Optional.empty(), a.classify(DOC, Set.of("INVOICE")));
        assertEquals(0, mock.callCount());
        assertFalse(AiAssistant.disabled().enabled());
    }

    @Test
    public void successfulAnswersAreCachedPerDocumentAndFieldSet() {
        MockGeminiClient mock = MockGeminiClient.answering(fields());
        GeminiAssistant a = new GeminiAssistant(mock, AiUsageTracker.unlimited());
        a.proposeFields(DOC, "INVOICE", List.of(VENDOR, TOTAL));
        a.proposeFields(DOC, "INVOICE", List.of(TOTAL, VENDOR));
        assertEquals(1, mock.callCount());
    }

    @Test
    public void classificationMustNameAKnownType() {
        GeminiAssistant ok = new GeminiAssistant(MockGeminiClient.answering("{\"type\":\"CONTRACT\",\"confidence\":0.8}"),
                AiUsageTracker.unlimited());
        assertEquals("CONTRACT", ok.classify(DOC, Set.of("INVOICE", "CONTRACT")).orElseThrow().type());
        GeminiAssistant unknown = new GeminiAssistant(MockGeminiClient.answering("{\"type\":\"PURCHASE_ORDER\"}"),
                AiUsageTracker.unlimited());
        assertEquals(Optional.empty(), unknown.classify(DOC, Set.of("INVOICE", "CONTRACT")));
    }

    @Test
    public void callCapHoldsUnderConcurrency() throws InterruptedException {
        AiUsageTracker usage = new AiUsageTracker(5, 0.30, 2.50);
        MockGeminiClient mock = MockGeminiClient.answering("{\"type\":\"INVOICE\"}");
        GeminiAssistant a = new GeminiAssistant(mock, usage);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        for (int i = 0; i < 40; i++) {
            pool.execute(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                a.classify(DOC, Set.of("INVOICE"));
            });
        }
        go.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        AiUsageTracker.Snapshot s = usage.snapshot();
        assertEquals(5, s.calls());
        assertEquals(5, mock.callCount());
        assertEquals(35, s.skipped());
        assertTrue(s.estimatedUsd().signum() > 0);
        assertTrue(s.toJson().contains("\"skippedByCallCap\": 35"));
    }

    @Test
    public void extractionToolAdapterReturnsGroundedValueOrNothing() {
        MockGeminiClient mock = MockGeminiClient.answering(fields(
                field("vendor", "Globex Corporation", "Globex Corporation", 3, "Issued by: Globex Corporation")));
        GeminiExtractionTool tool = new GeminiExtractionTool(new GeminiAssistant(mock, AiUsageTracker.unlimited()));
        assertEquals("gemini", tool.name());
        assertEquals(0, tool.costMillis());
        assertEquals("Globex Corporation", tool.extract(DOC, VENDOR).orElseThrow().value().asText());
        assertEquals(Optional.empty(), new GeminiExtractionTool(AiAssistant.disabled()).extract(DOC, VENDOR));
    }
}
