package docagent.google;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

/** Test transport: answers each request with a function of the request and records all requests. */
final class ScriptedHttp implements GoogleHttp {

    /** A scripted answer. */
    @FunctionalInterface
    interface Answer {
        Response answer(Request r) throws IOException;
    }

    final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
    private final Answer answer;

    ScriptedHttp(Answer answer) {
        this.answer = answer;
    }

    static ScriptedHttp of(Function<Request, Response> f) {
        return new ScriptedHttp(f::apply);
    }

    static Response json(int status, String body) {
        return new Response(status, body.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public Response send(Request request) throws IOException {
        requests.add(request);
        return answer.answer(request);
    }

    String bodyOf(int i) {
        return new String(requests.get(i).body(), StandardCharsets.UTF_8);
    }
}
