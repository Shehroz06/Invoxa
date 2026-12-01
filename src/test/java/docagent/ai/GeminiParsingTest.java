package docagent.ai;

import org.junit.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Tests {@link Json} and {@link GeminiResponseParser}: valid, fenced, malformed and partial answers. */
public class GeminiParsingTest {

    @Test
    public void jsonParsesNestedValuesAndEscapes() {
        Object v = Json.parse("{\"a\":[1,2.5,-3e2],\"b\":{\"c\":\"x\\\"y\\u00e9\\n\"},\"t\":true,\"n\":null}");
        Map<String, Object> m = Json.asObject(v).orElseThrow();
        assertEquals(List.of(new BigDecimal("1"), new BigDecimal("2.5"), new BigDecimal("-3e2")), m.get("a"));
        assertEquals("x\"yé\n", Json.asObject(m.get("b")).orElseThrow().get("c"));
        assertEquals(Boolean.TRUE, m.get("t"));
        assertTrue(m.containsKey("n"));
        assertEquals(Json.parse(Json.quote("tab\there \"q\" \\")), "tab\there \"q\" \\");
    }

    @Test
    public void jsonRejectsMalformedInput() {
        for (String bad : List.of("", "{", "{\"a\":}", "[1,]", "{\"a\":1} x", "tru", "\"unterminated")) {
            try {
                Json.parse(bad);
                fail("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
    }

    @Test
    public void extractionParsesValidAnswerInsideCodeFence() throws GeminiException {
        String answer = """
                ```json
                {"fields":[
                  {"name":"vendor","found":true,"raw":"Globex Corp","value":"Globex Corp","page":1,"line":3,"quote":"From: Globex Corp","confidence":0.97},
                  {"name":"total","found":false}
                ]}
                ```""";
        GeminiResponseParser.Extraction e = GeminiResponseParser.parseExtraction(answer, Set.of("vendor", "total"));
        assertEquals(1, e.suggestions().size());
        AiFieldSuggestion s = e.suggestions().get(0);
        assertEquals("vendor", s.field());
        assertEquals(3, s.line());
        assertEquals(0.97, s.modelConfidence(), 1e-9);
        assertTrue(e.problems().isEmpty());
    }

    @Test
    public void extractionSkipsEntriesWithMissingKeysOrUnrequestedFields() throws GeminiException {
        String answer = "{\"fields\":[{\"name\":\"total\",\"found\":true,\"raw\":\"10.00\"},"
                + "{\"name\":\"bank_account\",\"found\":true,\"raw\":\"x\",\"line\":1,\"quote\":\"x\"},"
                + "\"junk\"]}";
        GeminiResponseParser.Extraction e = GeminiResponseParser.parseExtraction(answer, Set.of("total"));
        assertTrue(e.suggestions().isEmpty());
        assertEquals(3, e.problems().size());
        assertTrue(e.problems().get(0).startsWith("total:"));
    }

    @Test
    public void extractionRejectsMalformedJson() {
        for (String bad : List.of("not json at all", "[1,2]", "{\"result\":[]}")) {
            try {
                GeminiResponseParser.parseExtraction(bad, Set.of("total"));
                fail("accepted " + bad);
            } catch (GeminiException e) {
                assertEquals(GeminiException.Kind.INVALID_RESPONSE, e.kind());
            }
        }
    }

    @Test
    public void classificationAndExplanationParse() throws GeminiException {
        GeminiResponseParser.Classification c =
                GeminiResponseParser.parseClassification("{\"type\":\"invoice\",\"confidence\":0.9,\"reason\":\"has totals\"}");
        assertEquals("INVOICE", c.type());
        assertEquals("Check totals. Checks: tax; vendor",
                GeminiResponseParser.parseExplanation("{\"summary\":\"Check totals.\",\"checks\":[\"tax\",\" vendor \"]}"));
        try {
            GeminiResponseParser.parseExplanation("{\"checks\":[]}");
            fail("summary is required");
        } catch (GeminiException e) {
            assertEquals(GeminiException.Kind.INVALID_RESPONSE, e.kind());
        }
    }
}
