package docagent.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Immutable request for a human to review a document the agent could not decide on.
 *
 * @param docId     the document to review; non-blank
 * @param source    where the document came from; non-blank
 * @param reasons   why it needs review; non-empty, copied defensively
 * @param createdAt when the ticket was raised; not null
 */
public record ReviewTicket(String docId, String source, List<String> reasons, Instant createdAt) {

    /**
     * @throws IllegalArgumentException if docId or source is blank, or reasons is empty
     * @throws NullPointerException     if any argument or reason is null
     */
    public ReviewTicket {
        Objects.requireNonNull(docId, "docId");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(createdAt, "createdAt");
        if (docId.isBlank() || source.isBlank()) {
            throw new IllegalArgumentException("docId and source must be non-blank");
        }
        reasons = List.copyOf(reasons);   // defensive copy; List.copyOf also rejects null elements
        if (reasons.isEmpty()) {
            throw new IllegalArgumentException("a review ticket needs at least one reason");
        }
    }
}
