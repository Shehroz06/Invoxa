package docagent.event;

/**
 * Canonical types of events flowing through the Document Intelligence platform.
 */
public enum EventType {
    /** A document was discovered on disk or in a stream and loaded into memory. */
    DOCUMENT_LOADED,
    /** A document was discovered as a file path awaiting loading/ingestion. */
    DOCUMENT_DISCOVERED,
    /** A document was uploaded via an external endpoint (Phase 2). */
    DOCUMENT_UPLOADED,
    /** Extraction confidence fell below threshold and requires follow-up (Phase 2). */
    LOW_CONFIDENCE_EXTRACTION,
    /** A scheduled automation or reconciliation task fired (Phase 2). */
    SCHEDULED_TASK,
    /** An anomaly was detected in a processed document (Phase 4). */
    ANOMALY_DETECTED,
    /** An email with relevant attachments arrived (Phase 5). */
    EMAIL_RECEIVED,
    /** A new file appeared in a monitored Google Drive folder (Phase 5). */
    DRIVE_DOCUMENT_ADDED,
    /** A tracked contract is approaching its expiry window (Phase 6). */
    CONTRACT_EXPIRING,
    /** Internal lifecycle or diagnostic event. */
    SYSTEM
}
