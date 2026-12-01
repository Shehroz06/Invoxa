package docagent.ai;

import docagent.extract.ValueParser;
import docagent.model.DocumentRecord;
import docagent.model.Evidence;
import docagent.model.ExtractionResult;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.FieldValue;
import docagent.model.Value;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * {@link AiAssistant} backed by a {@link GeminiClient}. Builds structured prompts, enforces the
 * call cap, records usage in {@link AiUsageTracker}, parses answers, and grounds each proposed
 * value to a real line of the document.
 *
 * <p><b>Confidence policy:</b> the model's self-reported confidence is never used as extraction
 * confidence. A grounded candidate gets the fixed {@link #CANDIDATE_CONFIDENCE}, and it only
 * counts after the agent's {@code EvidenceVerifier} accepts it.
 *
 * <p><b>Thread safety:</b> fields are final and refer to thread-safe objects (client, tracker,
 * {@link ConcurrentHashMap} cache).
 */
public final class GeminiAssistant implements AiAssistant {

    /** Tool name used in audit records and FieldValue.tool() for Gemini-sourced values. */
    public static final String TOOL_NAME = "gemini";

    /**
     * Confidence assigned to a Gemini value that is grounded in the document text. Fixed and
     * independent of what the model claims; it equals the invoice threshold, so it can satisfy
     * the policy, but it stays below the 0.9 that rule R03 asks for on totals (which then retries
     * with the deterministic layout tool).
     */
    public static final double CANDIDATE_CONFIDENCE = 0.80;

    private static final int CACHE_LIMIT = 512;

    private final GeminiClient client;
    private final AiUsageTracker usage;
    private final Map<String, FieldProposals> cache = new ConcurrentHashMap<>();

    /**
     * @param client Gemini client; not null
     * @param usage  usage tracker; not null
     */
    public GeminiAssistant(GeminiClient client, AiUsageTracker usage) {
        this.client = Objects.requireNonNull(client, "client");
        this.usage = Objects.requireNonNull(usage, "usage");
    }

    @Override
    public boolean enabled() {
        return client.isAvailable();
    }

    @Override
    public String model() {
        return client.model();
    }

    /** @return the usage tracker */
    public AiUsageTracker usage() {
        return usage;
    }

    @Override
    public FieldProposals proposeFields(DocumentRecord doc, String docType, List<FieldSpec> specs) {
        Objects.requireNonNull(doc, "doc");
        if (specs.isEmpty()) {
            return new FieldProposals(List.of(), List.of(), Optional.empty());
        }
        String key = doc.id() + "|" + doc.fullText().hashCode() + "|"
                + specs.stream().map(FieldSpec::name).sorted().collect(Collectors.joining(","));
        FieldProposals cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        FieldProposals fresh = askForFields(doc, docType, specs);
        if (fresh.failure().isEmpty()) {
            if (cache.size() >= CACHE_LIMIT) {
                cache.clear();
            }
            cache.put(key, fresh);
        }
        return fresh;
    }

    private FieldProposals askForFields(DocumentRecord doc, String docType, List<FieldSpec> specs) {
        Map<String, FieldSpec> byName = new LinkedHashMap<>();
        specs.forEach(s -> byName.put(s.name(), s));
        Outcome o = call(PromptTemplates.extraction(doc, docType, specs));
        if (o.failure != null) {
            return FieldProposals.failed(o.failure);
        }
        GeminiResponseParser.Extraction parsed;
        try {
            parsed = GeminiResponseParser.parseExtraction(o.text, byName.keySet());
        } catch (GeminiException e) {
            usage.recordFailure(e.kind());
            return FieldProposals.failed(e.kind() + ": " + e.getMessage());
        }
        List<FieldValue> candidates = new ArrayList<>();
        List<String> rejected = new ArrayList<>(parsed.problems());
        for (AiFieldSuggestion s : parsed.suggestions()) {
            ground(doc, byName.get(s.field()), s).ifPresentOrElse(candidates::add,
                    () -> rejected.add(s.field() + ": " + whyUngrounded(doc, byName.get(s.field()), s)));
        }
        return new FieldProposals(candidates, rejected, Optional.empty());
    }

    /**
     * Ties a suggestion to a real line. If the cited line does not contain the raw text but
     * exactly one line does (and it matches the quote), that line is used. Values are re-parsed
     * from the raw text by the deterministic ValueParser; the model's own normalised value must
     * agree for money, numbers and dates.
     */
    static Optional<FieldValue> ground(DocumentRecord doc, FieldSpec spec, AiFieldSuggestion s) {
        Optional<Integer> line = locate(doc, s);
        if (line.isEmpty()) {
            return Optional.empty();
        }
        Optional<Value> value = ValueParser.parse(s.raw(), spec.type());
        if (value.isEmpty() || !normalizedAgrees(spec.type(), s, value.get())) {
            return Optional.empty();
        }
        int n = line.get();
        Evidence ev = new Evidence(doc.pageOf(n), n, doc.line(n));
        return Optional.of(new FieldValue(spec.name(), spec.type(), s.raw(), value.get(),
                CANDIDATE_CONFIDENCE, ev, TOOL_NAME));
    }

    private static String whyUngrounded(DocumentRecord doc, FieldSpec spec, AiFieldSuggestion s) {
        if (locate(doc, s).isEmpty()) {
            return "\"" + s.raw() + "\" not found on cited line " + s.line() + " or any single matching line";
        }
        Optional<Value> value = ValueParser.parse(s.raw(), spec.type());
        if (value.isEmpty()) {
            return "\"" + s.raw() + "\" does not read as " + spec.type();
        }
        return "model value " + s.normalizedValue().orElse("?") + " disagrees with quoted text \"" + s.raw() + "\"";
    }

    private static Optional<Integer> locate(DocumentRecord doc, AiFieldSuggestion s) {
        if (s.line() <= doc.lineCount() && doc.line(s.line()).contains(s.raw())) {
            return Optional.of(s.line());
        }
        List<Integer> matches = new ArrayList<>();
        for (int n = 1; n <= doc.lineCount(); n++) {
            if (doc.line(n).contains(s.raw())) {
                matches.add(n);
            }
        }
        if (matches.size() == 1) {
            return Optional.of(matches.get(0));
        }
        List<Integer> quoted = matches.stream().filter(n -> doc.line(n).strip().equals(s.quote().strip())).toList();
        return quoted.size() == 1 ? Optional.of(quoted.get(0)) : Optional.empty();
    }

    private static boolean normalizedAgrees(FieldType type, AiFieldSuggestion s, Value parsed) {
        if (s.normalizedValue().isEmpty() || type == FieldType.TEXT || type == FieldType.ID) {
            return true;
        }
        Optional<Value> norm = ValueParser.parse(s.normalizedValue().get(), type);
        return norm.isEmpty() || norm.get().equals(parsed);
    }

    @Override
    public Optional<TypeProposal> classify(DocumentRecord doc, Set<String> types) {
        if (types.isEmpty()) {
            return Optional.empty();
        }
        Outcome o = call(PromptTemplates.classification(doc, types));
        if (o.failure != null) {
            return Optional.empty();
        }
        try {
            GeminiResponseParser.Classification c = GeminiResponseParser.parseClassification(o.text);
            return types.contains(c.type())
                    ? Optional.of(new TypeProposal(c.type(), c.modelConfidence(), c.reason()))
                    : Optional.empty();
        } catch (GeminiException e) {
            usage.recordFailure(e.kind());
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> explain(ExtractionResult result, String lowFields) {
        Outcome o = call(PromptTemplates.explanation(result, lowFields));
        if (o.failure != null) {
            return Optional.empty();
        }
        try {
            String text = GeminiResponseParser.parseExplanation(o.text);
            return Optional.of(text.length() > 600 ? text.substring(0, 600) + "..." : text);
        } catch (GeminiException e) {
            usage.recordFailure(e.kind());
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> investigate(String anomaly, List<String> evidence, ExtractionResult result) {
        Outcome o = call(PromptTemplates.investigation(anomaly, evidence, result));
        if (o.failure != null) {
            return Optional.empty();
        }
        try {
            String text = GeminiResponseParser.parseInvestigation(o.text);
            return Optional.of(text.length() > 800 ? text.substring(0, 800) + "..." : text);
        } catch (GeminiException e) {
            usage.recordFailure(e.kind());
            return Optional.empty();
        }
    }

    private record Outcome(String text, String failure) {
    }

    private Outcome call(GeminiRequest req) {
        if (!client.isAvailable()) {
            return new Outcome(null, "UNAVAILABLE: Gemini not configured");
        }
        if (!usage.tryAcquireCall(req.purpose())) {
            return new Outcome(null, "UNAVAILABLE: Gemini call cap for this run reached");
        }
        try {
            GeminiResponse r = client.generate(req);
            usage.recordSuccess(r);
            return new Outcome(r.text(), null);
        } catch (GeminiException e) {
            usage.recordFailure(e.kind());
            return new Outcome(null, e.kind() + ": " + e.getMessage());
        } catch (RuntimeException e) {
            usage.recordFailure(GeminiException.Kind.INVALID_RESPONSE);
            return new Outcome(null, "INVALID_RESPONSE: " + e.getClass().getSimpleName());
        }
    }
}
