package docagent.anomaly;

import docagent.model.FieldValue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The standard deterministic anomaly rules. Each is stateless and thread-safe.
 *
 * <p>Severity policy (documented in docs/anomalies.md):
 * exact duplicate (same number, vendor and total) = CRITICAL; other reuse of an invoice number,
 * subtotal+tax&ne;total, or an invoice dated in the future = HIGH; same vendor and amount under a
 * new number, an amount far above the vendor's usual, or a due date before the invoice date =
 * MEDIUM; missing mandatory fields or a very old invoice date = LOW (those are already handled
 * by the completeness rules in the policy and are recorded for reporting).
 */
public final class AnomalyRules {

    /** Invoice field names, as declared in policies/invoice.policy. */
    static final String INVOICE_NO = "invoice_no";
    static final String VENDOR = "vendor";
    static final String TOTAL = "total";
    static final String SUBTOTAL = "subtotal";
    static final String TAX = "tax";
    static final String INVOICE_DATE = "invoice_date";
    static final String DUE_DATE = "due_date";

    /** Tolerance for amount comparisons. */
    static final BigDecimal CENT = new BigDecimal("0.01");
    /** An amount this many times the vendor's median is unusual. */
    static final BigDecimal UNUSUAL_FACTOR = BigDecimal.valueOf(5);
    /** Earlier invoices from a vendor needed before "unusual amount" is judged. */
    static final int MIN_VENDOR_HISTORY = 3;
    /** Invoices dated more than this many days ago are flagged LOW. */
    static final long STALE_DAYS = 365;

    private AnomalyRules() {
    }

    /** @return the standard rules, in reporting order */
    public static List<AnomalyRule> standard() {
        return List.of(new DuplicateInvoiceNumber(), new DuplicateVendorAmount(), new TotalMismatch(),
                new MissingMandatoryFields(), new UnusualAmount(), new SuspiciousDates());
    }

    private static AnomalyResult anomaly(AnomalyRule rule, AnomalyRule.Input in, AnomalyType type,
                                         AnomalySeverity sev, String description, List<String> evidence,
                                         List<InvoiceFingerprint> related) {
        return AnomalyResult.detected(in.invoice().documentId(), type, sev, description, evidence,
                related.stream().map(InvoiceFingerprint::documentId).distinct().toList(), "rule:" + rule.name());
    }

    private static String cite(FieldValue v) {
        return v.name() + " = " + v.value().render() + " (page " + v.evidence().page() + ", line "
                + v.evidence().line() + ": \"" + v.evidence().snippet().strip() + "\")";
    }

    /** Same invoice number as an earlier invoice. */
    static final class DuplicateInvoiceNumber implements AnomalyRule {
        @Override
        public String name() {
            return "duplicate-invoice-number";
        }

        @Override
        public Optional<AnomalyResult> check(Input in) {
            List<InvoiceFingerprint> prior = in.matches().sameNumber();
            if (prior.isEmpty()) {
                return Optional.empty();
            }
            InvoiceFingerprint me = in.invoice();
            boolean exact = prior.stream().anyMatch(p -> p.sameVendorAs(me) && p.sameTotalAs(me));
            boolean otherVendor = prior.stream().anyMatch(p -> p.vendorKey().isPresent() && me.vendorKey().isPresent()
                    && !p.sameVendorAs(me));
            AnomalySeverity sev = exact ? AnomalySeverity.CRITICAL : AnomalySeverity.HIGH;
            String what = exact ? "exact duplicate of an earlier invoice (same number, vendor and total): "
                    + "possible double payment"
                    : otherVendor ? "invoice number already used by a different vendor"
                    : "invoice number already used with a different amount";
            List<String> ev = new ArrayList<>();
            ev.add("this: " + me.describe());
            prior.forEach(p -> ev.add("earlier: " + p.describe()));
            return Optional.of(anomaly(this, in, AnomalyType.DUPLICATE_INVOICE_NUMBER, sev,
                    "Invoice " + me.invoiceNo().orElse("?") + " is an " + what, ev, prior));
        }
    }

    /** Same vendor and total as an earlier invoice, under a different number. */
    static final class DuplicateVendorAmount implements AnomalyRule {
        @Override
        public String name() {
            return "duplicate-vendor-amount";
        }

        @Override
        public Optional<AnomalyResult> check(Input in) {
            InvoiceFingerprint me = in.invoice();
            List<InvoiceFingerprint> hits = in.matches().sameVendor().stream()
                    .filter(p -> p.sameTotalAs(me))
                    .filter(p -> me.invoiceKey().isEmpty() || !me.invoiceKey().equals(p.invoiceKey()))
                    .toList();
            if (hits.isEmpty()) {
                return Optional.empty();
            }
            List<String> ev = new ArrayList<>();
            ev.add("this: " + me.describe());
            hits.forEach(p -> ev.add("earlier: " + p.describe()));
            return Optional.of(anomaly(this, in, AnomalyType.DUPLICATE_VENDOR_AMOUNT, AnomalySeverity.MEDIUM,
                    "Same vendor and same total (" + me.total().map(BigDecimal::toPlainString).orElse("?")
                            + ") as " + hits.size() + " earlier invoice(s) with a different number", ev, hits));
        }
    }

    /** Subtotal + tax must equal total. */
    static final class TotalMismatch implements AnomalyRule {
        @Override
        public String name() {
            return "total-mismatch";
        }

        @Override
        public Optional<AnomalyResult> check(Input in) {
            Optional<FieldValue> s = in.field(SUBTOTAL);
            Optional<FieldValue> t = in.field(TAX);
            Optional<FieldValue> total = in.field(TOTAL);
            if (s.isEmpty() || t.isEmpty() || total.isEmpty()) {
                return Optional.empty();
            }
            BigDecimal expected = s.get().value().asNumber().add(t.get().value().asNumber());
            BigDecimal diff = expected.subtract(total.get().value().asNumber()).abs();
            if (diff.compareTo(CENT) <= 0) {
                return Optional.empty();
            }
            return Optional.of(anomaly(this, in, AnomalyType.TOTAL_MISMATCH, AnomalySeverity.HIGH,
                    "Subtotal + tax = " + expected.toPlainString() + " but total = "
                            + total.get().value().render() + " (difference " + diff.toPlainString() + ")",
                    List.of(cite(s.get()), cite(t.get()), cite(total.get())), List.of()));
        }
    }

    /** Invoice number, vendor, total and invoice date are mandatory. */
    static final class MissingMandatoryFields implements AnomalyRule {
        private static final List<String> MANDATORY = List.of(INVOICE_NO, VENDOR, TOTAL, INVOICE_DATE);

        @Override
        public String name() {
            return "missing-mandatory-fields";
        }

        @Override
        public Optional<AnomalyResult> check(Input in) {
            List<String> missing = MANDATORY.stream().filter(f -> in.field(f).isEmpty()).toList();
            if (missing.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(anomaly(this, in, AnomalyType.MISSING_MANDATORY_FIELD, AnomalySeverity.LOW,
                    "Mandatory field(s) not found: " + String.join(", ", missing),
                    List.of("fields extracted: " + in.fields().keySet()), List.of()));
        }
    }

    /** Total far above the vendor's median of earlier invoices. */
    static final class UnusualAmount implements AnomalyRule {
        @Override
        public String name() {
            return "unusual-amount";
        }

        @Override
        public Optional<AnomalyResult> check(Input in) {
            Optional<BigDecimal> total = in.invoice().total();
            List<InvoiceFingerprint> history = in.matches().sameVendor().stream()
                    .filter(p -> p.total().isPresent()).toList();
            if (total.isEmpty() || history.size() < MIN_VENDOR_HISTORY) {
                return Optional.empty();
            }
            List<BigDecimal> amounts = history.stream().map(p -> p.total().get()).sorted().toList();
            BigDecimal median = amounts.get(amounts.size() / 2);
            if (median.signum() <= 0 || total.get().compareTo(median.multiply(UNUSUAL_FACTOR)) <= 0) {
                return Optional.empty();
            }
            return Optional.of(anomaly(this, in, AnomalyType.UNUSUAL_AMOUNT, AnomalySeverity.MEDIUM,
                    "Total " + total.get().toPlainString() + " is more than " + UNUSUAL_FACTOR + "x this vendor's median ("
                            + median.toPlainString() + " over " + history.size() + " earlier invoices)",
                    List.of("this: " + in.invoice().describe(), "vendor amounts so far: " + amounts), history));
        }
    }

    /** Future invoice date, due date before invoice date, or a very old invoice. */
    static final class SuspiciousDates implements AnomalyRule {
        @Override
        public String name() {
            return "suspicious-dates";
        }

        @Override
        public Optional<AnomalyResult> check(Input in) {
            Optional<FieldValue> issued = in.field(INVOICE_DATE);
            Optional<FieldValue> due = in.field(DUE_DATE);
            List<String> problems = new ArrayList<>();
            List<String> ev = new ArrayList<>();
            AnomalySeverity sev = null;
            if (issued.isPresent()) {
                LocalDate d = issued.get().value().asDate();
                if (d.isAfter(in.today().plusDays(1))) {
                    problems.add("invoice date " + d + " is in the future");
                    sev = max(sev, AnomalySeverity.HIGH);
                } else if (ChronoUnit.DAYS.between(d, in.today()) > STALE_DAYS) {
                    problems.add("invoice date " + d + " is more than " + STALE_DAYS + " days old");
                    sev = max(sev, AnomalySeverity.LOW);
                }
                ev.add(cite(issued.get()));
            }
            if (issued.isPresent() && due.isPresent() && due.get().value().asDate().isBefore(issued.get().value().asDate())) {
                problems.add("due date " + due.get().value().render() + " is before the invoice date");
                sev = max(sev, AnomalySeverity.MEDIUM);
                ev.add(cite(due.get()));
            }
            if (sev == null) {
                return Optional.empty();
            }
            return Optional.of(anomaly(this, in, AnomalyType.SUSPICIOUS_DATE, sev,
                    "Suspicious dates: " + String.join("; ", problems), ev, List.of()));
        }

        private static AnomalySeverity max(AnomalySeverity a, AnomalySeverity b) {
            return a == null || b.compareTo(a) > 0 ? b : a;
        }
    }
}
