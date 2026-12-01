package docagent.ai;

import java.util.Objects;

/**
 * One prompt sent to Gemini.
 *
 * @param purpose           short label for logs and usage accounting (e.g. "extract"); non-blank
 * @param systemInstruction instructions that frame the task; not null (may be empty)
 * @param prompt            the user prompt; non-blank
 * @param expectJson        if true, asks the model for {@code application/json} output
 */
public record GeminiRequest(String purpose, String systemInstruction, String prompt, boolean expectJson) {
    /** Validates the fields. */
    public GeminiRequest {
        if (purpose == null || purpose.isBlank()) {
            throw new IllegalArgumentException("purpose must be non-blank");
        }
        Objects.requireNonNull(systemInstruction, "systemInstruction");
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("prompt must be non-blank");
        }
    }

    /** Never prints prompt text, which may contain document content. */
    @Override
    public String toString() {
        return "GeminiRequest[purpose=" + purpose + ", promptChars=" + prompt.length() + ", json=" + expectJson + "]";
    }
}
