package docagent.event;

import java.util.Optional;

/**
 * Typed, immutable payload carried by a {@link PlatformEvent}.
 * Implementations must be immutable and thread-safe.
 */
public interface EventPayload {

    /**
     * @return the document identifier associated with this payload, if this event targets a
     *         specific document (used for default idempotency and audit correlation)
     */
    Optional<String> documentId();

    /**
     * @return a concise, secret-free human-readable description for audit logs
     */
    String summary();
}
