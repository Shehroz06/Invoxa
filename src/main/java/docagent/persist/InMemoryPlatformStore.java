package docagent.persist;

import docagent.anomaly.AnomalyResult;
import docagent.anomaly.InvoiceFingerprint;
import docagent.event.EventProcessingRecord;
import docagent.model.AuditEvent;
import docagent.model.ExtractionResult;
import docagent.persist.StoreModels.ContractRecord;
import docagent.persist.StoreModels.DocumentDetail;
import docagent.persist.StoreModels.DocumentRow;
import docagent.persist.StoreModels.FieldRow;
import docagent.persist.StoreModels.NotificationRecord;
import docagent.persist.StoreModels.Overview;
import docagent.persist.StoreModels.ReviewDecision;
import docagent.persist.StoreModels.ReviewTask;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * {@link PlatformStore} kept in memory: fast and dependency-free for tests and for running without
 * a database. Data is lost when the process ends.
 *
 * <p>Thread safety: every method is {@code synchronized}; stored values are immutable records.
 */
public final class InMemoryPlatformStore implements PlatformStore {

    private record Doc(DocumentRow row, List<FieldRow> fields, List<String> notes, Map<String, String> metadata,
                       Optional<String> hash, Map<String, String> values) {
    }

    private final Map<String, Doc> docs = new LinkedHashMap<>();
    private final Map<String, AnomalyResult> anomalies = new LinkedHashMap<>();
    private final Map<Long, ReviewTask> reviews = new TreeMap<>();
    private final List<AuditEvent> audit = new ArrayList<>();
    private final Set<String> auditKeys = new HashSet<>();
    private final Map<String, EventProcessingRecord> events = new LinkedHashMap<>();
    private final List<NotificationRecord> notifications = new ArrayList<>();
    private final Map<String, ContractRecord> contracts = new HashMap<>();
    private long nextTaskId = 1;

    // Abstraction function:
    //   AF = a platform database whose documents are docs.values(), review tasks reviews.values(),
    //        anomalies anomalies.values(), audit log `audit` (oldest first), latest event states
    //        events.values(), notifications in send order, and contracts contracts.values().
    // Representation invariant:
    //   every map key equals its value's id (docId / anomalyId / task id / eventId / docId);
    //   at most one OPEN review task per docId; every task id < nextTaskId;
    //   auditKeys.size() == audit.size().
    // Safety from rep exposure:
    //   all fields are private; stored values are immutable records; readers return copies.
    // Thread safety: every public method is synchronized on this.

    private boolean checkRep() {
        docs.forEach((k, v) -> check(k.equals(v.row().docId()), "doc key"));
        anomalies.forEach((k, v) -> check(k.equals(v.anomalyId()), "anomaly key"));
        events.forEach((k, v) -> check(k.equals(v.eventId()), "event key"));
        contracts.forEach((k, v) -> check(k.equals(v.docId()), "contract key"));
        Set<String> open = new HashSet<>();
        reviews.forEach((k, v) -> {
            check(k == v.id() && k < nextTaskId, "task id");
            check(!v.isOpen() || open.add(v.docId()), "two open tasks for " + v.docId());
        });
        check(auditKeys.size() == audit.size(), "audit keys");
        return true;
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError("InMemoryPlatformStore RI violated: " + what);
        }
    }

    @Override
    public String kind() {
        return "memory";
    }

    @Override
    public synchronized void saveDocument(ExtractionResult r, Optional<String> hash, Map<String, String> metadata,
                                          Instant at) {
        Map<String, String> values = new HashMap<>();
        r.fields().values().forEach(v -> values.put(v.name(), v.value().render()));
        docs.remove(r.docId());
        docs.put(r.docId(), new Doc(Rows.row(r, at), Rows.fields(r), r.notes(), Map.copyOf(metadata), hash, values));
        assert checkRep();
    }

    @Override
    public synchronized void saveAnomaly(AnomalyResult a) {
        anomalies.put(a.anomalyId(), a);
        assert checkRep();
    }

    @Override
    public synchronized ReviewTask openReviewTask(String docId, String source, List<String> reasons, Instant at) {
        for (ReviewTask t : reviews.values()) {
            if (t.docId().equals(docId) && t.isOpen()) {
                return t;
            }
        }
        ReviewTask t = new ReviewTask(nextTaskId++, docId, source, reasons, "OPEN", at, Optional.empty(),
                Optional.empty(), Optional.empty());
        reviews.put(t.id(), t);
        assert checkRep();
        return t;
    }

    @Override
    public synchronized ReviewTask decideReview(long taskId, ReviewDecision decision, String reviewer, String comment,
                                                Instant at) {
        ReviewTask t = reviews.get(taskId);
        if (t == null) {
            throw new StoreException("review task " + taskId + " not found", false, null);
        }
        if (!t.isOpen()) {
            throw new StoreException("review task " + taskId + " was already decided (" + t.status() + ")", false, null);
        }
        ReviewTask decided = new ReviewTask(t.id(), t.docId(), t.source(), t.reasons(), decision.status(), t.createdAt(),
                Optional.of(at), Optional.of(reviewer), Optional.ofNullable(comment).filter(c -> !c.isBlank()));
        reviews.put(taskId, decided);
        assert checkRep();
        return decided;
    }

    @Override
    public synchronized void saveAudit(String sessionId, List<AuditEvent> batch) {
        for (AuditEvent e : batch) {
            if (auditKeys.add(sessionId + ":" + e.seq())) {
                audit.add(e);
            }
        }
    }

    @Override
    public synchronized void saveEvent(EventProcessingRecord e) {
        events.remove(e.eventId());
        events.put(e.eventId(), e);
        assert checkRep();
    }

    @Override
    public synchronized void saveNotification(NotificationRecord n) {
        notifications.add(n);
    }

    @Override
    public synchronized void saveContract(ContractRecord c) {
        ContractRecord old = contracts.get(c.docId());
        if (old != null && c.lastWarningDays().isEmpty() && old.lastWarningDays().isPresent()
                && old.endDate().equals(c.endDate())) {
            c = c.withWarning(old.lastWarningDays().get(), c.updatedAt());   // same term: keep what was announced
        }
        contracts.put(c.docId(), c);
        assert checkRep();
    }

    @Override
    public synchronized Optional<String> findDocumentByContentHash(String hash) {
        return docs.values().stream().filter(d -> d.hash().equals(Optional.of(hash))).map(d -> d.row().docId()).findFirst();
    }

    @Override
    public synchronized Overview overview(LocalDate today) {
        Map<String, Long> byStatus = new TreeMap<>();
        docs.values().forEach(d -> byStatus.merge(d.row().status(), 1L, Long::sum));
        Map<String, Long> bySeverity = new TreeMap<>();
        anomalies.values().forEach(a -> bySeverity.merge(a.severity().name(), 1L, Long::sum));
        long expiring = contracts.values().stream().filter(c -> c.endDate().isPresent()
                && !c.endDate().get().isBefore(today) && !c.endDate().get().isAfter(today.plusDays(30))).count();
        return new Overview(docs.size(), byStatus, reviews.values().stream().filter(ReviewTask::isOpen).count(),
                bySeverity, contracts.size(), expiring, events.size(), notifications.size(), kind());
    }

    @Override
    public synchronized List<DocumentRow> documents(int limit) {
        List<DocumentRow> rows = new ArrayList<>(docs.values().stream().map(Doc::row).toList());
        rows.sort(Comparator.comparing(DocumentRow::processedAt).reversed().thenComparing(DocumentRow::docId));
        return List.copyOf(rows.subList(0, Math.min(limit, rows.size())));
    }

    @Override
    public synchronized Optional<DocumentDetail> document(String docId) {
        return Optional.ofNullable(docs.get(docId)).map(d -> new DocumentDetail(d.row(), d.fields(), d.notes(), d.metadata()));
    }

    @Override
    public synchronized List<ReviewTask> reviewTasks(boolean openOnly, int limit) {
        List<ReviewTask> list = new ArrayList<>(reviews.values().stream().filter(t -> !openOnly || t.isOpen()).toList());
        list.sort(Comparator.comparing(ReviewTask::createdAt).reversed().thenComparing(ReviewTask::id, Comparator.reverseOrder()));
        return List.copyOf(list.subList(0, Math.min(limit, list.size())));
    }

    @Override
    public synchronized Optional<ReviewTask> reviewTask(long taskId) {
        return Optional.ofNullable(reviews.get(taskId));
    }

    @Override
    public synchronized List<AnomalyResult> anomalies(int limit) {
        List<AnomalyResult> list = new ArrayList<>(anomalies.values());
        list.sort(Comparator.comparing(AnomalyResult::severity).reversed().thenComparing(AnomalyResult::anomalyId));
        return List.copyOf(list.subList(0, Math.min(limit, list.size())));
    }

    @Override
    public synchronized List<ContractRecord> contracts() {
        List<ContractRecord> list = new ArrayList<>(contracts.values());
        list.sort(Comparator.comparing((ContractRecord c) -> c.endDate().orElse(LocalDate.MAX)).thenComparing(ContractRecord::docId));
        return List.copyOf(list);
    }

    @Override
    public synchronized List<EventProcessingRecord> events(int limit) {
        List<EventProcessingRecord> list = new ArrayList<>(events.values());
        list.sort(Comparator.comparing(EventProcessingRecord::updatedAt).reversed());
        return List.copyOf(list.subList(0, Math.min(limit, list.size())));
    }

    @Override
    public synchronized List<AuditEvent> audit(int limit, Optional<String> docId) {
        List<AuditEvent> list = new ArrayList<>(audit.stream().filter(e -> docId.isEmpty() || e.docId().equals(docId.get())).toList());
        java.util.Collections.reverse(list);                                   // later inserts first among equal times
        list.sort(Comparator.comparing(AuditEvent::time).reversed());         // stable: newest first, like the SQL store
        return List.copyOf(list.subList(0, Math.min(limit, list.size())));
    }

    @Override
    public synchronized List<NotificationRecord> notifications(int limit) {
        List<NotificationRecord> list = new ArrayList<>(notifications);
        java.util.Collections.reverse(list);
        return List.copyOf(list.subList(0, Math.min(limit, list.size())));
    }

    @Override
    public synchronized List<InvoiceFingerprint> invoiceHistory() {
        List<InvoiceFingerprint> out = new ArrayList<>();
        for (Doc d : docs.values()) {
            Rows.fingerprint(d.row().docId(), d.row().source(), d.row().docType(), d.values()).ifPresent(out::add);
        }
        return out;
    }

    @Override
    public void close() {
    }
}
