package docagent.trigger;

import docagent.anomaly.AnomalyRepository;
import docagent.anomaly.AnomalyResult;
import docagent.anomaly.InvestigationStatus;
import docagent.event.AttributesPayload;
import docagent.event.EventDispatcher;
import docagent.event.EventProcessingRecord;
import docagent.event.EventType;
import docagent.event.PlatformEvent;
import docagent.model.ExtractionResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Trigger 5 (Phase 4): after a document is processed, emits one {@link EventType#ANOMALY_DETECTED}
 * event for every OPEN anomaly of severity MEDIUM or higher found for it. The idempotency key is
 * the anomaly id, so reprocessing never investigates the same anomaly twice.
 *
 * <p>Thread safety: immutable; the repository and dispatcher are thread-safe.
 */
public final class AnomalyTrigger {

    private static final String SOURCE = "anomaly-trigger";

    private final AnomalyRepository anomalies;
    private final EventDispatcher dispatcher;

    /**
     * @param anomalies  the session's anomaly store; not null
     * @param dispatcher the session's event dispatcher; not null
     */
    public AnomalyTrigger(AnomalyRepository anomalies, EventDispatcher dispatcher) {
        this.anomalies = Objects.requireNonNull(anomalies, "anomalies");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
    }

    /**
     * @param result a completed extraction result; not null
     * @return one processing record per event dispatched (empty if there were no open anomalies)
     */
    public List<EventProcessingRecord> inspect(ExtractionResult result) {
        Objects.requireNonNull(result, "result");
        List<EventProcessingRecord> out = new ArrayList<>();
        for (AnomalyResult a : anomalies.forDocument(result.docId())) {
            if (!a.severity().needsReview() || a.investigationStatus() != InvestigationStatus.OPEN) {
                continue;
            }
            Map<String, String> attrs = new LinkedHashMap<>();
            attrs.put("anomalyId", a.anomalyId());
            attrs.put("type", a.type().name());
            attrs.put("severity", a.severity().name());
            attrs.put("description", a.description());
            attrs.put("source", result.source());
            PlatformEvent event = PlatformEvent.builder(EventType.ANOMALY_DETECTED, SOURCE,
                            AttributesPayload.forDocument(result.docId(), attrs))
                    .idempotencyKey("anomaly:" + a.anomalyId())
                    .build();
            out.add(dispatcher.dispatch(event));
        }
        return out;
    }
}
