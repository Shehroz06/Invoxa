package docagent.anomaly;

/**
 * How serious an anomaly is. Ordered from least to most serious.
 * <ul>
 *   <li>LOW: data-quality issue already handled by ordinary completeness rules; recorded only.</li>
 *   <li>MEDIUM: unusual; a human should look before payment.</li>
 *   <li>HIGH: likely error or fraud signal; review and investigate.</li>
 *   <li>CRITICAL: probable duplicate payment; must not be paid without review.</li>
 * </ul>
 */
public enum AnomalySeverity {
    LOW, MEDIUM, HIGH, CRITICAL;

    /** @return 1 for LOW up to 4 for CRITICAL (0 is used by the DSL for "no anomaly") */
    public int level() {
        return ordinal() + 1;
    }

    /** @return true if this severity sends a document to human review (MEDIUM or above) */
    public boolean needsReview() {
        return this.compareTo(MEDIUM) >= 0;
    }
}
