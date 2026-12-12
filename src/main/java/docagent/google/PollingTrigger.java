package docagent.google;

import docagent.adt.AuditTrail;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Shared polling loop for the Gmail and Drive triggers (Template Method): runs {@link #pollOnce()}
 * on a single background thread at a fixed delay, so polls never overlap.
 *
 * <ul>
 *   <li>Authorization problems (missing, expired or revoked token, wrong scope) <b>pause</b> the
 *   trigger with one clear audit entry instead of failing every interval; run google-auth and
 *   restart.</li>
 *   <li>Transient problems (network, 5xx, rate limit) are audited and retried next interval.</li>
 *   <li>Any unexpected exception is caught: a trigger never stops document processing.</li>
 * </ul>
 */
public abstract class PollingTrigger implements AutoCloseable {

    private final String name;
    private final Duration interval;
    protected final AuditTrail audit;
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicReference<String> lastError = new AtomicReference<>("");
    private final java.util.concurrent.locks.ReentrantLock pollLock = new java.util.concurrent.locks.ReentrantLock();
    private ScheduledExecutorService executor;

    /**
     * @param name     trigger name used in the audit, e.g. "gmail-trigger"
     * @param interval delay between polls; positive
     * @param audit    audit trail; not null
     */
    protected PollingTrigger(String name, Duration interval, AuditTrail audit) {
        this.name = Objects.requireNonNull(name, "name");
        if (interval.isNegative() || interval.isZero()) {
            throw new IllegalArgumentException("interval must be positive");
        }
        this.interval = interval;
        this.audit = Objects.requireNonNull(audit, "audit");
    }

    /**
     * Fetches new items and dispatches events for them.
     *
     * @return number of documents dispatched
     * @throws GoogleApiException on API failures
     */
    protected abstract int pollOnce() throws GoogleApiException;

    /** @return the trigger name */
    public String name() {
        return name;
    }

    /** @return true if paused because of an authorization problem */
    public boolean isPaused() {
        return paused.get();
    }

    /** @return the last error message, or "" */
    public String lastError() {
        return lastError.get();
    }

    /**
     * Runs one poll now, applying the error policy. Safe to call from tests.
     *
     * @return documents dispatched (0 if paused or failed)
     */
    public final int pollNow() {
        pollLock.lock();   // polls never overlap, even if called from several threads
        try {
            return pollLocked();
        } finally {
            pollLock.unlock();
        }
    }

    private int pollLocked() {
        if (paused.get()) {
            return 0;
        }
        try {
            int n = pollOnce();
            lastError.set("");
            return n;
        } catch (GoogleApiException e) {
            lastError.set(e.getMessage());
            if (e.kind().isAuthProblem()) {
                paused.set(true);
                audit.record("-", name, "GOOGLE_AUTH_FAILED", e.getMessage() + " (trigger paused)");
            } else {
                audit.record("-", name, "POLL_FAILED", e.getMessage() + (e.kind().isTransient() ? " (will retry)" : ""));
            }
            return 0;
        } catch (RuntimeException e) {
            lastError.set(e.toString());
            audit.record("-", name, "POLL_FAILED", e.toString());
            return 0;
        }
    }

    /** Starts polling at once and then every interval. */
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
        executor.scheduleWithFixedDelay(this::pollNow, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
        audit.record("-", name, "TRIGGER_STARTED", "polling every " + interval.toSeconds() + " s");
    }

    @Override
    public synchronized void close() {
        if (executor == null) {
            return;
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        executor = null;
        audit.record("-", name, "TRIGGER_STOPPED", "");
    }
}
