package docagent.google;

import com.sun.net.httpserver.HttpServer;
import docagent.ai.Json;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One-time OAuth 2.0 authorization for an installed app (loopback redirect + PKCE, as Google
 * recommends for desktop apps). It listens on 127.0.0.1 only, prints the consent URL (and tries to
 * open the browser), checks the {@code state} value, exchanges the code, and stores only the
 * refresh token via {@link TokenStore}.
 */
public final class GoogleAuthorizer {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final OAuthClientConfig client;
    private final TokenStore store;
    private final GoogleHttp http;
    private final Clock clock;

    /**
     * @param client OAuth client; not null
     * @param store  token store; not null
     * @param http   transport for the code exchange; not null
     * @param clock  clock; not null
     */
    public GoogleAuthorizer(OAuthClientConfig client, TokenStore store, GoogleHttp http, Clock clock) {
        this.client = Objects.requireNonNull(client, "client");
        this.store = Objects.requireNonNull(store, "store");
        this.http = Objects.requireNonNull(http, "http");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Runs the consent flow interactively.
     *
     * @param scopes scopes to request; not empty
     * @param out    where to print instructions
     * @param wait   how long to wait for the user
     * @return the stored grant
     * @throws GoogleApiException if consent is denied, times out, or the exchange fails
     * @throws IOException        if the loopback server or token file fails
     */
    public TokenStore.StoredToken authorize(List<String> scopes, PrintStream out, Duration wait)
            throws GoogleApiException, IOException {
        if (scopes.isEmpty()) {
            throw new GoogleApiException(GoogleApiException.Kind.NOT_CONFIGURED,
                    "no Google feature is enabled in .env (DOCAGENT_GMAIL_ENABLED, DOCAGENT_DRIVE_FOLDER_ID,"
                            + " DOCAGENT_NOTIFY_EMAIL_TO)", 0);
        }
        String state = randomToken(24);
        String verifier = randomToken(48);
        CompletableFuture<Map<String, String>> callback = new CompletableFuture<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            Map<String, String> q = query(ex.getRequestURI().getRawQuery());
            boolean ok = q.containsKey("code") && state.equals(q.get("state"));
            byte[] page = (ok ? "Authorization received. You can close this tab and return to the terminal."
                    : "Authorization failed or was denied. Return to the terminal.").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
            ex.sendResponseHeaders(200, page.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(page);
            }
            if (q.containsKey("code") || q.containsKey("error")) {
                callback.complete(q);
            }
        });
        server.start();
        try {
            String redirect = "http://127.0.0.1:" + server.getAddress().getPort();
            String url = authorizationUrl(redirect, scopes, state, challenge(verifier));
            out.println("Open this URL in a browser signed in to the Google account to connect:");
            out.println();
            out.println(url);
            out.println();
            out.println("Requested access: " + scopes);
            tryOpenBrowser(url);
            Map<String, String> q;
            try {
                q = callback.get(wait.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                throw new GoogleApiException(GoogleApiException.Kind.NOT_AUTHORIZED, "no answer within " + wait, 0);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GoogleApiException(GoogleApiException.Kind.NOT_AUTHORIZED, "interrupted", 0);
            } catch (ExecutionException e) {
                throw new GoogleApiException(GoogleApiException.Kind.NOT_AUTHORIZED, "callback failed", 0);
            }
            if (q.containsKey("error")) {
                throw new GoogleApiException(GoogleApiException.Kind.NOT_AUTHORIZED,
                        "consent was not given (" + q.get("error") + ")", 0);
            }
            if (!state.equals(q.get("state"))) {
                throw new GoogleApiException(GoogleApiException.Kind.NOT_AUTHORIZED, "state mismatch; ignored", 0);
            }
            TokenStore.StoredToken token = exchange(q.get("code"), verifier, redirect, scopes);
            store.save(token);
            return token;
        } finally {
            server.stop(0);
        }
    }

    /** Builds the consent URL (package-private for tests). */
    String authorizationUrl(String redirect, List<String> scopes, String state, String challenge) {
        return client.authUri() + "?response_type=code"
                + "&client_id=" + enc(client.clientId())
                + "&redirect_uri=" + enc(redirect)
                + "&scope=" + enc(String.join(" ", scopes))
                + "&access_type=offline&prompt=consent&include_granted_scopes=false"
                + "&state=" + enc(state)
                + "&code_challenge=" + enc(challenge) + "&code_challenge_method=S256";
    }

    /** Exchanges an authorization code (package-private for tests). */
    TokenStore.StoredToken exchange(String code, String verifier, String redirect, List<String> requested)
            throws GoogleApiException {
        Map<String, Object> answer = RefreshingTokenProvider.postForm(client.tokenUri(), Map.of(
                "grant_type", "authorization_code",
                "code", code,
                "code_verifier", verifier,
                "redirect_uri", redirect,
                "client_id", client.clientId(),
                "client_secret", client.clientSecret()), http, Duration.ofSeconds(20), "exchange authorization code");
        String refresh = Json.asString(answer.get("refresh_token")).filter(s -> !s.isBlank())
                .orElseThrow(() -> new GoogleApiException(GoogleApiException.Kind.INVALID_RESPONSE,
                        "Google returned no refresh token; remove the app at myaccount.google.com/permissions"
                                + " and run google-auth again", 200));
        List<String> granted = Json.asString(answer.get("scope"))
                .map(s -> List.of(s.trim().split("\\s+"))).orElse(requested);
        return new TokenStore.StoredToken(refresh, granted, clock.instant());
    }

    /** @return the PKCE S256 challenge for a verifier */
    static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String randomToken(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null) {
            return m;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                m.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static void tryOpenBrowser(String url) {
        try {
            if (java.awt.Desktop.isDesktopSupported()
                    && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                java.awt.Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (Exception | Error ignored) {
            // headless or unsupported: the URL is printed for the user to open
        }
    }

    /** @return the consent URL's query parameters (tests) */
    static Optional<String> param(String url, String name) {
        return Optional.ofNullable(query(URI.create(url).getRawQuery()).get(name));
    }
}
