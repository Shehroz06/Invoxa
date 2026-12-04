package docagent.anomaly;

/** Where an anomaly is in its investigation lifecycle. */
public enum InvestigationStatus {
    /** Detected; not yet investigated. */
    OPEN,
    /** Recorded only (LOW severity); no investigation needed. */
    RECORDED,
    /** An advisory AI investigation summary was added. */
    INVESTIGATED,
    /** AI investigation was attempted but unavailable; deterministic evidence stands. */
    INVESTIGATION_UNAVAILABLE,
    /** Waiting in the human review queue. Final decisions are always human. */
    QUEUED_FOR_REVIEW
}
