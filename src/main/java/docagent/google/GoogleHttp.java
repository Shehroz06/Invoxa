package docagent.google;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * Seam between the Google clients and the network, so OAuth, Gmail and Drive behaviour can be
 * tested offline with a scripted fake.
 */
public interface GoogleHttp {

    /**
     * One HTTP request.
     *
     * @param method  GET or POST
     * @param uri     target; never contains tokens
     * @param headers request headers (may contain the bearer token; never logged)
     * @param body    request body, empty for GET
     * @param timeout total timeout
     */
    record Request(String method, URI uri, Map<String, String> headers, byte[] body, Duration timeout) {
        /** Copies the headers and body. */
        public Request {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(uri, "uri");
            headers = Map.copyOf(headers);
            body = body.clone();
            Objects.requireNonNull(timeout, "timeout");
        }

        @Override
        public byte[] body() {
            return body.clone();
        }

        @Override
        public String toString() {
            return method + " " + uri;   // headers hold the token: never printed
        }
    }

    /**
     * One HTTP response.
     *
     * @param status HTTP status
     * @param body   raw body bytes
     */
    record Response(int status, byte[] body) {
        /** Copies the body. */
        public Response {
            body = body.clone();
        }

        @Override
        public byte[] body() {
            return body.clone();
        }

        /** @return the body as UTF-8 text */
        public String text() {
            return new String(body, java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    /**
     * @param request the request; not null
     * @return the response
     * @throws java.net.http.HttpTimeoutException on timeout
     * @throws IOException                         on network failure
     * @throws InterruptedException                if interrupted
     */
    Response send(Request request) throws IOException, InterruptedException;

    /** @return a transport backed by {@link HttpClient}; redirects are not followed */
    static GoogleHttp jdk(Duration connectTimeout) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        return req -> {
            HttpRequest.Builder b = HttpRequest.newBuilder(req.uri()).timeout(req.timeout());
            if (req.method().equals("GET")) {
                b.GET();
            } else {
                b.method(req.method(), HttpRequest.BodyPublishers.ofByteArray(req.body()));
            }
            req.headers().forEach(b::header);
            HttpResponse<byte[]> r = client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
            return new Response(r.statusCode(), r.body() == null ? new byte[0] : r.body());
        };
    }
}
