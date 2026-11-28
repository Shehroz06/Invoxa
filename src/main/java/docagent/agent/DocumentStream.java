package docagent.agent;

import docagent.adt.AuditTrail;
import docagent.adt.DocumentState;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.event.DocumentPayload;
import docagent.event.EventDispatcher;
import docagent.event.EventType;
import docagent.event.PlatformEvent;
import docagent.ingest.DocumentLoader;
import docagent.model.DocumentRecord;
import docagent.model.ReviewTicket;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Producer thread that simulates a live stream of incoming documents: it reads the files in an
 * inbox folder in name order, waits a random delay before each one (as if they arrived over
 * time), and either dispatches a {@code DOCUMENT_LOADED} event (when an {@link EventDispatcher}
 * is wired) or puts each loaded document directly into the {@link Inbox}. A file that cannot be
 * read is not dropped silently: it gets a NEEDS_REVIEW result and a review ticket.
 */
public final class DocumentStream implements Runnable {

    private static final String ACTOR = "inbox-stream";

    private final Path folder;
    private final DocumentLoader loader;
    private final Inbox inbox;
    private final AuditTrail audit;
    private final ReviewQueue reviews;
    private final ResultRepository results;
    private final EventDispatcher dispatcher;
    private final long minDelayMs;
    private final long maxDelayMs;
    private final Random random;

    /**
     * @param folder     folder with .pdf, .txt and image files
     * @param loader     document loader
     * @param inbox      where to send documents
     * @param audit      shared audit trail
     * @param reviews    shared review queue (for unreadable files)
     * @param results    shared result store (for unreadable files)
     * @param minDelayMs smallest delay before each document; >= 0
     * @param maxDelayMs largest delay; >= minDelayMs
     * @param seed       random seed, so runs are repeatable
     */
    public DocumentStream(Path folder, DocumentLoader loader, Inbox inbox, AuditTrail audit, ReviewQueue reviews,
                          ResultRepository results, long minDelayMs, long maxDelayMs, long seed) {
        this(folder, loader, inbox, audit, reviews, results, null, minDelayMs, maxDelayMs, seed);
    }

    /**
     * Event-driven constructor routing loaded documents through {@code dispatcher}.
     */
    public DocumentStream(Path folder, DocumentLoader loader, Inbox inbox, AuditTrail audit, ReviewQueue reviews,
                          ResultRepository results, EventDispatcher dispatcher,
                          long minDelayMs, long maxDelayMs, long seed) {
        if (minDelayMs < 0 || maxDelayMs < minDelayMs) {
            throw new IllegalArgumentException("bad delay range " + minDelayMs + ".." + maxDelayMs);
        }
        this.folder = folder;
        this.loader = loader;
        this.inbox = inbox;
        this.audit = audit;
        this.reviews = reviews;
        this.results = results;
        this.dispatcher = dispatcher;
        this.minDelayMs = minDelayMs;
        this.maxDelayMs = maxDelayMs;
        this.random = new Random(seed);
    }

    /**
     * @param folder a folder
     * @return the supported files directly in folder, sorted by name
     * @throws IOException if the folder cannot be listed
     */
    public static List<Path> inputFiles(Path folder) throws IOException {
        try (Stream<Path> s = Files.list(folder)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return docagent.trigger.SupportedDocuments.isSupportedFileName(n);
                    })
                    .sorted()
                    .toList();
        }
    }

    @Override
    public void run() {
        List<Path> files;
        try {
            files = inputFiles(folder);
        } catch (IOException e) {
            audit.record("-", ACTOR, "STREAM_ERROR", "cannot list " + folder + ": " + e.getMessage());
            return;
        }
        audit.record("-", ACTOR, "STREAM_START", files.size() + " file(s) in " + folder);
        try {
            for (Path file : files) {
                long delay = minDelayMs + (maxDelayMs > minDelayMs ? random.nextLong(maxDelayMs - minDelayMs + 1) : 0);
                Thread.sleep(delay);
                DocumentRecord doc;
                try {
                    docagent.ingest.DocumentLoader.Loaded detail = loader.loadDetailed(file);
                    doc = detail.document().withReceivedAt(Instant.now());
                    if (detail.ocrPages() > 0) {
                        audit.record(doc.id(), ACTOR, "OCR_APPLIED", detail.ocrPages() + " of " + doc.pages().size()
                                + " page(s) read by OCR (" + detail.ocrEngine().orElse("?")
                                + "); values come from a scan, check them carefully");
                    }
                } catch (IOException | RuntimeException e) {
                    unreadable(file, e);
                    continue;
                }
                if (dispatcher != null) {
                    PlatformEvent event = PlatformEvent.create(
                            EventType.DOCUMENT_LOADED,
                            ACTOR,
                            new DocumentPayload(doc),
                            UUID.randomUUID().toString()
                    );
                    dispatcher.dispatch(event);
                } else {
                    inbox.put(doc);
                    audit.record(doc.id(), ACTOR, "QUEUED", file.getFileName().toString());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            audit.record("-", ACTOR, "STREAM_INTERRUPTED", "stopping early");
        }
        audit.record("-", ACTOR, "STREAM_END", "all files sent");
    }

    private void unreadable(Path file, Exception e) {
        String id = DocumentLoader.idOf(file);
        String reason = "Could not read file: " + (e.getMessage() == null ? e.toString() : e.getMessage());
        audit.record(id, ACTOR, "LOAD_ERROR", reason);
        DocumentState state = new DocumentState(id, 0);
        state.escalate(reason);
        results.add(state.snapshot(file.toString(), "UNREADABLE", "-", ACTOR, 0));
        reviews.submit(new ReviewTicket(id, file.toString(), List.of(reason), Instant.now()));
    }
}
