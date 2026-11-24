package docagent.dsl;

import java.util.Optional;

/** The built-in functions policy rules can call, with their arities. */
public enum Builtin {
    /** missing(field): true if the field was not found. */
    MISSING("missing", 1, true),
    /** present(field): true if the field was found. */
    PRESENT("present", 1, true),
    /** confidence(field): the field's confidence in [0,1], or 0 if missing. */
    CONFIDENCE("confidence", 1, true),
    /** matches(text, regex): true if the whole text matches the regex. */
    MATCHES("matches", 2, false),
    /** contains(text, part): case-insensitive substring test. */
    CONTAINS("contains", 2, false),
    /** len(text): number of characters. */
    LEN("len", 1, false),
    /** abs(n): absolute value. */
    ABS("abs", 1, false),
    /** min(a, b): smaller number. */
    MIN("min", 2, false),
    /** max(a, b): larger number. */
    MAX("max", 2, false),
    /** days_between(d1, d2): whole days from d1 to d2 (negative if d2 is earlier). */
    DAYS_BETWEEN("days_between", 2, false),
    /** cost(): credits spent on this document so far. */
    COST("cost", 0, false),
    /** budget(): this document's credit budget. */
    BUDGET("budget", 0, false),
    /** flags(): number of warnings raised so far. */
    FLAGS("flags", 0, false),
    /** escalations(): number of escalations raised so far. */
    ESCALATIONS("escalations", 0, false),
    /** anomalies(): number of financial anomalies of severity MEDIUM or higher (Phase 4). */
    ANOMALIES("anomalies", 0, false),
    /** anomaly_severity(): highest anomaly severity, 0 = none, 1 = LOW ... 4 = CRITICAL (Phase 4). */
    ANOMALY_SEVERITY("anomaly_severity", 0, false);

    private final String dslName;
    private final int arity;
    private final boolean takesFieldName;

    Builtin(String dslName, int arity, boolean takesFieldName) {
        this.dslName = dslName;
        this.arity = arity;
        this.takesFieldName = takesFieldName;
    }

    /** @return the function's name in the DSL */
    public String dslName() {
        return dslName;
    }

    /** @return the exact number of arguments it takes */
    public int arity() {
        return arity;
    }

    /** @return true if its single argument must be a bare field name, not an arbitrary expression */
    public boolean takesFieldName() {
        return takesFieldName;
    }

    /**
     * @param name a function name as written in the DSL
     * @return the built-in with that name, if any
     */
    public static Optional<Builtin> lookup(String name) {
        for (Builtin b : values()) {
            if (b.dslName.equals(name)) {
                return Optional.of(b);
            }
        }
        return Optional.empty();
    }
}
