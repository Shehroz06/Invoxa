package docagent.trigger;

import docagent.adt.AuditTrail;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.event.AttributesPayload;
import docagent.event.EventDispatcher;
import docagent.event.EventProcessingRecord;
import docagent.event.EventType;
import docagent.event.FilePayload;
import docagent.event.PlatformEvent;
import docagent.ingest.DocumentLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Trigger 4: Configurable scheduler for recurring document reconciliation and platform tasks.
 *
 * <p>Uses an {@link AtomicBoolean} concurrency guard to avoid overlapping/duplicate executions,
 * emits {@link EventType#SCHEDULED_TASK} events with per-tick idempotency keys, and records full
 * execution status and failure history.
 */
public final class ScheduledAutomationTrigger implements AutoCloseable {

    private static final String SOURCE = "scheduler";

    /** Immutable snapshot of one scheduled execution attempt. */
    public record TaskExecutionRecord(
            long tick,
            String taskName,
            Instant startedAt,
            Instant finishedAt,
            String status,
            String detail
    ) {
    }

    private final String taskName;
    private final Duration initialDelay;
    private final Duration interval;
    private final Optional<Path> reconcileDir;
    private final EventDispatcher dispatcher;
    private final ResultRepository results;
    private final ReviewQueue reviews;
    private final AuditTrail audit;
    private final Clock clock;
    private final Runnable extraAction;

    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong tickCounter = new AtomicLong(0);
    private final CopyOnWriteArrayList<TaskExecutionRecord> history = new CopyOnWriteArrayList<>();

    private ScheduledExecutorService executor;

    public ScheduledAutomationTrigger(
            String taskName,
            Duration initialDelay,
            Duration interval,
            Optional<Path> reconcileDir,
            EventDispatcher dispatcher,
            ResultRepository results,
            ReviewQueue reviews,
            AuditTrail audit,
            Clock clock
    ) {
        this(taskName, initialDelay, interval, reconcileDir, dispatcher, results, reviews, audit, clock, () -> { });
    }

    public ScheduledAutomationTrigger(
            String taskName,
            Duration initialDelay,
            Duration interval,
            Optional<Path> reconcileDir,
            EventDispatcher dispatcher,
            ResultRepository results,
            ReviewQueue reviews,
            AuditTrail audit,
            Clock clock,
            Runnable extraAction
    ) {
        if (taskName == null || taskName.isBlank()) {
            throw new IllegalArgumentException("taskName must not be blank");
        }
        this.taskName = taskName;
        this.initialDelay = Objects.requireNonNull(initialDelay, "initialDelay");
        this.interval = Objects.requireNonNull(interval, "interval");
        if (initialDelay.isNegative()) {
            throw new IllegalArgumentException("initialDelay must be >= 0");
        }
        if (interval.isNegative() || interval.isZero()) {
            throw new IllegalArgumentException("interval must be positive");
        }
        this.reconcileDir = Objects.requireNonNull(reconcileDir, "reconcileDir");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.results = Objects.requireNonNull(results, "results");
        this.reviews = Objects.requireNonNull(reviews, "reviews");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.extraAction = Objects.requireNonNull(extraAction, "extraAction");
    }

    /** Starts the periodic schedule. Safe to call once; subsequent calls are no-ops. */
    public synchronized void start() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "scheduler-" + taskName);
            t.setDaemon(true);
            return t;
        });
        executor.scheduleAtFixedRate(
                this::runTickSafely,
                initialDelay.toMillis(),
                interval.toMillis(),
                TimeUnit.MILLISECONDS
        );
        audit.record("-", SOURCE, "SCHEDULER_STARTED",
                "task=" + taskName + ", intervalMs=" + interval.toMillis());
    }

    /**
     * Executes one scheduled tick immediately (useful for manual triggers and deterministic tests).
     * If another tick is already executing, skips cleanly without duplicate execution.
     */
    public TaskExecutionRecord triggerOnceNow() {
        return executeTick(tickCounter.incrementAndGet());
    }

    /**
     * Executes a specific tick number with idempotency protection.
     */
    public TaskExecutionRecord executeTick(long tick) {
        Instant startTime = clock.instant();
        if (!running.compareAndSet(false, true)) {
            String msg = "skipped overlapping tick " + tick + " for task " + taskName;
            audit.record("-", SOURCE, "SCHEDULED_SKIPPED", msg);
            TaskExecutionRecord skipped = new TaskExecutionRecord(
                    tick, taskName, startTime, clock.instant(), "SKIPPED", msg);
            history.add(skipped);
            return skipped;
        }
        try {
            int newlyQueued = reconcileMissedFiles();
            extraAction.run();
            if (reconcileDir.isPresent() && newlyQueued == 0) {
                // a folder re-scan that found nothing: keep it in the in-memory history only, so a quiet scan every
                // 30 s does not flood the event history and audit trail
                TaskExecutionRecord idle = new TaskExecutionRecord(
                        tick, taskName, startTime, clock.instant(), "IDLE", "tick=" + tick + ", nothing missed");
                history.add(idle);
                return idle;
            }
            audit.record("-", SOURCE, "SCHEDULED_TASK_STARTED", "task=" + taskName + ", tick=" + tick);

            Map<String, String> attrs = new LinkedHashMap<>();
            attrs.put("task", taskName);
            attrs.put("tick", Long.toString(tick));
            attrs.put("discovered", Integer.toString(newlyQueued));
            attrs.put("resultsCount", Integer.toString(results.size()));
            attrs.put("reviewsPending", Integer.toString(reviews.size()));

            PlatformEvent event = PlatformEvent.builder(
                            EventType.SCHEDULED_TASK,
                            SOURCE,
                            AttributesPayload.of(attrs))
                    .correlationId(UUID.randomUUID().toString())
                    .idempotencyKey("sched:" + taskName + ":" + tick)
                    .build();

            EventProcessingRecord rec = dispatcher.dispatch(event);
            String status = rec.status().name();
            String detail = "tick=" + tick + ", discovered=" + newlyQueued
                    + ", results=" + results.size() + ", reviews=" + reviews.size()
                    + ", eventStatus=" + status;
            audit.record("-", SOURCE, "SCHEDULED_TASK_COMPLETED", detail);
            TaskExecutionRecord done = new TaskExecutionRecord(
                    tick, taskName, startTime, clock.instant(), status, detail);
            history.add(done);
            return done;
        } catch (Exception e) {
            String err = e.getMessage() == null ? e.toString() : e.getClass().getSimpleName() + ": " + e.getMessage();
            audit.record("-", SOURCE, "SCHEDULED_TASK_FAILED", "task=" + taskName + ", tick=" + tick + ", " + err);
            TaskExecutionRecord failed = new TaskExecutionRecord(
                    tick, taskName, startTime, clock.instant(), "FAILED", err);
            history.add(failed);
            return failed;
        } finally {
            running.set(false);
        }
    }

    /** @return immutable snapshot of execution history */
    public List<TaskExecutionRecord> history() {
        return List.copyOf(history);
    }

    private void runTickSafely() {
        try {
            triggerOnceNow();
        } catch (Throwable t) {
            audit.record("-", SOURCE, "SCHEDULED_TASK_FAILED", t.toString());
        }
    }

    private int reconcileMissedFiles() throws IOException {
        if (reconcileDir.isEmpty()) {
            return 0;
        }
        Path dir = reconcileDir.get();
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        int queued = 0;
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(Files::isRegularFile)
                    .filter(SupportedDocuments::isSupportedPath)
                    .sorted()
                    .toList();
        }
        for (Path file : files) {
            String docId = DocumentLoader.idOf(file);
            if (results.get(docId).isPresent()) {
                continue;
            }
            PlatformEvent discovered = PlatformEvent.builder(
                            EventType.DOCUMENT_DISCOVERED,
                            SOURCE,
                            new FilePayload(file, docId))
                    .correlationId(UUID.randomUUID().toString())
                    .build();
            EventProcessingRecord rec = dispatcher.dispatch(discovered);
            if (rec.status().name().equals("COMPLETED") || rec.status().name().equals("PROCESSING")) {
                queued++;
            }
        }
        return queued;
    }

    @Override
    public synchronized void close() {
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(3, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                executor.shutdownNow();
            }
        }
        if (started.get()) {
            audit.record("-", SOURCE, "SCHEDULER_STOPPED", "task=" + taskName);
        }
    }
}
