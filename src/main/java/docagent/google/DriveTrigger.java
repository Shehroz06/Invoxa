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
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Trigger 7 (Phase 5): polls one Google Drive folder and emits a {@link EventType#DRIVE_DOCUMENT_ADDED}
 * event for every new supported file, and for every new <i>version</i> of a file (Drive file id plus
 * checksum or modification time). Already ingested versions are remembered across restarts in the
 * {@link ProcessedSourceStore}. Drive is never modified.
 */
public final class DriveTrigger extends PollingTrigger {

    private static final String NAME = "drive-trigger";

    private final DriveClient drive;
    private final String folderId;
    private final long maxBytes;
    private final Path downloadDir;
    private final ProcessedSourceStore processed;
    private final EventDispatcher dispatcher;

    /**
     * @param drive       Drive client; not null
     * @param folderId    watched folder id; not blank
     * @param maxBytes    largest accepted file
     * @param downloadDir where files are saved; not null
     * @param processed   ingestion memory; not null
     * @param dispatcher  event dispatcher; not null
     * @param audit       audit trail; not null
     * @param interval    poll interval; positive
     */
    public DriveTrigger(DriveClient drive, String folderId, long maxBytes, Path downloadDir,
                        ProcessedSourceStore processed, EventDispatcher dispatcher, AuditTrail audit, Duration interval) {
        super(NAME, interval, audit);
        this.drive = Objects.requireNonNull(drive, "drive");
        if (folderId == null || folderId.isBlank()) {
            throw new IllegalArgumentException("folderId must not be blank");
        }
        this.folderId = folderId;
        this.maxBytes = maxBytes;
        this.downloadDir = Objects.requireNonNull(downloadDir, "downloadDir");
        this.processed = Objects.requireNonNull(processed, "processed");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
    }

    @Override
    protected int pollOnce() throws GoogleApiException {
        int dispatched = 0;
        for (DriveClient.DriveFile f : drive.listFolder(folderId)) {
            try {
                dispatched += handle(f) ? 1 : 0;
            } catch (GoogleApiException e) {
                if (e.kind().isAuthProblem()) {
                    throw e;
                }
                audit.record("-", name(), "DRIVE_FILE_FAILED", f.name() + ": " + e.getMessage());
            }
        }
        return dispatched;
    }

    private boolean handle(DriveClient.DriveFile f) throws GoogleApiException {
        String key = "drive:" + f.id() + ":" + f.version();
        if (processed.contains(key)) {
            return false;
        }
        Optional<String> safe = SafeDownloads.safeName(f.name(), f.mimeType());
        if (safe.isEmpty()) {
            return false;   // folders, Google Docs, images, ...
        }
        String meta = "driveFile=" + f.id() + " name=" + f.name() + " modified=" + f.modifiedTime() + " size=" + f.size();
        if (f.size() > maxBytes) {
            mark(key, "skipped: too large; " + meta);
            audit.record("-", name(), "DRIVE_FILE_SKIPPED", meta + " (larger than " + maxBytes + " bytes)");
            return false;
        }
        byte[] bytes = drive.download(f, maxBytes);
        String docId = SafeDownloads.documentId("drive", f.id(), shortVersion(f.version()), safe.get());
        Optional<String> problem = SafeDownloads.contentProblem(safe.get(), bytes);
        if (problem.isPresent()) {
            mark(key, "skipped: " + problem.get() + "; " + meta);
            audit.record(docId, name(), "DRIVE_FILE_SKIPPED", meta + " (" + problem.get() + ")");
            return false;
        }
        Path file;
        try {
            file = SafeDownloads.save(downloadDir, docId + safe.get().substring(safe.get().lastIndexOf('.'))
                    .toLowerCase(Locale.ROOT), bytes);
        } catch (IOException e) {
            throw new GoogleApiException(GoogleApiException.Kind.NETWORK, "cannot save Drive file: " + e.getMessage(), 0);
        }
        if (!mark(key, "doc=" + docId + " " + meta)) {
            return false;
        }
        audit.record(docId, name(), "DRIVE_FILE", meta);
        PlatformEvent event = PlatformEvent.builder(EventType.DRIVE_DOCUMENT_ADDED, name(), new FilePayload(file, docId))
                .correlationId(f.id())
                .idempotencyKey(key)
                .build();
        EventProcessingRecord r = dispatcher.dispatch(event);
        audit.record(docId, name(), "DRIVE_DISPATCHED", f.name() + " -> " + r.status());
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

    /** @return a short, stable tag for a version string */
    static String shortVersion(String version) {
        return Integer.toHexString(version.hashCode());
    }
}
