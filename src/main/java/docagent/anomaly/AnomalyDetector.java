package docagent.anomaly;

import docagent.model.FieldValue;

import java.util.List;
import java.util.Map;

/**
 * Checks a processed document for financial anomalies before the policy decides its status.
 * Implementations must be thread-safe.
 */
public interface AnomalyDetector {

    /**
     * @param documentId the document id; non-blank
     * @param source     its file name or origin; not null
     * @param docType    the classified type (only INVOICE is checked by the standard detector)
     * @param fields     the verified extracted fields; not null
     * @return anomalies found, most severe first (empty if none or not applicable); never throws
     *         for bad data
     */
    List<AnomalyResult> detect(String documentId, String source, String docType, Map<String, FieldValue> fields);

    /** @return a detector that never finds anything */
    static AnomalyDetector none() {
        return (id, source, type, fields) -> List.of();
    }
}
