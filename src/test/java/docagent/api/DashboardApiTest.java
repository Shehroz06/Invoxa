package docagent.api;

import docagent.adt.AuditTrail;
import docagent.anomaly.AnomalySeverity;
import docagent.contract.ContractExpiryMonitor;
import docagent.model.Status;
import docagent.persist.InMemoryPlatformStore;
import docagent.persist.StoreFixtures;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DashboardApiTest {

    private static final String TOKEN = "test-token-0123456789abcdef";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private HttpServer server;
    private InMemoryPlatformStore store;
    private AuditTrail audit;
    private String base;

    @Before
    public void start() throws Exception {
        store = new InMemoryPlatformStore();
        audit = new AuditTrail();
        Instant t = Instant.parse("2026-12-01T10:00:00Z");
        store.saveDocument(StoreFixtures.invoice("inv-1", "INV-1", "Acme \"Quotes\" <Ltd>", "1170", Status.NEEDS_REVIEW),
                Optional.empty(), Map.of("trigger", "EMAIL_RECEIVED"), t);
        store.saveAnomaly(StoreFixtures.anomaly("an-1", "inv-1", AnomalySeverity.CRITICAL));
        store.openReviewTask("inv-1", "inv-1.txt", List.of("possible duplicate"), t);
        ContractExpiryMonitor monitor = new ContractExpiryMonitor(store, Clock.systemUTC(), a -> { });
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(DashboardApi.PREFIX, new DashboardApi(store, audit, monitor, () -> "{\"calls\":0}",
                () -> Map.of("watchFolder", "data/watch"), Clock.systemUTC(), TOKEN));
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort() + DashboardApi.PREFIX;
    }

    @After
    public void stop() {
        server.stop(0);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(base + path)).header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    public void everyEndpointNeedsTheToken() throws Exception {
        for (String p : List.of("overview", "documents", "reviews", "anomalies", "contracts", "events", "audit",
                "notifications", "ai-usage", "status", "session")) {
            assertEquals(p, 401, get(p, null).statusCode());
            assertEquals(p, 401, get(p, "wrong-token-0123456789").statusCode());
            assertEquals(p, 200, get(p, TOKEN).statusCode());
        }
        HttpResponse<String> noToken = HTTP.send(HttpRequest.newBuilder(URI.create(base + "reviews/1/decision"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"decision\":\"APPROVE\",\"reviewer\":\"X Y\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, noToken.statusCode());
        assertTrue(store.reviewTasks(true, 10).get(0).isOpen());
    }

    @Test
    public void readsReturnEscapedJson() throws Exception {
        String docs = get("documents", TOKEN).body();
        assertTrue(docs.contains("\"docId\":\"inv-1\""));
        String detail = get("documents/inv-1", TOKEN).body();
        assertTrue(detail, detail.contains("Acme \\\"Quotes\\\" <Ltd>"));
        assertTrue(detail.contains("\"trigger\":\"EMAIL_RECEIVED\""));
        assertTrue(detail.contains("\"anomalies\":[{"));
        assertTrue(get("overview", TOKEN).body().contains("\"openReviews\":1"));
        assertTrue(get("anomalies", TOKEN).body().contains("\"severity\":\"CRITICAL\""));
        assertEquals("{\"calls\":0}", get("ai-usage", TOKEN).body());
        assertEquals(404, get("documents/missing", TOKEN).statusCode());
    }

    @Test
    public void badInputIsRejected() throws Exception {
        assertEquals(400, get("documents?limit=0", TOKEN).statusCode());
        assertEquals(400, get("events?limit=501", TOKEN).statusCode());
        assertEquals(400, get("events?limit=abc", TOKEN).statusCode());
        assertEquals(400, get("documents/bad%20id", TOKEN).statusCode());
        assertEquals(404, get("documents/..%2F..%2Fsecret", TOKEN).statusCode());
        assertEquals(404, get("nope", TOKEN).statusCode());
        assertEquals(400, post("reviews/abc/decision", "{}").statusCode());
        assertEquals(400, post("reviews/1/decision", "not json").statusCode());
        assertEquals(413, post("reviews/1/decision", "{\"comment\":\"" + "x".repeat(20_000) + "\"}").statusCode());
    }

    @Test
    public void aDecisionNeedsAReviewerAndAReasonAndIsRecordedOnce() throws Exception {
        long id = store.reviewTasks(true, 1).get(0).id();
        String path = "reviews/" + id + "/decision";
        assertEquals(400, post(path, "{\"decision\":\"PAY_NOW\",\"reviewer\":\"Shehroz\"}").statusCode());
        assertEquals(400, post(path, "{\"decision\":\"APPROVE\"}").statusCode());
        assertEquals(400, post(path, "{\"decision\":\"REJECT\",\"reviewer\":\"Shehroz\"}").statusCode());
        assertTrue("nothing decided yet", store.reviewTask(id).orElseThrow().isOpen());

        HttpResponse<String> ok = post(path, "{\"decision\":\"REJECT\",\"reviewer\":\"Shehroz\",\"comment\":\"duplicate\"}");
        assertEquals(200, ok.statusCode());
        assertTrue(ok.body().contains("\"status\":\"REJECTED\""));
        assertEquals(409, post(path, "{\"decision\":\"APPROVE\",\"reviewer\":\"Talha\"}").statusCode());
        assertEquals(404, post("reviews/99999/decision", "{\"decision\":\"APPROVE\",\"reviewer\":\"Talha\"}").statusCode());

        var human = audit.snapshot().stream().filter(e -> e.actor().equals("human:Shehroz")).toList();
        assertEquals(1, human.size());
        assertEquals("REVIEW_REJECTED", human.get(0).kind());
        assertTrue(human.get(0).detail().contains("no payment"));
    }

    @Test
    public void contractCheckCanBeTriggeredByHand() throws Exception {
        HttpResponse<String> r = post("contracts/check", "");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("\"newAlerts\":[]"));
    }

    @Test
    public void tokensMustBeLongAndAreComparedExactly() {
        try {
            new DashboardApi(store, audit, new ContractExpiryMonitor(store, Clock.systemUTC(), a -> { }),
                    () -> "{}", Map::of, Clock.systemUTC(), "short");
            throw new AssertionError("short token accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        DashboardApi api = new DashboardApi(store, audit, new ContractExpiryMonitor(store, Clock.systemUTC(), a -> { }),
                () -> "{}", Map::of, Clock.systemUTC(), TOKEN);
        assertTrue(api.authorized("Bearer " + TOKEN));
        assertTrue(api.authorized("bearer " + TOKEN));
        assertFalse(api.authorized(TOKEN));
        assertFalse(api.authorized("Bearer " + TOKEN + "x"));
        assertFalse(api.authorized(null));
    }

    @Test
    public void staticFilesNeverLeaveTheirFolder() throws Exception {
        Path root = Files.createTempDirectory("dist");
        try {
            Files.writeString(root.resolve("index.html"), "<html></html>");
            StaticFiles files = new StaticFiles(root);
            assertTrue(files.available());
            assertEquals(root.resolve("index.html").toAbsolutePath().normalize(), files.resolve("/index.html"));
            assertEquals("unknown routes fall back to the app", root.resolve("index.html").toAbsolutePath().normalize(),
                    files.resolve("/reviews"));
            assertNull(files.resolve("/../secret.txt"));
            assertNull(files.resolve("/../../Windows/win.ini"));
            assertNull(files.resolve("/api/v1/x"));
            assertNull(files.resolve("/a\0b"));
        } finally {
            Files.delete(root.resolve("index.html"));
            Files.delete(root);
        }
    }

    @Test
    public void jsonWriterEscapesAndHandlesOptionals() {
        assertEquals("{\"a\":\"x\\\"y\",\"b\":null,\"c\":[1,true],\"d\":2.5}",
                JsonOut.write(JsonOut.obj("a", "x\"y", "b", Optional.empty(), "c", List.of(1, true), "d", 2.5)));
        assertEquals("1170.50", JsonOut.write(new java.math.BigDecimal("1170.50")));
    }

    @Test
    public void theRegisterSplitsInvoicesIntoVerifiedPendingAndRejected() throws Exception {
        Instant t = Instant.parse("2026-12-02T10:00:00Z");
        store.saveDocument(StoreFixtures.invoice("inv-2", "INV-2", "Globex", "500", Status.APPROVED), Optional.empty(), Map.of(), t);
        store.saveDocument(StoreFixtures.invoice("inv-3", "INV-3", "Hooli", "-5", Status.REJECTED), Optional.empty(), Map.of(), t);
        String before = get("records?type=invoice", TOKEN).body();
        assertTrue(before, before.contains("\"docId\":\"inv-1\"") && before.contains("\"verification\":\"PENDING\""));
        assertTrue(before, before.contains("\"verification\":\"VERIFIED\",\"by\":\"policy\""));
        assertTrue(before, before.contains("\"verification\":\"REJECTED\""));
        assertTrue(before, before.contains("\"invoice_no\":\"INV-2\""));

        // a reviewer's approval moves the pending invoice to verified, credited to the reviewer
        assertEquals(200, post("reviews/1/decision", "{\"decision\":\"APPROVE\",\"reviewer\":\"Sara Khan\"}").statusCode());
        String after = get("records?type=invoice", TOKEN).body();
        assertFalse(after, after.contains("\"verification\":\"PENDING\""));
        assertTrue(after, after.contains("\"by\":\"Sara Khan\""));

        assertEquals("[]", get("records?type=contract", TOKEN).body().strip());
        assertEquals(400, get("records?type=memo", TOKEN).statusCode());
        assertEquals(401, get("records?type=invoice", null).statusCode());
    }
}