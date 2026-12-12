package docagent.google;

/**
 * Supplies short-lived OAuth access tokens. Implementations must be thread-safe.
 */
public interface AccessTokenProvider {

    /**
     * @return a currently valid access token
     * @throws GoogleApiException NOT_CONFIGURED / NOT_AUTHORIZED / AUTH_REVOKED if a human must act,
     *                            NETWORK / SERVER_ERROR if refreshing failed transiently
     */
    String accessToken() throws GoogleApiException;

    /** Forgets the cached access token, e.g. after a 401, so the next call refreshes. */
    void invalidate();

    /** @return a provider that always returns the given token (tests) */
    static AccessTokenProvider fixed(String token) {
        return new AccessTokenProvider() {
            @Override
            public String accessToken() {
                return token;
            }

            @Override
            public void invalidate() {
            }
        };
    }
}
