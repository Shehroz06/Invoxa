package docagent.event;

/**
 * Handles a routed {@link PlatformEvent}. Implementations must be thread-safe if events may be
 * dispatched concurrently from multiple triggers or threads.
 */
@FunctionalInterface
public interface EventHandler {

    /**
     * Processes the given event.
     *
     * @param event validated, deduplicated event; never null
     * @throws Exception if processing fails; {@link EventDispatcher} records the failure
     */
    void handle(PlatformEvent event) throws Exception;
}
