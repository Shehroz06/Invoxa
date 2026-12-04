package docagent.anomaly;

import docagent.model.FieldValue;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Deterministic financial anomaly detection for invoices: builds a fingerprint from the verified
 * fields, atomically compares it with every earlier invoice ({@link InvoiceRegistry}), runs each
 * {@link AnomalyRule}, and stores the findings in the {@link AnomalyRepository}.
 *
 * <p>It only <i>reports</i>. It never changes a document's status, approves, or pays anything:
 * the policy DSL reads the findings through {@code anomalies()} / {@code anomaly_severity()}
 * and decides, and humans resolve the review queue.
 *
 * <p>Thread safety: all fields are final; the registry and repository are thread-safe; rules
 * are stateless; the clock is immutable.
 */
public final class AnomalyDetectionAgent implements AnomalyDetector {

    /** The only document type checked. */
    public static final String INVOICE = "INVOICE";

    private final InvoiceRegistry registry;
    private final AnomalyRepository repository;
    private final List<AnomalyRule> rules;
    private final Clock clock;

    /**
     * @param registry   invoice history; not null
     * @param repository where findings are stored; not null
     * @param rules      checks to run; not null, no nulls
     * @param clock      source of "today"; not null
     */
    public AnomalyDetectionAgent(InvoiceRegistry registry, AnomalyRepository repository, List<AnomalyRule> rules,
                                 Clock clock) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.rules = List.copyOf(rules);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** @return an agent with the standard rules and fresh stores */
    public static AnomalyDetectionAgent standard(Clock clock) {
        return new AnomalyDetectionAgent(new InvoiceRegistry(), new AnomalyRepository(), AnomalyRules.standard(), clock);
    }

    /** @return the anomaly store */
    public AnomalyRepository repository() {
        return repository;
    }

    /** @return the invoice history */
    public InvoiceRegistry registry() {
        return registry;
    }

    @Override
    public List<AnomalyResult> detect(String documentId, String source, String docType, Map<String, FieldValue> fields) {
        if (!INVOICE.equals(docType)) {
            return List.of();
        }
        InvoiceFingerprint f = new InvoiceFingerprint(documentId, source,
                text(fields, AnomalyRules.INVOICE_NO), text(fields, AnomalyRules.VENDOR),
                number(fields, AnomalyRules.TOTAL), date(fields, AnomalyRules.INVOICE_DATE));
        InvoiceRegistry.Matches matches = registry.register(f);
        AnomalyRule.Input in = new AnomalyRule.Input(f, fields, matches, LocalDate.now(clock));
        List<AnomalyResult> found = new ArrayList<>();
        for (AnomalyRule rule : rules) {
            Optional<AnomalyResult> hit;
            try {
                hit = rule.check(in);
            } catch (RuntimeException e) {
                // A broken rule must not stop the other checks; report it as a LOW finding.
                hit = Optional.of(AnomalyResult.detected(documentId, AnomalyType.MISSING_MANDATORY_FIELD,
                        AnomalySeverity.LOW, "anomaly rule " + rule.name() + " failed: " + e,
                        List.of("rule error"), List.of(), "rule:" + rule.name()));
            }
            hit.ifPresent(a -> {
                repository.add(a);
                // re-read so a document processed twice reports the stored record
                found.add(repository.get(a.anomalyId()).orElse(a));
            });
        }
        found.sort(Comparator.comparing(AnomalyResult::severity).reversed());
        return List.copyOf(found);
    }

    private static Optional<String> text(Map<String, FieldValue> fields, String name) {
        return Optional.ofNullable(fields.get(name)).map(v -> v.value().render());
    }

    private static Optional<BigDecimal> number(Map<String, FieldValue> fields, String name) {
        return Optional.ofNullable(fields.get(name)).map(v -> v.value().asNumber());
    }

    private static Optional<LocalDate> date(Map<String, FieldValue> fields, String name) {
        return Optional.ofNullable(fields.get(name)).map(v -> v.value().asDate());
    }
}
