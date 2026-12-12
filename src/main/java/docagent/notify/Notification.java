package docagent.notify;

import java.util.Objects;

/**
 * An immutable message for people (finance team, reviewers).
 *
 * @param kind       what happened; not null
 * @param priority   how urgent; not null
 * @param documentId the document concerned; non-blank
 * @param subject    one-line subject; non-blank, no line breaks
 * @param body       plain-text body; not null
 * @param dedupKey   equal keys are sent only once per session; non-blank
 */
public record Notification(Kind kind, Priority priority, String documentId, String subject, String body,
                           String dedupKey) {

    /** What the notification is about. */
    public enum Kind {
        /** A document was processed and approved. Off by default (would be noisy). */
        PROCESSED,
        /** The document could not be classified or no field could be extracted. */
        EXTRACTION_FAILED,
        /** A financial anomaly of severity MEDIUM or HIGH. */
        ANOMALY,
        /** A document waits in the review queue. */
        PENDING_REVIEW,
        /** Urgent: a critical anomaly (possible double payment) or a rejected document. */
        ESCALATION,
        /** A monitored contract reaches its 30/15/7-day or expiry warning window (Phase 6). */
        CONTRACT_EXPIRING
    }

    /** Urgency. */
    public enum Priority { LOW, NORMAL, HIGH }

    /** Validates. */
    public Notification {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(priority, "priority");
        if (documentId == null || documentId.isBlank() || subject == null || subject.isBlank()
                || dedupKey == null || dedupKey.isBlank()) {
            throw new IllegalArgumentException("documentId, subject and dedupKey must not be blank");
        }
        if (subject.contains("\n") || subject.contains("\r")) {
            throw new IllegalArgumentException("subject must be one line");
        }
        Objects.requireNonNull(body, "body");
    }
}
