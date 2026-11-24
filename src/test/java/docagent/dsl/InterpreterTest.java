package docagent.dsl;

import docagent.dsl.ast.Action;
import docagent.dsl.ast.Policy;
import docagent.extract.ToolRegistry;
import docagent.model.Value;
import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests for the DSL execution engine.
 *
 * Expression partitions:
 *   arithmetic: number op number / an operand missing / division by zero / non-number operand
 *   comparison: numbers, dates, text, booleans (== only) / an operand missing / mixed kinds
 *   logic: and/or with true/false/missing operands; short-circuit skips an erroneous right side
 *   functions: each built-in with present and missing arguments
 * Rule execution: rules fire in order; actions apply immediately (later rules see counts);
 *   an erroneous rule is skipped and the rest still run; retry rules only reported by the pre-pass.
 */
public class InterpreterTest {

    /** A RuleContext backed by maps, recording every action. */
    static final class FakeContext implements RuleContext {
        final Map<String, Value> values = new HashMap<>();
        final Map<String, Double> confidences = new HashMap<>();
        final List<String> log = new ArrayList<>();
        int flags;
        int escalations;
        long cost;
        long budget = 10_000;

        FakeContext with(String name, Value v, double conf) {
            values.put(name, v);
            confidences.put(name, conf);
            return this;
        }

        @Override public Value value(String name) { return values.getOrDefault(name, Value.missing()); }
        @Override public double confidence(String field) { return confidences.getOrDefault(field, 0.0); }
        @Override public long costMillis() { return cost; }
        @Override public long budgetMillis() { return budget; }
        @Override public int flagCount() { return flags; }
        @Override public int escalationCount() { return escalations; }
        @Override public void setDerived(String name, Value value) { values.put(name, value); log.add("set " + name + "=" + value.render()); }
        @Override public void escalate(String rule, String message) { escalations++; log.add("escalate " + message); }
        @Override public void flag(String rule, String message) { flags++; log.add("flag " + message); }
        @Override public void reject(String rule, String message) { log.add("reject " + message); }
        @Override public void note(String rule, String message) { log.add("note " + message); }
    }

    private final Interpreter interpreter = new Interpreter();
    private static final String FIELDS = "field a : number using keyword; field b : number using keyword; "
            + "field s : text using keyword; field d1 : date using keyword; field d2 : date using keyword; ";

    private static Policy policy(String rules) {
        ParseOutcome o = new PolicyParser(ToolRegistry.standard().names()).parse("policy p for T { " + FIELDS + rules + " }", "t");
        if (o.hasErrors()) {
            throw new AssertionError(o.diagnostics().toString());
        }
        return o.policies().get(0);
    }

    private Value eval(String expr, FakeContext ctx) {
        Policy p = policy("rule \"r\" when true then set out = " + expr + ";");
        interpreter.execute(p, ctx);
        return ctx.value("out");
    }

    private boolean fires(String condition, FakeContext ctx) {
        return interpreter.execute(policy("rule \"r\" when " + condition + " then flag \"x\";"), ctx).fired().contains("r");
    }

    private static FakeContext ab(double a, double b) {
        return new FakeContext().with("a", Value.number(a), 0.9).with("b", Value.number(b), 0.5);
    }

    @Test
    public void arithmeticOnNumbers() {
        assertEquals(Value.number(new BigDecimal("7.5")), eval("a + b * 2", ab(1.5, 3)));
        assertEquals(Value.number(new BigDecimal("0.5")), eval("a / b", ab(1, 2)));
        assertEquals(Value.number(-4), eval("-a", ab(4, 0)));
    }

    @Test
    public void missingOperandMakesArithmeticMissingAndComparisonFalse() {
        FakeContext ctx = new FakeContext().with("a", Value.number(1), 0.9);
        assertTrue(eval("a + b", ctx).isMissing());       // set is skipped when the value is missing
        assertEquals(false, fires("b > 0", ctx));
        assertEquals(false, fires("b <= 0", ctx));
        assertEquals(true, fires("missing(b) and present(a)", ctx));
    }

    @Test
    public void comparisonsOfEachKind() {
        FakeContext ctx = new FakeContext()
                .with("a", Value.number(10), 1).with("b", Value.number(10), 1).with("s", Value.text("Acme"), 1)
                .with("d1", Value.date(LocalDate.of(2026, 1, 1)), 1).with("d2", Value.date(LocalDate.of(2026, 3, 1)), 1);
        assertTrue(fires("a == b and a >= b and not a < b", ctx));
        assertTrue(fires("d1 < d2 and d2 > 2026-02-01", ctx));
        assertTrue(fires("s == \"Acme\" and s != \"Other\"", ctx));
        assertTrue(fires("(a > 1) == true", ctx));
    }

    @Test
    public void mixedKindComparisonSkipsOnlyThatRule() {
        FakeContext ctx = new FakeContext().with("a", Value.number(1), 1).with("s", Value.text("x"), 1);
        Interpreter.Report r = interpreter.execute(policy(
                "rule \"bad\" when a > s then flag \"never\";"
                + "rule \"good\" when a == 1 then flag \"yes\";"), ctx);
        assertEquals(List.of("good"), r.fired());
        assertEquals(1, r.errors().size());
        assertTrue(r.errors().get(0).contains("cannot compare NUMBER with TEXT"));
    }

    @Test
    public void divisionByZeroIsARuleError() {
        Interpreter.Report r = interpreter.execute(policy("rule \"r\" when a / b > 1 then flag \"x\";"), ab(1, 0));
        assertTrue(r.errors().get(0).contains("division by zero"));
    }

    @Test
    public void andOrShortCircuit() {
        // The right-hand sides would be errors (division by zero) if evaluated.
        assertEquals(false, fires("a > 5 and a / b > 1", ab(1, 0)));
        assertEquals(true, fires("a < 5 or a / b > 1", ab(1, 0)));
    }

    @Test
    public void builtInFunctions() {
        FakeContext ctx = new FakeContext().with("a", Value.number(-3), 0.85).with("s", Value.text("INV-1001"), 0.8)
                .with("d1", Value.date(LocalDate.of(2026, 11, 2)), 1).with("d2", Value.date(LocalDate.of(2026, 12, 2)), 1);
        ctx.cost = 7500;
        ctx.budget = 10_000;
        assertEquals(Value.number(3), eval("abs(a)", ctx));
        assertEquals(Value.number(30), eval("days_between(d1, d2)", ctx));
        assertEquals(Value.number(8), eval("len(s)", ctx));
        assertEquals(Value.number(-3), eval("min(a, 5)", ctx));
        assertEquals(Value.number(new BigDecimal("0.85")), eval("confidence(a)", ctx));
        assertEquals(Value.number(0), eval("confidence(b)", ctx));
        assertTrue(fires("matches(s, \"INV-\\d{4}\") and contains(s, \"inv\")", ctx));
        assertTrue(fires("cost() == budget() * 0.75", ctx));
        assertEquals(false, fires("matches(b, \".*\")", ctx));   // missing text never matches
    }

    @Test
    public void actionsApplyImmediatelyInRuleOrder() {
        FakeContext ctx = ab(1, 2);
        interpreter.execute(policy(
                "rule \"r1\" when a < b then escalate \"first\";"
                + "rule \"r2\" when escalations() == 1 then flag \"saw r1\", log \"logged\";"
                + "rule \"r3\" when escalations() == 0 then accept \"never\";"), ctx);
        assertEquals(List.of("escalate first", "flag saw r1", "note logged"), ctx.log);
    }

    @Test
    public void retryPrePassHasNoSideEffects() {
        FakeContext ctx = ab(1, 2);
        Policy p = policy("rule \"r1\" when confidence(b) < 0.9 then retry b with layout, flag \"low\";"
                + "rule \"r2\" when confidence(a) < 0.5 then retry a with layout;");
        List<Action.Retry> retries = interpreter.retryRequests(p, ctx);
        assertEquals(List.of(new Action.Retry("b", "layout")), retries);
        assertTrue(ctx.log.isEmpty());
        interpreter.execute(p, ctx);
        assertEquals(List.of("flag low"), ctx.log);   // execute applies the non-retry actions only
    }
}
