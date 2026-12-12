package docagent.google;

import docagent.ai.Json;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * Exchanges the stored refresh token for access tokens and caches each one until shortly before it
 * expires.
 *
 * <p>Abstraction function: AF(cachedToken, expiresAt) = "the access token cachedToken may be used
 * until expiresAt"; no usable token if cachedToken is null.
 * <p>Rep invariant: cachedToken == null iff expiresAt == null.
 * <p>Thread safety: a {@link ReentrantLock} guards the cache, so concurrent callers trigger at most
 * one refresh; the refresh itself (a network call) happens under the lock on purpose, so callers
 * wait for it instead of all refreshing.
 */
public final class RefreshingTokenProvider implements AccessTokenProvider {

    /** Refresh this long before Google's stated expiry. */
    static final Duration EARLY_REFRESH = Duration.ofSeconds(60);

    private final OAuthClientConfig client;
    private final TokenStore store;
    private final GoogleHttp http;
    private final Clock clock;
    private final Duration timeout;
    private final ReentrantLock lock = new ReentrantLock();
    private String cachedToken;
    private Instant expiresAt;

    /**
     * @param client  OAuth client; not null
     * @param store   where the refresh token is stored; not null
     * @param http    transport; not null
     * @param clock   clock; not null
     * @param timeout per-request timeout; not null
     */
    public RefreshingTokenProvider(OAuthClientConfig client, TokenStore store, GoogleHttp http, Clock clock,
                                   Duration timeout) {
        this.client = Objects.requireNonNull(client, "client");
        this.store = Objects.requireNonNull(store, "store");
        this.http = Objects.requireNonNull(http, "http");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
    }

    @Override
    public String accessToken() throws GoogleApiException {
        lock.lock();
        try {
            assert checkRep();
            if (cachedToken != null && clock.instant().isBefore(expiresAt)) {
                return cachedToken;
            }
            TokenStore.StoredToken stored = store.load().orElseThrow(() -> new GoogleApiException(
                    GoogleApiException.Kind.NOT_AUTHORIZED,
                    "no Google authorization stored in " + store.file() + "; run: .\\dev.ps1 google-auth", 0));
            Map<String, Object> answer = postForm(client.tokenUri(), Map.of(
                    "grant_type", "refresh_token",
                    "refresh_token", stored.refreshToken(),
                    "client_id", client.clientId(),
                    "client_secret", client.clientSecret()), http, timeout, "refresh Google access token");
            String token = Json.asString(answer.get("access_token")).filter(s -> !s.isBlank())
                    .orElseThrow(() -> new GoogleApiException(GoogleApiException.Kind.INVALID_RESPONSE,
                            "token response has no access_token", 200));
            long seconds = Json.asLong(answer.get("expires_in")).orElse(3600L);
            cachedToken = token;
            expiresAt = clock.instant().plusSeconds(seconds).minus(EARLY_REFRESH);
            assert checkRep();
            return token;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void invalidate() {
        lock.lock();
        try {
            cachedToken = null;
            expiresAt = null;
        } finally {
            lock.unlock();
        }
    }

    /**
     * POSTs an x-www-form-urlencoded body to a token endpoint.
     *
     * @return the JSON answer
     * @throws GoogleApiException AUTH_REVOKED on invalid_grant, otherwise by HTTP status
     */
    static Map<String, Object> postForm(String uri, Map<String, String> form, GoogleHttp http, Duration timeout,
                                        String context) throws GoogleApiException {
        String body = new LinkedHashMap<>(form).entrySet().stream()
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue())).collect(Collectors.joining("&"));
        GoogleHttp.Response r;
        try {
            r = http.send(new GoogleHttp.Request("POST", URI.create(uri),
                    Map.of("Content-Type", "application/x-www-form-urlencoded"),
                    body.getBytes(StandardCharsets.UTF_8), timeout));
        } catch (HttpTimeoutException e) {
            throw new GoogleApiException(GoogleApiException.Kind.NETWORK, context + " timed out", 0);
        } catch (IOException e) {
            throw new GoogleApiException(GoogleApiException.Kind.NETWORK, context + ": " + e.getClass().getSimpleName(), 0);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GoogleApiException(GoogleApiException.Kind.NETWORK, context + " interrupted", 0);
        }
        Optional<Map<String, Object>> json;
        try {
            json = Json.asObject(Json.parse(r.text()));
        } catch (IllegalArgumentException e) {
            json = Optional.empty();
        }
        if (r.status() / 100 != 2) {
            String error = json.flatMap(m -> Json.asString(m.get("error"))).orElse("");
            if (error.equals("invalid_grant")) {
                throw new GoogleApiException(GoogleApiException.Kind.AUTH_REVOKED,
                        "Google authorization expired or was revoked; run: .\\dev.ps1 google-auth", r.status());
            }
            if (error.equals("invalid_client") || error.equals("unauthorized_client")) {
                throw new GoogleApiException(GoogleApiException.Kind.NOT_CONFIGURED,
                        "OAuth client rejected (" + error + "); check GOOGLE_CREDENTIALS_PATH", r.status());
            }
            throw GoogleApiException.fromStatus(r.status(), context);
        }
        return json.orElseThrow(() -> new GoogleApiException(GoogleApiException.Kind.INVALID_RESPONSE,
                context + ": response is not a JSON object", r.status()));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private boolean checkRep() {
        if ((cachedToken == null) != (expiresAt == null)) {
            throw new AssertionError("cachedToken and expiresAt must be set together");
        }
        return true;
    }
}
