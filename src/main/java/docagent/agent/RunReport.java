package docagent.agent;

import docagent.anomaly.AnomalyResult;
import docagent.model.AuditEvent;
import docagent.model.ExtractionResult;
import docagent.model.ReviewTicket;
import docagent.model.Status;

import java.util.List;

/**
 * Immutable summary of a finished run.
 *
 * @param results       one result per input file, sorted by document id
 * @param reviews       review tickets, in the order raised
 * @param audit         the complete audit trail
 * @param spentMillis   credits spent by the whole run, in thousandths
 * @param limitMillis   the run's credit limit, in thousandths
 * @param elapsedMillis wall-clock duration of the run
 * @param workers       number of worker threads used
 * @param anomalies     financial anomalies detected in the run (Phase 4)
 */
public record RunReport(List<ExtractionResult> results, List<ReviewTicket> reviews, List<AuditEvent> audit,
                        long spentMillis, long limitMillis, long elapsedMillis, int workers,
                        List<AnomalyResult> anomalies) {

    /** Copies the lists. */
    public RunReport {
        results = List.copyOf(results);
        reviews = List.copyOf(reviews);
        audit = List.copyOf(audit);
        anomalies = List.copyOf(anomalies);
    }

    /** Pre-Phase-4 constructor: a report without anomalies. */
    public RunReport(List<ExtractionResult> results, List<ReviewTicket> reviews, List<AuditEvent> audit,
                     long spentMillis, long limitMillis, long elapsedMillis, int workers) {
        this(results, reviews, audit, spentMillis, limitMillis, elapsedMillis, workers, List.of());
    }

    /**
     * @param status a status
     * @return how many results have that status
     */
    public long count(Status status) {
        return results.stream().filter(r -> r.status() == status).count();
    }
}
