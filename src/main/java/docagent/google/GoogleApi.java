package docagent.google;

import docagent.ai.Json;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * Authorized calls to Google REST APIs: adds the bearer token, retries once with a fresh token on
 * 401, and turns every failure into a classified {@link GoogleApiException}. Response bodies are
 * capped so a misbehaving server cannot exhaust memory. Thread-safe if the provider and transport are.
 */
public final class GoogleApi {

    private final AccessTokenProvider tokens;
    private final GoogleHttp http;
    private final Duration timeout;

    /**
     * @param tokens  access tokens; not null
     * @param http    transport; not null
     * @param timeout per-request timeout; not null
     */
    public GoogleApi(AccessTokenProvider tokens, GoogleHttp http, Duration timeout) {
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        this.http = Objects.requireNonNull(http, "http");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
    }

    /** @return the response JSON object of an authorized GET */
    public Map<String, Object> getJson(String uri, String context) throws GoogleApiException {
        return json(call("GET", uri, new byte[0], Map.of(), Long.MAX_VALUE, context), context);
    }

    /** @return the response JSON object of an authorized POST with a JSON body */
    public Map<String, Object> postJson(String uri, String jsonBody, String context) throws GoogleApiException {
        return json(call("POST", uri, jsonBody.getBytes(StandardCharsets.UTF_8),
                Map.of("Content-Type", "application/json; charset=UTF-8"), Long.MAX_VALUE, context), context);
    }

    /**
     * @param maxBytes larger responses are refused
     * @return raw bytes of an authorized GET (file download)
     */
    public byte[] getBytes(String uri, long maxBytes, String context) throws GoogleApiException {
        return call("GET", uri, new byte[0], Map.of(), maxBytes, context).body();
    }

    /** @return {@code s} URL-encoded for a query value or path segment */
    public static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private GoogleHttp.Response call(String method, String uri, byte[] body, Map<String, String> extra, long maxBytes,
                                     String context) throws GoogleApiException {
        GoogleHttp.Response r = once(method, uri, body, extra, context);
        if (r.status() == 401) {
            tokens.invalidate();
            r = once(method, uri, body, extra, context);
        }
        if (r.status() / 100 != 2) {
            throw GoogleApiException.fromStatus(r.status(), context);
        }
        if (r.body().length > maxBytes) {
            throw new GoogleApiException(GoogleApiException.Kind.INVALID_RESPONSE,
                    context + ": response larger than " + maxBytes + " bytes", r.status());
        }
        return r;
    }

    private GoogleHttp.Response once(String method, String uri, byte[] body, Map<String, String> extra,
                                     String context) throws GoogleApiException {
        Map<String, String> headers = new java.util.HashMap<>(extra);
        headers.put("Authorization", "Bearer " + tokens.accessToken());
        try {
            return http.send(new GoogleHttp.Request(method, URI.create(uri), headers, body, timeout));
        } catch (HttpTimeoutException e) {
            throw new GoogleApiException(GoogleApiException.Kind.NETWORK, context + " timed out", 0);
        } catch (IOException e) {
            throw new GoogleApiException(GoogleApiException.Kind.NETWORK, context + ": " + e.getClass().getSimpleName(), 0);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GoogleApiException(GoogleApiException.Kind.NETWORK, context + " interrupted", 0);
        }
    }

    private static Map<String, Object> json(GoogleHttp.Response r, String context) throws GoogleApiException {
        try {
            return Json.asObject(Json.parse(r.text())).orElseThrow(IllegalArgumentException::new);
        } catch (IllegalArgumentException e) {
            throw new GoogleApiException(GoogleApiException.Kind.INVALID_RESPONSE,
                    context + ": response is not a JSON object", r.status());
        }
    }
}
