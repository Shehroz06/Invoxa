package docagent.event;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe idempotency guard ensuring that neither duplicate {@code eventId}s nor duplicate
 * document/idempotency keys cause repeated processing under concurrent submissions.
 *
 * <p>Abstraction function:
 *   AF(seenEvents, claimedKeys) = the set of already-seen eventIds and the map of active
 *   scoped idempotency keys to the eventId that claimed them.
 *
 * <p>Representation invariant:
 *   no null/blank keys or values in either map.
 *
 * <p>Thread safety:
 *   all state lives in {@link ConcurrentHashMap}s and reservations use atomic {@code putIfAbsent}.
 */
public final class IdempotencyGuard {

    private static final Set<EventType> INGESTION_TYPES = EnumSet.of(
            EventType.DOCUMENT_LOADED,
            EventType.DOCUMENT_DISCOVERED,
            EventType.DOCUMENT_UPLOADED,
            EventType.EMAIL_RECEIVED,
            EventType.DRIVE_DOCUMENT_ADDED
    );

    /** Result of attempting to claim an event for execution. */
    public enum ClaimOutcome {
        /** Event and its idempotency key were claimed atomically; caller may proceed. */
        CLAIMED,
        /** An event with the same {@code eventId} was already submitted. */
        DUPLICATE_EVENT_ID,
        /** A different event with the same document/idempotency key was already claimed. */
        DUPLICATE_IDEMPOTENCY_KEY
    }

    private final ConcurrentMap<String, Instant> seenEvents = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, String> claimedKeys = new ConcurrentHashMap<>();

    /**
     * Atomically attempts to reserve execution rights for {@code event}.
     *
     * @param event the event to claim; not null
     * @return outcome indicating whether execution may proceed or was deduplicated
     */
    public ClaimOutcome tryClaim(PlatformEvent event) {
        Objects.requireNonNull(event, "event");
        Instant previousEvent = seenEvents.putIfAbsent(event.eventId(), event.timestamp());
        if (previousEvent != null) {
            return ClaimOutcome.DUPLICATE_EVENT_ID;
        }
        Optional<String> scopedKey = scopedKey(event);
        if (scopedKey.isPresent()) {
            String owner = claimedKeys.putIfAbsent(scopedKey.get(), event.eventId());
            if (owner != null) {
                return ClaimOutcome.DUPLICATE_IDEMPOTENCY_KEY;
            }
        }
        assert checkRep();
        return ClaimOutcome.CLAIMED;
    }

    /**
     * Releases the document/idempotency key claimed by {@code event} (for example after a
     * transient handler failure), while retaining {@code eventId} in {@code seenEvents}.
     *
     * @param event the event whose key claim should be released; not null
     */
    public void releaseKey(PlatformEvent event) {
        Objects.requireNonNull(event, "event");
        scopedKey(event).ifPresent(k -> claimedKeys.remove(k, event.eventId()));
    }

    /**
     * @param eventId event id to check
     * @return true if {@code eventId} has already been claimed
     */
    public boolean hasSeenEvent(String eventId) {
        return seenEvents.containsKey(Objects.requireNonNull(eventId, "eventId"));
    }

    /**
     * @param event event whose scoped idempotency key to check
     * @return true if its scoped idempotency key is currently claimed
     */
    public boolean hasClaimedKey(PlatformEvent event) {
        Objects.requireNonNull(event, "event");
        return scopedKey(event).map(claimedKeys::containsKey).orElse(false);
    }

    /** @return number of unique eventIds recorded */
    public int seenEventCount() {
        return seenEvents.size();
    }

    /** @return number of active idempotency keys */
    public int claimedKeyCount() {
        return claimedKeys.size();
    }

    static Optional<String> scopedKey(PlatformEvent event) {
        if (event.idempotencyKey().isPresent()) {
            return Optional.of("KEY:" + event.idempotencyKey().get());
        }
        return event.payload().documentId().map(docId -> {
            String scope = INGESTION_TYPES.contains(event.type()) ? "INGEST" : event.type().name();
            return scope + ":" + docId;
        });
    }

    private boolean checkRep() {
        for (String id : seenEvents.keySet()) {
            if (id == null || id.isBlank()) {
                throw new AssertionError("blank eventId in IdempotencyGuard");
            }
        }
        for (var e : claimedKeys.entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null || e.getValue().isBlank()) {
                throw new AssertionError("blank entry in IdempotencyGuard claimedKeys");
            }
        }
        return true;
    }
}
