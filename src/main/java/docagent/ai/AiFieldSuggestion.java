package docagent.ai;

import java.util.Objects;
import java.util.Optional;

/**
 * One field value proposed by Gemini, exactly as the model stated it. It is <b>unverified</b>:
 * nothing here is trusted until {@code EvidenceVerifier} has checked it against the document.
 *
 * @param field           field name
 * @param raw             text the model says it read
 * @param normalizedValue the model's normalised reading, if given
 * @param page            cited page, if given
 * @param line            cited line
 * @param quote           cited line text
 * @param modelConfidence the model's self-reported confidence (audit only; never used as
 *                        extraction confidence)
 */
public record AiFieldSuggestion(String field, String raw, Optional<String> normalizedValue,
                                Optional<Integer> page, int line, String quote, double modelConfidence) {
    /** Validates the fields. */
    public AiFieldSuggestion {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(raw, "raw");
        Objects.requireNonNull(normalizedValue, "normalizedValue");
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(quote, "quote");
    }
}
