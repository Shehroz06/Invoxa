package docagent.ai;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * Seam between {@link GeminiService} and the network so retry, timeout and error handling can
 * be tested without real HTTP calls.
 */
public interface HttpTransport {

    /**
     * Result of one HTTP exchange.
     *
     * @param status     HTTP status code
     * @param body       response body (may be empty)
     * @param retryAfter value of the Retry-After header, if any
     */
    record Result(int status, String body, Optional<String> retryAfter) {
    }

    /**
     * POSTs a JSON body.
     *
     * @param uri     target; must not contain secrets
     * @param headers request headers (may contain the API key; never logged)
     * @param body    JSON body
     * @param timeout total request timeout
     * @return the response
     * @throws HttpTimeoutException if the timeout elapsed
     * @throws IOException          on network failure
     * @throws InterruptedException if interrupted while waiting
     */
    Result postJson(URI uri, Map<String, String> headers, String body, Duration timeout)
            throws IOException, InterruptedException;

    /** @return a transport backed by {@link java.net.http.HttpClient} */
    static HttpTransport jdk(Duration connectTimeout) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return (uri, headers, body, timeout) -> {
            HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                    .timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            headers.forEach(b::header);
            HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Result(r.statusCode(), r.body() == null ? "" : r.body(), r.headers().firstValue("Retry-After"));
        };
    }
}
