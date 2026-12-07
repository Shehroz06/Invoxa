package docagent.event;

/**
 * Thrown or reported when a {@link PlatformEvent} fails structural or semantic validation.
 */
public class EventValidationException extends IllegalArgumentException {

    public EventValidationException(String message) {
        super(message);
    }
}
