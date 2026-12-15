package docagent.persist;

import docagent.anomaly.AnomalyResult;
import docagent.anomaly.InvoiceFingerprint;
import docagent.event.EventProcessingRecord;
import docagent.model.AuditEvent;
import docagent.model.ExtractionResult;
import docagent.persist.StoreModels.ContractRecord;
import docagent.persist.StoreModels.DocumentDetail;
import docagent.persist.StoreModels.DocumentRow;
import docagent.persist.StoreModels.NotificationRecord;
import docagent.persist.StoreModels.Overview;
import docagent.persist.StoreModels.ReviewDecision;
import docagent.persist.StoreModels.ReviewTask;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Durable storage for everything the platform produces (Repository pattern). Two implementations:
 * {@link InMemoryPlatformStore} (tests, no database) and {@link JdbcPlatformStore} (PostgreSQL).
 * Implementations must be thread-safe. Writes that belong together (a document with its fields and
 * evidence) are atomic. Every method may throw {@link StoreException}.
 */
public interface PlatformStore extends AutoCloseable {

    /** @return "memory" or "postgresql" */
    String kind();

    // ---------------------------------------------------------------- writes

    /**
     * Saves (or replaces) a processed document with its fields, evidence and metadata, atomically.
     *
     * @param result      the result; not null
     * @param contentHash SHA-256 of the document text, for cross-restart duplicate detection
     * @param metadata    extra facts, e.g. source email id; not null
     * @param at          processing time
     */
    void saveDocument(ExtractionResult result, Optional<String> contentHash, Map<String, String> metadata, Instant at);

    /** Inserts or updates an anomaly (investigation status may change). */
    void saveAnomaly(AnomalyResult anomaly);

    /**
     * Opens a review task unless one is already open for the document (idempotent).
     *
     * @return the open task
     */
    ReviewTask openReviewTask(String docId, String source, List<String> reasons, Instant at);

    /**
     * Records a human decision on an open task.
     *
     * @return the decided task
     * @throws StoreException if the task does not exist or is not open
     */
    ReviewTask decideReview(long taskId, ReviewDecision decision, String reviewer, String comment, Instant at);

    /** Appends audit events of one session (duplicates by session and sequence are ignored). */
    void saveAudit(String sessionId, List<AuditEvent> events);

    /** Inserts or updates an event's latest status. */
    void saveEvent(EventProcessingRecord event);

    /** Appends a notification attempt. */
    void saveNotification(NotificationRecord notification);

    /**
     * Inserts or replaces a contract record. If the new record has no warning but the stored one
     * has, and the end date is unchanged, the stored warning is kept (re-processing a contract does
     * not repeat its alerts; a new end date resets them).
     */
    void saveContract(ContractRecord contract);

    // ---------------------------------------------------------------- reads

    /** @return the id of an already processed document with this content, if any */
    Optional<String> findDocumentByContentHash(String contentHash);

    /** @return dashboard counters; {@code today} decides "expiring in 30 days" */
    Overview overview(java.time.LocalDate today);

    /** @return the newest documents first */
    List<DocumentRow> documents(int limit);

    /** @return one document with fields, evidence and metadata */
    Optional<DocumentDetail> document(String docId);

    /** @return review tasks, newest first; only open ones if {@code openOnly} */
    List<ReviewTask> reviewTasks(boolean openOnly, int limit);

    /** @return one review task */
    Optional<ReviewTask> reviewTask(long taskId);

    /** @return anomalies, most severe first */
    List<AnomalyResult> anomalies(int limit);

    /** @return all contracts, soonest end date first */
    List<ContractRecord> contracts();

    /** @return latest events first */
    List<EventProcessingRecord> events(int limit);

    /** @return newest audit records first, optionally for one document */
    List<AuditEvent> audit(int limit, Optional<String> docId);

    /** @return newest notifications first */
    List<NotificationRecord> notifications(int limit);

    /** @return every stored invoice, oldest first, to rebuild duplicate detection after a restart */
    List<InvoiceFingerprint> invoiceHistory();

    /** Releases resources. Never throws. */
    @Override
    void close();
}
