package docagent.event;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Immutable event envelope shared across all triggers and processing stages.
 *
 * <p>Abstraction function:
 *   AF(...) = an immutable platform event with unique id {@code eventId}, type {@code type},
 *   originating {@code source}, occurrence {@code timestamp}, typed {@code payload},
 *   optional {@code correlationId}, and optional {@code idempotencyKey}.
 *
 * <p>Representation invariant:
 *   {@code eventId} and {@code source} are non-blank; {@code type}, {@code timestamp},
 *   {@code payload}, {@code correlationId}, and {@code idempotencyKey} are non-null;
 *   if present, {@code correlationId} and {@code idempotencyKey} are non-blank.
 */
public final class PlatformEvent {

    private final String eventId;
    private final EventType type;
    private final String source;
    private final Instant timestamp;
    private final EventPayload payload;
    private final Optional<String> correlationId;
    private final Optional<String> idempotencyKey;

    private PlatformEvent(
            String eventId,
            EventType type,
            String source,
            Instant timestamp,
            EventPayload payload,
            Optional<String> correlationId,
            Optional<String> idempotencyKey
    ) {
        this.eventId = requireNonBlank(eventId, "eventId");
        this.type = Objects.requireNonNull(type, "type");
        this.source = requireNonBlank(source, "source");
        this.timestamp = Objects.requireNonNull(timestamp, "timestamp");
        this.payload = Objects.requireNonNull(payload, "payload");
        this.correlationId = normalizeOptional(correlationId, "correlationId");
        this.idempotencyKey = normalizeOptional(idempotencyKey, "idempotencyKey");
        assert checkRep();
    }

    private boolean checkRep() {
        if (eventId.isBlank() || source.isBlank()) {
            throw new AssertionError("PlatformEvent has blank eventId or source");
        }
        if (correlationId.isPresent() && correlationId.get().isBlank()) {
            throw new AssertionError("PlatformEvent has blank correlationId");
        }
        if (idempotencyKey.isPresent() && idempotencyKey.get().isBlank()) {
            throw new AssertionError("PlatformEvent has blank idempotencyKey");
        }
        return true;
    }

    /**
     * Creates a new event with a generated UUID eventId and current UTC timestamp.
     */
    public static PlatformEvent create(EventType type, String source, EventPayload payload) {
        return builder(type, source, payload).build();
    }

    /**
     * Creates a new event with an explicit correlationId and generated UUID eventId.
     */
    public static PlatformEvent create(EventType type, String source, EventPayload payload, String correlationId) {
        return builder(type, source, payload).correlationId(correlationId).build();
    }

    public static Builder builder(EventType type, String source, EventPayload payload) {
        return new Builder(type, source, payload);
    }

    public String eventId() {
        return eventId;
    }

    public EventType type() {
        return type;
    }

    public String source() {
        return source;
    }

    public Instant timestamp() {
        return timestamp;
    }

    public EventPayload payload() {
        return payload;
    }

    public Optional<String> correlationId() {
        return correlationId;
    }

    /**
     * @return explicit idempotency key if supplied, otherwise the payload's documentId if present
     */
    public Optional<String> effectiveIdempotencyKey() {
        return idempotencyKey.isPresent() ? idempotencyKey : payload.documentId();
    }

    public Optional<String> idempotencyKey() {
        return idempotencyKey;
    }

    private static String requireNonBlank(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    private static Optional<String> normalizeOptional(Optional<String> opt, String field) {
        Objects.requireNonNull(opt, field);
        opt.ifPresent(v -> {
            if (v.isBlank()) {
                throw new IllegalArgumentException(field + " must not be blank when present");
            }
        });
        return opt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PlatformEvent that)) {
            return false;
        }
        return eventId.equals(that.eventId)
                && type == that.type
                && source.equals(that.source)
                && timestamp.equals(that.timestamp)
                && payload.equals(that.payload)
                && correlationId.equals(that.correlationId)
                && idempotencyKey.equals(that.idempotencyKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(eventId, type, source, timestamp, payload, correlationId, idempotencyKey);
    }

    @Override
    public String toString() {
        return "PlatformEvent[eventId=" + eventId
                + ", type=" + type
                + ", source=" + source
                + ", timestamp=" + timestamp
                + ", payload=" + payload.summary()
                + correlationId.map(c -> ", correlationId=" + c).orElse("") + "]";
    }

    public static final class Builder {
        private String eventId = UUID.randomUUID().toString();
        private final EventType type;
        private final String source;
        private Instant timestamp = Instant.now();
        private final EventPayload payload;
        private Optional<String> correlationId = Optional.empty();
        private Optional<String> idempotencyKey = Optional.empty();

        private Builder(EventType type, String source, EventPayload payload) {
            this.type = Objects.requireNonNull(type, "type");
            this.source = requireNonBlank(source, "source");
            this.payload = Objects.requireNonNull(payload, "payload");
        }

        public Builder eventId(String eventId) {
            this.eventId = eventId;
            return this;
        }

        public Builder timestamp(Instant timestamp) {
            this.timestamp = timestamp;
            return this;
        }

        public Builder correlationId(String correlationId) {
            this.correlationId = Optional.ofNullable(correlationId);
            return this;
        }

        public Builder idempotencyKey(String idempotencyKey) {
            this.idempotencyKey = Optional.ofNullable(idempotencyKey);
            return this;
        }

        public PlatformEvent build() {
            return new PlatformEvent(eventId, type, source, timestamp, payload, correlationId, idempotencyKey);
        }
    }
}
