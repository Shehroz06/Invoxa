package docagent.adt;

import docagent.model.ReviewTicket;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Thread-safe first-in-first-out queue of documents waiting for a human reviewer.
 * Agents add tickets; a reviewer (or the exporter) takes or lists them.
 *
 * <p><b>Thread safety argument:</b> the only state is a LinkedBlockingQueue, a thread-safe
 * collection from java.util.concurrent; every method is a single call on it, so there is no
 * check-then-act sequence that another thread could interleave with.
 */
public final class ReviewQueue {

    private final BlockingQueue<ReviewTicket> queue = new LinkedBlockingQueue<>();

    // Abstraction function:
    //   AF(queue) = the tickets t1, ..., tn waiting for review, oldest first (t1 = queue head).
    // Representation invariant:
    //   queue contains no null (guaranteed by LinkedBlockingQueue).
    // Safety from rep exposure:
    //   queue is private and final and never returned; snapshot() copies it. Tickets are immutable.

    /**
     * Adds a ticket at the back of the queue.
     *
     * @param ticket the ticket; not null
     */
    public void submit(ReviewTicket ticket) {
        queue.add(Objects.requireNonNull(ticket, "ticket"));
        for (java.util.function.Consumer<ReviewTicket> l : listeners) {
            try {
                l.accept(ticket);
            } catch (RuntimeException ignored) {
                // listeners (e.g. persistence) must never break the agent
            }
        }
    }

    private final java.util.List<java.util.function.Consumer<ReviewTicket>> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * Registers a listener told about every submitted ticket (Observer pattern). It runs on the
     * submitting thread and must be fast; its exceptions are ignored.
     */
    public void subscribe(java.util.function.Consumer<ReviewTicket> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /** @return and remove the oldest ticket, or empty if none is waiting */
    public Optional<ReviewTicket> poll() {
        return Optional.ofNullable(queue.poll());
    }

    /** @return the number of waiting tickets */
    public int size() {
        return queue.size();
    }

    /** @return a copy of the waiting tickets, oldest first */
    public List<ReviewTicket> snapshot() {
        return List.copyOf(queue);
    }
}
