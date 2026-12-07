package docagent.event;

/**
 * Validates {@link PlatformEvent} instances before routing and execution.
 */
public final class EventValidator {

    /**
     * Validates an incoming event, throwing {@link EventValidationException} if invalid.
     *
     * @param event event to validate (may be null)
     * @throws EventValidationException if the event or its type/payload contract is invalid
     */
    public void validate(PlatformEvent event) {
        if (event == null) {
            throw new EventValidationException("event must not be null");
        }
        if (event.eventId().isBlank()) {
            throw new EventValidationException("eventId must not be blank");
        }
        if (event.source().isBlank()) {
            throw new EventValidationException("source must not be blank");
        }
        if (event.type() == EventType.DOCUMENT_LOADED && !(event.payload() instanceof DocumentPayload)) {
            throw new EventValidationException("DOCUMENT_LOADED requires DocumentPayload");
        }
        if (event.type() == EventType.DOCUMENT_DISCOVERED
                && !(event.payload() instanceof FilePayload || event.payload() instanceof DocumentPayload)) {
            throw new EventValidationException("DOCUMENT_DISCOVERED requires FilePayload or DocumentPayload");
        }
        if (event.type() == EventType.DOCUMENT_UPLOADED
                && !(event.payload() instanceof FilePayload || event.payload() instanceof DocumentPayload)) {
            throw new EventValidationException("DOCUMENT_UPLOADED requires FilePayload or DocumentPayload");
        }
        if ((event.type() == EventType.EMAIL_RECEIVED || event.type() == EventType.DRIVE_DOCUMENT_ADDED)
                && !(event.payload() instanceof FilePayload)) {
            throw new EventValidationException(event.type() + " requires FilePayload");
        }
        if (event.type() == EventType.CONTRACT_EXPIRING
                && !(event.payload() instanceof AttributesPayload ap && ap.documentId().isPresent())) {
            throw new EventValidationException("CONTRACT_EXPIRING requires AttributesPayload with a documentId");
        }
    }
}
