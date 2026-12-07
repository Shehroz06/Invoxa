package docagent.event;

import docagent.adt.AuditTrail;

import java.util.List;
import java.util.Objects;

/**
 * Central, thread-safe event dispatcher responsible for validating events, enforcing idempotency,
 * routing events to handlers via {@link EventRouter}, tracking processing status, handling errors,
 * and recording structured audit entries in {@link AuditTrail}.
 *
 * <p>Thread safety: all collaborators ({@link EventRouter}, {@link IdempotencyGuard},
 * {@link EventStatusTracker}, {@link AuditTrail}) are thread-safe, and {@link EventValidator} is
 * stateless. Multiple threads may call {@link #dispatch(PlatformEvent)} concurrently.
 */
public final class EventDispatcher {

    private static final String ACTOR = "event-dispatcher";

    private final EventRouter router;
    private final IdempotencyGuard idempotency;
    private final EventStatusTracker tracker;
    private final EventValidator validator;
    private final AuditTrail audit;
    private final boolean releaseKeyOnFailure;

    /**
     * Creates a dispatcher with default validator and tracker and {@code releaseKeyOnFailure = true}.
     */
    public EventDispatcher(EventRouter router, IdempotencyGuard idempotency, AuditTrail audit) {
        this(router, idempotency, new EventStatusTracker(), new EventValidator(), audit, true);
    }

    /**
     * Full dependency-injected constructor.
     */
    public EventDispatcher(
            EventRouter router,
            IdempotencyGuard idempotency,
            EventStatusTracker tracker,
            EventValidator validator,
            AuditTrail audit,
            boolean releaseKeyOnFailure
    ) {
        this.router = Objects.requireNonNull(router, "router");
        this.idempotency = Objects.requireNonNull(idempotency, "idempotency");
        this.tracker = Objects.requireNonNull(tracker, "tracker");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.releaseKeyOnFailure = releaseKeyOnFailure;
    }

    /**
     * Validates, deduplicates, routes, and executes handlers for {@code event}.
     * Never throws for validation, routing, or handler failures; instead returns an
     * {@link EventProcessingRecord} describing the outcome.
     *
     * @param event event to dispatch (if null, recorded as rejected without crashing)
     * @return immutable processing status record
     */
    public EventProcessingRecord dispatch(PlatformEvent event) {
        try {
            validator.validate(event);
        } catch (EventValidationException e) {
            String docId = event == null ? "-" : docIdOf(event);
            String eventId = event == null ? "<null>" : event.eventId();
            audit.record(docId, ACTOR, "EVENT_REJECTED",
                    "eventId=" + eventId + ", reason=" + e.getMessage());
            if (event != null) {
                return tracker.update(event, EventStatus.REJECTED, e.getMessage());
            }
            return new EventProcessingRecord(
                    "<null>", EventType.SYSTEM, EventStatus.REJECTED,
                    java.time.Instant.now(), e.getMessage(), java.util.Optional.empty());
        }

        String docId = docIdOf(event);
        IdempotencyGuard.ClaimOutcome claim = idempotency.tryClaim(event);
        if (claim != IdempotencyGuard.ClaimOutcome.CLAIMED) {
            String reason = claim == IdempotencyGuard.ClaimOutcome.DUPLICATE_EVENT_ID
                    ? "duplicate eventId " + event.eventId()
                    : "duplicate idempotency key for " + event.effectiveIdempotencyKey().orElse(docId);
            audit.record(docId, ACTOR, "EVENT_DUPLICATE",
                    "type=" + event.type() + ", eventId=" + event.eventId() + ", " + reason);
            if (claim == IdempotencyGuard.ClaimOutcome.DUPLICATE_IDEMPOTENCY_KEY) {
                return tracker.update(event, EventStatus.DUPLICATE, reason);
            }
            // Keep prior status for exact duplicate eventId if already tracked, else record DUPLICATE.
            return tracker.get(event.eventId())
                    .orElseGet(() -> tracker.update(event, EventStatus.DUPLICATE, reason));
        }

        List<EventHandler> handlers = router.handlersFor(event.type());
        if (handlers.isEmpty()) {
            String msg = "no handlers registered for " + event.type();
            audit.record(docId, ACTOR, "EVENT_UNROUTED",
                    "type=" + event.type() + ", eventId=" + event.eventId());
            if (releaseKeyOnFailure) {
                idempotency.releaseKey(event);
            }
            return tracker.update(event, EventStatus.UNROUTED, msg);
        }

        tracker.update(event, EventStatus.PROCESSING,
                "dispatching to " + handlers.size() + " handler(s)");
        audit.record(docId, ACTOR, "EVENT_DISPATCHED",
                "type=" + event.type() + ", eventId=" + event.eventId()
                        + ", source=" + event.source()
                        + event.correlationId().map(c -> ", correlationId=" + c).orElse("")
                        + ", " + event.payload().summary());

        try {
            for (EventHandler handler : handlers) {
                handler.handle(event);
            }
            audit.record(docId, ACTOR, "EVENT_COMPLETED",
                    "type=" + event.type() + ", eventId=" + event.eventId());
            return tracker.update(event, EventStatus.COMPLETED, "completed");
        } catch (Exception e) {
            if (releaseKeyOnFailure) {
                idempotency.releaseKey(event);
            }
            String err = e.getMessage() == null ? e.toString() : e.getClass().getSimpleName() + ": " + e.getMessage();
            audit.record(docId, ACTOR, "EVENT_FAILED",
                    "type=" + event.type() + ", eventId=" + event.eventId() + ", error=" + err);
            return tracker.update(event, EventStatus.FAILED, err);
        }
    }

    public EventStatusTracker statusTracker() {
        return tracker;
    }

    public IdempotencyGuard idempotencyGuard() {
        return idempotency;
    }

    public EventRouter router() {
        return router;
    }

    private static String docIdOf(PlatformEvent event) {
        return event.payload().documentId().orElse("-");
    }
}
