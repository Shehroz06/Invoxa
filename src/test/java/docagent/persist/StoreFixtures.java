package docagent.persist;

import docagent.anomaly.AnomalyResult;
import docagent.anomaly.AnomalySeverity;
import docagent.anomaly.AnomalyType;
import docagent.anomaly.InvestigationStatus;
import docagent.model.Evidence;
import docagent.model.ExtractionResult;
import docagent.model.FieldType;
import docagent.model.FieldValue;
import docagent.model.Status;
import docagent.model.Value;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Builders for store tests. */
public final class StoreFixtures {

    private StoreFixtures() {
    }

    public static FieldValue field(String name, FieldType type, Value v, int line) {
        return new FieldValue(name, type, v.render(), v, 0.9, new Evidence(1, line, name + ": " + v.render()), "regex");
    }

    /** An invoice result with invoice_no, vendor, total and invoice_date. */
    public static ExtractionResult invoice(String docId, String number, String vendor, String total, Status status) {
        Map<String, FieldValue> f = new LinkedHashMap<>();
        f.put("invoice_no", field("invoice_no", FieldType.ID, Value.text(number), 2));
        f.put("vendor", field("vendor", FieldType.TEXT, Value.text(vendor), 3));
        f.put("total", field("total", FieldType.MONEY, Value.number(new BigDecimal(total)), 9));
        f.put("invoice_date", field("invoice_date", FieldType.DATE, Value.date(LocalDate.of(2026, 12, 1)), 4));
        return new ExtractionResult(docId, docId + ".txt", "INVOICE", "invoice_standard", status, f, Map.of(),
                List.of(), status == Status.NEEDS_REVIEW ? List.of("[R16] check me") : List.of(), List.of("a note"),
                status == Status.REJECTED ? "bad document" : null, 8500, "agent-1", 12);
    }

    /** A contract result running from start to end. */
    public static ExtractionResult contract(String docId, LocalDate start, LocalDate end, Status status) {
        Map<String, FieldValue> f = new LinkedHashMap<>();
        f.put("contract_id", field("contract_id", FieldType.ID, Value.text("CTR-" + docId), 2));
        f.put("party_a", field("party_a", FieldType.TEXT, Value.text("Northwind"), 3));
        f.put("party_b", field("party_b", FieldType.TEXT, Value.text("Contoso"), 4));
        f.put("start_date", field("start_date", FieldType.DATE, Value.date(start), 5));
        f.put("end_date", field("end_date", FieldType.DATE, Value.date(end), 6));
        f.put("notice_days", field("notice_days", FieldType.NUMBER, Value.number(30), 7));
        return new ExtractionResult(docId, docId + ".txt", "CONTRACT", "contract_review", status, f, Map.of(),
                List.of(), status == Status.NEEDS_REVIEW ? List.of("[C05] legal sign-off") : List.of(), List.of(),
                status == Status.REJECTED ? "bad" : null, 10500, "agent-1", 12);
    }

    public static AnomalyResult anomaly(String id, String docId, AnomalySeverity severity) {
        return new AnomalyResult(id, docId, AnomalyType.DUPLICATE_INVOICE_NUMBER, severity, "duplicate of earlier invoice",
                List.of("this: " + docId), List.of("earlier-doc"), "rules", InvestigationStatus.QUEUED_FOR_REVIEW,
                Optional.empty());
    }
}
