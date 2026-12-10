package docagent.trigger;

import docagent.event.AttributesPayload;
import docagent.event.EventDispatcher;
import docagent.event.EventProcessingRecord;
import docagent.event.EventType;
import docagent.event.PlatformEvent;
import docagent.model.ExtractionResult;
import docagent.model.FieldValue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Trigger 3: Inspects completed {@link ExtractionResult}s after deterministic agent processing
 * (preserving all policy DSL retry rules) and emits a {@link EventType#LOW_CONFIDENCE_EXTRACTION}
 * event whenever any extracted field's confidence falls below the configured threshold.
 */
public final class LowConfidenceTrigger {

    private static final String SOURCE = "low-confidence-trigger";

    private final double confidenceThreshold;
    private final EventDispatcher dispatcher;

    /**
     * @param confidenceThreshold minimum acceptable confidence in [0, 1]
     * @param dispatcher          event dispatcher to notify when confidence is below threshold
     */
    public LowConfidenceTrigger(double confidenceThreshold, EventDispatcher dispatcher) {
        if (!(confidenceThreshold >= 0.0 && confidenceThreshold <= 1.0)) {
            throw new IllegalArgumentException("confidenceThreshold must be in [0,1]: " + confidenceThreshold);
        }
        this.confidenceThreshold = confidenceThreshold;
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
    }

    public double confidenceThreshold() {
        return confidenceThreshold;
    }

    /**
     * Inspects {@code result} and dispatches a {@code LOW_CONFIDENCE_EXTRACTION} event if one or
     * more fields have confidence strictly below {@link #confidenceThreshold()}.
     *
     * @param result completed extraction result; not null
     * @return the dispatched event record if triggered, or empty if all fields met the threshold
     */
    public Optional<EventProcessingRecord> inspect(ExtractionResult result) {
        Objects.requireNonNull(result, "result");
        List<String> lowFields = new ArrayList<>();
        double minConfidence = 1.0;

        for (FieldValue fv : result.fields().values()) {
            if (fv.confidence() + 1e-9 < confidenceThreshold) {
                lowFields.add(fv.name() + "(" + fv.tool() + "="
                        + String.format(Locale.ROOT, "%.2f", fv.confidence()) + ")");
                if (fv.confidence() < minConfidence) {
                    minConfidence = fv.confidence();
                }
            }
        }
        if (lowFields.isEmpty()) {
            return Optional.empty();
        }

        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("threshold", String.format(Locale.ROOT, "%.2f", confidenceThreshold));
        attrs.put("minConfidence", String.format(Locale.ROOT, "%.2f", minConfidence));
        attrs.put("lowFields", String.join("; ", lowFields));
        attrs.put("currentStatus", result.status().name());
        attrs.put("source", result.source());

        PlatformEvent event = PlatformEvent.builder(
                        EventType.LOW_CONFIDENCE_EXTRACTION,
                        SOURCE,
                        AttributesPayload.forDocument(result.docId(), attrs))
                .correlationId(UUID.randomUUID().toString())
                .build();

        return Optional.of(dispatcher.dispatch(event));
    }
}
