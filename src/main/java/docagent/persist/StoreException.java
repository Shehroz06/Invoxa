package docagent.persist;

/**
 * A storage failure. {@link #isTransient()} is true for connection problems, where retrying may
 * help; false for constraint violations, unknown ids, or invalid state transitions.
 */
public final class StoreException extends RuntimeException {

    private final boolean transientFailure;

    /**
     * @param message          what failed, without credentials
     * @param transientFailure retry may succeed
     * @param cause            underlying cause, may be null
     */
    public StoreException(String message, boolean transientFailure, Throwable cause) {
        super(message, cause);
        this.transientFailure = transientFailure;
    }

    /** @return true if retrying later may succeed */
    public boolean isTransient() {
        return transientFailure;
    }
}
