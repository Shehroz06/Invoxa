package docagent.anomaly;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Immutable summary of one invoice, used to compare invoices across documents.
 *
 * @param documentId  document id; non-blank
 * @param source      file name or origin; not null
 * @param invoiceNo   extracted invoice number, if any
 * @param vendor      extracted vendor, if any
 * @param total       extracted total, if any
 * @param invoiceDate extracted invoice date, if any
 */
public record InvoiceFingerprint(String documentId, String source, Optional<String> invoiceNo,
                                 Optional<String> vendor, Optional<BigDecimal> total,
                                 Optional<LocalDate> invoiceDate) {

    private static final Set<String> COMPANY_SUFFIXES =
            Set.of("ltd", "limited", "inc", "llc", "corp", "corporation", "co", "company", "plc", "pvt", "gmbh");

    /** Validates the fields. */
    public InvoiceFingerprint {
        Objects.requireNonNull(documentId, "documentId");
        if (documentId.isBlank()) {
            throw new IllegalArgumentException("documentId is blank");
        }
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(invoiceNo, "invoiceNo");
        Objects.requireNonNull(vendor, "vendor");
        Objects.requireNonNull(total, "total");
        Objects.requireNonNull(invoiceDate, "invoiceDate");
    }

    /** @return the invoice number with case, spaces and punctuation removed ("inv-1001" == "INV 1001"), if any */
    public Optional<String> invoiceKey() {
        return invoiceNo.map(n -> n.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT)).filter(s -> !s.isEmpty());
    }

    /** @return the vendor in lower case with punctuation and company suffixes removed, if any */
    public Optional<String> vendorKey() {
        return vendor.map(v -> Arrays.stream(v.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
                        .filter(w -> !w.isEmpty() && !COMPANY_SUFFIXES.contains(w))
                        .collect(Collectors.joining(" ")))
                .filter(s -> !s.isEmpty());
    }

    /** @return true if both totals are present and equal in value (scale ignored) */
    public boolean sameTotalAs(InvoiceFingerprint other) {
        return total.isPresent() && other.total.isPresent() && total.get().compareTo(other.total.get()) == 0;
    }

    /** @return true if both vendor keys are present and equal */
    public boolean sameVendorAs(InvoiceFingerprint other) {
        return vendorKey().isPresent() && vendorKey().equals(other.vendorKey());
    }

    /** @return a short description for evidence lists */
    public String describe() {
        return documentId + " (" + source + "): no=" + invoiceNo.orElse("?") + ", vendor=" + vendor.orElse("?")
                + ", total=" + total.map(BigDecimal::toPlainString).orElse("?")
                + ", date=" + invoiceDate.map(LocalDate::toString).orElse("?");
    }
}
