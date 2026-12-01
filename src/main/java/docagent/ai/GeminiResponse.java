package docagent.ai;

import java.util.Objects;

/**
 * A successful Gemini answer.
 *
 * @param text         the model's text output; not null
 * @param model        model that answered; not null
 * @param inputTokens  prompt tokens billed; >= 0
 * @param outputTokens output tokens billed (including any thinking tokens); >= 0
 * @param attempts     HTTP attempts it took (1 = no retry); >= 1
 * @param latencyMillis wall time including retries; >= 0
 */
public record GeminiResponse(String text, String model, long inputTokens, long outputTokens,
                             int attempts, long latencyMillis) {
    /** Validates the fields. */
    public GeminiResponse {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(model, "model");
        if (inputTokens < 0 || outputTokens < 0 || attempts < 1 || latencyMillis < 0) {
            throw new IllegalArgumentException("invalid usage numbers");
        }
    }
}
