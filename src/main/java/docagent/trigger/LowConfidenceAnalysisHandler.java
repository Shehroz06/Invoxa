package docagent.trigger;

import docagent.adt.AuditTrail;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.event.AttributesPayload;
import docagent.event.EventHandler;
import docagent.event.PlatformEvent;
import docagent.model.ExtractionResult;
import docagent.model.ReviewTicket;
import docagent.model.Status;

import docagent.ai.AiAssistant;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Handles {@code LOW_CONFIDENCE_EXTRACTION} events by performing secondary inspection and
 * routing unresolved cases (for example, documents that passed policy rules despite weak field
 * confidence) into {@link ReviewQueue} with full audit logging.
 */
public final class LowConfidenceAnalysisHandler implements EventHandler {

    private static final String ACTOR = "low-confidence-analyzer";

    private final ResultRepository results;
    private final ReviewQueue reviews;
    private final AuditTrail audit;
    private final Clock clock;
    private final AiAssistant ai;

    public LowConfidenceAnalysisHandler(
            ResultRepository results,
            ReviewQueue reviews,
            AuditTrail audit,
            Clock clock
    ) {
        this(results, reviews, audit, clock, AiAssistant.disabled());
    }

    /**
     * @param ai optional AI assistant that adds an advisory explanation for the reviewer; it
     *           never changes the document's status; not null
     */
    public LowConfidenceAnalysisHandler(
            ResultRepository results,
            ReviewQueue reviews,
            AuditTrail audit,
            Clock clock,
            AiAssistant ai
    ) {
        this.results = Objects.requireNonNull(results, "results");
        this.reviews = Objects.requireNonNull(reviews, "reviews");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ai = Objects.requireNonNull(ai, "ai");
    }

    @Override
    public void handle(PlatformEvent event) {
        String docId = event.payload().documentId().orElse("-");
        String detail = event.payload() instanceof AttributesPayload ap
                ? ap.attributes().getOrDefault("lowFields", event.payload().summary())
                : event.payload().summary();
        String threshold = event.payload() instanceof AttributesPayload ap
                ? ap.attributes().getOrDefault("threshold", "?")
                : "?";

        audit.record(docId, ACTOR, "LOW_CONFIDENCE_ANALYSIS",
                "threshold=" + threshold + ", lowFields=[" + detail + "]");

        Optional<ExtractionResult> existing = results.get(docId);
        if (existing.isPresent() && existing.get().status() != Status.APPROVED) {
            // Document already escalated or rejected by policy rules; avoid duplicate review ticket.
            audit.record(docId, ACTOR, "LOW_CONFIDENCE_NOTED",
                    "already " + existing.get().status() + "; keeping existing review/rejection");
            return;
        }

        String source = existing.map(ExtractionResult::source)
                .orElseGet(() -> event.payload() instanceof AttributesPayload ap
                        ? ap.attributes().getOrDefault("source", event.source())
                        : event.source());
        String reason = "Low-confidence extraction below " + threshold + ": " + detail;
        List<String> reasons = new ArrayList<>(List.of(reason));
        if (ai.enabled() && existing.isPresent()) {
            Optional<String> note = ai.explain(existing.get(), detail);
            if (note.isPresent()) {
                audit.record(docId, ACTOR, "AI_EXPLANATION", note.get());
                reasons.add("AI note (advisory only): " + note.get());
            } else {
                audit.record(docId, ACTOR, "AI_UNAVAILABLE", "no explanation; review proceeds without it");
            }
        }
        reviews.submit(new ReviewTicket(docId, source, reasons, clock.instant()));
        audit.record(docId, ACTOR, "LOW_CONFIDENCE_ESCALATED", reason);
    }
}
