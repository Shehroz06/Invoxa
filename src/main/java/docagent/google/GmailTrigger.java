package docagent.google;

import docagent.adt.AuditTrail;
import docagent.event.EventDispatcher;
import docagent.event.EventProcessingRecord;
import docagent.event.EventType;
import docagent.event.FilePayload;
import docagent.event.PlatformEvent;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Trigger 6 (Phase 5): polls a Gmail mailbox for emails with attachments, downloads supported
 * .pdf/.txt attachments safely, and emits one {@link EventType#EMAIL_RECEIVED} event per attachment.
 *
 * <p>Duplicates are prevented at two levels: the {@link ProcessedSourceStore} remembers every
 * attachment ({@code gmail:<messageId>:<partId>}) and every fully handled message across restarts,
 * and the event's idempotency key stops a second dispatch within one session. The source email id,
 * sender, subject and attachment name are recorded in the audit trail and the store.
 * The mailbox is never modified.
 */
public final class GmailTrigger extends PollingTrigger {

    private static final String NAME = "gmail-trigger";

    private final GmailClient gmail;
    private final String query;
    private final int maxMessages;
    /** Attached images smaller than this are logos/icons, not documents. */
    static final long MIN_IMAGE_BYTES = 20_000;

    private final long maxBytes;
    private final Path downloadDir;
    private final ProcessedSourceStore processed;
    private final EventDispatcher dispatcher;

    /**
     * @param gmail       Gmail client; not null
     * @param query       Gmail search query; not blank
     * @param maxMessages messages examined per poll
     * @param maxBytes    largest accepted attachment
     * @param downloadDir where attachments are saved; not null
     * @param processed   ingestion memory; not null
     * @param dispatcher  event dispatcher; not null
     * @param audit       audit trail; not null
     * @param interval    poll interval; positive
     */
    public GmailTrigger(GmailClient gmail, String query, int maxMessages, long maxBytes, Path downloadDir,
                        ProcessedSourceStore processed, EventDispatcher dispatcher, AuditTrail audit, Duration interval) {
        super(NAME, interval, audit);
        this.gmail = Objects.requireNonNull(gmail, "gmail");
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query must not be blank");
        }
        this.query = query;
        this.maxMessages = maxMessages;
        this.maxBytes = maxBytes;
        this.downloadDir = Objects.requireNonNull(downloadDir, "downloadDir");
        this.processed = Objects.requireNonNull(processed, "processed");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
    }

    @Override
    protected int pollOnce() throws GoogleApiException {
        int dispatched = 0;
        List<String> ids = gmail.listMessageIds(query, maxMessages);
        for (String id : ids) {
            if (processed.contains(messageKey(id))) {
                continue;
            }
            GmailClient.Message msg = gmail.getMessage(id);
            boolean complete = true;
            for (GmailClient.Attachment a : msg.attachments()) {
                try {
                    dispatched += handle(msg, a) ? 1 : 0;
                } catch (GoogleApiException e) {
                    if (e.kind().isAuthProblem()) {
                        throw e;
                    }
                    complete = false;   // retried next poll
                    audit.record("-", name(), "EMAIL_ATTACHMENT_FAILED", id + " " + a.filename() + ": " + e.getMessage());
                }
            }
            if (complete) {
                mark(messageKey(id), "message from=" + msg.from() + " subject=" + msg.subject()
                        + " attachments=" + msg.attachments().size());
            }
        }
        return dispatched;
    }

    /** @return true if an event was dispatched */
    private boolean handle(GmailClient.Message msg, GmailClient.Attachment a) throws GoogleApiException {
        String key = "gmail:" + msg.id() + ":" + a.partId();
        if (processed.contains(key)) {
            return false;
        }
        Optional<String> safe = SafeDownloads.safeName(a.filename(), a.mimeType());
        if (safe.isEmpty()) {
            return false;   // not a supported document (e.g. an inline image)
        }
        if (docagent.ingest.DocumentLoader.isImage(safe.get().toLowerCase(java.util.Locale.ROOT))
                && a.size() > 0 && a.size() < MIN_IMAGE_BYTES) {
            return false;   // icons and logos; a readable scan or photo is never this small
        }
        String meta = "email=" + msg.id() + " from=" + msg.from() + " subject=" + msg.subject()
                + " attachment=" + a.filename() + " size=" + a.size();
        if (a.size() > maxBytes) {
            mark(key, "skipped: too large; " + meta);
            audit.record("-", name(), "EMAIL_ATTACHMENT_SKIPPED", meta + " (larger than " + maxBytes + " bytes)");
            return false;
        }
        byte[] bytes = gmail.downloadAttachment(msg.id(), a, maxBytes);
        String docId = SafeDownloads.documentId("gmail", msg.id(), a.partId(), safe.get());
        Optional<String> problem = SafeDownloads.contentProblem(safe.get(), bytes);
        if (problem.isPresent()) {
            mark(key, "skipped: " + problem.get() + "; " + meta);
            audit.record(docId, name(), "EMAIL_ATTACHMENT_SKIPPED", meta + " (" + problem.get() + ")");
            return false;
        }
        Path file;
        try {
            file = SafeDownloads.save(downloadDir, docId + extension(safe.get()), bytes);
        } catch (IOException e) {
            throw new GoogleApiException(GoogleApiException.Kind.NETWORK, "cannot save attachment: " + e.getMessage(), 0);
        }
        if (!mark(key, "doc=" + docId + " " + meta)) {
            return false;   // another poll got there first
        }
        audit.record(docId, name(), "EMAIL_ATTACHMENT", meta);
        PlatformEvent event = PlatformEvent.builder(EventType.EMAIL_RECEIVED, name(), new FilePayload(file, docId))
                .correlationId(msg.id())
                .idempotencyKey(key)
                .build();
        EventProcessingRecord r = dispatcher.dispatch(event);
        audit.record(docId, name(), "EMAIL_DISPATCHED", a.filename() + " -> " + r.status());
        return true;
    }

    private boolean mark(String key, String meta) throws GoogleApiException {
        try {
            return processed.markIfNew(key, meta);
        } catch (IOException e) {
            throw new GoogleApiException(GoogleApiException.Kind.NETWORK,
                    "cannot record processed item: " + e.getMessage(), 0);
        }
    }

    private static String messageKey(String id) {
        return "gmail-msg:" + id;
    }

    private static String extension(String safeName) {
        return safeName.substring(safeName.lastIndexOf('.')).toLowerCase(java.util.Locale.ROOT);
    }
}
