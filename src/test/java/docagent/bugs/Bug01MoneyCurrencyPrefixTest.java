package docagent.bugs;

import docagent.TestDocs;
import docagent.agent.AgentRig;
import docagent.extract.ValueParser;
import docagent.model.ExtractionResult;
import docagent.model.Status;
import docagent.model.Value;
import org.junit.Test;

import java.math.BigDecimal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * BUG-01 regression tests: ValueParser.parseMoney failed on amounts written with a currency
 * prefix that contains a dot ("Rs. 18,000.00") and on lines with more than one number
 * ("800.00 plus tax 136.00."). See docs/bug-fix-log.md.
 *
 * Reproduction: with assertions on (-ea), the postcondition assertion inside parseMoney fails;
 * without -ea the amount silently comes back empty and the field is reported missing.
 */
public class Bug01MoneyCurrencyPrefixTest {

    @Test
    public void currencyPrefixWithDot() {
        assertEquals(0, new BigDecimal("18000").compareTo(ValueParser.parseMoney("Rs. 18,000.00").orElseThrow()));
    }

    @Test
    public void firstOfSeveralNumbers() {
        assertEquals(0, new BigDecimal("800").compareTo(ValueParser.parseMoney("800.00 plus tax 136.00.").orElseThrow()));
    }

    @Test
    public void initechInvoiceIsApproved() {
        ExtractionResult r = new AgentRig(1_000_000).agent.process(TestDocs.sample("invoice_initech_1003.txt"), "t");
        assertEquals(r.escalations().toString(), Status.APPROVED, r.status());
        assertEquals(Value.number(21060), r.fields().get("total").value());
    }

    @Test
    public void wayneInvoiceIsReviewedForTheRightReasons() {
        ExtractionResult r = new AgentRig(1_000_000).agent.process(TestDocs.sample("invoice_wayne_1006.txt"), "t");
        assertEquals(1, r.escalations().size());
        assertTrue(r.escalations().get(0).startsWith("[R01"));
        assertEquals(2, r.flags().size());   // R09 payment terms, R12 test vendor
        assertEquals(Value.number(936), r.fields().get("total").value());
    }
}
