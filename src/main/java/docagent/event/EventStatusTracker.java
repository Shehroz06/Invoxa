package docagent.event;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Thread-safe tracker of {@link EventProcessingRecord} entries keyed by {@code eventId}.
 *
 * <p>Abstraction function:
 *   AF(records) = map from eventId to its most recent {@link EventProcessingRecord}.
 * <p>Representation invariant:
 *   for every (k, r) in records: r.eventId().equals(k).
 * <p>Thread safety:
 *   backed by {@link ConcurrentHashMap}; values are immutable records.
 */
public final class EventStatusTracker {

    private final ConcurrentMap<String, EventProcessingRecord> records = new ConcurrentHashMap<>();
    private final Clock clock;
    private final List<Consumer<EventProcessingRecord>> listeners = new CopyOnWriteArrayList<>();

    public EventStatusTracker() {
        this(Clock.systemUTC());
    }

    public EventStatusTracker(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Records or updates the status of an event.
     */
    public EventProcessingRecord update(PlatformEvent event, EventStatus status, String detail) {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(detail, "detail");
        EventProcessingRecord rec = new EventProcessingRecord(
                event.eventId(),
                event.type(),
                status,
                clock.instant(),
                detail,
                event.correlationId()
        );
        records.put(event.eventId(), rec);
        assert checkRep();
        for (Consumer<EventProcessingRecord> l : listeners) {
            try {
                l.accept(rec);
            } catch (RuntimeException ignored) {
                // a listener failure must never break dispatch
            }
        }
        return rec;
    }

    /**
     * Registers a listener told about every status change (Observer pattern), e.g. to persist it.
     * Listeners run on the caller's thread and must be fast; their exceptions are ignored.
     */
    public void subscribe(Consumer<EventProcessingRecord> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * @param eventId event identifier
     * @return current status record for {@code eventId}, if tracked
     */
    public Optional<EventProcessingRecord> get(String eventId) {
        Objects.requireNonNull(eventId, "eventId");
        return Optional.ofNullable(records.get(eventId));
    }

    /**
     * @return snapshot of all tracked records ordered by {@code updatedAt} then {@code eventId}
     */
    public List<EventProcessingRecord> snapshot() {
        List<EventProcessingRecord> list = new ArrayList<>(records.values());
        list.sort(Comparator.comparing(EventProcessingRecord::updatedAt)
                .thenComparing(EventProcessingRecord::eventId));
        return List.copyOf(list);
    }

    /** @return number of tracked event records */
    public int size() {
        return records.size();
    }

    private boolean checkRep() {
        for (var entry : records.entrySet()) {
            if (!entry.getKey().equals(entry.getValue().eventId())) {
                throw new AssertionError("EventStatusTracker RI violated for key " + entry.getKey());
            }
        }
        return true;
    }
}
