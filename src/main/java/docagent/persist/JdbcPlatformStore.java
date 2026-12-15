package docagent.persist;

import docagent.anomaly.AnomalyResult;
import docagent.anomaly.AnomalySeverity;
import docagent.anomaly.AnomalyType;
import docagent.anomaly.InvestigationStatus;
import docagent.anomaly.InvoiceFingerprint;
import docagent.event.EventProcessingRecord;
import docagent.event.EventStatus;
import docagent.event.EventType;
import docagent.model.AuditEvent;
import docagent.model.ExtractionResult;
import docagent.model.FieldValue;
import docagent.persist.StoreModels.ContractRecord;
import docagent.persist.StoreModels.DocumentDetail;
import docagent.persist.StoreModels.DocumentRow;
import docagent.persist.StoreModels.FieldRow;
import docagent.persist.StoreModels.NotificationRecord;
import docagent.persist.StoreModels.Overview;
import docagent.persist.StoreModels.ReviewDecision;
import docagent.persist.StoreModels.ReviewTask;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * {@link PlatformStore} on PostgreSQL via plain JDBC with prepared statements (no string-built SQL
 * with user data). Multi-table writes run in one transaction. Connection problems surface as
 * transient {@link StoreException}s; the async {@link PersistenceWriter} retries them.
 *
 * <p>Thread safety: no shared mutable state; each call uses its own connection.
 */
public final class JdbcPlatformStore implements PlatformStore {

    /** SQL work on one connection. */
    @FunctionalInterface
    private interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    private final Database db;

    /** @param db database; not null */
    public JdbcPlatformStore(Database db) {
        this.db = Objects.requireNonNull(db, "db");
    }

    @Override
    public String kind() {
        return "postgresql";
    }

    private <T> T read(String what, Work<T> w) {
        try (Connection c = db.connect()) {
            return w.run(c);
        } catch (SQLException e) {
            throw new StoreException(what + " failed: " + Database.firstLine(e.getMessage()),
                    Database.isConnectionProblem(e), e);
        }
    }

    private <T> T tx(String what, Work<T> w) {
        try (Connection c = db.connect()) {
            c.setAutoCommit(false);
            try {
                T out = w.run(c);
                c.commit();
                return out;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new StoreException(what + " failed: " + Database.firstLine(e.getMessage()),
                    Database.isConnectionProblem(e), e);
        }
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static Optional<String> opt(ResultSet r, String col) throws SQLException {
        return Optional.ofNullable(r.getString(col));
    }

    // ------------------------------------------------------------------ writes

    @Override
    public void saveDocument(ExtractionResult r, Optional<String> hash, Map<String, String> metadata, Instant at) {
        tx("save document " + r.docId(), c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO documents (doc_id, source, content_hash) VALUES (?, ?, ?) "
                            + "ON CONFLICT (doc_id) DO UPDATE SET source = EXCLUDED.source, "
                            + "content_hash = COALESCE(EXCLUDED.content_hash, documents.content_hash)")) {
                p.setString(1, r.docId());
                p.setString(2, r.source());
                p.setString(3, hash.orElse(null));
                p.executeUpdate();
            }
            for (String table : List.of("extracted_fields", "document_metadata", "processing_results")) {
                try (PreparedStatement p = c.prepareStatement("DELETE FROM " + table + " WHERE doc_id = ?")) {
                    p.setString(1, r.docId());
                    p.executeUpdate();
                }
            }
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO processing_results (doc_id, doc_type, policy, status, rejection, escalations, flags, "
                            + "notes, worker, cost_millis, elapsed_millis, processed_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)")) {
                p.setString(1, r.docId());
                p.setString(2, r.docType());
                p.setString(3, r.policy());
                p.setString(4, r.status().name());
                p.setString(5, r.rejection().orElse(null));
                p.setString(6, Rows.jsonList(r.escalations()));
                p.setString(7, Rows.jsonList(r.flags()));
                p.setString(8, Rows.jsonList(r.notes()));
                p.setString(9, r.worker());
                p.setLong(10, r.costMillis());
                p.setLong(11, r.elapsedMillis());
                p.setTimestamp(12, ts(at));
                p.executeUpdate();
            }
            try (PreparedStatement f = c.prepareStatement(
                    "INSERT INTO extracted_fields (doc_id, name, field_type, raw_text, value_text, confidence, tool) "
                            + "VALUES (?,?,?,?,?,?,?) RETURNING field_id");
                 PreparedStatement e = c.prepareStatement(
                         "INSERT INTO evidence (field_id, page, line, snippet) VALUES (?,?,?,?)")) {
                for (FieldValue v : r.fields().values()) {
                    f.setString(1, r.docId());
                    f.setString(2, v.name());
                    f.setString(3, v.type().name());
                    f.setString(4, v.raw());
                    f.setString(5, v.value().render());
                    f.setBigDecimal(6, BigDecimal.valueOf(v.confidence()).setScale(4, java.math.RoundingMode.HALF_UP));
                    f.setString(7, v.tool());
                    long id;
                    try (ResultSet k = f.executeQuery()) {
                        k.next();
                        id = k.getLong(1);
                    }
                    e.setLong(1, id);
                    e.setInt(2, v.evidence().page());
                    e.setInt(3, v.evidence().line());
                    e.setString(4, v.evidence().snippet());
                    e.executeUpdate();
                }
            }
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO document_metadata (doc_id, meta_key, value) VALUES (?,?,?)")) {
                for (Map.Entry<String, String> m : new TreeMap<>(metadata).entrySet()) {
                    p.setString(1, r.docId());
                    p.setString(2, m.getKey());
                    p.setString(3, m.getValue());
                    p.addBatch();
                }
                p.executeBatch();
            }
            return null;
        });
    }

    @Override
    public void saveAnomaly(AnomalyResult a) {
        tx("save anomaly " + a.anomalyId(), c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO anomalies (anomaly_id, doc_id, anomaly_type, severity, description, evidence, related_docs, "
                            + "detection_source, investigation_status, investigation_summary) VALUES (?,?,?,?,?,?,?,?,?,?) "
                            + "ON CONFLICT (anomaly_id) DO UPDATE SET investigation_status = EXCLUDED.investigation_status, "
                            + "investigation_summary = EXCLUDED.investigation_summary, description = EXCLUDED.description, "
                            + "evidence = EXCLUDED.evidence, related_docs = EXCLUDED.related_docs, severity = EXCLUDED.severity")) {
                p.setString(1, a.anomalyId());
                p.setString(2, a.documentId());
                p.setString(3, a.type().name());
                p.setString(4, a.severity().name());
                p.setString(5, a.description());
                p.setString(6, Rows.jsonList(a.evidence()));
                p.setString(7, Rows.jsonList(a.relatedDocumentIds()));
                p.setString(8, a.detectionSource());
                p.setString(9, a.investigationStatus().name());
                p.setString(10, a.investigationSummary().orElse(null));
                p.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public ReviewTask openReviewTask(String docId, String source, List<String> reasons, Instant at) {
        return tx("open review task " + docId, c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO review_tasks (doc_id, source, reasons, status, created_at) VALUES (?,?,?,'OPEN',?) "
                            + "ON CONFLICT (doc_id) WHERE status = 'OPEN' DO NOTHING")) {
                p.setString(1, docId);
                p.setString(2, source);
                p.setString(3, Rows.jsonList(reasons));
                p.setTimestamp(4, ts(at));
                p.executeUpdate();
            }
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT * FROM review_tasks WHERE doc_id = ? AND status = 'OPEN'")) {
                p.setString(1, docId);
                try (ResultSet r = p.executeQuery()) {
                    r.next();
                    return task(r);
                }
            }
        });
    }

    @Override
    public ReviewTask decideReview(long taskId, ReviewDecision decision, String reviewer, String comment, Instant at) {
        return tx("decide review task " + taskId, c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "UPDATE review_tasks SET status = ?, decided_at = ?, reviewer = ?, comment = ? "
                            + "WHERE task_id = ? AND status = 'OPEN'")) {
                p.setString(1, decision.status());
                p.setTimestamp(2, ts(at));
                p.setString(3, reviewer);
                p.setString(4, comment == null || comment.isBlank() ? null : comment);
                p.setLong(5, taskId);
                if (p.executeUpdate() == 0) {
                    Optional<ReviewTask> existing = findTask(c, taskId);
                    throw new StoreException(existing.isEmpty() ? "review task " + taskId + " not found"
                            : "review task " + taskId + " was already decided (" + existing.get().status() + ")", false, null);
                }
            }
            return findTask(c, taskId).orElseThrow();
        });
    }

    private static Optional<ReviewTask> findTask(Connection c, long id) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT * FROM review_tasks WHERE task_id = ?")) {
            p.setLong(1, id);
            try (ResultSet r = p.executeQuery()) {
                return r.next() ? Optional.of(task(r)) : Optional.empty();
            }
        }
    }

    private static ReviewTask task(ResultSet r) throws SQLException {
        Timestamp decided = r.getTimestamp("decided_at");
        return new ReviewTask(r.getLong("task_id"), r.getString("doc_id"), r.getString("source"),
                Rows.parseList(r.getString("reasons")), r.getString("status"), r.getTimestamp("created_at").toInstant(),
                Optional.ofNullable(decided).map(Timestamp::toInstant), opt(r, "reviewer"), opt(r, "comment"));
    }

    @Override
    public void saveAudit(String sessionId, List<AuditEvent> events) {
        if (events.isEmpty()) {
            return;
        }
        tx("save audit", c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO audit_records (session_id, seq, at, doc_id, actor, kind, detail) VALUES (?,?,?,?,?,?,?) "
                            + "ON CONFLICT (session_id, seq) DO NOTHING")) {
                for (AuditEvent e : events) {
                    p.setString(1, sessionId);
                    p.setLong(2, e.seq());
                    p.setTimestamp(3, ts(e.time()));
                    p.setString(4, e.docId());
                    p.setString(5, e.actor());
                    p.setString(6, e.kind());
                    p.setString(7, e.detail());
                    p.addBatch();
                }
                p.executeBatch();
            }
            return null;
        });
    }

    @Override
    public void saveEvent(EventProcessingRecord e) {
        tx("save event", c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO events (event_id, event_type, status, detail, correlation_id, updated_at) VALUES (?,?,?,?,?,?) "
                            + "ON CONFLICT (event_id) DO UPDATE SET status = EXCLUDED.status, detail = EXCLUDED.detail, "
                            + "updated_at = EXCLUDED.updated_at")) {
                p.setString(1, e.eventId());
                p.setString(2, e.type().name());
                p.setString(3, e.status().name());
                p.setString(4, e.detail());
                p.setString(5, e.correlationId().orElse(null));
                p.setTimestamp(6, ts(e.updatedAt()));
                p.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public void saveNotification(NotificationRecord n) {
        tx("save notification", c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO notification_history (doc_id, kind, priority, channel, outcome, subject, dedup_key, at) "
                            + "VALUES (?,?,?,?,?,?,?,?)")) {
                p.setString(1, n.docId());
                p.setString(2, n.kind());
                p.setString(3, n.priority());
                p.setString(4, n.channel());
                p.setString(5, n.outcome());
                p.setString(6, n.subject());
                p.setString(7, n.dedupKey());
                p.setTimestamp(8, ts(n.at()));
                p.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public void saveContract(ContractRecord k) {
        tx("save contract " + k.docId(), c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO contract_records (doc_id, contract_id, source, party_a, party_b, start_date, end_date, "
                            + "notice_days, contract_value, renewal_clause, last_warning_days, updated_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (doc_id) DO UPDATE SET "
                            + "contract_id = EXCLUDED.contract_id, source = EXCLUDED.source, party_a = EXCLUDED.party_a, "
                            + "party_b = EXCLUDED.party_b, start_date = EXCLUDED.start_date, end_date = EXCLUDED.end_date, "
                            + "notice_days = EXCLUDED.notice_days, contract_value = EXCLUDED.contract_value, "
                            + "renewal_clause = EXCLUDED.renewal_clause, last_warning_days = CASE "
                            + "WHEN contract_records.end_date IS NOT DISTINCT FROM EXCLUDED.end_date "
                            + "THEN COALESCE(EXCLUDED.last_warning_days, contract_records.last_warning_days) "
                            + "ELSE EXCLUDED.last_warning_days END, "
                            + "updated_at = EXCLUDED.updated_at")) {
                p.setString(1, k.docId());
                p.setString(2, k.contractId().orElse(null));
                p.setString(3, k.source());
                p.setString(4, k.partyA().orElse(null));
                p.setString(5, k.partyB().orElse(null));
                p.setDate(6, k.startDate().map(Date::valueOf).orElse(null));
                p.setDate(7, k.endDate().map(Date::valueOf).orElse(null));
                if (k.noticeDays().isPresent()) {
                    p.setInt(8, k.noticeDays().get());
                } else {
                    p.setNull(8, Types.INTEGER);
                }
                p.setBigDecimal(9, k.value().orElse(null));
                p.setString(10, k.renewalClause().orElse(null));
                if (k.lastWarningDays().isPresent()) {
                    p.setInt(11, k.lastWarningDays().get());
                } else {
                    p.setNull(11, Types.INTEGER);
                }
                p.setTimestamp(12, ts(k.updatedAt()));
                p.executeUpdate();
            }
            return null;
        });
    }

    // ------------------------------------------------------------------ reads

    @Override
    public Optional<String> findDocumentByContentHash(String hash) {
        return read("find document by hash", c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT d.doc_id FROM documents d JOIN processing_results r ON r.doc_id = d.doc_id "
                            + "WHERE d.content_hash = ? ORDER BY r.processed_at LIMIT 1")) {
                p.setString(1, hash);
                try (ResultSet r = p.executeQuery()) {
                    return r.next() ? Optional.of(r.getString(1)) : Optional.<String>empty();
                }
            }
        });
    }

    private static long count(Connection c, String sql) throws SQLException {
        try (PreparedStatement p = c.prepareStatement(sql); ResultSet r = p.executeQuery()) {
            r.next();
            return r.getLong(1);
        }
    }

    private static Map<String, Long> grouped(Connection c, String sql) throws SQLException {
        Map<String, Long> m = new TreeMap<>();
        try (PreparedStatement p = c.prepareStatement(sql); ResultSet r = p.executeQuery()) {
            while (r.next()) {
                m.put(r.getString(1), r.getLong(2));
            }
        }
        return m;
    }

    @Override
    public Overview overview(LocalDate today) {
        return read("overview", c -> {
            long expiring;
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT count(*) FROM contract_records WHERE end_date BETWEEN ? AND ?")) {
                p.setDate(1, Date.valueOf(today));
                p.setDate(2, Date.valueOf(today.plusDays(30)));
                try (ResultSet r = p.executeQuery()) {
                    r.next();
                    expiring = r.getLong(1);
                }
            }
            return new Overview(count(c, "SELECT count(*) FROM processing_results"),
                    grouped(c, "SELECT status, count(*) FROM processing_results GROUP BY status"),
                    count(c, "SELECT count(*) FROM review_tasks WHERE status = 'OPEN'"),
                    grouped(c, "SELECT severity, count(*) FROM anomalies GROUP BY severity"),
                    count(c, "SELECT count(*) FROM contract_records"), expiring,
                    count(c, "SELECT count(*) FROM events"), count(c, "SELECT count(*) FROM notification_history"), kind());
        });
    }

    private static final String DOC_SELECT = "SELECT d.doc_id, d.source, r.doc_type, r.policy, r.status, r.rejection, "
            + "r.escalations, r.flags, r.notes, r.worker, r.cost_millis, r.processed_at, "
            + "(SELECT count(*) FROM extracted_fields f WHERE f.doc_id = d.doc_id) AS field_count "
            + "FROM documents d JOIN processing_results r ON r.doc_id = d.doc_id ";

    private static DocumentRow docRow(ResultSet r) throws SQLException {
        return new DocumentRow(r.getString("doc_id"), r.getString("source"), r.getString("doc_type"),
                r.getString("policy"), r.getString("status"), r.getInt("field_count"),
                Rows.parseList(r.getString("escalations")), Rows.parseList(r.getString("flags")), opt(r, "rejection"),
                r.getString("worker"), r.getLong("cost_millis"), r.getTimestamp("processed_at").toInstant());
    }

    @Override
    public List<DocumentRow> documents(int limit) {
        return read("list documents", c -> {
            try (PreparedStatement p = c.prepareStatement(DOC_SELECT + "ORDER BY r.processed_at DESC, d.doc_id LIMIT ?")) {
                p.setInt(1, limit);
                List<DocumentRow> out = new ArrayList<>();
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        out.add(docRow(r));
                    }
                }
                return out;
            }
        });
    }

    @Override
    public Optional<DocumentDetail> document(String docId) {
        return read("read document", c -> {
            DocumentRow row;
            List<String> notes;
            try (PreparedStatement p = c.prepareStatement(DOC_SELECT + "WHERE d.doc_id = ?")) {
                p.setString(1, docId);
                try (ResultSet r = p.executeQuery()) {
                    if (!r.next()) {
                        return Optional.<DocumentDetail>empty();
                    }
                    row = docRow(r);
                    notes = Rows.parseList(r.getString("notes"));
                }
            }
            List<FieldRow> fields = new ArrayList<>();
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT f.*, e.page, e.line, e.snippet FROM extracted_fields f LEFT JOIN evidence e ON e.field_id = f.field_id "
                            + "WHERE f.doc_id = ? ORDER BY f.field_id")) {
                p.setString(1, docId);
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        fields.add(new FieldRow(r.getString("name"), r.getString("field_type"), r.getString("raw_text"),
                                r.getString("value_text"), r.getBigDecimal("confidence").doubleValue(), r.getString("tool"),
                                r.getInt("page"), r.getInt("line"), Objects.toString(r.getString("snippet"), "")));
                    }
                }
            }
            Map<String, String> meta = new LinkedHashMap<>();
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT meta_key, value FROM document_metadata WHERE doc_id = ? ORDER BY meta_key")) {
                p.setString(1, docId);
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        meta.put(r.getString(1), r.getString(2));
                    }
                }
            }
            return Optional.of(new DocumentDetail(row, fields, notes, meta));
        });
    }

    @Override
    public List<ReviewTask> reviewTasks(boolean openOnly, int limit) {
        return read("list review tasks", c -> {
            try (PreparedStatement p = c.prepareStatement("SELECT * FROM review_tasks "
                    + (openOnly ? "WHERE status = 'OPEN' " : "") + "ORDER BY created_at DESC, task_id DESC LIMIT ?")) {
                p.setInt(1, limit);
                List<ReviewTask> out = new ArrayList<>();
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        out.add(task(r));
                    }
                }
                return out;
            }
        });
    }

    @Override
    public Optional<ReviewTask> reviewTask(long taskId) {
        return read("read review task", c -> findTask(c, taskId));
    }

    @Override
    public List<AnomalyResult> anomalies(int limit) {
        return read("list anomalies", c -> {
            try (PreparedStatement p = c.prepareStatement("SELECT * FROM anomalies ORDER BY CASE severity "
                    + "WHEN 'CRITICAL' THEN 0 WHEN 'HIGH' THEN 1 WHEN 'MEDIUM' THEN 2 ELSE 3 END, anomaly_id LIMIT ?")) {
                p.setInt(1, limit);
                List<AnomalyResult> out = new ArrayList<>();
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        out.add(new AnomalyResult(r.getString("anomaly_id"), r.getString("doc_id"),
                                AnomalyType.valueOf(r.getString("anomaly_type")),
                                AnomalySeverity.valueOf(r.getString("severity")), r.getString("description"),
                                Rows.parseList(r.getString("evidence")), Rows.parseList(r.getString("related_docs")),
                                r.getString("detection_source"), InvestigationStatus.valueOf(r.getString("investigation_status")),
                                opt(r, "investigation_summary")));
                    }
                }
                return out;
            }
        });
    }

    @Override
    public List<ContractRecord> contracts() {
        return read("list contracts", c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT * FROM contract_records ORDER BY end_date NULLS LAST, doc_id");
                 ResultSet r = p.executeQuery()) {
                List<ContractRecord> out = new ArrayList<>();
                while (r.next()) {
                    Date start = r.getDate("start_date");
                    Date end = r.getDate("end_date");
                    int notice = r.getInt("notice_days");
                    boolean noticeNull = r.wasNull();
                    int warn = r.getInt("last_warning_days");
                    boolean warnNull = r.wasNull();
                    out.add(new ContractRecord(r.getString("doc_id"), opt(r, "contract_id"), r.getString("source"),
                            opt(r, "party_a"), opt(r, "party_b"), Optional.ofNullable(start).map(Date::toLocalDate),
                            Optional.ofNullable(end).map(Date::toLocalDate), noticeNull ? Optional.empty() : Optional.of(notice),
                            Optional.ofNullable(r.getBigDecimal("contract_value")), opt(r, "renewal_clause"),
                            warnNull ? Optional.empty() : Optional.of(warn), r.getTimestamp("updated_at").toInstant()));
                }
                return out;
            }
        });
    }

    @Override
    public List<EventProcessingRecord> events(int limit) {
        return read("list events", c -> {
            try (PreparedStatement p = c.prepareStatement("SELECT * FROM events ORDER BY updated_at DESC LIMIT ?")) {
                p.setInt(1, limit);
                List<EventProcessingRecord> out = new ArrayList<>();
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        out.add(new EventProcessingRecord(r.getString("event_id"), EventType.valueOf(r.getString("event_type")),
                                EventStatus.valueOf(r.getString("status")), r.getTimestamp("updated_at").toInstant(),
                                r.getString("detail"), opt(r, "correlation_id")));
                    }
                }
                return out;
            }
        });
    }

    @Override
    public List<AuditEvent> audit(int limit, Optional<String> docId) {
        return read("list audit", c -> {
            try (PreparedStatement p = c.prepareStatement("SELECT * FROM audit_records "
                    + (docId.isPresent() ? "WHERE doc_id = ? " : "") + "ORDER BY at DESC, record_id DESC LIMIT ?")) {
                int i = 1;
                if (docId.isPresent()) {
                    p.setString(i++, docId.get());
                }
                p.setInt(i, limit);
                List<AuditEvent> out = new ArrayList<>();
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        out.add(new AuditEvent(r.getLong("seq"), r.getTimestamp("at").toInstant(), r.getString("doc_id"),
                                r.getString("actor"), r.getString("kind"), r.getString("detail")));
                    }
                }
                return out;
            }
        });
    }

    @Override
    public List<NotificationRecord> notifications(int limit) {
        return read("list notifications", c -> {
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT * FROM notification_history ORDER BY at DESC, notification_id DESC LIMIT ?")) {
                p.setInt(1, limit);
                List<NotificationRecord> out = new ArrayList<>();
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        out.add(new NotificationRecord(r.getString("doc_id"), r.getString("kind"), r.getString("priority"),
                                r.getString("channel"), r.getString("outcome"), r.getString("subject"),
                                r.getString("dedup_key"), r.getTimestamp("at").toInstant()));
                    }
                }
                return out;
            }
        });
    }

    @Override
    public List<InvoiceFingerprint> invoiceHistory() {
        return read("load invoice history", c -> {
            Map<String, String[]> docs = new LinkedHashMap<>();
            Map<String, Map<String, String>> values = new HashMap<>();
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT d.doc_id, d.source, f.name, f.value_text FROM documents d "
                            + "JOIN processing_results r ON r.doc_id = d.doc_id "
                            + "LEFT JOIN extracted_fields f ON f.doc_id = d.doc_id "
                            + "WHERE r.doc_type = 'INVOICE' ORDER BY r.processed_at, d.doc_id");
                 ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    String id = r.getString(1);
                    docs.putIfAbsent(id, new String[]{r.getString(2)});
                    if (r.getString(3) != null) {
                        values.computeIfAbsent(id, k -> new HashMap<>()).put(r.getString(3), r.getString(4));
                    }
                }
            }
            List<InvoiceFingerprint> out = new ArrayList<>();
            docs.forEach((id, src) -> Rows.fingerprint(id, src[0], "INVOICE", values.getOrDefault(id, Map.of()))
                    .ifPresent(out::add));
            return out;
        });
    }

    @Override
    public void close() {
    }
}
