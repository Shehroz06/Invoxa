package docagent.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Immutable entry in the audit trail: one thing an agent did, numbered in the order it
 * happened across all threads.
 *
 * @param seq    1-based position in the audit trail; seq >= 1
 * @param time   when it happened; not null
 * @param docId  the document it concerns, or "-" for run-level events; non-blank
 * @param actor  the thread or component that did it (e.g. "agent-2"); non-blank
 * @param kind   a short upper-case event kind such as TOOL_HIT or RULE_FIRED; non-blank
 * @param detail human-readable detail; not null (may be empty)
 */
public record AuditEvent(long seq, Instant time, String docId, String actor, String kind, String detail) {

    /**
     * @throws IllegalArgumentException if seq < 1 or a non-blank argument is blank
     * @throws NullPointerException     if any reference argument is null
     */
    public AuditEvent {
        if (seq < 1) {
            throw new IllegalArgumentException("seq must be >= 1: " + seq);
        }
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(detail, "detail");
        for (String s : new String[] {docId, actor, kind}) {
            Objects.requireNonNull(s, "docId/actor/kind");
            if (s.isBlank()) {
                throw new IllegalArgumentException("docId, actor and kind must be non-blank");
            }
        }
    }
}
