package docagent.event;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Thread-safe routing registry mapping {@link EventType}s to ordered {@link EventHandler}s.
 *
 * <p>Thread safety: backed by {@link ConcurrentHashMap} and {@link CopyOnWriteArrayList}, so
 * registration and concurrent event dispatch can occur safely across threads.
 */
public final class EventRouter {

    private final ConcurrentMap<EventType, CopyOnWriteArrayList<EventHandler>> routes = new ConcurrentHashMap<>();

    /**
     * Registers a handler for the given event type.
     *
     * @param type    event type; not null
     * @param handler handler to invoke when an event of {@code type} arrives; not null
     * @return this router for fluent configuration
     */
    public EventRouter register(EventType type, EventHandler handler) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(handler, "handler");
        routes.computeIfAbsent(type, k -> new CopyOnWriteArrayList<>()).add(handler);
        return this;
    }

    /**
     * @param type event type; not null
     * @return unmodifiable snapshot of registered handlers for {@code type} in registration order
     */
    public List<EventHandler> handlersFor(EventType type) {
        Objects.requireNonNull(type, "type");
        List<EventHandler> list = routes.get(type);
        return list == null ? List.of() : List.copyOf(list);
    }

    /**
     * @param type event type; not null
     * @return true if at least one handler is registered for {@code type}
     */
    public boolean hasHandlers(EventType type) {
        return !handlersFor(type).isEmpty();
    }
}
