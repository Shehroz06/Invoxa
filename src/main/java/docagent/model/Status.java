package docagent.model;

/** The final decision the agent reaches for one document. */
public enum Status {
    /** Every field was extracted and every policy check passed. */
    APPROVED,
    /** At least one rule escalated the document, so a human must look at it. */
    NEEDS_REVIEW,
    /** A rule rejected the document outright. */
    REJECTED
}
