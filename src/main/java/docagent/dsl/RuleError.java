package docagent.dsl;

/** A problem found while evaluating a rule, such as a type mismatch or division by zero. */
public final class RuleError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** @param message what went wrong */
    public RuleError(String message) {
        super(message);
    }
}
