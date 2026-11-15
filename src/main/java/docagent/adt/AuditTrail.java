package docagent.adt;

import docagent.model.AuditEvent;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Thread-safe, append-only log of everything the agents do. Events get consecutive sequence
 * numbers 1, 2, 3, ... in the exact order they were appended, across all threads.
 *
 * <p><b>Thread safety argument:</b> the event list is only read or written while holding
 * {@code lock}. The sequence number is computed from the list size under that same lock, so
 * "take the next number" and "append the event" happen as one atomic step: two threads can
 * never get the same number and the list is always in number order. The listener runs under
 * the lock too, so it sees events in sequence order; it must not call back into this trail.
 * {@code clock} and {@code listener} are final and set before the trail is shared.
 */
public final class AuditTrail {

    private final ReentrantLock lock = new ReentrantLock();
    private final List<AuditEvent> events = new ArrayList<>();   // guarded by lock
    private final Clock clock;
    private final Consumer<AuditEvent> listener;

    // Abstraction function:
    //   AF(events) = the ordered history e1, e2, ..., en of agent actions, where ei = events[i-1].
    // Representation invariant:
    //   events.get(i).seq() == i + 1 for every 0 <= i < events.size()
    // Safety from rep exposure:
    //   events is private and final and never returned; snapshot() returns a copy.
    //   AuditEvent is an immutable record.

    /** Creates an empty trail using the system clock and no listener. */
    public AuditTrail() {
        this(Clock.systemUTC(), e -> { });
    }

    /**
     * @param clock    source of event timestamps; not null
     * @param listener called with each event right after it is appended, while the trail's lock
     *                 is held; must be fast and must not call back into this trail; not null
     */
    public AuditTrail(Clock clock, Consumer<AuditEvent> listener) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    // Must be called with the lock held.
    private boolean checkRep() {
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i).seq() != i + 1) {
                throw new AssertionError("AuditTrail RI violated at index " + i + ": seq " + events.get(i).seq());
            }
        }
        return true;
    }

    /**
     * Appends an event with the next sequence number.
     *
     * @param docId  document concerned, or "-" for run-level events; non-blank
     * @param actor  who did it; non-blank
     * @param kind   event kind; non-blank
     * @param detail detail text; not null
     * @return the appended event, whose seq is one more than the previous event's
     */
    public AuditEvent record(String docId, String actor, String kind, String detail) {
        lock.lock();
        try {
            AuditEvent event = new AuditEvent(events.size() + 1L, clock.instant(), docId, actor, kind, detail);
            events.add(event);
            listener.accept(event);
            assert events.size() > 1000 || checkRep();   // full check is O(n); skip it on big logs
            return event;
        } finally {
            lock.unlock();
        }
    }

    /** @return a copy of every event so far, in sequence order */
    public List<AuditEvent> snapshot() {
        lock.lock();
        try {
            assert checkRep();
            return List.copyOf(events);
        } finally {
            lock.unlock();
        }
    }

    /** @return the number of events so far */
    public int size() {
        lock.lock();
        try {
            return events.size();
        } finally {
            lock.unlock();
        }
    }
}
