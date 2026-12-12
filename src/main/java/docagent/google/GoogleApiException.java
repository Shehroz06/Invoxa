package docagent.google;

/**
 * A Google API or OAuth failure, classified so triggers can react: pause on authorization
 * problems, retry later on transient ones. Messages never contain tokens or secrets.
 */
public final class GoogleApiException extends Exception {

    /** Failure classes. */
    public enum Kind {
        /** Client secrets or token file not configured. Fix .env / run google-auth. */
        NOT_CONFIGURED(false, true),
        /** No stored authorization yet. Run google-auth. */
        NOT_AUTHORIZED(false, true),
        /** Refresh token expired or revoked (invalid_grant). Run google-auth again. */
        AUTH_REVOKED(false, true),
        /** Authorized, but the scope or file permission does not allow this call (403). */
        PERMISSION_DENIED(false, true),
        /** Mailbox, message, folder or file does not exist (404). */
        NOT_FOUND(false, false),
        /** Quota or rate limit (429). */
        RATE_LIMITED(true, false),
        /** 5xx from Google. */
        SERVER_ERROR(true, false),
        /** Timeout or connection failure. */
        NETWORK(true, false),
        /** Unexpected or unparsable response, or other 4xx. */
        INVALID_RESPONSE(false, false);

        private final boolean transientFailure;
        private final boolean authProblem;

        Kind(boolean transientFailure, boolean authProblem) {
            this.transientFailure = transientFailure;
            this.authProblem = authProblem;
        }

        /** @return true if retrying later may succeed */
        public boolean isTransient() {
            return transientFailure;
        }

        /** @return true if a human must fix configuration or re-authorize */
        public boolean isAuthProblem() {
            return authProblem;
        }
    }

    private final Kind kind;
    private final int httpStatus;

    /**
     * @param kind       failure class; not null
     * @param message    human-readable message without secrets
     * @param httpStatus HTTP status, or 0 if none
     */
    public GoogleApiException(Kind kind, String message, int httpStatus) {
        super(kind + ": " + message);
        this.kind = java.util.Objects.requireNonNull(kind, "kind");
        this.httpStatus = httpStatus;
    }

    /** @return the failure class */
    public Kind kind() {
        return kind;
    }

    /** @return HTTP status, 0 if none */
    public int httpStatus() {
        return httpStatus;
    }

    /**
     * Maps an HTTP status to a failure.
     *
     * @param status  HTTP status (not 2xx)
     * @param context what was being done, e.g. "list Gmail messages"
     * @return the exception
     */
    public static GoogleApiException fromStatus(int status, String context) {
        Kind k = switch (status) {
            case 401 -> Kind.AUTH_REVOKED;
            case 403 -> Kind.PERMISSION_DENIED;
            case 404 -> Kind.NOT_FOUND;
            case 429 -> Kind.RATE_LIMITED;
            default -> status >= 500 ? Kind.SERVER_ERROR : Kind.INVALID_RESPONSE;
        };
        return new GoogleApiException(k, context + " failed with HTTP " + status, status);
    }
}
