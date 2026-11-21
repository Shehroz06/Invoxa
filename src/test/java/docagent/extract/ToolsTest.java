package docagent.extract;

import docagent.model.DocumentRecord;
import docagent.model.Evidence;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.FieldValue;
import docagent.model.Value;
import org.junit.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests for the three extraction tools, the evidence verifier and the classifier.
 *
 * RegexTool: spec has no pattern / pattern matches once / matches with different values / no match;
 *            pattern with and without a capturing group.
 * KeywordTool: value after label on the same line / on the next line / label inside a longer word
 *              (must not match) / two lines disagree / first label has no value, second does / no label.
 * LayoutTool: dot leaders / two-space gap / label not at line start (must not match) / prose line.
 * EvidenceVerifier: genuine value; line out of range; quoted text differs; raw not on line;
 *                   raw parses to a different value; wrong page.
 * DocumentClassifier: invoice, contract, neither.
 */
public class ToolsTest {

    private static DocumentRecord doc(String text) {
        return new DocumentRecord("t", "test", List.of(text), java.time.Instant.EPOCH);
    }

    private static final DocumentRecord INVOICE = doc(String.join("\n",
            "TAX INVOICE",
            "Invoice No: INV-1001",
            "Ref INV-1001 repeated",
            "Vendor:",
            "Acme Supplies Ltd.",
            "Subtotal ............ 1,250.00",
            "Tax                   212.50",
            "Total ............... 1,462.50",
            "The total amount includes tax."));

    private static FieldSpec spec(String name, FieldType type, String pattern, String... labels) {
        return new FieldSpec(name, type, List.of(labels), pattern, List.of("regex", "keyword", "layout"));
    }

    // ----------------------------------------------------------- RegexTool

    @Test
    public void regexSameValueTwiceGivesFullPrior() {
        FieldValue v = new RegexTool().extract(INVOICE, spec("no", FieldType.ID, "INV-\\d+")).orElseThrow();
        assertEquals(Value.text("INV-1001"), v.value());
        assertEquals(0.80, v.confidence(), 1e-9);
        assertEquals(2, v.evidence().line());
    }

    @Test
    public void regexDifferentValuesLowerConfidence() {
        DocumentRecord d = doc("INV-1\nINV-2");
        FieldValue v = new RegexTool().extract(d, spec("no", FieldType.ID, "INV-\\d+")).orElseThrow();
        assertEquals(Value.text("INV-1"), v.value());
        assertEquals(0.55, v.confidence(), 1e-9);
    }

    @Test
    public void regexUsesCapturingGroup() {
        FieldValue v = new RegexTool().extract(INVOICE, spec("t", FieldType.MONEY, "Total \\.+ ([\\d,.]+)")).orElseThrow();
        assertEquals(Value.number(1462.5), v.value());
        assertEquals("1,462.50", v.raw());
    }

    @Test
    public void regexWithoutPatternOrMatchFindsNothing() {
        assertTrue(new RegexTool().extract(INVOICE, spec("no", FieldType.ID, null, "Invoice No")).isEmpty());
        assertTrue(new RegexTool().extract(INVOICE, spec("no", FieldType.ID, "XYZ-\\d+")).isEmpty());
    }

    // ----------------------------------------------------------- KeywordTool

    @Test
    public void keywordValueOnSameLine() {
        FieldValue v = new KeywordTool().extract(INVOICE, spec("no", FieldType.ID, null, "Invoice No")).orElseThrow();
        assertEquals(Value.text("INV-1001"), v.value());
        assertEquals(0.85, v.confidence(), 1e-9);
    }

    @Test
    public void keywordValueOnNextLine() {
        FieldValue v = new KeywordTool().extract(INVOICE, spec("vendor", FieldType.TEXT, null, "Vendor")).orElseThrow();
        assertEquals(Value.text("Acme Supplies Ltd."), v.value());
        assertEquals(5, v.evidence().line());
    }

    @Test
    public void keywordDoesNotMatchInsideLongerWord() {
        // "Total" must not match "Subtotal"; the prose line has no amount, so only line 8 counts.
        FieldValue v = new KeywordTool().extract(INVOICE, spec("total", FieldType.MONEY, null, "Total")).orElseThrow();
        assertEquals(Value.number(1462.5), v.value());
        assertEquals(8, v.evidence().line());
        assertEquals(0.85, v.confidence(), 1e-9);
    }

    @Test
    public void keywordDisagreeingLinesLowerConfidence() {
        DocumentRecord d = doc("Total: 10\nTotal: 20");
        assertEquals(0.60, new KeywordTool().extract(d, spec("t", FieldType.MONEY, null, "Total")).orElseThrow().confidence(), 1e-9);
    }

    @Test
    public void keywordFallsThroughToNextLabel() {
        FieldValue v = new KeywordTool().extract(INVOICE, spec("t", FieldType.MONEY, null, "Amount Due", "Total")).orElseThrow();
        assertEquals(Value.number(1462.5), v.value());
    }

    @Test
    public void keywordWithoutLabelFindsNothing() {
        assertTrue(new KeywordTool().extract(INVOICE, spec("d", FieldType.DATE, null, "Due Date")).isEmpty());
    }

    // ----------------------------------------------------------- LayoutTool

    @Test
    public void layoutReadsDotLeaderAndGapRows() {
        LayoutTool tool = new LayoutTool();
        assertEquals(Value.number(1250), tool.extract(INVOICE, spec("s", FieldType.MONEY, null, "Subtotal")).orElseThrow().value());
        FieldValue tax = tool.extract(INVOICE, spec("tax", FieldType.MONEY, null, "Tax")).orElseThrow();
        assertEquals(Value.number(212.5), tax.value());
        assertEquals(0.95, tax.confidence(), 1e-9);
    }

    @Test
    public void layoutIgnoresProseAndLabelsNotAtLineStart() {
        DocumentRecord d = doc("The Total is 5 dollars\nGrand Total ...... 9");
        assertTrue(new LayoutTool().extract(d, spec("t", FieldType.MONEY, null, "Total")).isEmpty());
    }

    // ----------------------------------------------------------- EvidenceVerifier

    private static FieldValue claim(int page, int line, String snippet, String raw, Value value) {
        return new FieldValue("total", FieldType.MONEY, raw, value, 0.9, new Evidence(page, line, snippet), "test");
    }

    @Test
    public void verifierAcceptsGenuineEvidence() {
        FieldValue real = new LayoutTool().extract(INVOICE, spec("t", FieldType.MONEY, null, "Total")).orElseThrow();
        assertEquals(Optional.empty(), new EvidenceVerifier().check(INVOICE, real));
    }

    @Test
    public void verifierRejectsFabricatedEvidence() {
        EvidenceVerifier v = new EvidenceVerifier();
        String line8 = INVOICE.line(8);
        assertTrue(v.check(INVOICE, claim(1, 99, line8, "1,462.50", Value.number(1462.5))).isPresent());       // no such line
        assertTrue(v.check(INVOICE, claim(1, 8, "Total 9,999.00", "9,999.00", Value.number(9999))).isPresent()); // misquoted
        assertTrue(v.check(INVOICE, claim(1, 8, line8, "9,999.00", Value.number(9999))).isPresent());          // raw not on line
        assertTrue(v.check(INVOICE, claim(1, 8, line8, "1,462.50", Value.number(1000))).isPresent());          // wrong value
        assertTrue(v.check(INVOICE, claim(2, 8, line8, "1,462.50", Value.number(1462.5))).isPresent());        // wrong page
    }

    // ----------------------------------------------------------- DocumentClassifier

    @Test
    public void classifierRecognisesTypes() {
        DocumentClassifier c = DocumentClassifier.standard();
        assertEquals("INVOICE", c.classify(INVOICE));
        assertEquals("CONTRACT", c.classify(doc("SERVICE AGREEMENT\nEffective Date: 2026-01-01\nGoverning Law: X")));
        assertEquals(DocumentClassifier.UNKNOWN, c.classify(doc("Lunch menu for Friday")));
    }

    @Test
    public void dateFieldViaKeywordWithMonthName() {
        DocumentRecord d = doc("Commencement Date: 1 March 2026");
        FieldValue v = new KeywordTool().extract(d, spec("s", FieldType.DATE, null, "Commencement Date")).orElseThrow();
        assertEquals(Value.date(LocalDate.of(2026, 3, 1)), v.value());
        assertFalse(v.raw().isBlank());
    }
}
