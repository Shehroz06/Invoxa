package docagent.event;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable status record for a dispatched {@link PlatformEvent}.
 *
 * @param eventId       event identifier; non-blank
 * @param type          event type; not null
 * @param status        current processing status; not null
 * @param updatedAt     timestamp of this status update; not null
 * @param detail        human-readable status or error message; not null
 * @param correlationId optional correlation identifier; not null
 */
public record EventProcessingRecord(
        String eventId,
        EventType type,
        EventStatus status,
        Instant updatedAt,
        String detail,
        Optional<String> correlationId
) {
    public EventProcessingRecord {
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("eventId must not be blank");
        }
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(detail, "detail");
        Objects.requireNonNull(correlationId, "correlationId");
    }
}
