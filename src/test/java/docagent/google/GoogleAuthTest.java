package docagent.google;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * OAuth handling, offline. Partitions: client secret {installed, web, missing fields, not JSON};
 * token file {absent, valid, corrupt}; access token {first call, cached, expired, revoked
 * (invalid_grant), bad client, network failure}; consent {URL with PKCE and offline access,
 * code exchange with and without refresh token}. Secrets never appear in toString().
 */
public class GoogleAuthTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String CLIENT_JSON = "{\"installed\":{\"client_id\":\"cid.apps.googleusercontent.com\","
            + "\"client_secret\":\"s3cret\",\"token_uri\":\"https://oauth2.example/token\"}}";

    /** A clock the test can move. */
    static final class MovableClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-19T10:00:00Z"));

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    private TokenStore storeWithToken() throws Exception {
        TokenStore s = new TokenStore(tmp.newFolder().toPath());
        s.save(new TokenStore.StoredToken("refresh-1", List.of(GoogleScopes.GMAIL_READONLY), Instant.EPOCH));
        return s;
    }

    @Test
    public void clientSecretParsingAndSecretHiding() throws Exception {
        OAuthClientConfig c = OAuthClientConfig.parse(CLIENT_JSON);
        assertEquals("cid.apps.googleusercontent.com", c.clientId());
        assertEquals(OAuthClientConfig.DEFAULT_AUTH_URI, c.authUri());
        assertEquals("https://oauth2.example/token", c.tokenUri());
        assertFalse(c.toString().contains("s3cret"));
        assertEquals("x", OAuthClientConfig.parse("{\"web\":{\"client_id\":\"x\",\"client_secret\":\"y\"}}").clientId());
        for (String bad : List.of("{\"installed\":{\"client_id\":\"x\"}}", "not json", "{}")) {
            try {
                OAuthClientConfig.parse(bad);
                fail("accepted " + bad);
            } catch (GoogleApiException e) {
                assertEquals(GoogleApiException.Kind.NOT_CONFIGURED, e.kind());
            }
        }
        try {
            OAuthClientConfig.load(tmp.getRoot().toPath().resolve("missing.json"));
            fail();
        } catch (GoogleApiException e) {
            assertEquals(GoogleApiException.Kind.NOT_CONFIGURED, e.kind());
        }
    }

    @Test
    public void tokenStoreRoundTripCorruptionAndHiding() throws Exception {
        TokenStore s = new TokenStore(tmp.newFolder().toPath());
        assertTrue(s.load().isEmpty());
        TokenStore.StoredToken t = new TokenStore.StoredToken("r-123", List.of("a", "b"), Instant.parse("2026-12-19T00:00:00Z"));
        s.save(t);
        assertEquals(t, s.load().orElseThrow());
        assertFalse(t.toString().contains("r-123"));
        Files.writeString(s.file(), "{broken");
        try {
            s.load();
            fail();
        } catch (GoogleApiException e) {
            assertEquals(GoogleApiException.Kind.NOT_CONFIGURED, e.kind());
        }
        s.clear();
        assertTrue(s.load().isEmpty());
    }

    @Test
    public void accessTokenIsCachedUntilShortlyBeforeExpiry() throws Exception {
        AtomicInteger n = new AtomicInteger();
        ScriptedHttp http = ScriptedHttp.of(r -> ScriptedHttp.json(200,
                "{\"access_token\":\"at-" + n.incrementAndGet() + "\",\"expires_in\":3600}"));
        MovableClock clock = new MovableClock();
        RefreshingTokenProvider p = new RefreshingTokenProvider(OAuthClientConfig.parse(CLIENT_JSON), storeWithToken(),
                http, clock, Duration.ofSeconds(5));
        assertEquals("at-1", p.accessToken());
        assertEquals("at-1", p.accessToken());
        assertTrue(http.bodyOf(0).contains("grant_type=refresh_token"));
        assertTrue(http.bodyOf(0).contains("refresh_token=refresh-1"));
        assertEquals("https://oauth2.example/token", http.requests.get(0).uri().toString());
        clock.now.set(clock.now.get().plusSeconds(3600 - 61));
        assertEquals("at-1", p.accessToken());            // still valid
        clock.now.set(clock.now.get().plusSeconds(2));
        assertEquals("at-2", p.accessToken());            // inside the 60 s early-refresh window
        p.invalidate();
        assertEquals("at-3", p.accessToken());
        assertFalse(http.requests.get(0).toString().contains("refresh-1"));
    }

    @Test
    public void refreshFailuresAreClassified() throws Exception {
        OAuthClientConfig c = OAuthClientConfig.parse(CLIENT_JSON);
        Object[][] cases = {
                {400, "{\"error\":\"invalid_grant\"}", GoogleApiException.Kind.AUTH_REVOKED},
                {401, "{\"error\":\"invalid_client\"}", GoogleApiException.Kind.NOT_CONFIGURED},
                {503, "oops", GoogleApiException.Kind.SERVER_ERROR},
                {200, "{\"token_type\":\"Bearer\"}", GoogleApiException.Kind.INVALID_RESPONSE},
        };
        for (Object[] k : cases) {
            ScriptedHttp http = ScriptedHttp.of(r -> ScriptedHttp.json((int) k[0], (String) k[1]));
            try {
                new RefreshingTokenProvider(c, storeWithToken(), http, Clock.systemUTC(), Duration.ofSeconds(1)).accessToken();
                fail("no exception for " + k[1]);
            } catch (GoogleApiException e) {
                assertEquals(k[0] + " " + k[1], k[2], e.kind());
                assertTrue(e.kind() != GoogleApiException.Kind.AUTH_REVOKED || e.getMessage().contains("google-auth"));
            }
        }
        ScriptedHttp down = new ScriptedHttp(r -> {
            throw new java.net.ConnectException("refused");
        });
        try {
            new RefreshingTokenProvider(c, storeWithToken(), down, Clock.systemUTC(), Duration.ofSeconds(1)).accessToken();
            fail();
        } catch (GoogleApiException e) {
            assertEquals(GoogleApiException.Kind.NETWORK, e.kind());
            assertTrue(e.kind().isTransient());
        }
        try {
            new RefreshingTokenProvider(c, new TokenStore(tmp.newFolder().toPath()), down, Clock.systemUTC(),
                    Duration.ofSeconds(1)).accessToken();
            fail();
        } catch (GoogleApiException e) {
            assertEquals(GoogleApiException.Kind.NOT_AUTHORIZED, e.kind());
            assertTrue(e.kind().isAuthProblem());
        }
    }

    @Test
    public void concurrentCallersTriggerOneRefresh() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ScriptedHttp http = new ScriptedHttp(r -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return ScriptedHttp.json(200, "{\"access_token\":\"shared\",\"expires_in\":3600}");
        });
        RefreshingTokenProvider p = new RefreshingTokenProvider(OAuthClientConfig.parse(CLIENT_JSON), storeWithToken(),
                http, Clock.systemUTC(), Duration.ofSeconds(5));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<java.util.concurrent.Future<String>> fs = new java.util.ArrayList<>();
        for (int i = 0; i < 32; i++) {
            fs.add(pool.submit(p::accessToken));
        }
        for (var f : fs) {
            assertEquals("shared", f.get());
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(1, calls.get());
    }

    @Test
    public void consentUrlUsesPkceAndOfflineAccess() throws Exception {
        GoogleAuthorizer a = new GoogleAuthorizer(OAuthClientConfig.parse(CLIENT_JSON), storeWithToken(),
                ScriptedHttp.of(r -> null), Clock.systemUTC());
        String url = a.authorizationUrl("http://127.0.0.1:5555", List.of(GoogleScopes.GMAIL_READONLY,
                GoogleScopes.DRIVE_READONLY), "st", "ch");
        assertTrue(url.startsWith(OAuthClientConfig.DEFAULT_AUTH_URI + "?"));
        assertEquals("offline", GoogleAuthorizer.param(url, "access_type").orElseThrow());
        assertEquals("S256", GoogleAuthorizer.param(url, "code_challenge_method").orElseThrow());
        assertEquals("http://127.0.0.1:5555", GoogleAuthorizer.param(url, "redirect_uri").orElseThrow());
        assertEquals(GoogleScopes.GMAIL_READONLY + " " + GoogleScopes.DRIVE_READONLY,
                GoogleAuthorizer.param(url, "scope").orElseThrow());
        assertFalse(url.contains("s3cret"));
        // RFC 7636 appendix B test vector
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                GoogleAuthorizer.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
    }

    @Test
    public void codeExchangeKeepsOnlyTheRefreshTokenAndGrantedScopes() throws Exception {
        ScriptedHttp http = ScriptedHttp.of(r -> ScriptedHttp.json(200, "{\"access_token\":\"a\",\"refresh_token\":\"r-9\","
                + "\"scope\":\"" + GoogleScopes.GMAIL_READONLY + "\",\"expires_in\":3599}"));
        GoogleAuthorizer a = new GoogleAuthorizer(OAuthClientConfig.parse(CLIENT_JSON), storeWithToken(), http, Clock.systemUTC());
        TokenStore.StoredToken t = a.exchange("code-1", "verifier-1", "http://127.0.0.1:1",
                List.of(GoogleScopes.GMAIL_READONLY, GoogleScopes.GMAIL_SEND));
        assertEquals("r-9", t.refreshToken());
        assertEquals(List.of(GoogleScopes.GMAIL_READONLY), t.scopes());
        assertTrue(http.bodyOf(0).contains("code_verifier=verifier-1"));
        ScriptedHttp noRefresh = ScriptedHttp.of(r -> ScriptedHttp.json(200, "{\"access_token\":\"a\"}"));
        try {
            new GoogleAuthorizer(OAuthClientConfig.parse(CLIENT_JSON), storeWithToken(), noRefresh, Clock.systemUTC())
                    .exchange("c", "v", "http://127.0.0.1:1", List.of());
            fail();
        } catch (GoogleApiException e) {
            assertEquals(GoogleApiException.Kind.INVALID_RESPONSE, e.kind());
        }
    }

    @Test
    public void scopesAreLeastPrivilege() {
        assertEquals(List.of(), GoogleScopes.forFeatures(false, false, false));
        assertEquals(List.of(GoogleScopes.GMAIL_READONLY), GoogleScopes.forFeatures(true, false, false));
        assertEquals(List.of(GoogleScopes.GMAIL_SEND, GoogleScopes.DRIVE_READONLY), GoogleScopes.forFeatures(false, true, true));
    }
}
