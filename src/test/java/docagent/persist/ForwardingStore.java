package docagent.persist;

import docagent.anomaly.AnomalyResult;
import docagent.anomaly.InvoiceFingerprint;
import docagent.event.EventProcessingRecord;
import docagent.model.AuditEvent;
import docagent.model.ExtractionResult;
import docagent.persist.StoreModels.ContractRecord;
import docagent.persist.StoreModels.DocumentDetail;
import docagent.persist.StoreModels.DocumentRow;
import docagent.persist.StoreModels.NotificationRecord;
import docagent.persist.StoreModels.Overview;
import docagent.persist.StoreModels.ReviewDecision;
import docagent.persist.StoreModels.ReviewTask;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Test helper: delegates every call; subclasses override what they want to fake. */
public class ForwardingStore implements PlatformStore {

    protected final PlatformStore d;

    public ForwardingStore(PlatformStore delegate) {
        this.d = delegate;
    }

    @Override public String kind() { return d.kind(); }
    @Override public void saveDocument(ExtractionResult r, Optional<String> h, Map<String, String> m, Instant at) { d.saveDocument(r, h, m, at); }
    @Override public void saveAnomaly(AnomalyResult a) { d.saveAnomaly(a); }
    @Override public ReviewTask openReviewTask(String doc, String src, List<String> r, Instant at) { return d.openReviewTask(doc, src, r, at); }
    @Override public ReviewTask decideReview(long id, ReviewDecision x, String who, String c, Instant at) { return d.decideReview(id, x, who, c, at); }
    @Override public void saveAudit(String s, List<AuditEvent> e) { d.saveAudit(s, e); }
    @Override public void saveEvent(EventProcessingRecord e) { d.saveEvent(e); }
    @Override public void saveNotification(NotificationRecord n) { d.saveNotification(n); }
    @Override public void saveContract(ContractRecord c) { d.saveContract(c); }
    @Override public Optional<String> findDocumentByContentHash(String h) { return d.findDocumentByContentHash(h); }
    @Override public Overview overview(LocalDate t) { return d.overview(t); }
    @Override public List<DocumentRow> documents(int l) { return d.documents(l); }
    @Override public Optional<DocumentDetail> document(String id) { return d.document(id); }
    @Override public List<ReviewTask> reviewTasks(boolean o, int l) { return d.reviewTasks(o, l); }
    @Override public Optional<ReviewTask> reviewTask(long id) { return d.reviewTask(id); }
    @Override public List<AnomalyResult> anomalies(int l) { return d.anomalies(l); }
    @Override public List<ContractRecord> contracts() { return d.contracts(); }
    @Override public List<EventProcessingRecord> events(int l) { return d.events(l); }
    @Override public List<AuditEvent> audit(int l, Optional<String> doc) { return d.audit(l, doc); }
    @Override public List<NotificationRecord> notifications(int l) { return d.notifications(l); }
    @Override public List<InvoiceFingerprint> invoiceHistory() { return d.invoiceHistory(); }
    @Override public void close() { d.close(); }
}
