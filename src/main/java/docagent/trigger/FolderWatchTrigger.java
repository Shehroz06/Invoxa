package docagent.trigger;

import docagent.adt.AuditTrail;
import docagent.event.EventDispatcher;
import docagent.event.EventProcessingRecord;
import docagent.event.EventType;
import docagent.event.FilePayload;
import docagent.event.PlatformEvent;
import docagent.ingest.DocumentLoader;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * Trigger 2: Continuous directory monitor powered by {@link WatchService}.
 *
 * <p>Detects newly created or modified {@code .pdf} / {@code .txt} files, waits for file size and
 * modification time to stabilize so partially copied files are not read prematurely, prevents
 * duplicate dispatches via content fingerprints and {@link EventDispatcher}'s idempotency guard,
 * and emits {@link EventType#DOCUMENT_DISCOVERED} events.
 */
public final class FolderWatchTrigger implements AutoCloseable {

    private static final String SOURCE = "folder-watcher";
    private static final int MAX_STABILITY_CHECKS = 10;

    private final Path watchDir;
    private final Duration stabilityDelay;
    private final boolean scanExistingOnStart;
    private final EventDispatcher dispatcher;
    private final AuditTrail audit;
    private final ConcurrentMap<Path, String> processedFingerprints = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private WatchService watchService;
    private Thread watcherThread;

    public FolderWatchTrigger(
            Path watchDir,
            Duration stabilityDelay,
            boolean scanExistingOnStart,
            EventDispatcher dispatcher,
            AuditTrail audit
    ) {
        this.watchDir = Objects.requireNonNull(watchDir, "watchDir").toAbsolutePath().normalize();
        this.stabilityDelay = Objects.requireNonNull(stabilityDelay, "stabilityDelay");
        if (stabilityDelay.isNegative()) {
            throw new IllegalArgumentException("stabilityDelay must be >= 0");
        }
        this.scanExistingOnStart = scanExistingOnStart;
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.audit = Objects.requireNonNull(audit, "audit");
    }

    /**
     * Creates the monitored folder if needed, registers the {@link WatchService}, and starts
     * the background watcher thread.
     */
    public synchronized void start() throws IOException {
        if (running.get()) {
            return;
        }
        Files.createDirectories(watchDir);
        this.watchService = FileSystems.getDefault().newWatchService();
        watchDir.register(
                watchService,
                StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_MODIFY,
                StandardWatchEventKinds.OVERFLOW
        );
        running.set(true);
        if (scanExistingOnStart) {
            scanDirectory();
        }
        watcherThread = new Thread(this::watchLoop, "folder-watch-" + watchDir.getFileName());
        watcherThread.setDaemon(true);
        watcherThread.start();
        audit.record("-", SOURCE, "WATCHER_STARTED", "monitoring " + watchDir);
    }

    public boolean isRunning() {
        return running.get();
    }

    /**
     * Performs a synchronous scan of {@code watchDir} and dispatches any new stable files.
     */
    public void scanDirectory() throws IOException {
        if (!Files.isDirectory(watchDir)) {
            return;
        }
        List<Path> files;
        try (Stream<Path> s = Files.list(watchDir)) {
            files = s.filter(Files::isRegularFile)
                    .filter(SupportedDocuments::isSupportedPath)
                    .sorted()
                    .toList();
        }
        for (Path file : files) {
            processCandidate(file);
        }
    }

    @Override
    public synchronized void close() {
        running.set(false);
        if (watchService != null) {
            try {
                watchService.close();
            } catch (IOException ignored) {
                // Closing watch service on shutdown
            }
        }
        if (watcherThread != null) {
            watcherThread.interrupt();
            try {
                watcherThread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        audit.record("-", SOURCE, "WATCHER_STOPPED", watchDir.toString());
    }

    private void watchLoop() {
        while (running.get()) {
            try {
                WatchKey key = watchService.poll(100, TimeUnit.MILLISECONDS);
                if (key == null) {
                    continue;
                }
                for (WatchEvent<?> event : key.pollEvents()) {
                    WatchEvent.Kind<?> kind = event.kind();
                    if (kind == StandardWatchEventKinds.OVERFLOW) {
                        scanDirectory();
                        continue;
                    }
                    @SuppressWarnings("unchecked")
                    WatchEvent<Path> pathEvent = (WatchEvent<Path>) event;
                    Path candidate = watchDir.resolve(pathEvent.context()).toAbsolutePath().normalize();
                    if (SupportedDocuments.isSupportedPath(candidate) && Files.isRegularFile(candidate)) {
                        processCandidate(candidate);
                    }
                }
                if (!key.reset()) {
                    audit.record("-", SOURCE, "WATCHER_KEY_INVALID", "watch key invalidated for " + watchDir);
                    break;
                }
            } catch (ClosedWatchServiceException e) {
                break;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (IOException | RuntimeException e) {
                audit.record("-", SOURCE, "WATCHER_ERROR", e.toString());
            }
        }
    }

    private void processCandidate(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        String fingerprint = waitUntilStable(normalized);
        if (fingerprint == null) {
            return;
        }
        String previous = processedFingerprints.putIfAbsent(normalized, fingerprint);
        if (fingerprint.equals(previous)) {
            return;
        }
        if (previous != null && !processedFingerprints.replace(normalized, previous, fingerprint)) {
            return;
        }
        String docId = DocumentLoader.idOf(normalized);
        PlatformEvent event = PlatformEvent.builder(
                        EventType.DOCUMENT_DISCOVERED,
                        SOURCE,
                        new FilePayload(normalized, docId))
                .correlationId(UUID.randomUUID().toString())
                .build();
        EventProcessingRecord result = dispatcher.dispatch(event);
        audit.record(docId, SOURCE, "WATCHER_DISPATCHED",
                normalized.getFileName() + " -> " + result.status());
    }

    private String waitUntilStable(Path file) {
        long waitMs = stabilityDelay.toMillis();
        try {
            String prev = null;
            for (int attempt = 0; attempt < MAX_STABILITY_CHECKS; attempt++) {
                if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
                    return null;
                }
                long size = Files.size(file);
                long mtime = Files.getLastModifiedTime(file).toMillis();
                String current = size + ":" + mtime;
                if (size > 0 && current.equals(prev)) {
                    return current;
                }
                prev = current;
                if (waitMs > 0) {
                    Thread.sleep(waitMs);
                } else if (size > 0) {
                    return current;
                }
            }
            // Fallback check after bounded stability probes: only accept if non-empty.
            if (Files.isRegularFile(file) && Files.size(file) > 0) {
                return Files.size(file) + ":" + Files.getLastModifiedTime(file).toMillis();
            }
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException e) {
            return null;
        }
    }
}
