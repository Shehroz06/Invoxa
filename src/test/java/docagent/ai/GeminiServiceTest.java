package docagent.ai;

import docagent.config.PlatformConfig;
import org.junit.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests {@link GeminiService} against a scripted HTTP transport: valid answers, timeouts,
 * rate limiting with Retry-After, server errors, auth failures, malformed JSON, blocked prompts,
 * and that the API key never leaks into URLs or error messages.
 */
public class GeminiServiceTest {

    private static final String KEY = "test-secret-key-123";

    /** Transport that replays scripted steps and records what it was sent. */
    private static final class ScriptedTransport implements HttpTransport {
        final Deque<Object> steps = new ArrayDeque<>();
        final List<URI> uris = new ArrayList<>();
        final List<Map<String, String>> headers = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();

        ScriptedTransport then(Object step) {
            steps.add(step);
            return this;
        }

        @Override
        public Result postJson(URI uri, Map<String, String> h, String body, Duration timeout) throws IOException {
            uris.add(uri);
            headers.add(h);
            bodies.add(body);
            Object step = steps.poll();
            if (step instanceof IOException e) {
                throw e;
            }
            if (step instanceof Result r) {
                return r;
            }
            throw new AssertionError("no scripted step left");
        }
    }

    private static HttpTransport.Result ok(String text) {
        return new HttpTransport.Result(200, """
                {"candidates":[{"content":{"parts":[{"text":%s}]},"finishReason":"STOP"}],
                 "usageMetadata":{"promptTokenCount":120,"candidatesTokenCount":30,"thoughtsTokenCount":5},
                 "modelVersion":"gemini-2.5-flash"}""".formatted(Json.quote(text)), Optional.empty());
    }

    private static HttpTransport.Result status(int code, String body, String retryAfter) {
        return new HttpTransport.Result(code, body, Optional.ofNullable(retryAfter));
    }

    private static PlatformConfig.GeminiSettings settings(int retries) {
        return new PlatformConfig.GeminiSettings(Optional.of(KEY), "gemini-2.5-flash", Duration.ofSeconds(2), retries);
    }

    private static final GeminiRequest REQ = new GeminiRequest("extract", "sys", "Extract the total", true);

    @Test
    public void validResponseIsParsedWithTokenUsage() throws Exception {
        ScriptedTransport t = new ScriptedTransport().then(ok("{\"fields\":[]}"));
        List<Long> sleeps = new ArrayList<>();
        GeminiResponse r = new GeminiService(settings(2), t, sleeps::add).generate(REQ);

        assertEquals("{\"fields\":[]}", r.text());
        assertEquals(120, r.inputTokens());
        assertEquals(35, r.outputTokens());   // candidates + thinking tokens
        assertEquals(1, r.attempts());
        assertTrue(sleeps.isEmpty());
        // request shape: JSON mode, key only in header, never in URL
        assertTrue(t.bodies.get(0).contains("\"responseMimeType\":\"application/json\""));
        assertTrue(t.uris.get(0).toString().endsWith("/v1beta/models/gemini-2.5-flash:generateContent"));
        assertFalse(t.uris.get(0).toString().contains(KEY));
        assertEquals(KEY, t.headers.get(0).get("x-goog-api-key"));
    }

    @Test
    public void rateLimitIsRetriedHonouringRetryAfter() throws Exception {
        ScriptedTransport t = new ScriptedTransport()
                .then(status(429, "{\"error\":{\"message\":\"Resource exhausted\"}}", "3"))
                .then(ok("{}"));
        List<Long> sleeps = new ArrayList<>();
        GeminiResponse r = new GeminiService(settings(2), t, sleeps::add).generate(REQ);
        assertEquals(2, r.attempts());
        assertEquals(List.of(3000L), sleeps);
    }

    @Test
    public void timeoutsAreRetriedThenReported() {
        ScriptedTransport t = new ScriptedTransport()
                .then(new HttpTimeoutException("t1")).then(new HttpTimeoutException("t2")).then(new HttpTimeoutException("t3"));
        List<Long> sleeps = new ArrayList<>();
        try {
            new GeminiService(settings(2), t, sleeps::add).generate(REQ);
            fail("expected timeout");
        } catch (GeminiException e) {
            assertEquals(GeminiException.Kind.TIMEOUT, e.kind());
        }
        assertEquals(3, t.uris.size());
        assertEquals(List.of(500L, 1000L), sleeps);   // exponential backoff
    }

    @Test
    public void serverErrorsExhaustRetries() {
        ScriptedTransport t = new ScriptedTransport()
                .then(status(503, "", null)).then(status(500, "", null));
        try {
            new GeminiService(settings(1), t, ms -> { }).generate(REQ);
            fail("expected failure");
        } catch (GeminiException e) {
            assertEquals(GeminiException.Kind.SERVER_ERROR, e.kind());
            assertEquals(500, e.httpStatus());
        }
        assertEquals(2, t.uris.size());
    }

    @Test
    public void authFailureIsNotRetriedAndDoesNotLeakKey() {
        ScriptedTransport t = new ScriptedTransport()
                .then(status(403, "{\"error\":{\"message\":\"API key not valid\"}}", null));
        try {
            new GeminiService(settings(3), t, ms -> { }).generate(REQ);
            fail("expected auth failure");
        } catch (GeminiException e) {
            assertEquals(GeminiException.Kind.AUTH, e.kind());
            assertFalse(e.getMessage().contains(KEY));
            assertTrue(e.getMessage().contains("API key not valid"));
        }
        assertEquals(1, t.uris.size());
    }

    @Test
    public void networkFailureIsRetried() throws Exception {
        ScriptedTransport t = new ScriptedTransport().then(new IOException("connection reset")).then(ok("{}"));
        assertEquals(2, new GeminiService(settings(1), t, ms -> { }).generate(REQ).attempts());
    }

    @Test
    public void malformedEnvelopeIsInvalidResponse() {
        ScriptedTransport t = new ScriptedTransport().then(status(200, "<html>oops</html>", null));
        try {
            new GeminiService(settings(2), t, ms -> { }).generate(REQ);
            fail("expected invalid response");
        } catch (GeminiException e) {
            assertEquals(GeminiException.Kind.INVALID_RESPONSE, e.kind());
        }
        assertEquals(1, t.uris.size());   // not retried
    }

    @Test
    public void blockedPromptAndEmptyAnswerAreInvalidResponses() {
        ScriptedTransport t = new ScriptedTransport()
                .then(status(200, "{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}", null))
                .then(status(200, "{\"candidates\":[{\"content\":{\"parts\":[]},\"finishReason\":\"MAX_TOKENS\"}]}", null));
        GeminiService s = new GeminiService(settings(0), t, ms -> { });
        for (String expected : List.of("SAFETY", "MAX_TOKENS")) {
            try {
                s.generate(REQ);
                fail("expected invalid response");
            } catch (GeminiException e) {
                assertEquals(GeminiException.Kind.INVALID_RESPONSE, e.kind());
                assertTrue(e.getMessage().contains(expected));
            }
        }
    }

    @Test
    public void missingKeyIsUnavailableWithoutAnyHttpCall() {
        ScriptedTransport t = new ScriptedTransport();
        GeminiService s = new GeminiService(new PlatformConfig.GeminiSettings(
                Optional.empty(), "gemini-2.5-flash", Duration.ofSeconds(1), 1), t, ms -> { });
        assertFalse(s.isAvailable());
        try {
            s.generate(REQ);
            fail("expected unavailable");
        } catch (GeminiException e) {
            assertEquals(GeminiException.Kind.UNAVAILABLE, e.kind());
        }
        assertTrue(t.uris.isEmpty());
        assertFalse(s.toString().contains(KEY));
    }

    @Test
    public void requestBodyEscapesDocumentText() {
        String body = GeminiService.requestBody(new GeminiRequest("x", "", "line \"one\"\nline\ttwo", false));
        Object parsed = Json.parse(body);   // must be valid JSON
        assertTrue(parsed instanceof Map);
        assertFalse(body.contains("responseMimeType"));
        assertFalse(body.contains("systemInstruction"));
    }
}
