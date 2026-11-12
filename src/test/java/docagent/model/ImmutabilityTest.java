package docagent.model;

import org.junit.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Whitebox tests for immutability and defensive copying of the data transfer objects
 * (DocumentRecord, FieldSpec, ReviewTicket, ExtractionResult).
 *
 * Partitions for each DTO:
 *   - input collection mutated by the caller after construction (defensive copy in constructor)
 *   - collection returned by a getter mutated by the caller (unmodifiable / copy in getter)
 *   - invalid input (precondition violations raise the documented exception)
 * DocumentRecord also: one page / several pages, \n and \r\n line breaks, line index at
 * 0, 1, lineCount, lineCount+1.
 */
public class ImmutabilityTest {

    private static final Instant T0 = Instant.EPOCH;

    // ----------------------------------------------------------- DocumentRecord

    @Test
    public void documentCopiesThePageListGivenToIt() {
        List<String> pages = new ArrayList<>(List.of("a\nb", "c"));
        DocumentRecord d = new DocumentRecord("d1", "src", pages, T0);
        pages.set(0, "CHANGED");
        pages.add("extra");
        assertEquals(List.of("a\nb", "c"), d.pages());
        assertEquals("a", d.line(1));
    }

    @Test(expected = UnsupportedOperationException.class)
    public void documentPagesCannotBeChangedThroughGetter() {
        new DocumentRecord("d1", "src", List.of("a"), T0).pages().add("x");
    }

    @Test(expected = UnsupportedOperationException.class)
    public void documentLinesCannotBeChangedThroughGetter() {
        new DocumentRecord("d1", "src", List.of("a"), T0).lines().set(0, "x");
    }

    @Test
    public void linesAreNumberedAcrossPagesAndKnowTheirPage() {
        DocumentRecord d = new DocumentRecord("d1", "src", List.of("p1 l1\r\np1 l2", "p2 l1"), T0);
        assertEquals(3, d.lineCount());
        assertEquals("p1 l2", d.line(2));
        assertEquals(1, d.pageOf(2));
        assertEquals(2, d.pageOf(3));
        assertEquals(2, d.pageCount());
    }

    @Test(expected = IndexOutOfBoundsException.class)
    public void lineZeroIsOutOfRange() {
        new DocumentRecord("d1", "src", List.of("a"), T0).line(0);
    }

    @Test(expected = IndexOutOfBoundsException.class)
    public void linePastTheEndIsOutOfRange() {
        DocumentRecord d = new DocumentRecord("d1", "src", List.of("a\nb"), T0);
        d.line(d.lineCount() + 1);
    }

    @Test(expected = IllegalArgumentException.class)
    public void documentNeedsAPage() {
        new DocumentRecord("d1", "src", List.of(), T0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void documentNeedsAnId() {
        new DocumentRecord(" ", "src", List.of("a"), T0);
    }

    @Test
    public void withReceivedAtReturnsANewDocument() {
        DocumentRecord d = new DocumentRecord("d1", "src", List.of("a"), T0);
        DocumentRecord e = d.withReceivedAt(Instant.ofEpochSecond(5));
        assertEquals(T0, d.receivedAt());
        assertEquals(Instant.ofEpochSecond(5), e.receivedAt());
        assertEquals(d.lines(), e.lines());
    }

    // ----------------------------------------------------------- FieldSpec

    @Test
    public void fieldSpecCopiesLabelsAndTools() {
        List<String> labels = new ArrayList<>(List.of("Total"));
        List<String> tools = new ArrayList<>(List.of("keyword"));
        FieldSpec f = new FieldSpec("total", FieldType.MONEY, labels, null, tools);
        labels.add("Amount");
        tools.clear();
        assertEquals(List.of("Total"), f.labels());
        assertEquals(List.of("keyword"), f.tools());
    }

    @Test(expected = UnsupportedOperationException.class)
    public void fieldSpecToolsAreUnmodifiable() {
        new FieldSpec("total", FieldType.MONEY, List.of(), null, List.of("keyword")).tools().add("layout");
    }

    @Test(expected = IllegalArgumentException.class)
    public void fieldSpecRejectsInvalidRegex() {
        new FieldSpec("total", FieldType.MONEY, List.of(), "([unclosed", List.of("regex"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void fieldSpecRejectsDuplicateTools() {
        new FieldSpec("total", FieldType.MONEY, List.of(), null, List.of("regex", "regex"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void fieldSpecRejectsBadName() {
        new FieldSpec("2total", FieldType.MONEY, List.of(), null, List.of("regex"));
    }

    // ----------------------------------------------------------- ReviewTicket

    @Test
    public void reviewTicketCopiesReasons() {
        List<String> reasons = new ArrayList<>(List.of("r1"));
        ReviewTicket t = new ReviewTicket("d", "s", reasons, T0);
        reasons.add("r2");
        assertEquals(List.of("r1"), t.reasons());
    }

    @Test(expected = IllegalArgumentException.class)
    public void reviewTicketNeedsAReason() {
        new ReviewTicket("d", "s", List.of(), T0);
    }

    // ----------------------------------------------------------- ExtractionResult

    @Test
    public void resultCopiesEveryCollection() {
        Map<String, FieldValue> fields = new LinkedHashMap<>();
        FieldValue fv = new FieldValue("total", FieldType.MONEY, "10", Value.number(10), 0.9, new Evidence(1, 1, "Total 10"), "layout");
        fields.put("total", fv);
        Map<String, Value> derived = new HashMap<>();
        List<String> flags = new ArrayList<>(List.of("f"));
        ExtractionResult r = new ExtractionResult("d", "s", "INVOICE", "p", Status.APPROVED, fields, derived,
                flags, List.of(), List.of(), null, 0, "w", 0);
        fields.clear();
        derived.put("x", Value.number(1));
        flags.add("g");
        assertEquals(1, r.fields().size());
        assertTrue(r.derived().isEmpty());
        assertEquals(List.of("f"), r.flags());
    }

    @Test(expected = UnsupportedOperationException.class)
    public void resultFieldsAreUnmodifiable() {
        ExtractionResult r = new ExtractionResult("d", "s", "T", "p", Status.APPROVED, Map.of(), Map.of(),
                List.of(), List.of(), List.of(), null, 0, "w", 0);
        r.fields().put("x", null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void resultStatusMustAgreeWithEscalations() {
        new ExtractionResult("d", "s", "T", "p", Status.APPROVED, Map.of(), Map.of(),
                List.of(), List.of("needs review"), List.of(), null, 0, "w", 0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void fieldValueConfidenceMustBeAProbability() {
        new FieldValue("total", FieldType.MONEY, "10", Value.number(10), 1.2, new Evidence(1, 1, "Total 10"), "layout");
    }

    @Test(expected = IllegalArgumentException.class)
    public void fieldValueCannotBeMissing() {
        new FieldValue("total", FieldType.MONEY, "10", Value.missing(), 0.5, new Evidence(1, 1, "Total 10"), "layout");
    }
}
