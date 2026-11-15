package docagent.adt;

import docagent.model.ExtractionResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe store of finished results, one per document id.
 *
 * <p><b>Thread safety argument:</b> the only state is a ConcurrentHashMap. Adding uses the
 * atomic {@code putIfAbsent}, so "is the id new?" and "store it" cannot be split by another
 * thread: if two workers ever finished the same document, exactly one would win and the other
 * would get an exception instead of silently overwriting.
 */
public final class ResultRepository {

    private final ConcurrentMap<String, ExtractionResult> results = new ConcurrentHashMap<>();

    // Abstraction function:
    //   AF(results) = the set of finished documents; results[id] is the outcome for document id.
    // Representation invariant:
    //   for every entry (k, r): r.docId().equals(k)
    // Safety from rep exposure:
    //   results is private and final and never returned; snapshot() copies the values.
    //   ExtractionResult is immutable.

    /**
     * Stores a finished result.
     *
     * @param result the result; not null; its docId must not be stored already
     * @throws IllegalStateException if a result for the same docId is already stored
     */
    public void add(ExtractionResult result) {
        Objects.requireNonNull(result, "result");
        ExtractionResult previous = results.putIfAbsent(result.docId(), result);
        if (previous != null) {
            throw new IllegalStateException("document " + result.docId() + " was already processed");
        }
        for (java.util.function.Consumer<ExtractionResult> l : listeners) {
            try {
                l.accept(result);
            } catch (RuntimeException ignored) {
                // listeners (e.g. persistence) must never break the agent
            }
        }
    }

    private final List<java.util.function.Consumer<ExtractionResult>> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * Registers a listener told about every stored result (Observer pattern). It runs on the
     * storing thread and must be fast; its exceptions are ignored.
     */
    public void subscribe(java.util.function.Consumer<ExtractionResult> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * @param docId a document id
     * @return the result for docId, if stored
     */
    public Optional<ExtractionResult> get(String docId) {
        return Optional.ofNullable(results.get(docId));
    }

    /** @return the number of stored results */
    public int size() {
        return results.size();
    }

    /** @return a copy of all results, sorted by document id */
    public List<ExtractionResult> snapshot() {
        List<ExtractionResult> list = new ArrayList<>(results.values());
        list.sort(Comparator.comparing(ExtractionResult::docId));
        return list;
    }
}
