package docagent.dsl;

import docagent.model.Value;

/**
 * What the interpreter can see and do while running a policy's rules for one document.
 * The agent implements this on top of its DocumentState.
 */
public interface RuleContext {

    /**
     * @param name a field or derived name
     * @return its value, or MISSING if it has none
     */
    Value value(String name);

    /**
     * @param field a field name
     * @return the extraction confidence in [0,1], or 0 if the field is missing
     */
    double confidence(String field);

    /** @return credits spent on the document so far, in thousandths */
    long costMillis();

    /** @return the document's budget, in thousandths */
    long budgetMillis();

    /** @return number of warnings raised so far */
    int flagCount();

    /** @return number of escalations raised so far */
    int escalationCount();

    /**
     * @return number of financial anomalies of severity MEDIUM or higher found for the document;
     *         0 by default (contexts without anomaly detection)
     */
    default int anomalyCount() {
        return 0;
    }

    /**
     * @return highest anomaly severity level: 0 none, 1 LOW, 2 MEDIUM, 3 HIGH, 4 CRITICAL;
     *         0 by default
     */
    default int maxAnomalySeverity() {
        return 0;
    }

    /**
     * Stores a derived value.
     *
     * @param name  the derived name
     * @param value its value; not MISSING
     */
    void setDerived(String name, Value value);

    /** @param rule the rule's name @param message why a human must review the document */
    void escalate(String rule, String message);

    /** @param rule the rule's name @param message the warning */
    void flag(String rule, String message);

    /** @param rule the rule's name @param message why the document is rejected */
    void reject(String rule, String message);

    /** @param rule the rule's name @param message an informational note */
    void note(String rule, String message);
}
