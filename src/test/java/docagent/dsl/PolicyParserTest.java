package docagent.dsl;

import docagent.TestDocs;
import docagent.dsl.ast.Action;
import docagent.dsl.ast.Binary;
import docagent.dsl.ast.Call;
import docagent.dsl.ast.Expr;
import docagent.dsl.ast.FieldRef;
import docagent.dsl.ast.Literal;
import docagent.dsl.ast.Policy;
import docagent.dsl.ast.Rule;
import docagent.dsl.ast.Unary;
import docagent.extract.ToolRegistry;
import docagent.model.FieldType;
import docagent.model.Value;
import org.junit.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests for the DSL front end (ANTLR grammar + AstBuilder visitor + PolicyValidator).
 *
 * Valid input partitions: empty file; minimal policy (defaults for budget/threshold); every
 *   field clause; every action kind; every literal kind; comments; string escapes.
 * Precedence/associativity: * over +, + over comparison, comparison over not, not over and,
 *   and over or; left associativity of -; unary minus.
 * Syntax errors (recovery): missing ';' after a field (token inserted, field kept); incomplete
 *   expression (rule dropped, next rule kept); stray character from the lexer.
 * Semantic errors: unknown field, unknown function, wrong arity, non-field argument to
 *   confidence(), unknown tool in field / retry, set onto a field, bad threshold, duplicate policy type.
 * Real files: policies/invoice.policy and policies/contract.policy parse with no errors.
 */
public class PolicyParserTest {

    private final PolicyParser parser = new PolicyParser(ToolRegistry.standard().names());

    private ParseOutcome parse(String src) {
        return parser.parse(src, "test");
    }

    private Policy only(String src) {
        ParseOutcome o = parse(src);
        assertEquals("diagnostics: " + o.diagnostics(), 0, o.errorCount());
        assertEquals(1, o.policies().size());
        return o.policies().get(0);
    }

    private Expr cond(String condition) {
        Policy p = only("policy p for T { field a : number using keyword; field b : number using keyword;"
                + " field c : number using keyword; rule \"r\" when " + condition + " then flag \"x\"; }");
        return p.rules().get(0).condition();
    }

    private static FieldRef f(String n) {
        return new FieldRef(n);
    }

    private static Literal n(long v) {
        return new Literal(Value.number(v));
    }

    // ----------------------------------------------------------- valid input

    @Test
    public void emptyInputHasNoPoliciesAndNoErrors() {
        ParseOutcome o = parse("  // nothing here\n");
        assertTrue(o.policies().isEmpty());
        assertFalse(o.hasErrors());
    }

    @Test
    public void minimalPolicyGetsDefaults() {
        Policy p = only("policy p for RECEIPT { field n : id using regex; }");
        assertEquals("p", p.name());
        assertEquals("RECEIPT", p.docType());
        assertEquals(5000, p.budgetMillis());
        assertEquals(0.8, p.threshold(), 1e-9);
    }

    @Test
    public void fieldClausesAreAllRead() {
        Policy p = only("policy p for T { budget 2.5; threshold 0.9;\n"
                + "  field total : money label \"Total\", \"Amount \\\"Due\\\"\" pattern \"\\d+\" using keyword, layout; }");
        assertEquals(2500, p.budgetMillis());
        assertEquals(0.9, p.threshold(), 1e-9);
        var f = p.fields().get(0);
        assertEquals(FieldType.MONEY, f.type());
        assertEquals(List.of("Total", "Amount \"Due\""), f.labels());
        assertEquals("\\d+", f.pattern().orElseThrow());
        assertEquals(List.of("keyword", "layout"), f.tools());
    }

    @Test
    public void everyActionKindIsBuilt() {
        Policy p = only("policy p for T { field a : money using keyword;\n"
                + "rule \"r\" when true then escalate \"e\", flag \"f\", reject \"r\", accept, accept \"ok\",\n"
                + "  retry a with layout, set d = a * 2, log \"l\"; }");
        List<Action> actions = p.rules().get(0).actions();
        assertEquals(List.of(new Action.Escalate("e"), new Action.Flag("f"), new Action.Reject("r"),
                new Action.Accept(""), new Action.Accept("ok"), new Action.Retry("a", "layout"),
                new Action.SetVar("d", new Binary(Binary.Op.MUL, f("a"), n(2))), new Action.Log("l")), actions);
    }

    @Test
    public void literalsOfEveryKind() {
        assertEquals(new Binary(Binary.Op.EQ, f("a"), new Literal(Value.date(LocalDate.of(2026, 1, 31)))), cond("a == 2026-01-31"));
        assertEquals(new Binary(Binary.Op.EQ, f("a"), new Literal(Value.text("x"))), cond("a == \"x\""));
        assertEquals(new Binary(Binary.Op.EQ, f("a"), new Literal(Value.number(0.25))), cond("a == 0.25"));
        assertEquals(new Literal(Value.bool(false)), cond("false"));
    }

    // ----------------------------------------------------------- precedence

    @Test
    public void multiplicationBindsTighterThanAddition() {
        assertEquals(new Binary(Binary.Op.GT, new Binary(Binary.Op.ADD, f("a"), new Binary(Binary.Op.MUL, f("b"), f("c"))), n(1)),
                cond("a + b * c > 1"));
    }

    @Test
    public void subtractionIsLeftAssociative() {
        assertEquals(new Binary(Binary.Op.GT, new Binary(Binary.Op.SUB, new Binary(Binary.Op.SUB, f("a"), f("b")), f("c")), n(0)),
                cond("a - b - c > 0"));
    }

    @Test
    public void notAppliesToTheWholeComparison() {
        assertEquals(new Unary(Unary.Op.NOT, new Binary(Binary.Op.LT, f("a"), f("b"))), cond("not a < b"));
    }

    @Test
    public void andBindsTighterThanOr() {
        Expr lt = new Binary(Binary.Op.LT, f("a"), n(1));
        Expr gt = new Binary(Binary.Op.GT, f("b"), n(2));
        Expr eq = new Binary(Binary.Op.EQ, f("c"), n(3));
        assertEquals(new Binary(Binary.Op.OR, lt, new Binary(Binary.Op.AND, gt, eq)), cond("a < 1 or b > 2 and c == 3"));
    }

    @Test
    public void unaryMinusAndCalls() {
        assertEquals(new Binary(Binary.Op.LT, new Binary(Binary.Op.MUL, new Unary(Unary.Op.NEG, f("a")), f("b")),
                new Call("abs", List.of(f("c")))), cond("-a * b < abs(c)"));
        assertEquals(new Binary(Binary.Op.GT, new Call("cost", List.of()), new Call("budget", List.of())), cond("cost() > budget()"));
    }

    // ----------------------------------------------------------- syntax errors and recovery

    @Test
    public void missingSemicolonIsReportedButFieldIsKept() {
        ParseOutcome o = parse("policy p for T { field a : id using regex\n rule \"r\" when missing(a) then flag \"x\"; }");
        assertTrue(o.hasErrors());
        assertTrue(o.diagnostics().get(0).message().contains("missing ';'"));
        Policy p = o.policies().get(0);
        assertEquals(1, p.fields().size());
        assertEquals(1, p.rules().size());
    }

    @Test
    public void brokenRuleIsDroppedAndNextRuleKept() {
        ParseOutcome o = parse("policy p for T { field a : money using keyword;\n"
                + "rule \"bad\" when a > then flag \"x\";\n"
                + "rule \"good\" when a > 1 then flag \"y\"; }");
        assertTrue(o.hasErrors());
        List<Rule> rules = o.policies().get(0).rules();
        assertEquals(1, rules.size());
        assertEquals("good", rules.get(0).name());
    }

    @Test
    public void strayCharacterIsAnErrorNotACrash() {
        ParseOutcome o = parse("policy p for T { field a : money using keyword; @ rule \"r\" when a > 1 then flag \"y\"; }");
        assertTrue(o.hasErrors());
        assertEquals(1, o.policies().size());
    }

    @Test
    public void garbageInputNeverThrows() {
        for (String junk : List.of("policy", "policy p for", "}}}{{{", "rule \"x\" when then;", "policy p for T { field }")) {
            parse(junk);   // must not throw
        }
    }

    // ----------------------------------------------------------- semantic errors

    private void assertRuleRejected(String condition, String messagePart) {
        ParseOutcome o = parse("policy p for T { field a : money using keyword;\n rule \"r\" when " + condition + " then flag \"x\"; }");
        assertTrue(o.policies().get(0).rules().isEmpty());
        assertTrue(o.diagnostics().toString(), o.diagnostics().stream().anyMatch(d -> d.message().contains(messagePart)));
    }

    @Test
    public void unknownNamesAndBadCallsAreRejected() {
        assertRuleRejected("b > 1", "unknown field 'b'");
        assertRuleRejected("sqrt(a) > 1", "unknown function 'sqrt'");
        assertRuleRejected("abs(a, a) > 1", "takes 1 argument");
        assertRuleRejected("confidence(a + 1) < 0.5", "needs a field name");
        assertRuleRejected("matches(a, \"([\")", "invalid regular expression");
    }

    @Test
    public void unknownToolsAreRejected() {
        ParseOutcome o = parse("policy p for T { field a : money using ocr; field b : money using ocr, layout;\n"
                + " rule \"r\" when b > 1 then retry b with magic; }");
        Policy p = o.policies().get(0);
        assertEquals(1, p.fields().size());
        assertEquals(List.of("layout"), p.fields().get(0).tools());
        assertTrue(p.rules().isEmpty());
        assertEquals(4, o.errorCount());
    }

    @Test
    public void setCannotOverwriteAField() {
        ParseOutcome o = parse("policy p for T { field a : money using keyword; rule \"r\" when true then set a = 1; }");
        assertTrue(o.policies().get(0).rules().isEmpty());
    }

    @Test
    public void derivedNamesMayBeUsedByOtherRules() {
        Policy p = only("policy p for T { field a : money using keyword;\n"
                + " rule \"r1\" when present(a) then set double_a = a * 2;\n"
                + " rule \"r2\" when double_a > 10 then flag \"big\"; }");
        assertEquals(2, p.rules().size());
    }

    @Test
    public void badThresholdAndDuplicateTypeAreReported() {
        ParseOutcome o = parse("policy p for T { threshold 1.5; field a : id using regex; }\n"
                + "policy q for T { field a : id using regex; }");
        assertEquals(1, o.policies().size());
        assertEquals(0.8, o.policies().get(0).threshold(), 1e-9);
        assertEquals(2, o.errorCount());
    }

    // ----------------------------------------------------------- the real policies

    @Test
    public void realPolicyFilesParseCleanly() {
        List<Policy> ps = TestDocs.realPolicies();
        assertEquals(2, ps.size());
        Policy invoice = ps.stream().filter(p -> p.docType().equals("INVOICE")).findFirst().orElseThrow();
        Policy contract = ps.stream().filter(p -> p.docType().equals("CONTRACT")).findFirst().orElseThrow();
        assertEquals(7, invoice.fields().size());
        assertEquals(17, invoice.rules().size());   // 15 original + R16/R17 anomaly rules (Phase 4)
        assertEquals(9, contract.fields().size());
        assertEquals(12, contract.rules().size());
    }
}
