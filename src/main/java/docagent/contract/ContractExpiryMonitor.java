package docagent.contract;

import docagent.persist.PlatformStore;
import docagent.persist.StoreModels.ContractRecord;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Scheduled contract expiry check. For each stored contract it finds the warning window the
 * contract is in (30, 15 or 7 days before its end date, or 0 = ends today / has ended) and, the
 * first time a contract enters a smaller window, records that in the store and hands an
 * {@link Alert} to the sink (which raises a CONTRACT_EXPIRING event, opens a review task and
 * notifies). It never renews, extends or terminates a contract: deciding is left to a human.
 *
 * <p>Thread safety: {@link #checkNow} holds a lock for the whole read-decide-write sequence, so a
 * scheduled check and a manual one (dashboard button) cannot announce the same window twice.
 */
public final class ContractExpiryMonitor implements AutoCloseable {

    /** Warning windows in days, largest first. */
    public static final List<Integer> WINDOWS = List.of(30, 15, 7, 0);

    /**
     * One warning.
     *
     * @param daysLeft days until the end date (negative if it has passed)
     * @param window   the window entered: 30, 15, 7 or 0
     */
    public record Alert(ContractRecord contract, long daysLeft, int window) {
        /** @return one-line description for audit and notification */
        public String describe() {
            String name = contract.contractId().orElse(contract.docId());
            String parties = contract.partyA().orElse("?") + " / " + contract.partyB().orElse("?");
            String when = daysLeft < 0 ? "ended " + (-daysLeft) + " day(s) ago"
                    : daysLeft == 0 ? "ends today" : "ends in " + daysLeft + " day(s)";
            return "Contract " + name + " (" + parties + ") " + when + " on " + contract.endDate().orElseThrow();
        }
    }

    private final PlatformStore store;
    private final Clock clock;
    private final Consumer<Alert> sink;
    private final ReentrantLock lock = new ReentrantLock();
    private ScheduledExecutorService scheduler;   // guarded by lock

    /**
     * @param store contracts; not null
     * @param clock decides "today" (UTC); not null
     * @param sink  receives each new alert; exceptions are caught per alert; not null
     */
    public ContractExpiryMonitor(PlatformStore store, Clock clock, Consumer<Alert> sink) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    /**
     * @return the window a contract ending in {@code daysLeft} days is in: the smallest of
     *         30/15/7/0 that is >= daysLeft, 0 if it ends today or has ended, empty if > 30 days away
     */
    public static Optional<Integer> windowFor(long daysLeft) {
        if (daysLeft > WINDOWS.get(0)) {
            return Optional.empty();
        }
        int found = WINDOWS.get(0);
        for (int w : WINDOWS) {
            if (daysLeft <= w) {
                found = w;
            }
        }
        return Optional.of(found);
    }

    /** Checks using today's date from the clock. */
    public List<Alert> checkNow() {
        return checkOn(LocalDate.now(clock));
    }

    /**
     * Checks every contract as if today were {@code today}.
     *
     * @return the new alerts (each window is announced once per contract)
     */
    public List<Alert> checkOn(LocalDate today) {
        lock.lock();
        try {
            List<Alert> out = new ArrayList<>();
            for (ContractRecord c : store.contracts()) {
                if (c.endDate().isEmpty()) {
                    continue;
                }
                long days = ChronoUnit.DAYS.between(today, c.endDate().get());
                Optional<Integer> window = windowFor(days);
                if (window.isEmpty() || (c.lastWarningDays().isPresent() && c.lastWarningDays().get() <= window.get())) {
                    continue;
                }
                ContractRecord warned = c.withWarning(window.get(), clock.instant());
                store.saveContract(warned);
                Alert a = new Alert(warned, days, window.get());
                out.add(a);
                try {
                    sink.accept(a);
                } catch (RuntimeException ignored) {
                    // the warning is recorded; one failing sink must not stop the other contracts
                }
            }
            return out;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Runs {@link #checkNow} now and then every {@code interval} on a daemon thread.
     * Errors (e.g. database down) are reported to {@code errors} and retried at the next tick.
     */
    public void start(Duration interval, Consumer<String> errors) {
        lock.lock();
        try {
            if (scheduler != null) {
                throw new IllegalStateException("already started");
            }
            scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "contract-monitor");
                t.setDaemon(true);
                return t;
            });
            scheduler.scheduleWithFixedDelay(() -> {
                try {
                    checkNow();
                } catch (RuntimeException e) {
                    errors.accept("contract check failed: " + e.getMessage());
                }
            }, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        ScheduledExecutorService s;
        lock.lock();
        try {
            s = scheduler;
            scheduler = null;
        } finally {
            lock.unlock();
        }
        if (s != null) {
            s.shutdownNow();
        }
    }
}
