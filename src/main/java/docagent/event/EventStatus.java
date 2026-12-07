package docagent.event;

/**
 * Lifecycle status of an event processed by {@link EventDispatcher}.
 */
public enum EventStatus {
    /** Event passed validation and idempotency checks and was queued/dispatched to handlers. */
    PROCESSING,
    /** All registered handlers completed without error. */
    COMPLETED,
    /** Event was rejected because its eventId or idempotency key was already seen. */
    DUPLICATE,
    /** Event failed validation before routing. */
    REJECTED,
    /** No handler was registered for the event type. */
    UNROUTED,
    /** A handler threw an exception while processing the event. */
    FAILED
}
