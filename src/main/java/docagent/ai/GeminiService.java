package docagent.ai;

import docagent.config.PlatformConfig;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * {@link GeminiClient} that calls the Gemini REST API ({@code models/{model}:generateContent})
 * with the JDK's own HTTP client, so the project needs no extra JARs.
 *
 * <p><b>Failure handling:</b> each attempt has the configured timeout. Timeouts, network errors,
 * HTTP 429 and HTTP 5xx are retried up to {@code maxRetries} times with exponential backoff
 * (honouring {@code Retry-After} on 429, capped). HTTP 400/401/403/404, blocked prompts, empty
 * answers and malformed response JSON fail at once with a typed {@link GeminiException}.
 *
 * <p><b>Secrets:</b> the API key travels only in the {@code x-goog-api-key} header, never in the
 * URL, log lines, exception messages or {@code toString()}. Logs record purpose, model, status,
 * attempt and token counts only, never prompt or document text.
 *
 * <p>Thread safety: immutable after construction; the JDK HttpClient is thread-safe.
 */
public final class GeminiService implements GeminiClient {

    /** Pause between retries. Injected so tests do not actually sleep. */
    @FunctionalInterface
    public interface Sleeper {
        /** @param millis how long to wait; >= 0 */
        void sleep(long millis) throws InterruptedException;
    }

    private static final Logger LOG = Logger.getLogger(GeminiService.class.getName());
    private static final long BASE_BACKOFF_MS = 500;
    private static final long MAX_BACKOFF_MS = 30_000;

    private final PlatformConfig.GeminiSettings settings;
    private final HttpTransport transport;
    private final Sleeper sleeper;

    /** @param settings Gemini settings (API key from the environment / .env); not null */
    public GeminiService(PlatformConfig.GeminiSettings settings) {
        this(settings, HttpTransport.jdk(Duration.ofSeconds(10)), Thread::sleep);
    }

    /**
     * @param settings  Gemini settings; not null
     * @param transport HTTP transport; not null
     * @param sleeper   backoff sleeper; not null
     */
    public GeminiService(PlatformConfig.GeminiSettings settings, HttpTransport transport, Sleeper sleeper) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    @Override
    public boolean isAvailable() {
        return settings.isConfigured();
    }

    @Override
    public String model() {
        return settings.model();
    }

    @Override
    public GeminiResponse generate(GeminiRequest request) throws GeminiException {
        Objects.requireNonNull(request, "request");
        if (!isAvailable()) {
            throw new GeminiException(GeminiException.Kind.UNAVAILABLE, "GEMINI_API_KEY is not set");
        }
        URI uri = endpoint();
        Map<String, String> headers = Map.of(
                "Content-Type", "application/json; charset=utf-8",
                "x-goog-api-key", settings.apiKey().orElseThrow());
        String body = requestBody(request);

        long start = System.nanoTime();
        GeminiException last = null;
        int maxAttempts = settings.maxRetries() + 1;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            long retryAfterMs = -1;
            try {
                HttpTransport.Result r = transport.postJson(uri, headers, body, settings.timeout());
                if (r.status() == 200) {
                    GeminiResponse resp = parseResponse(r.body(), attempt, elapsed(start));
                    LOG.fine(() -> logLine(request, "ok", 200, resp.inputTokens(), resp.outputTokens()));
                    return resp;
                }
                last = httpError(r);
                retryAfterMs = parseRetryAfter(r.retryAfter());
            } catch (HttpTimeoutException e) {
                last = new GeminiException(GeminiException.Kind.TIMEOUT, 0,
                        "Gemini call timed out after " + settings.timeout().toMillis() + " ms", null);
            } catch (IOException e) {
                last = new GeminiException(GeminiException.Kind.SERVER_ERROR, 0,
                        "network error calling Gemini: " + e.getClass().getSimpleName(), null);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GeminiException(GeminiException.Kind.UNAVAILABLE, "interrupted while calling Gemini");
            }
            final GeminiException failure = last;
            final int n = attempt;
            LOG.log(Level.WARNING, () -> logLine(request, "attempt " + n + "/" + maxAttempts + " failed: "
                    + failure.kind(), failure.httpStatus(), 0, 0));
            if (!last.kind().retryable() || attempt == maxAttempts) {
                break;
            }
            long backoff = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS << (attempt - 1));
            try {
                sleeper.sleep(Math.max(backoff, Math.min(retryAfterMs, MAX_BACKOFF_MS)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GeminiException(GeminiException.Kind.UNAVAILABLE, "interrupted while backing off");
            }
        }
        throw last;
    }

    private URI endpoint() {
        String base = settings.baseUrl().replaceAll("/+$", "");
        return URI.create(base + "/v1beta/models/" + URLEncoder.encode(settings.model(), StandardCharsets.UTF_8)
                + ":generateContent");
    }

    static String requestBody(GeminiRequest req) {
        StringBuilder b = new StringBuilder(req.prompt().length() + 512).append('{');
        if (!req.systemInstruction().isBlank()) {
            b.append("\"systemInstruction\":{\"parts\":[{\"text\":").append(Json.quote(req.systemInstruction()))
                    .append("}]},");
        }
        b.append("\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":").append(Json.quote(req.prompt()))
                .append("}]}],");
        b.append("\"generationConfig\":{\"temperature\":0");
        if (req.expectJson()) {
            b.append(",\"responseMimeType\":\"application/json\"");
        }
        return b.append("}}").toString();
    }

    private GeminiResponse parseResponse(String body, int attempts, long latency) throws GeminiException {
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(body)).orElseThrow(() -> new IllegalArgumentException("not an object"));
        } catch (IllegalArgumentException e) {
            throw new GeminiException(GeminiException.Kind.INVALID_RESPONSE, 200,
                    "Gemini response is not valid JSON", null);
        }
        Optional<String> blocked = Json.asObject(root.get("promptFeedback"))
                .flatMap(pf -> Json.asString(pf.get("blockReason")));
        if (blocked.isPresent()) {
            throw new GeminiException(GeminiException.Kind.INVALID_RESPONSE, 200,
                    "Gemini blocked the prompt: " + blocked.get(), null);
        }
        List<Object> candidates = Json.asArray(root.get("candidates")).orElse(List.of());
        if (candidates.isEmpty()) {
            throw new GeminiException(GeminiException.Kind.INVALID_RESPONSE, 200, "Gemini returned no candidates", null);
        }
        Map<String, Object> first = Json.asObject(candidates.get(0)).orElse(Map.of());
        StringBuilder text = new StringBuilder();
        Json.asObject(first.get("content"))
                .flatMap(c -> Json.asArray(c.get("parts")))
                .orElse(List.of())
                .forEach(p -> Json.asObject(p).flatMap(m -> Json.asString(m.get("text"))).ifPresent(text::append));
        if (text.toString().isBlank()) {
            String reason = Json.asString(first.get("finishReason")).orElse("unknown");
            throw new GeminiException(GeminiException.Kind.INVALID_RESPONSE, 200,
                    "Gemini returned an empty answer (finishReason=" + reason + ")", null);
        }
        Map<String, Object> usage = Json.asObject(root.get("usageMetadata")).orElse(Map.of());
        long in = Json.asLong(usage.get("promptTokenCount")).orElse(0L);
        long out = Json.asLong(usage.get("candidatesTokenCount")).orElse(0L)
                + Json.asLong(usage.get("thoughtsTokenCount")).orElse(0L);
        String model = Json.asString(root.get("modelVersion")).orElse(settings.model());
        return new GeminiResponse(text.toString(), model, in, out, attempts, latency);
    }

    private static GeminiException httpError(HttpTransport.Result r) {
        int s = r.status();
        String detail = apiErrorMessage(r.body());
        if (s == 429) {
            return new GeminiException(GeminiException.Kind.RATE_LIMITED, s, "Gemini rate limit (HTTP 429)" + detail, null);
        }
        if (s == 401 || s == 403) {
            return new GeminiException(GeminiException.Kind.AUTH, s,
                    "Gemini rejected the API key (HTTP " + s + "); check GEMINI_API_KEY" + detail, null);
        }
        if (s >= 500) {
            return new GeminiException(GeminiException.Kind.SERVER_ERROR, s, "Gemini server error (HTTP " + s + ")" + detail, null);
        }
        return new GeminiException(GeminiException.Kind.BAD_REQUEST, s, "Gemini request failed (HTTP " + s + ")" + detail, null);
    }

    /** Extracts Google's error.message, truncated; it never contains the key. */
    private static String apiErrorMessage(String body) {
        try {
            return Json.asObject(Json.parse(body))
                    .flatMap(m -> Json.asObject(m.get("error")))
                    .flatMap(e -> Json.asString(e.get("message")))
                    .map(msg -> ": " + (msg.length() > 200 ? msg.substring(0, 200) + "..." : msg))
                    .orElse("");
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static long parseRetryAfter(Optional<String> header) {
        if (header.isEmpty()) {
            return -1;
        }
        try {
            return Math.round(Double.parseDouble(header.get().trim()) * 1000);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private String logLine(GeminiRequest req, String outcome, int status, long in, long out) {
        return String.format(Locale.ROOT, "gemini purpose=%s model=%s outcome=%s status=%d inTok=%d outTok=%d",
                req.purpose(), settings.model(), outcome, status, in, out);
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    @Override
    public String toString() {
        return "GeminiService[" + settings + "]";
    }
}
