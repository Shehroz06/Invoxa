package docagent.agent;

import docagent.adt.AuditTrail;
import docagent.adt.CostLedger;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.anomaly.AnomalyRepository;
import docagent.event.EventDispatcher;
import docagent.notify.NotificationCenter;
import docagent.event.EventProcessingRecord;
import docagent.event.PlatformEvent;
import docagent.contract.ContractExpiryMonitor;
import docagent.persist.PersistenceWriter;
import docagent.persist.PlatformStore;

import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A running, event-driven pipeline session backed by a bounded {@link Inbox}, a fixed
 * {@link AgentWorker} pool, shared thread-safe stores, and an {@link EventDispatcher}.
 *
 * <p>Callers submit {@link PlatformEvent}s via {@link #dispatch(PlatformEvent)} and shut down
 * cleanly with {@link #awaitReport()}.
 */
public final class PipelineSession implements AutoCloseable {

    private final int workers;
    private final long startNanos;
    private final Inbox inbox;
    private final ExecutorService pool;
    private final EventDispatcher dispatcher;
    private final CostLedger ledger;
    private final AuditTrail audit;
    private final ReviewQueue reviews;
    private final ResultRepository results;
    private final AnomalyRepository anomalies;
    private final NotificationCenter notifications;
    private final PersistenceWriter writer;
    private final ContractExpiryMonitor contracts;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile RunReport cachedReport;

    PipelineSession(
            int workers,
            long startNanos,
            Inbox inbox,
            ExecutorService pool,
            EventDispatcher dispatcher,
            CostLedger ledger,
            AuditTrail audit,
            ReviewQueue reviews,
            ResultRepository results,
            AnomalyRepository anomalies,
            NotificationCenter notifications,
            PersistenceWriter writer,
            ContractExpiryMonitor contracts
    ) {
        this.writer = Objects.requireNonNull(writer, "writer");
        this.contracts = Objects.requireNonNull(contracts, "contracts");
        this.notifications = Objects.requireNonNull(notifications, "notifications");
        this.workers = workers;
        this.startNanos = startNanos;
        this.inbox = Objects.requireNonNull(inbox, "inbox");
        this.pool = Objects.requireNonNull(pool, "pool");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.reviews = Objects.requireNonNull(reviews, "reviews");
        this.results = Objects.requireNonNull(results, "results");
        this.anomalies = Objects.requireNonNull(anomalies, "anomalies");
    }

    /** @return this session's financial anomaly store (Phase 4) */
    public AnomalyRepository anomalies() {
        return anomalies;
    }

    /**
     * Dispatches an event into this pipeline session with validation and idempotency checks.
     */
    public EventProcessingRecord dispatch(PlatformEvent event) {
        return dispatcher.dispatch(event);
    }

    public EventDispatcher dispatcher() {
        return dispatcher;
    }

    public AuditTrail audit() {
        return audit;
    }

    public ReviewQueue reviews() {
        return reviews;
    }

    public ResultRepository results() {
        return results;
    }

    /** @return the durable store this session writes to (Phase 6) */
    public PlatformStore store() {
        return writer.store();
    }

    /** @return the background writer (exposes write counters) */
    public PersistenceWriter writer() {
        return writer;
    }

    /** @return the contract expiry monitor bound to this session's dispatcher */
    public ContractExpiryMonitor contracts() {
        return contracts;
    }

    public CostLedger ledger() {
        return ledger;
    }

    /**
     * Signals workers to finish queued work, awaits pool termination, and builds the
     * {@link RunReport}. Idempotent: subsequent calls return the same report.
     */
    public RunReport awaitReport() throws InterruptedException {
        if (closed.compareAndSet(false, true)) {
            inbox.close(workers);
            pool.shutdown();
            if (!pool.awaitTermination(10, TimeUnit.MINUTES)) {
                pool.shutdownNow();
                audit.record("-", "orchestrator", "TIMEOUT", "workers did not finish in 10 minutes");
            }
            notifications.close();   // deliver what is still queued before the report is built
            long elapsed = (System.nanoTime() - startNanos) / 1_000_000;
            audit.record("-", "orchestrator", "RUN_END",
                    results.size() + " result(s), " + reviews.size() + " for review");
            cachedReport = new RunReport(
                    results.snapshot(),
                    reviews.snapshot(),
                    audit.snapshot(),
                    ledger.spentMillis(),
                    ledger.limitMillis(),
                    elapsed,
                    workers,
                    anomalies.all()
            );
            contracts.close();
            writer.close();          // flush everything to the store before returning
        } else {
            while (cachedReport == null) {
                Thread.onSpinWait();
            }
        }
        return cachedReport;
    }

    @Override
    public void close() throws InterruptedException {
        awaitReport();
    }
}
