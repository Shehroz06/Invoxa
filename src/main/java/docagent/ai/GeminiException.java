package docagent.ai;

import java.util.Objects;

/**
 * A failed Gemini call. Messages never contain the API key or document text.
 */
public final class GeminiException extends Exception {

    /** Why the call failed. */
    public enum Kind {
        /** No API key configured, the client is disabled, or the call budget is used up. */
        UNAVAILABLE(false),
        /** The request did not complete within the configured timeout. */
        TIMEOUT(true),
        /** HTTP 429: quota or rate limit hit. */
        RATE_LIMITED(true),
        /** HTTP 5xx or a network error. */
        SERVER_ERROR(true),
        /** HTTP 401/403: the key is invalid, revoked, or lacks permission. */
        AUTH(false),
        /** HTTP 400/404 or another non-retryable client error (bad model name, bad request). */
        BAD_REQUEST(false),
        /** The model answered but the response was blocked, empty, or not valid JSON. */
        INVALID_RESPONSE(false);

        private final boolean retryable;

        Kind(boolean retryable) {
            this.retryable = retryable;
        }

        /** @return whether repeating the same request may succeed */
        public boolean retryable() {
            return retryable;
        }
    }

    private final Kind kind;
    private final int httpStatus;

    /**
     * @param kind       failure category; not null
     * @param httpStatus HTTP status, or 0 if none
     * @param message    secret-free description
     * @param cause      underlying cause, may be null
     */
    public GeminiException(Kind kind, int httpStatus, String message, Throwable cause) {
        super(message, cause);
        this.kind = Objects.requireNonNull(kind, "kind");
        this.httpStatus = httpStatus;
    }

    /** @return a GeminiException without HTTP status or cause */
    public GeminiException(Kind kind, String message) {
        this(kind, 0, message, null);
    }

    /** @return the failure category */
    public Kind kind() {
        return kind;
    }

    /** @return the HTTP status, or 0 if the failure was not an HTTP response */
    public int httpStatus() {
        return httpStatus;
    }
}
