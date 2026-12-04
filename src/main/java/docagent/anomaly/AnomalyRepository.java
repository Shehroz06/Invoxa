package docagent.anomaly;

import docagent.ai.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * Thread-safe store of detected anomalies, by anomaly id.
 *
 * <p>Thread safety: a {@link ConcurrentHashMap} of immutable {@link AnomalyResult}s. Adds use
 * {@code putIfAbsent} and updates use {@code computeIfPresent}, so each is one atomic step.
 */
public final class AnomalyRepository {

    private final ConcurrentHashMap<String, AnomalyResult> byId = new ConcurrentHashMap<>();
    private final List<Consumer<AnomalyResult>> listeners = new CopyOnWriteArrayList<>();

    /**
     * Registers a listener told about every added or updated anomaly (Observer pattern), e.g. to
     * persist it. Listeners run on the caller's thread and must be fast; their exceptions are ignored.
     */
    public void subscribe(Consumer<AnomalyResult> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    private void changed(AnomalyResult a) {
        for (Consumer<AnomalyResult> l : listeners) {
            try {
                l.accept(a);
            } catch (RuntimeException ignored) {
                // a listener failure must never break detection
            }
        }
    }

    /**
     * @param a an anomaly; not null
     * @return true if added, false if an anomaly with the same id already exists (kept unchanged)
     */
    public boolean add(AnomalyResult a) {
        Objects.requireNonNull(a, "a");
        boolean added = byId.putIfAbsent(a.anomalyId(), a) == null;
        if (added) {
            changed(a);
        }
        return added;
    }

    /** @return the anomaly with this id, if any */
    public Optional<AnomalyResult> get(String anomalyId) {
        return Optional.ofNullable(byId.get(anomalyId));
    }

    /**
     * Atomically replaces an anomaly with {@code change.apply(current)}.
     *
     * @return the updated anomaly, or empty if there is none with that id
     * @throws IllegalArgumentException if change returns an anomaly with a different id
     */
    public Optional<AnomalyResult> update(String anomalyId, UnaryOperator<AnomalyResult> change) {
        Optional<AnomalyResult> out = Optional.ofNullable(byId.computeIfPresent(anomalyId, (k, cur) -> {
            AnomalyResult next = Objects.requireNonNull(change.apply(cur));
            if (!next.anomalyId().equals(k)) {
                throw new IllegalArgumentException("update may not change the anomaly id");
            }
            return next;
        }));
        out.ifPresent(this::changed);
        return out;
    }

    /** @return the anomalies for one document, sorted most severe first */
    public List<AnomalyResult> forDocument(String documentId) {
        return byId.values().stream().filter(a -> a.documentId().equals(documentId))
                .sorted(ORDER).toList();
    }

    /** @return every anomaly, sorted by document then most severe first */
    public List<AnomalyResult> all() {
        List<AnomalyResult> list = new ArrayList<>(byId.values());
        list.sort(Comparator.comparing(AnomalyResult::documentId).thenComparing(ORDER));
        return List.copyOf(list);
    }

    private static final Comparator<AnomalyResult> ORDER =
            Comparator.comparing(AnomalyResult::severity).reversed().thenComparing(AnomalyResult::type);

    /** @return every anomaly as a JSON array */
    public String toJson() {
        StringBuilder b = new StringBuilder("[");
        List<AnomalyResult> list = all();
        for (int i = 0; i < list.size(); i++) {
            AnomalyResult a = list.get(i);
            b.append(i == 0 ? "\n" : ",\n").append("  {")
                    .append("\"anomalyId\": ").append(Json.quote(a.anomalyId()))
                    .append(", \"documentId\": ").append(Json.quote(a.documentId()))
                    .append(", \"type\": ").append(Json.quote(a.type().name()))
                    .append(", \"severity\": ").append(Json.quote(a.severity().name()))
                    .append(", \"description\": ").append(Json.quote(a.description()))
                    .append(", \"evidence\": ").append(array(a.evidence()))
                    .append(", \"relatedDocumentIds\": ").append(array(a.relatedDocumentIds()))
                    .append(", \"detectionSource\": ").append(Json.quote(a.detectionSource()))
                    .append(", \"investigationStatus\": ").append(Json.quote(a.investigationStatus().name()))
                    .append(", \"investigationSummary\": ")
                    .append(a.investigationSummary().map(Json::quote).orElse("null"))
                    .append('}');
        }
        return b.append(list.isEmpty() ? "]\n" : "\n]\n").toString();
    }

    private static String array(List<String> items) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            b.append(i == 0 ? "" : ", ").append(Json.quote(items.get(i)));
        }
        return b.append(']').toString();
    }
}
