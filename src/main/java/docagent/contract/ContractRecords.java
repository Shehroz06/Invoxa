package docagent.contract;

import docagent.model.DocumentRecord;
import docagent.model.ExtractionResult;
import docagent.model.FieldValue;
import docagent.model.Status;
import docagent.model.Value;
import docagent.persist.StoreModels.ContractRecord;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Builds {@link ContractRecord}s from verified extraction results. Only evidence-verified field
 * values are used (the agent stores nothing else in a result), and rejected contracts are not
 * monitored.
 */
public final class ContractRecords {

    /** Document type the contract policy classifies. */
    public static final String CONTRACT = "CONTRACT";
    private static final int MAX_CLAUSE = 300;

    private ContractRecords() {
    }

    /**
     * @param r             a finished result; not null
     * @param renewalClause the document's renewal line, if found
     * @param at            record time
     * @return a contract record, or empty if r is not a contract, was rejected, has no end date,
     *         or ends before it starts
     */
    public static Optional<ContractRecord> fromResult(ExtractionResult r, Optional<String> renewalClause, Instant at) {
        if (!CONTRACT.equals(r.docType()) || r.status() == Status.REJECTED) {
            return Optional.empty();
        }
        Map<String, FieldValue> f = r.fields();
        Optional<LocalDate> end = date(f, "end_date");
        Optional<LocalDate> start = date(f, "start_date");
        if (end.isEmpty() || (start.isPresent() && end.get().isBefore(start.get()))) {
            return Optional.empty();   // no usable term (policy C02 already sends such a contract to review)
        }
        return Optional.of(new ContractRecord(r.docId(), text(f, "contract_id"), r.source(), text(f, "party_a"),
                text(f, "party_b"), start, end, number(f, "notice_days").map(BigDecimal::intValue),
                number(f, "contract_value"), renewalClause, Optional.empty(), at));
    }

    /**
     * @return the first line mentioning renewal ("renew", "renewal", "auto-renew"), trimmed and
     *         shortened, if any; it is shown to the human reviewer, never acted on
     */
    public static Optional<String> renewalClause(DocumentRecord doc) {
        for (String line : doc.lines()) {
            if (line.toLowerCase(Locale.ROOT).contains("renew")) {
                String t = line.strip();
                return Optional.of(t.length() > MAX_CLAUSE ? t.substring(0, MAX_CLAUSE) + "..." : t);
            }
        }
        return Optional.empty();
    }

    private static Optional<Value> value(Map<String, FieldValue> f, String name) {
        return Optional.ofNullable(f.get(name)).map(FieldValue::value).filter(v -> !v.isMissing());
    }

    private static Optional<String> text(Map<String, FieldValue> f, String name) {
        return value(f, name).map(Value::render).filter(s -> !s.isBlank());
    }

    private static Optional<LocalDate> date(Map<String, FieldValue> f, String name) {
        return value(f, name).filter(v -> v.kind() == Value.Kind.DATE).map(Value::asDate);
    }

    private static Optional<BigDecimal> number(Map<String, FieldValue> f, String name) {
        return value(f, name).filter(v -> v.kind() == Value.Kind.NUMBER).map(Value::asNumber);
    }
}
