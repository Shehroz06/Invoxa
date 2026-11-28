package docagent.agent;

import docagent.adt.AuditTrail;
import docagent.adt.DocumentState;
import docagent.anomaly.AnomalyResult;
import docagent.dsl.RuleContext;
import docagent.model.FieldValue;
import docagent.model.Value;

import java.util.List;

/**
 * Adapts a {@link DocumentState} to the interpreter's {@link RuleContext} and writes every
 * action a rule takes to the audit trail. Confined to the worker thread that owns the state.
 */
final class StateRuleContext implements RuleContext {

    private final DocumentState state;
    private final String worker;
    private final AuditTrail audit;
    private final List<AnomalyResult> anomalies;

    StateRuleContext(DocumentState state, String worker, AuditTrail audit) {
        this(state, worker, audit, List.of());
    }

    StateRuleContext(DocumentState state, String worker, AuditTrail audit, List<AnomalyResult> anomalies) {
        this.state = state;
        this.worker = worker;
        this.audit = audit;
        this.anomalies = List.copyOf(anomalies);
    }

    @Override
    public int anomalyCount() {
        return (int) anomalies.stream().filter(a -> a.severity().needsReview()).count();
    }

    @Override
    public int maxAnomalySeverity() {
        return anomalies.stream().mapToInt(a -> a.severity().level()).max().orElse(0);
    }

    @Override
    public Value value(String name) {
        return state.valueOf(name);
    }

    @Override
    public double confidence(String field) {
        return state.field(field).map(FieldValue::confidence).orElse(0.0);
    }

    @Override
    public long costMillis() {
        return state.spentMillis();
    }

    @Override
    public long budgetMillis() {
        return state.budgetMillis();
    }

    @Override
    public int flagCount() {
        return state.flags().size();
    }

    @Override
    public int escalationCount() {
        return state.escalations().size();
    }

    @Override
    public void setDerived(String name, Value value) {
        state.setDerived(name, value);
        audit.record(state.docId(), worker, "DERIVED", name + " = " + value.render());
    }

    @Override
    public void escalate(String rule, String message) {
        state.escalate("[" + rule + "] " + message);
        audit.record(state.docId(), worker, "RULE_ESCALATE", rule + ": " + message);
    }

    @Override
    public void flag(String rule, String message) {
        state.flag("[" + rule + "] " + message);
        audit.record(state.docId(), worker, "RULE_FLAG", rule + ": " + message);
    }

    @Override
    public void reject(String rule, String message) {
        state.reject("[" + rule + "] " + message);
        audit.record(state.docId(), worker, "RULE_REJECT", rule + ": " + message);
    }

    @Override
    public void note(String rule, String message) {
        state.note("[" + rule + "] " + message);
        audit.record(state.docId(), worker, "RULE_NOTE", rule + ": " + message);
    }
}
