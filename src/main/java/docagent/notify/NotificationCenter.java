package docagent.notify;

import docagent.adt.AuditTrail;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.List;

/**
 * Per-session notification hub: filters by enabled kinds, sends each dedup key only once, delivers
 * on one background thread so a slow email server never delays the agent workers, and records every
 * outcome (sent, failed, duplicate, dropped) in the audit trail. {@link #submit} never throws.
 *
 * <p>Thread safety: the dedup set is a concurrent set claimed with {@code add} (atomic); delivery
 * happens on a single-thread executor with a bounded queue (overflow is dropped and audited).
 */
public final class NotificationCenter implements AutoCloseable {

    private static final String ACTOR = "notifier";
    /** Notifications waiting for delivery before new ones are dropped. */
    static final int QUEUE_CAPACITY = 200;

    private final NotificationService service;
    private final Set<Notification.Kind> enabled;
    private final AuditTrail audit;
    private final Set<String> seen = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor executor;
    private final List<BiConsumer<Notification, String>> listeners = new CopyOnWriteArrayList<>();

    /**
     * @param service delivery channel; not null
     * @param enabled kinds to deliver; not null
     * @param audit   audit trail; not null
     */
    public NotificationCenter(NotificationService service, Set<Notification.Kind> enabled, AuditTrail audit) {
        this.service = Objects.requireNonNull(service, "service");
        this.enabled = enabled.isEmpty() ? EnumSet.noneOf(Notification.Kind.class) : EnumSet.copyOf(enabled);
        this.audit = Objects.requireNonNull(audit, "audit");
        this.executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY), r -> {
            Thread t = new Thread(r, "notifier");
            t.setDaemon(true);
            return t;
        });
    }

    /** @return the delivery channel's name */
    public String channel() {
        return service.channel();
    }

    /**
     * Queues a notification for delivery. Never throws.
     *
     * @param n the notification; null is ignored
     * @return true if it was queued (enabled, new, queue not full)
     */
    public boolean submit(Notification n) {
        if (n == null || !enabled.contains(n.kind())) {
            return false;
        }
        if (!seen.add(n.dedupKey())) {
            audit.record(n.documentId(), ACTOR, "NOTIFY_DUPLICATE", n.kind() + " already sent: " + n.dedupKey());
            return false;
        }
        try {
            executor.execute(() -> deliver(n));
            return true;
        } catch (RejectedExecutionException e) {
            audit.record(n.documentId(), ACTOR, "NOTIFY_DROPPED", n.kind() + " (queue full or closed): " + n.subject());
            outcome(n, "DROPPED");
            return false;
        }
    }

    /**
     * Registers a listener told the outcome (SENT, FAILED, DROPPED) of each notification, e.g. to
     * keep a notification history. Exceptions from the listener are ignored.
     */
    public void subscribe(BiConsumer<Notification, String> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    private void outcome(Notification n, String outcome) {
        for (BiConsumer<Notification, String> l : listeners) {
            try {
                l.accept(n, outcome);
            } catch (RuntimeException ignored) {
                // history is best effort; delivery already happened
            }
        }
    }

    private void deliver(Notification n) {
        try {
            service.deliver(n);
            audit.record(n.documentId(), ACTOR, "NOTIFY_SENT", service.channel() + " " + n.kind() + "/" + n.priority()
                    + ": " + n.subject());
            outcome(n, "SENT");
        } catch (Exception | Error e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            audit.record(n.documentId(), ACTOR, "NOTIFY_FAILED", service.channel() + " " + n.kind() + ": "
                    + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage()));
            outcome(n, "FAILED");
        }
    }

    /** Delivers what is queued (up to 30 s), then stops. */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
