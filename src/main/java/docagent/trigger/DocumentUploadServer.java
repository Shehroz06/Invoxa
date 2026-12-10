package docagent.trigger;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import docagent.adt.AuditTrail;
import docagent.adt.ResultRepository;
import docagent.event.EventDispatcher;
import docagent.event.EventProcessingRecord;
import docagent.event.EventStatus;
import docagent.event.EventStatusTracker;
import docagent.event.EventType;
import docagent.event.FilePayload;
import docagent.event.PlatformEvent;
import docagent.model.ExtractionResult;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Trigger 1: HTTP REST endpoint for uploading PDF/TXT documents and inspecting event/document status.
 *
 * <p>Endpoints:
 * <ul>
 *   <li>{@code POST /api/documents/upload} — accepts {@code multipart/form-data} ({@code file} field)
 *       or raw body with {@code X-Filename} header / {@code ?filename=...} query parameter.</li>
 *   <li>{@code GET /api/events/{eventId}} — returns event-processing status from {@link EventStatusTracker}.</li>
 *   <li>{@code GET /api/documents/{docId}} — returns processing result from {@link ResultRepository}.</li>
 *   <li>{@code GET /api/health} — returns server health status.</li>
 * </ul>
 */
public final class DocumentUploadServer implements AutoCloseable {

    private static final String SOURCE = "rest-upload";
    private static final Pattern BOUNDARY_PATTERN = Pattern.compile("boundary=(?:\"([^\"]+)\"|([^;\\s]+))", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILENAME_PATTERN = Pattern.compile("filename=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);

    private final Path uploadDir;
    private final long maxUploadBytes;
    private final EventDispatcher dispatcher;
    private final EventStatusTracker statusTracker;
    private final ResultRepository results;
    private final AuditTrail audit;
    private final HttpServer server;
    private final ExecutorService executor;

    public DocumentUploadServer(
            int port,
            Path uploadDir,
            long maxUploadBytes,
            EventDispatcher dispatcher,
            ResultRepository results,
            AuditTrail audit
    ) throws IOException {
        this(port, uploadDir, maxUploadBytes, 4, dispatcher, results, audit);
    }

    public DocumentUploadServer(
            int port,
            Path uploadDir,
            long maxUploadBytes,
            int httpThreads,
            EventDispatcher dispatcher,
            ResultRepository results,
            AuditTrail audit
    ) throws IOException {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be in 0..65535: " + port);
        }
        if (maxUploadBytes < 1) {
            throw new IllegalArgumentException("maxUploadBytes must be >= 1");
        }
        if (httpThreads < 1) {
            throw new IllegalArgumentException("httpThreads must be >= 1");
        }
        this.uploadDir = Objects.requireNonNull(uploadDir, "uploadDir");
        this.maxUploadBytes = maxUploadBytes;
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.statusTracker = dispatcher.statusTracker();
        this.results = Objects.requireNonNull(results, "results");
        this.audit = Objects.requireNonNull(audit, "audit");

        Files.createDirectories(uploadDir);
        this.server = HttpServer.create(new InetSocketAddress(port), 0);
        AtomicInteger n = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(httpThreads, r -> {
            Thread t = new Thread(r, "http-upload-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        this.server.setExecutor(executor);
        this.server.createContext("/api/documents/", this::routeDocuments);
        this.server.createContext("/api/events/", this::handleGetEvent);
        this.server.createContext("/api/health", this::handleHealth);
    }

    private void routeDocuments(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        if ("/api/documents/upload".equals(path) || "/api/documents/upload/".equals(path)) {
            handleUpload(ex);
        } else {
            handleGetDocument(ex);
        }
    }

    /**
     * Serves another path prefix on the same port and thread pool (used by the Phase 6 dashboard
     * API and the dashboard's static files).
     *
     * @param pathPrefix e.g. "/api/v1/"; not null
     * @param handler    request handler; not null
     */
    public void addContext(String pathPrefix, com.sun.net.httpserver.HttpHandler handler) {
        server.createContext(Objects.requireNonNull(pathPrefix, "pathPrefix"), Objects.requireNonNull(handler, "handler"));
    }

    /** Starts accepting HTTP requests. */
    public void start() {
        server.start();
        audit.record("-", SOURCE, "UPLOAD_SERVER_STARTED", "listening on port " + port());
    }

    /** @return the actual bound TCP port */
    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(1);
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
        audit.record("-", SOURCE, "UPLOAD_SERVER_STOPPED", "port " + port());
    }

    private void handleHealth(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "METHOD_NOT_ALLOWED", "Use GET for /api/health");
            return;
        }
        sendJson(ex, 200, "{\"status\":\"UP\",\"port\":" + port() + "}");
    }

    private void handleGetEvent(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "METHOD_NOT_ALLOWED", "Use GET for /api/events/{eventId}");
            return;
        }
        String path = ex.getRequestURI().getPath();
        String eventId = path.substring("/api/events/".length()).strip();
        if (eventId.isEmpty() || eventId.contains("/")) {
            sendError(ex, 400, "INVALID_EVENT_ID", "Provide a single eventId in the path");
            return;
        }
        Optional<EventProcessingRecord> record = statusTracker.get(eventId);
        if (record.isEmpty()) {
            sendError(ex, 404, "EVENT_NOT_FOUND", "No event found with id " + eventId);
            return;
        }
        EventProcessingRecord r = record.get();
        String json = "{"
                + "\"eventId\":" + q(r.eventId()) + ","
                + "\"type\":" + q(r.type().name()) + ","
                + "\"status\":" + q(r.status().name()) + ","
                + "\"updatedAt\":" + q(r.updatedAt().toString()) + ","
                + "\"detail\":" + q(r.detail()) + ","
                + "\"correlationId\":" + r.correlationId().map(DocumentUploadServer::q).orElse("null")
                + "}";
        sendJson(ex, 200, json);
    }

    private void handleGetDocument(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "METHOD_NOT_ALLOWED", "Use GET for /api/documents/{docId}");
            return;
        }
        String path = ex.getRequestURI().getPath();
        String docId = path.substring("/api/documents/".length()).strip();
        if (docId.isEmpty() || docId.contains("/")) {
            sendError(ex, 400, "INVALID_DOCUMENT_ID", "Provide a single docId in the path");
            return;
        }
        Optional<ExtractionResult> res = results.get(docId);
        if (res.isEmpty()) {
            sendError(ex, 404, "DOCUMENT_NOT_FOUND", "No processed result yet for " + docId);
            return;
        }
        ExtractionResult r = res.get();
        String json = "{"
                + "\"docId\":" + q(r.docId()) + ","
                + "\"docType\":" + q(r.docType()) + ","
                + "\"status\":" + q(r.status().name()) + ","
                + "\"policy\":" + q(r.policy()) + ","
                + "\"fieldsCount\":" + r.fields().size() + ","
                + "\"flagsCount\":" + r.flags().size() + ","
                + "\"escalationsCount\":" + r.escalations().size()
                + "}";
        sendJson(ex, 200, json);
    }

    private void handleUpload(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "METHOD_NOT_ALLOWED", "Use POST for /api/documents/upload");
            return;
        }
        try {
            Map<String, String> query = parseQuery(ex.getRequestURI().getRawQuery());
            Headers headers = ex.getRequestHeaders();
            String contentType = Optional.ofNullable(headers.getFirst("Content-Type")).orElse("");

            byte[] rawBody;
            try {
                rawBody = readBounded(ex.getRequestBody(), maxUploadBytes + 64 * 1024);
            } catch (PayloadTooLargeException e) {
                sendError(ex, 413, "PAYLOAD_TOO_LARGE", e.getMessage());
                return;
            }

            UploadedPayload uploaded = extractUploadedPayload(contentType, headers, query, rawBody);
            if (uploaded.bytes().length == 0) {
                sendError(ex, 400, "EMPTY_FILE", "Uploaded document must not be empty");
                return;
            }
            if (uploaded.bytes().length > maxUploadBytes) {
                sendError(ex, 413, "PAYLOAD_TOO_LARGE",
                        "File exceeds maximum allowed size of " + maxUploadBytes + " bytes");
                return;
            }

            String safeFilename = SupportedDocuments.sanitizeFilename(uploaded.filename());
            String docId = resolveDocumentId(headers, query, safeFilename);
            Path storedPath = storeSafely(docId, safeFilename, uploaded.bytes());

            String correlationId = Optional.ofNullable(headers.getFirst("X-Correlation-Id"))
                    .filter(s -> !s.isBlank())
                    .orElseGet(() -> UUID.randomUUID().toString());

            PlatformEvent event = PlatformEvent.builder(
                            EventType.DOCUMENT_UPLOADED,
                            SOURCE,
                            new FilePayload(storedPath, docId))
                    .correlationId(correlationId)
                    .build();

            EventProcessingRecord record = dispatcher.dispatch(event);
            int httpStatus = switch (record.status()) {
                case COMPLETED, PROCESSING -> 202;
                case DUPLICATE -> 409;
                case REJECTED -> 400;
                case UNROUTED, FAILED -> 500;
            };
            String json = "{"
                    + "\"eventId\":" + q(record.eventId()) + ","
                    + "\"documentId\":" + q(docId) + ","
                    + "\"status\":" + q(record.status().name()) + ","
                    + "\"correlationId\":" + q(correlationId) + ","
                    + "\"detail\":" + q(record.detail()) + ","
                    + "\"storedFile\":" + q(storedPath.getFileName().toString())
                    + "}";
            sendJson(ex, httpStatus, json);
        } catch (UnsupportedMediaException e) {
            sendError(ex, 415, "UNSUPPORTED_MEDIA_TYPE", e.getMessage());
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, "INVALID_REQUEST", e.getMessage());
        } catch (Exception e) {
            audit.record("-", SOURCE, "UPLOAD_ERROR", e.toString());
            sendError(ex, 500, "INTERNAL_ERROR", "Failed to process upload");
        }
    }

    private UploadedPayload extractUploadedPayload(
            String contentType,
            Headers headers,
            Map<String, String> query,
            byte[] body
    ) {
        String lowerCt = contentType.toLowerCase(Locale.ROOT);
        if (lowerCt.contains("multipart/form-data")) {
            Matcher bm = BOUNDARY_PATTERN.matcher(contentType);
            if (!bm.find()) {
                throw new IllegalArgumentException("multipart/form-data missing boundary");
            }
            String boundary = bm.group(1) != null ? bm.group(1) : bm.group(2);
            return parseMultipartFile(body, boundary);
        }
        if (!lowerCt.isBlank()
                && !lowerCt.contains("application/pdf")
                && !lowerCt.contains("text/plain")
                && !lowerCt.startsWith("image/png") && !lowerCt.startsWith("image/jpeg") && !lowerCt.startsWith("image/tiff")
                && !lowerCt.contains("application/octet-stream")) {
            throw new UnsupportedMediaException("Unsupported Content-Type: " + contentType);
        }
        String filename = Optional.ofNullable(headers.getFirst("X-Filename"))
                .filter(s -> !s.isBlank())
                .orElse(query.get("filename"));
        if (filename == null || filename.isBlank()) {
            throw new IllegalArgumentException("Provide filename via multipart/form-data, X-Filename header, or ?filename=");
        }
        return new UploadedPayload(filename, body);
    }

    private static UploadedPayload parseMultipartFile(byte[] body, String boundary) {
        // Use ISO-8859-1 for 1:1 byte-to-char mapping so binary PDF payloads are preserved verbatim.
        String raw = new String(body, StandardCharsets.ISO_8859_1);
        String delimiter = "--" + boundary;
        int pos = raw.indexOf(delimiter);
        while (pos >= 0) {
            int partStart = pos + delimiter.length();
            if (raw.startsWith("--", partStart)) {
                break; // closing boundary
            }
            if (raw.startsWith("\r\n", partStart)) {
                partStart += 2;
            } else if (raw.startsWith("\n", partStart)) {
                partStart += 1;
            }
            int headerEnd = raw.indexOf("\r\n\r\n", partStart);
            int sepLen = 4;
            if (headerEnd < 0) {
                headerEnd = raw.indexOf("\n\n", partStart);
                sepLen = 2;
            }
            if (headerEnd < 0) {
                break;
            }
            String partHeaders = raw.substring(partStart, headerEnd);
            int contentStart = headerEnd + sepLen;
            int nextBoundary = raw.indexOf("\r\n" + delimiter, contentStart);
            if (nextBoundary < 0) {
                nextBoundary = raw.indexOf("\n" + delimiter, contentStart);
            }
            if (nextBoundary < 0) {
                throw new IllegalArgumentException("Malformed multipart body: missing closing boundary");
            }
            Matcher fm = FILENAME_PATTERN.matcher(partHeaders);
            if (fm.find()) {
                byte[] fileBytes = Arrays.copyOfRange(body, contentStart, nextBoundary);
                return new UploadedPayload(fm.group(1), fileBytes);
            }
            pos = nextBoundary + 1;
        }
        throw new IllegalArgumentException("Multipart request does not contain a file part with filename");
    }

    private static String resolveDocumentId(Headers headers, Map<String, String> query, String safeFilename) {
        String explicit = Optional.ofNullable(headers.getFirst("X-Document-Id"))
                .filter(s -> !s.isBlank())
                .orElse(query.get("docId"));
        if (explicit != null && !explicit.isBlank()) {
            return SupportedDocuments.sanitizeDocumentId(explicit);
        }
        String shortId = UUID.randomUUID().toString().substring(0, 8);
        return SupportedDocuments.stemOf(safeFilename) + "-" + shortId;
    }

    private Path storeSafely(String docId, String safeFilename, byte[] bytes) throws IOException {
        Files.createDirectories(uploadDir);
        String ext = safeFilename.substring(safeFilename.lastIndexOf('.')).toLowerCase(Locale.ROOT);
        Path target = uploadDir.resolve(docId + ext).normalize();
        if (!target.startsWith(uploadDir.normalize())) {
            throw new IllegalArgumentException("Unsafe target path");
        }
        Path tmp = Files.createTempFile(uploadDir, ".upload-", ".tmp");
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return target;
    }

    private static byte[] readBounded(InputStream in, long hardLimit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > hardLimit) {
                throw new PayloadTooLargeException("Request body exceeds maximum size limit");
            }
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }

    private static void sendError(HttpExchange ex, int status, String code, String message) throws IOException {
        String json = "{\"error\":" + q(code) + ",\"message\":" + q(message) + "}";
        sendJson(ex, status, json);
    }

    private static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String q(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    private record UploadedPayload(String filename, byte[] bytes) {
    }

    private static final class PayloadTooLargeException extends RuntimeException {
        PayloadTooLargeException(String message) {
            super(message);
        }
    }

    private static final class UnsupportedMediaException extends RuntimeException {
        UnsupportedMediaException(String message) {
            super(message);
        }
    }
}
