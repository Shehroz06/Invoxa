package docagent.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Turns Gemini's JSON answers into typed objects. Tolerates markdown code fences around the
 * JSON; rejects anything structurally wrong with {@link GeminiException.Kind#INVALID_RESPONSE};
 * skips (and reports) individual malformed field entries instead of failing the whole answer.
 *
 * <p>Stateless.
 */
public final class GeminiResponseParser {

    /**
     * Parsed extraction answer.
     *
     * @param suggestions well-formed suggestions for requested fields
     * @param problems    why other entries were skipped
     */
    public record Extraction(List<AiFieldSuggestion> suggestions, List<String> problems) {
        /** Copies the lists. */
        public Extraction {
            suggestions = List.copyOf(suggestions);
            problems = List.copyOf(problems);
        }
    }

    /**
     * Parsed classification answer.
     *
     * @param type            the type the model chose (upper case)
     * @param modelConfidence model's confidence, 0 if absent
     * @param reason          short reason, may be empty
     */
    public record Classification(String type, double modelConfidence, String reason) {
    }

    private GeminiResponseParser() {
    }

    /**
     * @param text      model answer
     * @param requested field names that were asked for; others are ignored
     * @return the parsed suggestions
     * @throws GeminiException if the answer is not a JSON object with a "fields" array
     */
    public static Extraction parseExtraction(String text, Set<String> requested) throws GeminiException {
        Map<String, Object> root = object(text);
        List<Object> entries = Json.asArray(root.get("fields"))
                .orElseThrow(() -> invalid("answer has no \"fields\" array"));
        List<AiFieldSuggestion> out = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (Object e : entries) {
            Optional<Map<String, Object>> m = Json.asObject(e);
            if (m.isEmpty()) {
                problems.add("entry is not an object");
                continue;
            }
            Map<String, Object> f = m.get();
            Optional<String> name = Json.asString(f.get("name"));
            if (name.isEmpty() || !requested.contains(name.get())) {
                problems.add("entry for unknown or unrequested field " + name.orElse("<none>"));
                continue;
            }
            if (!Json.asBoolean(f.get("found")).orElse(false)) {
                continue;   // the model says it is not there: nothing to verify
            }
            Optional<String> raw = Json.asString(f.get("raw")).filter(s -> !s.isBlank());
            Optional<Integer> line = Json.asInt(f.get("line")).filter(n -> n >= 1);
            Optional<String> quote = Json.asString(f.get("quote"));
            if (raw.isEmpty() || line.isEmpty() || quote.isEmpty()) {
                problems.add(name.get() + ": missing raw, line or quote");
                continue;
            }
            double conf = Json.asDouble(f.get("confidence")).filter(c -> c >= 0 && c <= 1).orElse(0.0);
            Optional<String> value = Json.asString(f.get("value")).filter(s -> !s.isBlank())
                    .or(() -> Json.asDouble(f.get("value")).map(d -> f.get("value").toString()));
            out.add(new AiFieldSuggestion(name.get(), raw.get(), value,
                    Json.asInt(f.get("page")).filter(p -> p >= 1), line.get(), quote.get(), conf));
        }
        return new Extraction(out, problems);
    }

    /**
     * @param text model answer
     * @return the parsed classification
     * @throws GeminiException if the answer has no "type" string
     */
    public static Classification parseClassification(String text) throws GeminiException {
        Map<String, Object> root = object(text);
        String type = Json.asString(root.get("type")).map(String::strip).filter(s -> !s.isEmpty())
                .orElseThrow(() -> invalid("answer has no \"type\""));
        return new Classification(type.toUpperCase(java.util.Locale.ROOT),
                Json.asDouble(root.get("confidence")).orElse(0.0),
                Json.asString(root.get("reason")).orElse(""));
    }

    /**
     * @param text model answer
     * @return "summary" plus "checks" joined into one line
     * @throws GeminiException if the answer has no "summary" string
     */
    public static String parseExplanation(String text) throws GeminiException {
        Map<String, Object> root = object(text);
        String summary = Json.asString(root.get("summary")).map(String::strip).filter(s -> !s.isEmpty())
                .orElseThrow(() -> invalid("answer has no \"summary\""));
        List<String> checks = new ArrayList<>();
        Json.asArray(root.get("checks")).orElse(List.of())
                .forEach(c -> Json.asString(c).map(String::strip).filter(s -> !s.isEmpty()).ifPresent(checks::add));
        return checks.isEmpty() ? summary : summary + " Checks: " + String.join("; ", checks);
    }

    /**
     * @param text model answer to an investigation prompt
     * @return "Risk: x. summary Likely causes: ... Checks: ..." in one line
     * @throws GeminiException if the answer has no "summary" string
     */
    public static String parseInvestigation(String text) throws GeminiException {
        Map<String, Object> root = object(text);
        String summary = Json.asString(root.get("summary")).map(String::strip).filter(s -> !s.isEmpty())
                .orElseThrow(() -> invalid("answer has no \"summary\""));
        StringBuilder b = new StringBuilder();
        Json.asString(root.get("risk")).map(String::strip).filter(s -> !s.isEmpty())
                .ifPresent(r -> b.append("Risk: ").append(r).append(". "));
        b.append(summary);
        appendList(b, " Likely causes: ", root.get("likelyCauses"));
        appendList(b, " Checks: ", root.get("checks"));
        return b.toString();
    }

    private static void appendList(StringBuilder b, String label, Object value) {
        List<String> items = new ArrayList<>();
        Json.asArray(value).orElse(List.of())
                .forEach(c -> Json.asString(c).map(String::strip).filter(s -> !s.isEmpty()).ifPresent(items::add));
        if (!items.isEmpty()) {
            b.append(label).append(String.join("; ", items));
        }
    }

    private static Map<String, Object> object(String text) throws GeminiException {
        String t = stripFences(text);
        try {
            return Json.asObject(Json.parse(t)).orElseThrow(() -> invalid("answer is not a JSON object"));
        } catch (IllegalArgumentException e) {
            throw invalid("answer is not valid JSON (" + e.getMessage() + ")");
        }
    }

    static String stripFences(String text) {
        String t = text == null ? "" : text.strip();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            t = nl < 0 ? "" : t.substring(nl + 1);
            if (t.endsWith("```")) {
                t = t.substring(0, t.length() - 3);
            }
        }
        return t.strip();
    }

    private static GeminiException invalid(String message) {
        return new GeminiException(GeminiException.Kind.INVALID_RESPONSE, message);
    }
}
