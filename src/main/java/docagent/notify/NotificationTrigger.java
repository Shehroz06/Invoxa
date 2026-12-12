package docagent.notify;

import docagent.anomaly.AnomalyRepository;
import docagent.anomaly.AnomalyResult;
import docagent.anomaly.AnomalySeverity;
import docagent.model.ExtractionResult;
import docagent.model.Status;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Turns finished documents and their anomalies into {@link Notification}s:
 * <ul>
 *   <li>CRITICAL anomaly or REJECTED document: ESCALATION, HIGH priority;</li>
 *   <li>MEDIUM / HIGH anomaly: ANOMALY;</li>
 *   <li>unknown type or no field extracted: EXTRACTION_FAILED;</li>
 *   <li>NEEDS_REVIEW: PENDING_REVIEW;</li>
 *   <li>APPROVED: PROCESSED (off by default).</li>
 * </ul>
 * Stateless apart from its final collaborators; thread-safe.
 */
public final class NotificationTrigger {

    private final NotificationCenter center;
    private final AnomalyRepository anomalies;

    /**
     * @param center    the session's notification hub; not null
     * @param anomalies the session's anomaly store; not null
     */
    public NotificationTrigger(NotificationCenter center, AnomalyRepository anomalies) {
        this.center = Objects.requireNonNull(center, "center");
        this.anomalies = Objects.requireNonNull(anomalies, "anomalies");
    }

    /**
     * Builds and submits the notifications for one finished document. Never throws.
     *
     * @param r the result; not null
     */
    public void inspect(ExtractionResult r) {
        try {
            build(r, anomalies.forDocument(r.docId())).forEach(center::submit);
        } catch (RuntimeException ignored) {
            // notifications must never affect processing; NotificationCenter audits delivery problems
        }
    }

    /**
     * @param r     the result
     * @param found the document's anomalies
     * @return the notifications for it (pure function, for tests)
     */
    public static List<Notification> build(ExtractionResult r, List<AnomalyResult> found) {
        List<Notification> out = new ArrayList<>();
        String doc = r.docId();
        String header = "Document: " + r.source() + " (" + doc + ")\nType: " + r.docType() + "\nStatus: " + r.status() + "\n";
        for (AnomalyResult a : found) {
            if (!a.severity().needsReview()) {
                continue;
            }
            boolean critical = a.severity() == AnomalySeverity.CRITICAL;
            out.add(new Notification(critical ? Notification.Kind.ESCALATION : Notification.Kind.ANOMALY,
                    critical ? Notification.Priority.HIGH : Notification.Priority.NORMAL, doc,
                    (critical ? "Possible duplicate payment: " : a.severity() + " anomaly: ") + a.type() + " in " + r.source(),
                    header + "\n" + a.description() + "\n\nEvidence:\n- " + String.join("\n- ", a.evidence())
                            + (a.relatedDocumentIds().isEmpty() ? "" : "\nRelated documents: " + a.relatedDocumentIds())
                            + "\n\nDo not pay this invoice before a person has reviewed it.",
                    "anomaly:" + a.anomalyId()));
        }
        if (r.status() == Status.REJECTED) {
            out.add(new Notification(Notification.Kind.ESCALATION, Notification.Priority.HIGH, doc,
                    "Document rejected: " + r.source(),
                    header + "Reason: " + r.rejection().orElse("policy rule"), "rejected:" + doc));
        }
        if ("UNKNOWN".equals(r.docType()) || r.fields().isEmpty()) {
            out.add(new Notification(Notification.Kind.EXTRACTION_FAILED, Notification.Priority.NORMAL, doc,
                    "Could not read document: " + r.source(),
                    header + "The agent could not classify the document or extract any field. It may be a scan"
                            + " without a text layer or an unsupported layout.", "extraction-failed:" + doc));
        }
        if (r.status() == Status.NEEDS_REVIEW) {
            out.add(new Notification(Notification.Kind.PENDING_REVIEW, Notification.Priority.NORMAL, doc,
                    "Review needed: " + r.source(),
                    header + "Reasons:\n- " + String.join("\n- ", r.escalations()), "review:" + doc));
        }
        if (r.status() == Status.APPROVED) {
            out.add(new Notification(Notification.Kind.PROCESSED, Notification.Priority.LOW, doc,
                    "Processed: " + r.source(), header + r.fields().size() + " field(s) verified.", "processed:" + doc));
        }
        return out;
    }
}
