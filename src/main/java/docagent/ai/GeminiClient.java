package docagent.ai;

/**
 * Low-level access to a Gemini model. Implementations: {@link GeminiService} (real REST API)
 * and {@link MockGeminiClient} (scripted, offline).
 *
 * <p>Implementations must be thread-safe: one client is shared by every agent worker.
 */
public interface GeminiClient {

    /** @return whether calls can be made at all (e.g. an API key is configured) */
    boolean isAvailable();

    /** @return the model name used for calls */
    String model();

    /**
     * Sends one prompt, with the implementation's timeout and retry policy.
     *
     * @param request the prompt; not null
     * @return the model's answer
     * @throws GeminiException if the call failed after any retries; never contains secrets
     */
    GeminiResponse generate(GeminiRequest request) throws GeminiException;
}
