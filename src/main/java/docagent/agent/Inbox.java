package docagent.agent;

import docagent.model.DocumentRecord;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/**
 * The message channel between the document stream (producer) and the agent workers
 * (consumers). This is the message-passing part of the design: the only thing threads hand to
 * each other is an immutable DocumentRecord, through a thread-safe bounded queue.
 *
 * <p>A bounded queue gives back-pressure: if workers fall behind, the producer blocks instead of
 * piling up documents in memory. Shutdown uses "poison pill" messages: one stop message per
 * consumer, each consumer stops after taking one.
 *
 * <p><b>Thread safety argument:</b> the only state is an ArrayBlockingQueue (thread-safe);
 * messages are immutable records.
 */
public final class Inbox {

    /** A message: a document, or (doc == null) the stop signal. */
    private record Message(DocumentRecord doc) {
    }

    private final BlockingQueue<Message> queue;

    /**
     * @param capacity maximum number of waiting documents; requires capacity >= 1
     */
    public Inbox(int capacity) {
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    /**
     * Hands a document to the workers, waiting while the inbox is full.
     *
     * @param doc the document; not null
     * @throws InterruptedException if interrupted while waiting
     */
    public void put(DocumentRecord doc) throws InterruptedException {
        queue.put(new Message(Objects.requireNonNull(doc, "doc")));
    }

    /**
     * Tells consumers to stop once they have taken everything sent before this call.
     *
     * @param consumers number of consumers; one stop message is sent for each
     * @throws InterruptedException if interrupted while waiting for space
     */
    public void close(int consumers) throws InterruptedException {
        for (int i = 0; i < consumers; i++) {
            queue.put(new Message(null));
        }
    }

    /**
     * Waits for the next message.
     *
     * @return the next document, or empty if this consumer should stop
     * @throws InterruptedException if interrupted while waiting
     */
    public Optional<DocumentRecord> take() throws InterruptedException {
        return Optional.ofNullable(queue.take().doc());
    }
}
