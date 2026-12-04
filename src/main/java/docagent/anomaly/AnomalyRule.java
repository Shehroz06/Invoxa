package docagent.anomaly;

import docagent.model.FieldValue;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One deterministic anomaly check (Strategy pattern). New checks are added by writing a new
 * rule, without changing {@link AnomalyDetectionAgent} (open/closed principle).
 *
 * <p>Implementations must be stateless: one rule instance is shared by every worker.
 */
@FunctionalInterface
public interface AnomalyRule {

    /**
     * Everything a rule may look at for one invoice.
     *
     * @param invoice the invoice's fingerprint
     * @param fields  the verified extracted fields, by name (unmodifiable)
     * @param matches earlier invoices sharing its number or vendor
     * @param today   the current date (injected clock)
     */
    record Input(InvoiceFingerprint invoice, Map<String, FieldValue> fields, InvoiceRegistry.Matches matches,
                 LocalDate today) {
        /** Copies the field map. */
        public Input {
            Objects.requireNonNull(invoice, "invoice");
            fields = Map.copyOf(fields);
            Objects.requireNonNull(matches, "matches");
            Objects.requireNonNull(today, "today");
        }

        /** @return the field's value, if it was extracted */
        public Optional<FieldValue> field(String name) {
            return Optional.ofNullable(fields.get(name));
        }
    }

    /** @return the rule's name, used as detection source "rule:&lt;name&gt;" */
    default String name() {
        return getClass().getSimpleName();
    }

    /**
     * @param in the invoice to check; not null
     * @return at most one anomaly (rules combine findings of their type into one record)
     */
    Optional<AnomalyResult> check(Input in);
}
