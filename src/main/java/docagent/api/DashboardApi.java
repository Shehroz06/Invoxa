package docagent.api;

import docagent.adt.AuditTrail;
import docagent.ai.Json;
import docagent.anomaly.AnomalyResult;
import docagent.contract.ContractExpiryMonitor;
import docagent.event.EventProcessingRecord;
import docagent.model.AuditEvent;
import docagent.persist.PlatformStore;
import docagent.persist.StoreException;
import docagent.persist.StoreModels.ContractRecord;
import docagent.persist.StoreModels.DocumentDetail;
import docagent.persist.StoreModels.DocumentRow;
import docagent.persist.StoreModels.NotificationRecord;
import docagent.persist.StoreModels.Overview;
import docagent.persist.StoreModels.ReviewDecision;
import docagent.persist.StoreModels.ReviewTask;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The dashboard REST API ({@code /api/v1/...}), documented in docs/api.md.
 *
 * <p>Security: every request needs {@code Authorization: Bearer <DOCAGENT_API_TOKEN>} (compared
 * in constant time). Inputs are validated (id patterns, limit ranges, body size, JSON shape).
 * Responses never contain API keys, OAuth tokens or database credentials. The only write is a
 * human review decision, which must name the reviewer; approving records a decision and never
 * triggers a payment or any other external action.
 */
public final class DashboardApi implements HttpHandler {

    /** Path prefix handled by this API. */
    public static final String PREFIX = "/api/v1/";
    private static final Pattern DOC_ID = Pattern.compile("[A-Za-z0-9._:@-]{1,120}");
    private static final Pattern REVIEWER = Pattern.compile("[\\p{L}\\p{N} ._@'-]{2,80}");
    private static final int MAX_BODY = 16 * 1024;
    private static final int MAX_COMMENT = 2_000;

    private final PlatformStore store;
    private final AuditTrail audit;
    private final ContractExpiryMonitor contracts;
    private final Supplier<String> aiUsageJson;
    private final Supplier<Map<String, Object>> runtimeStatus;
    private final Clock clock;
    private final byte[] token;

    /**
     * @param store         data source; not null
     * @param audit         receives human decisions; not null
     * @param contracts     for the manual "check contracts now" action; not null
     * @param aiUsageJson   current Gemini usage as JSON; not null
     * @param runtimeStatus extra status (triggers, store writer counters); not null
     * @param clock         time source; not null
     * @param apiToken      the bearer token; at least 16 characters
     */
    public DashboardApi(PlatformStore store, AuditTrail audit, ContractExpiryMonitor contracts,
                        Supplier<String> aiUsageJson, Supplier<Map<String, Object>> runtimeStatus, Clock clock,
                        String apiToken) {
        this.store = Objects.requireNonNull(store, "store");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.contracts = Objects.requireNonNull(contracts, "contracts");
        this.aiUsageJson = Objects.requireNonNull(aiUsageJson, "aiUsageJson");
        this.runtimeStatus = Objects.requireNonNull(runtimeStatus, "runtimeStatus");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (apiToken == null || apiToken.strip().length() < 16) {
            throw new IllegalArgumentException("API token must be at least 16 characters");
        }
        this.token = apiToken.strip().getBytes(StandardCharsets.UTF_8);
    }

    /** Thrown for a request the client must fix. */
    static final class ApiError extends RuntimeException {
        final int status;
        final String code;

        ApiError(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        try (ex) {
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            try {
                if (!authorized(ex.getRequestHeaders().getFirst("Authorization"))) {
                    ex.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                    throw new ApiError(401, "UNAUTHORIZED", "Send Authorization: Bearer <DOCAGENT_API_TOKEN>");
                }
                Object body = route(ex.getRequestMethod().toUpperCase(Locale.ROOT),
                        ex.getRequestURI().getPath().substring(PREFIX.length()), query(ex.getRequestURI().getRawQuery()), ex);
                send(ex, 200, JsonOut.write(body));
            } catch (ApiError e) {
                send(ex, e.status, JsonOut.write(JsonOut.obj("error", e.code, "message", e.getMessage())));
            } catch (StoreException e) {
                send(ex, e.isTransient() ? 503 : 500, JsonOut.write(JsonOut.obj("error",
                        e.isTransient() ? "STORE_UNAVAILABLE" : "STORE_ERROR", "message", e.getMessage())));
            } catch (RuntimeException e) {
                send(ex, 500, JsonOut.write(JsonOut.obj("error", "INTERNAL", "message", e.getClass().getSimpleName())));
            }
        }
    }

    /** Constant-time token comparison. */
    boolean authorized(String header) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        return MessageDigest.isEqual(token, header.substring(7).strip().getBytes(StandardCharsets.UTF_8));
    }

    private Object route(String method, String path, Map<String, String> q, HttpExchange ex) throws IOException {
        String[] parts = path.isEmpty() ? new String[0] : path.split("/", -1);
        if (parts.length == 0) {
            throw new ApiError(404, "NOT_FOUND", "unknown endpoint");
        }
        String head = parts[0];
        if ("POST".equals(method)) {
            if (parts.length == 3 && "reviews".equals(head) && "decision".equals(parts[2])) {
                return decide(parseTaskId(parts[1]), readJson(ex));
            }
            if (parts.length == 2 && "contracts".equals(head) && "check".equals(parts[1])) {
                return checkContracts();
            }
            throw new ApiError(404, "NOT_FOUND", "unknown endpoint: POST /" + path);
        }
        if (!"GET".equals(method)) {
            throw new ApiError(405, "METHOD_NOT_ALLOWED", "use GET, or POST for decisions");
        }
        int limit = limit(q.get("limit"));
        boolean single = parts.length == 1 || (parts.length == 2 && parts[1].isEmpty());
        if (!single && !("documents".equals(head) && parts.length == 2)) {
            throw new ApiError(404, "NOT_FOUND", "unknown endpoint: GET /" + path);
        }
        return switch (head) {
            case "session" -> JsonOut.obj("ok", true, "store", store.kind());
            case "status" -> runtimeStatus.get();
            case "overview" -> overview(store.overview(LocalDate.now(clock)));
            case "documents" -> single ? JsonOut.list(store.documents(limit), DashboardApi::doc) : document(parts[1]);
            case "reviews" -> JsonOut.list(store.reviewTasks(!"all".equals(q.get("status")), limit), DashboardApi::task);
            case "anomalies" -> JsonOut.list(store.anomalies(limit), DashboardApi::anomaly);
            case "contracts" -> JsonOut.list(store.contracts(), this::contract);
            case "records" -> records(q.get("type"), limit);
            case "events" -> JsonOut.list(store.events(limit), DashboardApi::event);
            case "audit" -> JsonOut.list(store.audit(limit, Optional.ofNullable(q.get("docId")).map(DashboardApi::docId)),
                    DashboardApi::auditEvent);
            case "notifications" -> JsonOut.list(store.notifications(limit), DashboardApi::notification);
            case "ai-usage" -> new JsonOut.Raw(aiUsageJson.get());
            default -> throw new ApiError(404, "NOT_FOUND", "unknown endpoint: GET /" + path);
        };
    }

    // ---------------------------------------------------------------- actions

    private Object decide(long taskId, Map<String, Object> body) {
        String decisionName = Json.asString(body.get("decision")).orElse("").strip().toUpperCase(Locale.ROOT);
        ReviewDecision decision;
        try {
            decision = ReviewDecision.valueOf(decisionName);
        } catch (IllegalArgumentException e) {
            throw new ApiError(400, "BAD_DECISION", "decision must be APPROVE, REJECT or REQUEST_CLARIFICATION");
        }
        String reviewer = Json.asString(body.get("reviewer")).orElse("").strip();
        if (!REVIEWER.matcher(reviewer).matches()) {
            throw new ApiError(400, "BAD_REVIEWER", "reviewer (your name, 2-80 letters) is required");
        }
        String comment = Json.asString(body.get("comment")).orElse("").strip();
        if (comment.length() > MAX_COMMENT) {
            throw new ApiError(400, "BAD_COMMENT", "comment is longer than " + MAX_COMMENT + " characters");
        }
        if (decision != ReviewDecision.APPROVE && comment.isEmpty()) {
            throw new ApiError(400, "COMMENT_REQUIRED", "a comment is required to reject or ask for clarification");
        }
        ReviewTask before = store.reviewTask(taskId)
                .orElseThrow(() -> new ApiError(404, "NOT_FOUND", "review task " + taskId + " not found"));
        if (!before.isOpen()) {
            throw new ApiError(409, "ALREADY_DECIDED", "review task " + taskId + " was already " + before.status());
        }
        ReviewTask after;
        try {
            after = store.decideReview(taskId, decision, reviewer, comment, clock.instant());
        } catch (StoreException e) {
            if (!e.isTransient()) {
                throw new ApiError(409, "ALREADY_DECIDED", e.getMessage());   // lost a race with another reviewer
            }
            throw e;
        }
        audit.record(after.docId(), "human:" + reviewer, "REVIEW_" + decision.status(),
                "task " + taskId + (comment.isEmpty() ? "" : ": " + comment)
                        + " (decision recorded only; no payment or external action is taken)");
        return task(after);
    }

    private Object checkContracts() {
        List<ContractExpiryMonitor.Alert> alerts = contracts.checkNow();
        return JsonOut.obj("checkedAt", clock.instant().toString(), "newAlerts",
                JsonOut.list(alerts, a -> JsonOut.obj("docId", a.contract().docId(), "window", a.window(),
                        "daysLeft", a.daysLeft(), "description", a.describe())));
    }

    // ---------------------------------------------------------------- views

    private static Object overview(Overview o) {
        return JsonOut.obj("documents", o.documents(), "byStatus", o.byStatus(), "openReviews", o.openReviews(),
                "anomaliesBySeverity", o.anomaliesBySeverity(), "contracts", o.contracts(),
                "contractsExpiringIn30Days", o.contractsExpiringIn30Days(), "events", o.events(),
                "notifications", o.notifications(), "storage", o.storage());
    }

    private static Object doc(DocumentRow d) {
        return JsonOut.obj("docId", d.docId(), "source", d.source(), "docType", d.docType(), "policy", d.policy(),
                "status", d.status(), "fieldCount", d.fieldCount(), "escalations", d.escalations(), "flags", d.flags(),
                "rejection", d.rejection(), "worker", d.worker(), "costMillis", d.costMillis(),
                "processedAt", d.processedAt().toString());
    }

    /**
     * The register of invoices or contracts: each document with its key values and whether it is
     * verified (approved by the policy or by a reviewer), rejected, or still waiting for a person.
     * A reviewer's decision overrides the automatic outcome.
     */
    private Object records(String rawType, int limit) {
        String type = rawType == null ? "" : rawType.strip().toUpperCase(Locale.ROOT);
        if (!type.equals("INVOICE") && !type.equals("CONTRACT")) {
            throw new ApiError(400, "BAD_TYPE", "type must be invoice or contract");
        }
        Map<String, ReviewTask> latestReview = new HashMap<>();
        for (ReviewTask t : store.reviewTasks(false, 1000)) {
            latestReview.merge(t.docId(), t, (a, b) -> a.createdAt().isAfter(b.createdAt()) ? a : b);
        }
        List<Object> out = new java.util.ArrayList<>();
        for (DocumentRow d : store.documents(limit)) {
            if (!d.docType().equals(type)) {
                continue;
            }
            Map<String, String> values = new java.util.LinkedHashMap<>();
            store.document(d.docId()).ifPresent(detail -> detail.fields().forEach(f -> values.put(f.name(), f.value())));
            ReviewTask review = latestReview.get(d.docId());
            String verification;
            String by;
            String reason;
            if (review != null && !review.isOpen()) {
                verification = switch (review.status()) {
                    case "APPROVED" -> "VERIFIED";
                    case "REJECTED" -> "REJECTED";
                    default -> "PENDING";
                };
                by = review.reviewer().orElse("reviewer");
                reason = review.comment().filter(c -> !c.isBlank())
                        .orElse(review.status().equals("APPROVED") ? "approved by reviewer" : review.status().toLowerCase(Locale.ROOT));
            } else {
                verification = switch (d.status()) {
                    case "APPROVED" -> "VERIFIED";
                    case "REJECTED" -> "REJECTED";
                    default -> "PENDING";
                };
                by = verification.equals("PENDING") ? "" : "policy";
                reason = d.rejection().orElse(d.escalations().isEmpty() ? "" : d.escalations().get(0));
            }
            out.add(JsonOut.obj("docId", d.docId(), "source", d.source(), "status", d.status(),
                    "verification", verification, "by", by, "reason", reason, "values", values,
                    "processedAt", d.processedAt().toString()));
        }
        return out;
    }

    private Object document(String rawId) {
        DocumentDetail d = store.document(docId(rawId))
                .orElseThrow(() -> new ApiError(404, "NOT_FOUND", "document " + rawId + " not found"));
        Map<String, Object> m = new java.util.LinkedHashMap<>(JsonOut.obj("document", doc(d.document())));
        m.put("fields", JsonOut.list(d.fields(), f -> JsonOut.obj("name", f.name(), "type", f.type(), "raw", f.raw(),
                "value", f.value(), "confidence", f.confidence(), "tool", f.tool(),
                "evidence", JsonOut.obj("page", f.page(), "line", f.line(), "snippet", f.snippet()))));
        m.put("notes", d.notes());
        m.put("metadata", d.metadata());
        m.put("anomalies", JsonOut.list(store.anomalies(500).stream()
                .filter(a -> a.documentId().equals(d.document().docId())).toList(), DashboardApi::anomaly));
        m.put("audit", JsonOut.list(store.audit(200, Optional.of(d.document().docId())), DashboardApi::auditEvent));
        return m;
    }

    private static Object task(ReviewTask t) {
        return JsonOut.obj("id", t.id(), "docId", t.docId(), "source", t.source(), "reasons", t.reasons(),
                "status", t.status(), "createdAt", t.createdAt().toString(),
                "decidedAt", t.decidedAt().map(Object::toString), "reviewer", t.reviewer(), "comment", t.comment());
    }

    private static Object anomaly(AnomalyResult a) {
        return JsonOut.obj("id", a.anomalyId(), "docId", a.documentId(), "type", a.type().name(),
                "severity", a.severity().name(), "description", a.description(), "evidence", a.evidence(),
                "relatedDocs", a.relatedDocumentIds(), "detectionSource", a.detectionSource(),
                "investigationStatus", a.investigationStatus().name(), "investigationSummary", a.investigationSummary());
    }

    private Object contract(ContractRecord c) {
        Long days = c.endDate().map(e -> ChronoUnit.DAYS.between(LocalDate.now(clock), e)).orElse(null);
        return JsonOut.obj("docId", c.docId(), "contractId", c.contractId(), "source", c.source(),
                "partyA", c.partyA(), "partyB", c.partyB(), "startDate", c.startDate().map(Object::toString),
                "endDate", c.endDate().map(Object::toString), "daysLeft", days, "noticeDays", c.noticeDays(),
                "value", c.value(), "renewalClause", c.renewalClause(), "lastWarningDays", c.lastWarningDays());
    }

    private static Object event(EventProcessingRecord e) {
        return JsonOut.obj("eventId", e.eventId(), "type", e.type().name(), "status", e.status().name(),
                "detail", e.detail(), "correlationId", e.correlationId(), "updatedAt", e.updatedAt().toString());
    }

    private static Object auditEvent(AuditEvent e) {
        return JsonOut.obj("seq", e.seq(), "time", e.time().toString(), "docId", e.docId(), "actor", e.actor(),
                "kind", e.kind(), "detail", e.detail());
    }

    private static Object notification(NotificationRecord n) {
        return JsonOut.obj("docId", n.docId(), "kind", n.kind(), "priority", n.priority(), "channel", n.channel(),
                "outcome", n.outcome(), "subject", n.subject(), "at", n.at().toString());
    }

    // ---------------------------------------------------------------- input

    static String docId(String raw) {
        if (raw == null || !DOC_ID.matcher(raw).matches()) {
            throw new ApiError(400, "BAD_ID", "document id must match " + DOC_ID.pattern());
        }
        return raw;
    }

    static long parseTaskId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id < 1) {
                throw new NumberFormatException();
            }
            return id;
        } catch (NumberFormatException e) {
            throw new ApiError(400, "BAD_ID", "review task id must be a positive number");
        }
    }

    static int limit(String raw) {
        if (raw == null || raw.isBlank()) {
            return 100;
        }
        try {
            int n = Integer.parseInt(raw.strip());
            if (n < 1 || n > 500) {
                throw new NumberFormatException();
            }
            return n;
        } catch (NumberFormatException e) {
            throw new ApiError(400, "BAD_LIMIT", "limit must be 1..500");
        }
    }

    private static Map<String, Object> readJson(HttpExchange ex) throws IOException {
        String type = Objects.toString(ex.getRequestHeaders().getFirst("Content-Type"), "");
        if (!type.toLowerCase(Locale.ROOT).startsWith("application/json")) {
            throw new ApiError(415, "UNSUPPORTED_MEDIA_TYPE", "send Content-Type: application/json");
        }
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try (InputStream in = ex.getRequestBody()) {
            byte[] b = new byte[4096];
            for (int n; (n = in.read(b)) != -1; ) {
                buf.write(b, 0, n);
                if (buf.size() > MAX_BODY) {
                    throw new ApiError(413, "PAYLOAD_TOO_LARGE", "body exceeds " + MAX_BODY + " bytes");
                }
            }
        }
        try {
            return Json.asObject(Json.parse(buf.toString(StandardCharsets.UTF_8)))
                    .orElseThrow(() -> new ApiError(400, "BAD_JSON", "body must be a JSON object"));
        } catch (IllegalArgumentException e) {
            throw new ApiError(400, "BAD_JSON", "body is not valid JSON");
        }
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null || raw.isBlank()) {
            return m;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                m.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private static void send(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
