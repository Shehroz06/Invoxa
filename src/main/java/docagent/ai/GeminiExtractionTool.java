package docagent.ai;

import docagent.extract.ExtractionTool;
import docagent.model.DocumentRecord;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.FieldValue;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link ExtractionTool} adapter over {@link AiAssistant}, so Gemini can be named in a policy
 * ({@code using keyword, gemini}) or a retry rule ({@code retry vendor with gemini}) when it is
 * registered. Like every tool, its result is checked by {@code EvidenceVerifier} in the agent.
 *
 * <p>Thread safety: stateless apart from the thread-safe assistant.
 */
public final class GeminiExtractionTool implements ExtractionTool {

    private final AiAssistant assistant;

    /** @param assistant the AI assistant; not null */
    public GeminiExtractionTool(AiAssistant assistant) {
        this.assistant = Objects.requireNonNull(assistant, "assistant");
    }

    @Override
    public String name() {
        return GeminiAssistant.TOOL_NAME;
    }

    /** Gemini spend is tracked in {@link AiUsageTracker}, not in document credits. */
    @Override
    public long costMillis() {
        return 0;
    }

    /**
     * A deliberately conservative prior so the planner prefers deterministic tools whenever
     * they can reach the threshold.
     */
    @Override
    public double prior(FieldType type) {
        return 0.5;
    }

    @Override
    public Optional<FieldValue> extract(DocumentRecord doc, FieldSpec spec) {
        if (!assistant.enabled()) {
            return Optional.empty();
        }
        return assistant.proposeFields(doc, "UNSPECIFIED", List.of(spec)).candidates().stream()
                .filter(v -> v.name().equals(spec.name()))
                .findFirst();
    }
}
