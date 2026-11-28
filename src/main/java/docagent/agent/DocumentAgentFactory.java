package docagent.agent;

import docagent.adt.AuditTrail;
import docagent.adt.CostLedger;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.anomaly.AnomalyDetector;

/**
 * Factory for constructing a {@link DocumentAgent} for a pipeline run or session.
 * Enables dependency injection and configurable agent setups in {@link Orchestrator}.
 */
@FunctionalInterface
public interface DocumentAgentFactory {

    /**
     * Creates a configured {@link DocumentAgent} bound to the run's shared thread-safe stores.
     */
    DocumentAgent create(
            PolicySet policies,
            CostLedger ledger,
            AuditTrail audit,
            ReviewQueue reviews,
            ResultRepository results
    );

    /**
     * Creates an agent that also uses the session's anomaly detector (Phase 4). The default
     * ignores the detector, so custom factories written before Phase 4 keep working.
     *
     * @param anomalyDetector the session's detector; not null
     */
    default DocumentAgent create(
            PolicySet policies,
            CostLedger ledger,
            AuditTrail audit,
            ReviewQueue reviews,
            ResultRepository results,
            AnomalyDetector anomalyDetector
    ) {
        return create(policies, ledger, audit, reviews, results);
    }
}
