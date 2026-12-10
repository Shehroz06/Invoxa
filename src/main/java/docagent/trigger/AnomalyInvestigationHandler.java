package docagent.trigger;

import docagent.adt.AuditTrail;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.ai.AiAssistant;
import docagent.anomaly.AnomalyRepository;
import docagent.anomaly.AnomalyResult;
import docagent.anomaly.AnomalySeverity;
import docagent.anomaly.InvestigationStatus;
import docagent.event.AttributesPayload;
import docagent.event.EventHandler;
import docagent.event.PlatformEvent;
import docagent.model.ExtractionResult;
import docagent.model.ReviewTicket;
import docagent.model.Status;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Handles {@code ANOMALY_DETECTED}: investigates the anomaly and makes sure a human sees it.
 * <ol>
 *   <li>For HIGH and CRITICAL anomalies, asks the AI assistant (if enabled) for an advisory
 *       investigation summary. MEDIUM anomalies are not sent to the AI (cost control).</li>
 *   <li>If the document was somehow APPROVED (e.g. a custom policy without rule R16), submits a
 *       review ticket so it cannot be paid unreviewed. NEEDS_REVIEW documents are already in the
 *       queue; REJECTED ones will not be paid.</li>
 *   <li>Records every step in the audit trail and updates the anomaly's investigation status.</li>
 * </ol>
 * It never approves, rejects, pays, or changes a document's status.
 */
public final class AnomalyInvestigationHandler implements EventHandler {

    private static final String ACTOR = "anomaly-investigator";

    private final AnomalyRepository anomalies;
    private final ResultRepository results;
    private final ReviewQueue reviews;
    private final AuditTrail audit;
    private final Clock clock;
    private final AiAssistant ai;

    /**
     * @param anomalies session anomaly store; not null
     * @param results   session results; not null
     * @param reviews   session review queue; not null
     * @param audit     session audit trail; not null
     * @param clock     clock for ticket timestamps; not null
     * @param ai        AI assistant (may be disabled); not null
     */
    public AnomalyInvestigationHandler(AnomalyRepository anomalies, ResultRepository results, ReviewQueue reviews,
                                       AuditTrail audit, Clock clock, AiAssistant ai) {
        this.anomalies = Objects.requireNonNull(anomalies, "anomalies");
        this.results = Objects.requireNonNull(results, "results");
        this.reviews = Objects.requireNonNull(reviews, "reviews");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ai = Objects.requireNonNull(ai, "ai");
    }

    @Override
    public void handle(PlatformEvent event) {
        String docId = event.payload().documentId().orElse("-");
        String anomalyId = event.payload() instanceof AttributesPayload ap
                ? ap.attributes().getOrDefault("anomalyId", "") : "";
        Optional<AnomalyResult> found = anomalies.get(anomalyId);
        if (found.isEmpty()) {
            audit.record(docId, ACTOR, "ANOMALY_UNKNOWN", "no stored anomaly with id '" + anomalyId + "'");
            return;
        }
        AnomalyResult a = found.get();
        audit.record(docId, ACTOR, "ANOMALY_INVESTIGATION", a.summaryLine());
        Optional<ExtractionResult> result = results.get(docId);

        InvestigationStatus status = InvestigationStatus.QUEUED_FOR_REVIEW;
        Optional<String> summary = Optional.empty();
        if (ai.enabled() && a.severity().compareTo(AnomalySeverity.HIGH) >= 0 && result.isPresent()) {
            summary = ai.investigate(a.summaryLine(), a.evidence(), result.get());
            if (summary.isPresent()) {
                status = InvestigationStatus.INVESTIGATED;
                audit.record(docId, ACTOR, "AI_INVESTIGATION", summary.get());
            } else {
                status = InvestigationStatus.INVESTIGATION_UNAVAILABLE;
                audit.record(docId, ACTOR, "AI_UNAVAILABLE", "no investigation; deterministic evidence stands");
            }
        }

        Status docStatus = result.map(ExtractionResult::status).orElse(Status.NEEDS_REVIEW);
        if (docStatus == Status.APPROVED || result.isEmpty()) {
            List<String> reasons = new ArrayList<>();
            reasons.add("Financial anomaly: " + a.summaryLine());
            summary.ifPresent(s -> reasons.add("AI investigation (advisory only): " + s));
            String source = result.map(ExtractionResult::source)
                    .orElseGet(() -> event.payload() instanceof AttributesPayload ap
                            ? ap.attributes().getOrDefault("source", event.source()) : event.source());
            reviews.submit(new ReviewTicket(docId, source, reasons, clock.instant()));
            audit.record(docId, ACTOR, "ANOMALY_ESCALATED", "approved document sent to review: " + a.type());
        } else if (docStatus == Status.NEEDS_REVIEW) {
            audit.record(docId, ACTOR, "ANOMALY_QUEUED", "document already in the review queue");
        } else {
            audit.record(docId, ACTOR, "ANOMALY_NOTED", "document already rejected; it will not be paid");
        }
        InvestigationStatus finalStatus = status;
        Optional<String> finalSummary = summary;
        anomalies.update(anomalyId, cur -> cur.withInvestigation(finalStatus, finalSummary));
    }
}
