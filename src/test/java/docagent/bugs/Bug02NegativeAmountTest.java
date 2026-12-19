package docagent.bugs;

import docagent.TestDocs;
import docagent.agent.AgentRig;
import docagent.extract.KeywordTool;
import docagent.extract.ValueParser;
import docagent.model.ExtractionResult;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.Status;
import docagent.model.Value;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * BUG-02 regression tests: the keyword tool dropped the minus sign of negative amounts
 * ("Subtotal ...... -500.00" was read as 500), because stripSeparators treated '-' as a
 * separator. See docs/bug-fix-log.md.
 */
public class Bug02NegativeAmountTest {

    @Test
    public void stripSeparatorsKeepsAMinusSignBeforeADigit() {
        assertEquals("-500.00", ValueParser.stripSeparators(" ......... -500.00"));
        assertEquals("INV-1", ValueParser.stripSeparators(" - INV-1"));   // a dash used as a separator still goes
    }

    @Test
    public void keywordToolReadsNegativeAmount() {
        FieldSpec spec = new FieldSpec("subtotal", FieldType.MONEY, List.of("Subtotal"), null, List.of("keyword"));
        assertEquals(Value.number(-500), new KeywordTool().extract(TestDocs.doc("Subtotal ........ -500.00"), spec).orElseThrow().value());
    }

    @Test
    public void creditNoteIsRejectedOnlyForItsNegativeTotal() {
        ExtractionResult r = new AgentRig(1_000_000).agent.process(TestDocs.sample("invoice_hooli_1007.txt"), "t");
        assertEquals(Status.REJECTED, r.status());
        assertTrue(r.rejection().orElseThrow().startsWith("[R07"));
        assertTrue("totals reconcile, so R05 must not fire: " + r.escalations(), r.escalations().isEmpty());
    }
}
