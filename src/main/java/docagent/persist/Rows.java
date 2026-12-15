package docagent.persist;

import docagent.ai.Json;
import docagent.anomaly.InvoiceFingerprint;
import docagent.model.ExtractionResult;
import docagent.model.FieldValue;
import docagent.persist.StoreModels.DocumentRow;
import docagent.persist.StoreModels.FieldRow;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Conversions shared by the store implementations. */
final class Rows {

    private Rows() {
    }

    static DocumentRow row(ExtractionResult r, Instant at) {
        return new DocumentRow(r.docId(), r.source(), r.docType(), r.policy(), r.status().name(), r.fields().size(),
                r.escalations(), r.flags(), r.rejection(), r.worker(), r.costMillis(), at);
    }

    static List<FieldRow> fields(ExtractionResult r) {
        List<FieldRow> out = new ArrayList<>();
        for (FieldValue v : r.fields().values()) {
            out.add(new FieldRow(v.name(), v.type().name(), v.raw(), v.value().render(), v.confidence(), v.tool(),
                    v.evidence().page(), v.evidence().line(), v.evidence().snippet()));
        }
        return out;
    }

    /** @return the invoice fingerprint of a document's stored fields, if it is an invoice */
    static Optional<InvoiceFingerprint> fingerprint(String docId, String source, String docType,
                                                    Map<String, String> valuesByField) {
        if (!"INVOICE".equals(docType)) {
            return Optional.empty();
        }
        Optional<BigDecimal> total = Optional.ofNullable(valuesByField.get("total")).flatMap(Rows::decimal);
        Optional<LocalDate> date = Optional.ofNullable(valuesByField.get("invoice_date")).flatMap(Rows::date);
        return Optional.of(new InvoiceFingerprint(docId, source, Optional.ofNullable(valuesByField.get("invoice_no")),
                Optional.ofNullable(valuesByField.get("vendor")), total, date));
    }

    static Optional<BigDecimal> decimal(String s) {
        try {
            return Optional.of(new BigDecimal(s.replace(",", "").strip()));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    static Optional<LocalDate> date(String s) {
        try {
            return Optional.of(LocalDate.parse(s.strip()));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    static String jsonList(List<String> items) {
        return "[" + String.join(",", items.stream().map(Json::quote).toList()) + "]";
    }

    static List<String> parseList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return Json.asArray(Json.parse(json)).orElse(List.of()).stream()
                    .map(o -> Json.asString(o).orElse(String.valueOf(o))).toList();
        } catch (IllegalArgumentException e) {
            return List.of(json);
        }
    }

    /** @return hex SHA-256 of the document text pages joined by form feeds */
    static String hash(List<String> pages) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(d.digest(String.join("\f", pages).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
