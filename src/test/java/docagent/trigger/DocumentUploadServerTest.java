package docagent.trigger;

import docagent.TestDocs;
import docagent.agent.Orchestrator;
import docagent.agent.PipelineSession;
import docagent.agent.PolicySet;
import docagent.agent.RunReport;
import docagent.model.Status;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests Trigger 1 ({@link DocumentUploadServer}): multipart & raw uploads, validation,
 * event/document status endpoints, duplicate handling, and concurrent HTTP uploads.
 */
public class DocumentUploadServerTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Test
    public void multipartUploadProcessesDocumentAndExposesStatusEndpoints() throws Exception {
        Path uploadDir = Files.createTempDirectory("docagent-upload-multipart");
        try (PipelineSession session = new Orchestrator().startSession(
                2, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { });
             DocumentUploadServer server = new DocumentUploadServer(
                     0, uploadDir, 1024 * 1024, session.dispatcher(), session.results(), session.audit())) {
            server.start();
            String base = "http://localhost:" + server.port();

            byte[] invoiceBytes = Files.readAllBytes(TestDocs.SOURCES.resolve("invoice_acme_1001.txt"));
            String boundary = "----DocAgentTestBoundary7357";
            byte[] body = multipartBody(boundary, "invoice_acme_1001.txt", "text/plain", invoiceBytes);

            HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/documents/upload?docId=upload-acme-1"))
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());

            assertEquals(202, resp.statusCode());
            assertTrue(resp.body().contains("\"documentId\":\"upload-acme-1\""));
            assertTrue(resp.body().contains("\"status\":\"COMPLETED\""));
            String eventId = extractJsonString(resp.body(), "eventId");

            HttpResponse<String> eventResp = HTTP.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/events/" + eventId)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, eventResp.statusCode());
            assertTrue(eventResp.body().contains("\"status\":\"COMPLETED\""));

            RunReport report = session.awaitReport();
            assertEquals(1, report.results().size());
            assertEquals(Status.APPROVED, report.results().get(0).status());

            HttpResponse<String> docResp = HTTP.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/documents/upload-acme-1")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, docResp.statusCode());
            assertTrue(docResp.body().contains("\"status\":\"APPROVED\""));
        } finally {
            deleteDir(uploadDir);
        }
    }

    @Test
    public void validatesBadRequestsSizeLimitsAndDuplicateDocumentIds() throws Exception {
        Path uploadDir = Files.createTempDirectory("docagent-upload-validation");
        try (PipelineSession session = new Orchestrator().startSession(
                2, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { });
             DocumentUploadServer server = new DocumentUploadServer(
                     0, uploadDir, 128, session.dispatcher(), session.results(), session.audit())) {
            server.start();
            String base = "http://localhost:" + server.port();

            // 405 Method Not Allowed
            HttpResponse<String> getUpload = HTTP.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/documents/upload")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(405, getUpload.statusCode());

            // 400 Unsupported extension
            HttpResponse<String> badExt = HTTP.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/documents/upload"))
                            .header("Content-Type", "application/octet-stream")
                            .header("X-Filename", "malware.exe")
                            .POST(HttpRequest.BodyPublishers.ofString("abc"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, badExt.statusCode());
            assertTrue(badExt.body().contains("INVALID_REQUEST"));

            // 400 Empty file
            HttpResponse<String> empty = HTTP.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/documents/upload"))
                            .header("Content-Type", "text/plain")
                            .header("X-Filename", "empty.txt")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[0]))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, empty.statusCode());

            // 413 Too Large (> 128 bytes)
            HttpResponse<String> tooLarge = HTTP.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/documents/upload"))
                            .header("Content-Type", "text/plain")
                            .header("X-Filename", "big.txt")
                            .POST(HttpRequest.BodyPublishers.ofString("x".repeat(300)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(413, tooLarge.statusCode());

            // 202 First upload with explicit docId, then 409 Duplicate on second upload with same docId
            HttpResponse<String> first = HTTP.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/documents/upload"))
                            .header("Content-Type", "text/plain")
                            .header("X-Filename", "../../evil/doc.txt")
                            .header("X-Document-Id", "dup-doc-1")
                            .POST(HttpRequest.BodyPublishers.ofString("Invoice No: INV-1001\nTotal: 100.00"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(202, first.statusCode());
            assertTrue(Files.exists(uploadDir.resolve("dup-doc-1.txt")));

            HttpResponse<String> duplicate = HTTP.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/documents/upload"))
                            .header("Content-Type", "text/plain")
                            .header("X-Filename", "doc.txt")
                            .header("X-Document-Id", "dup-doc-1")
                            .POST(HttpRequest.BodyPublishers.ofString("Invoice No: INV-1001\nTotal: 100.00"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(409, duplicate.statusCode());
            assertTrue(duplicate.body().contains("\"status\":\"DUPLICATE\""));

            session.awaitReport();
        } finally {
            deleteDir(uploadDir);
        }
    }

    @Test
    public void handlesConcurrentUploadsSafely() throws Exception {
        Path uploadDir = Files.createTempDirectory("docagent-upload-concurrent");
        try (PipelineSession session = new Orchestrator().startSession(
                4, 1_000_000L, 16, new PolicySet(TestDocs.realPolicies()), e -> { });
             DocumentUploadServer server = new DocumentUploadServer(
                     0, uploadDir, 1024 * 1024, 6, session.dispatcher(), session.results(), session.audit())) {
            server.start();
            String base = "http://localhost:" + server.port();
            byte[] invoiceBytes = Files.readAllBytes(TestDocs.SOURCES.resolve("invoice_acme_1001.txt"));

            int count = 10;
            ExecutorService clients = Executors.newFixedThreadPool(count);
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                final int idx = i;
                tasks.add(() -> {
                    HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/documents/upload"))
                            .header("Content-Type", "text/plain")
                            .header("X-Filename", "invoice_" + idx + ".txt")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(invoiceBytes))
                            .build();
                    return HTTP.send(req, HttpResponse.BodyHandlers.ofString()).statusCode();
                });
            }
            List<Future<Integer>> futures = clients.invokeAll(tasks);
            clients.shutdownNow();

            for (Future<Integer> f : futures) {
                assertEquals(Integer.valueOf(202), f.get());
            }

            RunReport report = session.awaitReport();
            assertEquals(count, report.results().size());
        } finally {
            deleteDir(uploadDir);
        }
    }

    private static byte[] multipartBody(String boundary, String filename, String contentType, byte[] content)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String head = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(content);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    private static String extractJsonString(String json, String key) {
        String needle = "\"" + key + "\":\"";
        int start = json.indexOf(needle) + needle.length();
        int end = json.indexOf('"', start);
        return json.substring(start, end);
    }

    private static void deleteDir(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var s = Files.list(dir)) {
            for (Path p : s.toList()) {
                Files.deleteIfExists(p);
            }
        }
        Files.deleteIfExists(dir);
    }
}
