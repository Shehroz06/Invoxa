package docagent.anomaly;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable record of one detected anomaly.
 *
 * <p>Rep invariant: ids, description and detectionSource are non-blank; evidence and
 * relatedDocumentIds contain no null or blank strings; relatedDocumentIds does not contain
 * documentId. Safety from rep exposure: all fields are final and immutable (lists are
 * {@link List#copyOf} copies); "with" methods return new objects.
 *
 * @param anomalyId           unique id, e.g. "inv-7:DUPLICATE_INVOICE_NUMBER"
 * @param documentId          the document the anomaly is about
 * @param type                anomaly kind
 * @param severity            how serious it is
 * @param description         human-readable explanation
 * @param evidence            the facts it is based on (field values with source lines)
 * @param relatedDocumentIds  other documents involved (e.g. the earlier duplicate)
 * @param detectionSource     which rule found it, e.g. "rule:duplicate-invoice-number"
 * @param investigationStatus lifecycle state
 * @param investigationSummary advisory AI summary, if any
 */
public record AnomalyResult(String anomalyId, String documentId, AnomalyType type, AnomalySeverity severity,
                            String description, List<String> evidence, List<String> relatedDocumentIds,
                            String detectionSource, InvestigationStatus investigationStatus,
                            Optional<String> investigationSummary) {

    /**
     * Validates and copies.
     *
     * @throws IllegalArgumentException if a string is blank or documentId is listed as related
     * @throws NullPointerException     if any argument is null
     */
    public AnomalyResult {
        requireText(anomalyId, "anomalyId");
        requireText(documentId, "documentId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(severity, "severity");
        requireText(description, "description");
        evidence = List.copyOf(evidence);
        relatedDocumentIds = List.copyOf(relatedDocumentIds);
        requireText(detectionSource, "detectionSource");
        Objects.requireNonNull(investigationStatus, "investigationStatus");
        Objects.requireNonNull(investigationSummary, "investigationSummary");
        evidence.forEach(e -> requireText(e, "evidence item"));
        relatedDocumentIds.forEach(e -> requireText(e, "related id"));
        if (relatedDocumentIds.contains(documentId)) {
            throw new IllegalArgumentException("a document cannot be related to itself");
        }
    }

    /**
     * Creates a newly detected anomaly: OPEN if it needs review, RECORDED if LOW.
     *
     * @return the anomaly with id {@code documentId + ":" + type}
     */
    public static AnomalyResult detected(String documentId, AnomalyType type, AnomalySeverity severity,
                                         String description, List<String> evidence, List<String> related,
                                         String detectionSource) {
        return new AnomalyResult(documentId + ":" + type, documentId, type, severity, description, evidence, related,
                detectionSource, severity.needsReview() ? InvestigationStatus.OPEN : InvestigationStatus.RECORDED,
                Optional.empty());
    }

    /**
     * @param status  new status; not null
     * @param summary advisory summary, or empty
     * @return a copy with the new investigation state
     */
    public AnomalyResult withInvestigation(InvestigationStatus status, Optional<String> summary) {
        return new AnomalyResult(anomalyId, documentId, type, severity, description, evidence, relatedDocumentIds,
                detectionSource, status, summary);
    }

    /** @return one line for logs and prompts */
    public String summaryLine() {
        return severity + " " + type + ": " + description
                + (relatedDocumentIds.isEmpty() ? "" : " (related: " + String.join(", ", relatedDocumentIds) + ")");
    }

    private static void requireText(String s, String what) {
        Objects.requireNonNull(s, what);
        if (s.isBlank()) {
            throw new IllegalArgumentException(what + " is blank");
        }
    }
}
