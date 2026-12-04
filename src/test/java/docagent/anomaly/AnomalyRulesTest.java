package docagent.anomaly;

import docagent.extract.ValueParser;
import docagent.model.Evidence;
import docagent.model.FieldType;
import docagent.model.FieldValue;
import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Partition and boundary tests for each anomaly rule.
 *
 * <p>Partitions: duplicate number {none, exact, other vendor, other amount}; vendor+amount
 * {none, same total different number, same number}; totals {diff 0, diff = 0.01 (boundary),
 * diff 0.02, a field missing}; mandatory fields {all present, some missing}; unusual amount
 * {history &lt; 3, exactly 5x median (boundary), above 5x}; dates {normal, today+1 (boundary),
 * today+2, due before issue, 365 days old (boundary), 366 days old}.
 */
public class AnomalyRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 18);

    private static FieldValue fv(String name, FieldType type, String raw) {
        return new FieldValue(name, type, raw, ValueParser.parse(raw, type).orElseThrow(), 0.9,
                new Evidence(1, 1, name + ": " + raw), "keyword");
    }

    private static Map<String, FieldValue> invoice(String no, String vendor, String sub, String tax, String total,
                                                   String date, String due) {
        Map<String, FieldValue> m = new LinkedHashMap<>();
        if (no != null) m.put("invoice_no", fv("invoice_no", FieldType.ID, no));
        if (vendor != null) m.put("vendor", fv("vendor", FieldType.TEXT, vendor));
        if (sub != null) m.put("subtotal", fv("subtotal", FieldType.MONEY, sub));
        if (tax != null) m.put("tax", fv("tax", FieldType.MONEY, tax));
        if (total != null) m.put("total", fv("total", FieldType.MONEY, total));
        if (date != null) m.put("invoice_date", fv("invoice_date", FieldType.DATE, date));
        if (due != null) m.put("due_date", fv("due_date", FieldType.DATE, due));
        return m;
    }

    private static Map<String, FieldValue> clean(String id, String vendor, String total) {
        return invoice(id, vendor, total, "0.00", total, "2026-12-01", "2026-12-31");
    }

    private static List<AnomalyResult> run(AnomalyDetectionAgent agent, String doc, Map<String, FieldValue> f) {
        return agent.detect(doc, doc + ".pdf", "INVOICE", f);
    }

    private static AnomalyDetectionAgent agent() {
        return new AnomalyDetectionAgent(new InvoiceRegistry(), new AnomalyRepository(), AnomalyRules.standard(),
                java.time.Clock.fixed(TODAY.atStartOfDay(java.time.ZoneOffset.UTC).toInstant(), java.time.ZoneOffset.UTC));
    }

    private static Optional<AnomalyResult> ofType(List<AnomalyResult> list, AnomalyType t) {
        return list.stream().filter(a -> a.type() == t).findFirst();
    }

    @Test
    public void cleanInvoiceHasNoAnomaliesAndNonInvoicesAreSkipped() {
        AnomalyDetectionAgent a = agent();
        assertTrue(run(a, "d1", clean("INV-1", "Acme Ltd", "100.00")).isEmpty());
        assertTrue(a.detect("c1", "c1.pdf", "CONTRACT", Map.of()).isEmpty());
        assertEquals(1, a.registry().size());
    }

    @Test
    public void exactDuplicateIsCriticalAndNormalisesNumberAndVendor() {
        AnomalyDetectionAgent a = agent();
        run(a, "d1", clean("INV-1001", "Acme Supplies Ltd.", "1,462.50"));
        List<AnomalyResult> r = run(a, "d2", clean("inv-1001", "ACME SUPPLIES", "1462.5"));
        AnomalyResult dup = ofType(r, AnomalyType.DUPLICATE_INVOICE_NUMBER).orElseThrow();
        assertEquals(AnomalySeverity.CRITICAL, dup.severity());
        assertEquals(List.of("d1"), dup.relatedDocumentIds());
        assertEquals("rule:duplicate-invoice-number", dup.detectionSource());
        assertEquals(InvestigationStatus.OPEN, dup.investigationStatus());
        assertEquals(AnomalySeverity.CRITICAL, r.get(0).severity());   // most severe first
    }

    @Test
    public void reusedNumberWithOtherVendorOrAmountIsHigh() {
        AnomalyDetectionAgent a = agent();
        run(a, "d1", clean("INV-7", "Acme", "100.00"));
        AnomalyResult otherVendor = ofType(run(a, "d2", clean("INV-7", "Globex", "100.00")),
                AnomalyType.DUPLICATE_INVOICE_NUMBER).orElseThrow();
        assertEquals(AnomalySeverity.HIGH, otherVendor.severity());
        assertTrue(otherVendor.description().contains("different vendor"));
        AnomalyResult otherAmount = ofType(run(a, "d3", clean("INV-7", "Acme", "250.00")),
                AnomalyType.DUPLICATE_INVOICE_NUMBER).orElseThrow();
        assertEquals(AnomalySeverity.HIGH, otherAmount.severity());
    }

    @Test
    public void sameVendorAndAmountUnderNewNumberIsMedium() {
        AnomalyDetectionAgent a = agent();
        run(a, "d1", clean("INV-1", "Acme", "500.00"));
        List<AnomalyResult> r = run(a, "d2", clean("INV-2", "Acme", "500.00"));
        assertEquals(AnomalySeverity.MEDIUM, ofType(r, AnomalyType.DUPLICATE_VENDOR_AMOUNT).orElseThrow().severity());
        assertTrue(ofType(r, AnomalyType.DUPLICATE_INVOICE_NUMBER).isEmpty());
        assertTrue(ofType(run(a, "d3", clean("INV-3", "Acme", "500.01")), AnomalyType.DUPLICATE_VENDOR_AMOUNT).isEmpty());
    }

    @Test
    public void totalMismatchBoundaries() {
        AnomalyDetectionAgent a = agent();
        assertTrue(run(a, "d1", invoice("INV-1", "A", "100.00", "10.00", "110.01", "2026-12-01", null)).isEmpty());
        AnomalyResult m = ofType(run(a, "d2", invoice("INV-2", "B", "100.00", "10.00", "110.02", "2026-12-01", null)),
                AnomalyType.TOTAL_MISMATCH).orElseThrow();
        assertEquals(AnomalySeverity.HIGH, m.severity());
        assertEquals(3, m.evidence().size());
        assertTrue(m.evidence().get(2).contains("line 1"));
        assertTrue(ofType(run(a, "d3", invoice("INV-3", "C", "100.00", null, "999.00", "2026-12-01", null)),
                AnomalyType.TOTAL_MISMATCH).isEmpty());
    }

    @Test
    public void missingMandatoryFieldsAreLowAndListed() {
        List<AnomalyResult> r = run(agent(), "d1", invoice(null, null, null, null, "10.00", "2026-12-01", null));
        AnomalyResult m = ofType(r, AnomalyType.MISSING_MANDATORY_FIELD).orElseThrow();
        assertEquals(AnomalySeverity.LOW, m.severity());
        assertEquals(InvestigationStatus.RECORDED, m.investigationStatus());
        assertTrue(m.description().contains("invoice_no, vendor"));
    }

    @Test
    public void unusualAmountNeedsHistoryAndMoreThanFiveTimesMedian() {
        AnomalyDetectionAgent a = agent();
        run(a, "h1", clean("INV-1", "Acme", "100.00"));
        run(a, "h2", clean("INV-2", "Acme", "120.00"));
        assertTrue(ofType(run(a, "x1", clean("INV-9", "Acme", "9000.00")), AnomalyType.UNUSUAL_AMOUNT).isEmpty()); // history 2
        // history now 100, 120, 9000 -> median 120; 600 = exactly 5x is not unusual, 600.01 is
        assertTrue(ofType(run(a, "x2", clean("INV-10", "Acme", "600.00")), AnomalyType.UNUSUAL_AMOUNT).isEmpty());
        AnomalyDetectionAgent b = agent();
        run(b, "h1", clean("INV-1", "Acme", "100.00"));
        run(b, "h2", clean("INV-2", "Acme", "120.00"));
        run(b, "h3", clean("INV-3", "Acme", "110.00"));
        AnomalyResult u = ofType(run(b, "x", clean("INV-4", "Acme", "600.01")), AnomalyType.UNUSUAL_AMOUNT).orElseThrow();
        assertEquals(AnomalySeverity.MEDIUM, u.severity());
        assertEquals(3, u.relatedDocumentIds().size());
    }

    @Test
    public void dateBoundaries() {
        AnomalyDetectionAgent a = agent();
        assertTrue(ofType(run(a, "t1", invoice("I1", "A", null, null, "1.00", "2026-12-19", null)),
                AnomalyType.SUSPICIOUS_DATE).isEmpty());                                       // today + 1
        assertEquals(AnomalySeverity.HIGH, ofType(run(a, "t2", invoice("I2", "B", null, null, "1.00", "2026-12-20", null)),
                AnomalyType.SUSPICIOUS_DATE).orElseThrow().severity());                       // today + 2
        assertEquals(AnomalySeverity.MEDIUM, ofType(run(a, "t3", invoice("I3", "C", null, null, "1.00", "2026-12-10", "2026-12-01")),
                AnomalyType.SUSPICIOUS_DATE).orElseThrow().severity());                       // due before issue
        assertTrue(ofType(run(a, "t4", invoice("I4", "D", null, null, "1.00", "2025-12-18", null)),
                AnomalyType.SUSPICIOUS_DATE).isEmpty());                                       // exactly 365 days
        assertEquals(AnomalySeverity.LOW, ofType(run(a, "t5", invoice("I5", "E", null, null, "1.00", "2025-12-17", null)),
                AnomalyType.SUSPICIOUS_DATE).orElseThrow().severity());                       // 366 days
    }

    @Test
    public void reprocessingTheSameDocumentDoesNotDuplicateItself() {
        AnomalyDetectionAgent a = agent();
        run(a, "d1", clean("INV-1", "Acme", "10.00"));
        assertTrue(run(a, "d1", clean("INV-1", "Acme", "10.00")).isEmpty());
        assertEquals(1, a.registry().size());
    }

    @Test
    public void brokenRuleIsContainedAndOthersStillRun() {
        AnomalyRule broken = in -> {
            throw new IllegalStateException("boom");
        };
        AnomalyDetectionAgent a = new AnomalyDetectionAgent(new InvoiceRegistry(), new AnomalyRepository(),
                List.of(broken, new AnomalyRules.TotalMismatch()), java.time.Clock.systemUTC());
        List<AnomalyResult> r = a.detect("d", "d", "INVOICE", invoice("I", "A", "1.00", "1.00", "5.00", "2026-12-01", null));
        assertEquals(2, r.size());
        assertEquals(AnomalyType.TOTAL_MISMATCH, r.get(0).type());
        assertTrue(r.get(1).description().contains("failed"));
    }

    @Test
    public void anomalyResultIsImmutableAndValidated() {
        List<String> ev = new java.util.ArrayList<>(List.of("e1"));
        AnomalyResult a = AnomalyResult.detected("d", AnomalyType.TOTAL_MISMATCH, AnomalySeverity.HIGH, "x", ev,
                List.of("d0"), "rule:t");
        ev.add("e2");
        assertEquals(List.of("e1"), a.evidence());
        try {
            a.evidence().add("e3");
            throw new AssertionError("evidence list must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
        AnomalyResult b = a.withInvestigation(InvestigationStatus.INVESTIGATED, Optional.of("s"));
        assertEquals(InvestigationStatus.OPEN, a.investigationStatus());
        assertEquals(a.anomalyId(), b.anomalyId());
        try {
            AnomalyResult.detected("d", AnomalyType.TOTAL_MISMATCH, AnomalySeverity.HIGH, "x", List.of(), List.of("d"), "r");
            throw new AssertionError("self-reference must be rejected");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        assertEquals(4, AnomalySeverity.CRITICAL.level());
        assertTrue(AnomalySeverity.MEDIUM.needsReview());
        assertTrue(!AnomalySeverity.LOW.needsReview());
        assertEquals(0, new BigDecimal("1.0").compareTo(BigDecimal.ONE));
    }
}
