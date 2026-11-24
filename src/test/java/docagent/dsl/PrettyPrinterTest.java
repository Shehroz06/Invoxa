package docagent.dsl;

import docagent.TestDocs;
import docagent.dsl.ast.Policy;
import docagent.extract.ToolRegistry;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

/**
 * "Code as data": the AST can be printed back to DSL text and re-parsed without change.
 * Partitions: each real policy; strings containing quotes, backslashes and regex escapes;
 * nested unary/binary expressions.
 */
public class PrettyPrinterTest {

    private final PolicyParser parser = new PolicyParser(ToolRegistry.standard().names());

    private void assertRoundTrip(Policy p) {
        String printed = PrettyPrinter.print(p);
        ParseOutcome again = parser.parse(printed, "printed");
        assertFalse(printed + "\n" + again.diagnostics(), again.hasErrors());
        assertEquals(p, again.policies().get(0));
    }

    @Test
    public void realPoliciesSurviveARoundTrip() {
        TestDocs.realPolicies().forEach(this::assertRoundTrip);
    }

    @Test
    public void trickyStringsAndExpressionsSurviveARoundTrip() {
        ParseOutcome o = parser.parse("policy p for T { field a : text label \"say \\\"hi\\\"\", \"back\\\\slash\\\\\" "
                + "pattern \"A\\d+\\\\\\\\\" using regex;\n"
                + "rule \"r \\\"q\\\"\" when not (not present(a)) and -(-1) < 2 - -3 then flag \"x\\\\\"; }", "t");
        assertFalse(o.diagnostics().toString(), o.hasErrors());
        assertRoundTrip(o.policies().get(0));
    }
}
