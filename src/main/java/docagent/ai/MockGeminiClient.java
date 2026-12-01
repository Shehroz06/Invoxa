package docagent.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * Offline, scripted {@link GeminiClient} for automated tests and demos without an API key.
 * A responder function maps each request to an answer text or a {@link GeminiException}.
 *
 * <p>Thread safety: the responder must be thread-safe; the request log is a
 * {@link CopyOnWriteArrayList}.
 */
public final class MockGeminiClient implements GeminiClient {

    /** Produces the mock answer for a request. */
    @FunctionalInterface
    public interface Responder {
        /**
         * @param request the request
         * @return answer text
         * @throws GeminiException to simulate a failure
         */
        String respond(GeminiRequest request) throws GeminiException;
    }

    private final Responder responder;
    private final boolean available;
    private final List<GeminiRequest> requests = new CopyOnWriteArrayList<>();

    /** @param responder produces answers; not null */
    public MockGeminiClient(Responder responder) {
        this(responder, true);
    }

    /**
     * @param responder produces answers; not null
     * @param available value of {@link #isAvailable()}
     */
    public MockGeminiClient(Responder responder, boolean available) {
        this.responder = Objects.requireNonNull(responder, "responder");
        this.available = available;
    }

    /** @return a mock that answers every request with the same text */
    public static MockGeminiClient answering(String text) {
        return new MockGeminiClient(r -> text);
    }

    /** @return a mock that answers based on the request's purpose */
    public static MockGeminiClient byPurpose(Function<String, String> answers) {
        return new MockGeminiClient(r -> answers.apply(r.purpose()));
    }

    /** @return a mock whose every call fails with the given kind */
    public static MockGeminiClient failing(GeminiException.Kind kind) {
        return new MockGeminiClient(r -> {
            throw new GeminiException(kind, "simulated " + kind);
        });
    }

    @Override
    public boolean isAvailable() {
        return available;
    }

    @Override
    public String model() {
        return "mock-gemini";
    }

    @Override
    public GeminiResponse generate(GeminiRequest request) throws GeminiException {
        requests.add(Objects.requireNonNull(request, "request"));
        if (!available) {
            throw new GeminiException(GeminiException.Kind.UNAVAILABLE, "mock disabled");
        }
        String text = responder.respond(request);
        return new GeminiResponse(text, model(), request.prompt().length() / 4, text.length() / 4, 1, 0);
    }

    /** @return a copy of every request received, in order */
    public List<GeminiRequest> requests() {
        return new ArrayList<>(requests);
    }

    /** @return number of requests received */
    public int callCount() {
        return requests.size();
    }
}
