package docagent.persist;

import docagent.model.AuditEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Writes to a {@link PlatformStore} on one background thread, so agent workers never wait for the
 * database and a database outage never stops document processing.
 *
 * <p>Producer-consumer: any thread calls {@link #submit}; one writer thread takes tasks from a
 * bounded queue (overflow is counted and dropped, never blocks the caller). Transient failures
 * (connection lost) are retried with back-off; permanent ones are counted and reported.
 * Audit events are coalesced: many {@link #audit} calls become one batched insert.
 *
 * <p>Thread safety: the queue and the audit buffer are concurrent collections; counters are atomic;
 * only the writer thread touches the store.
 */
public final class PersistenceWriter implements AutoCloseable {

    /** Pending writes before new ones are dropped. */
    static final int CAPACITY = 10_000;
    private static final long[] BACKOFF_MS = {250, 1_000, 3_000};

    private record Task(String what, Consumer<PlatformStore> work) {
    }

    private static final Task STOP = new Task("stop", s -> { });

    private final PlatformStore store;
    private final String sessionId;
    private final Consumer<String> errors;
    private final BlockingQueue<Task> queue = new ArrayBlockingQueue<>(CAPACITY);
    private final ConcurrentLinkedQueue<AuditEvent> pendingAudit = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean auditScheduled = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong written = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final Thread thread;

    /**
     * @param store     destination; not null
     * @param sessionId unique id of this run, used to de-duplicate audit records; not blank
     * @param errors    receives one line per failed write (never credentials); not null
     */
    public PersistenceWriter(PlatformStore store, String sessionId, Consumer<String> errors) {
        this.store = Objects.requireNonNull(store, "store");
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId must not be blank");
        }
        this.sessionId = sessionId;
        this.errors = Objects.requireNonNull(errors, "errors");
        this.thread = new Thread(this::loop, "store-writer");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    /** @return the store written to */
    public PlatformStore store() {
        return store;
    }

    /**
     * Queues a write. Never blocks and never throws.
     *
     * @return false if the writer is closed or the queue is full (the write is dropped and counted)
     */
    public boolean submit(String what, Consumer<PlatformStore> work) {
        if (closed.get() || !queue.offer(new Task(what, work))) {
            dropped.incrementAndGet();
            return false;
        }
        return true;
    }

    /** Buffers an audit event; buffered events are inserted together. Never blocks. */
    public void audit(AuditEvent e) {
        if (closed.get()) {
            return;
        }
        pendingAudit.add(e);
        if (auditScheduled.compareAndSet(false, true)) {
            if (!submit("audit batch", this::flushAudit)) {
                auditScheduled.set(false);
            }
        }
    }

    private void flushAudit(PlatformStore s) {
        auditScheduled.set(false);              // events added from now on schedule a new flush
        List<AuditEvent> batch = new ArrayList<>();
        for (AuditEvent e; (e = pendingAudit.poll()) != null; ) {
            batch.add(e);
        }
        try {
            s.saveAudit(sessionId, batch);
        } catch (RuntimeException ex) {
            pendingAudit.addAll(batch);         // retried by run(); kept for the next flush otherwise
            throw ex;
        }
    }

    private void loop() {
        while (true) {
            Task t;
            try {
                t = queue.take();
            } catch (InterruptedException e) {
                return;
            }
            if (t == STOP) {
                return;
            }
            run(t);
        }
    }

    private void run(Task t) {
        for (int attempt = 0; ; attempt++) {
            try {
                t.work().accept(store);
                written.incrementAndGet();
                return;
            } catch (StoreException e) {
                // retried even while closing, so a short outage at shutdown loses nothing
                if (e.isTransient() && attempt < BACKOFF_MS.length) {
                    sleep(BACKOFF_MS[attempt]);
                    continue;
                }
                fail(t, e);
                return;
            } catch (RuntimeException e) {
                fail(t, e);
                return;
            }
        }
    }

    private void fail(Task t, RuntimeException e) {
        failed.incrementAndGet();
        errors.accept("store write failed (" + t.what() + "): " + e.getMessage());
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** @return writes that succeeded */
    public long written() {
        return written.get();
    }

    /** @return writes that failed after retries */
    public long failed() {
        return failed.get();
    }

    /** @return writes dropped because the queue was full or closed */
    public long dropped() {
        return dropped.get();
    }

    /**
     * Writes everything still queued (waiting up to 30 s), then stops. Idempotent.
     */
    @Override
    public void close() {
        if (!pendingAudit.isEmpty() && auditScheduled.compareAndSet(false, true)) {
            submit("final audit batch", this::flushAudit);
        }
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            if (!queue.offer(STOP, 30, TimeUnit.SECONDS)) {
                thread.interrupt();
            }
            thread.join(30_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
