package docagent.extract;

import docagent.model.FieldType;
import docagent.model.Value;
import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Blackbox tests for ValueParser, written before the implementation (test-first).
 *
 * parseMoney partitions:
 *   digits: none / some
 *   grouping: plain "1250" / thousands separators "1,250"
 *   fraction: none / ".50"
 *   sign: positive / leading "-"
 *   surrounding text: none / currency code before "USD " / words after
 * parseDate partitions (format): ISO, d/m/yyyy, "d Month yyyy", "Month d, yyyy", "d-Mon-yyyy",
 *   impossible date (31/02), no date
 *   boundary: single-digit day and month
 * parseId: plain, with slashes, trailing punctuation, nothing usable
 * parseNumber: number followed by a unit, no number
 * parseText: leading separators, only separators
 */
public class ValueParserTest {

    private static BigDecimal money(String raw) {
        return ValueParser.parseMoney(raw).orElseThrow();
    }

    @Test
    public void moneyPlainInteger() {
        assertEquals(0, new BigDecimal("1250").compareTo(money("1250")));
    }

    @Test
    public void moneyWithThousandsSeparatorsAndCents() {
        assertEquals(0, new BigDecimal("1462.50").compareTo(money("1,462.50")));
    }

    @Test
    public void moneyWithCurrencyCodeBefore() {
        assertEquals(0, new BigDecimal("1250").compareTo(money("USD 1,250.00")));
    }

    @Test
    public void moneyNegative() {
        assertEquals(0, new BigDecimal("-500").compareTo(money("-500.00")));
    }

    @Test
    public void moneyWithoutDigitsIsEmpty() {
        assertEquals(Optional.empty(), ValueParser.parseMoney("INVOICE"));
        assertEquals(Optional.empty(), ValueParser.parseMoney(""));
    }

    @Test
    public void dateIso() {
        assertEquals(LocalDate.of(2026, 11, 2), ValueParser.parseDate("2026-11-02").orElseThrow());
    }

    @Test
    public void dateDayFirstWithSlashes() {
        assertEquals(LocalDate.of(2026, 11, 2), ValueParser.parseDate("02/11/2026").orElseThrow());
        assertEquals(LocalDate.of(2026, 1, 5), ValueParser.parseDate("5/1/2026").orElseThrow());
    }

    @Test
    public void dateWithMonthName() {
        assertEquals(LocalDate.of(2026, 11, 5), ValueParser.parseDate("5 November 2026").orElseThrow());
        assertEquals(LocalDate.of(2026, 11, 5), ValueParser.parseDate("November 5, 2026").orElseThrow());
        assertEquals(LocalDate.of(2026, 11, 5), ValueParser.parseDate("05-Nov-2026").orElseThrow());
    }

    @Test
    public void impossibleDateIsEmpty() {
        assertEquals(Optional.empty(), ValueParser.parseDate("31/02/2026"));
        assertEquals(Optional.empty(), ValueParser.parseDate("no date here"));
    }

    @Test
    public void idVariants() {
        assertEquals("INV-1001", ValueParser.parseId("INV-1001").orElseThrow());
        assertEquals("ST/2026/77", ValueParser.parseId("ST/2026/77 (old format)").orElseThrow());
        assertEquals("INV-1", ValueParser.parseId("INV-1.").orElseThrow());
        assertEquals(Optional.empty(), ValueParser.parseId(" -- "));
    }

    @Test
    public void numberFollowedByUnit() {
        assertEquals(0, BigDecimal.valueOf(30).compareTo(ValueParser.parseNumber("30 days written notice").orElseThrow()));
        assertEquals(Optional.empty(), ValueParser.parseNumber("none"));
    }

    @Test
    public void textLosesLeadingSeparators() {
        assertEquals("Acme Ltd.", ValueParser.parseText(" : Acme Ltd.  ").orElseThrow());
        assertEquals(Optional.empty(), ValueParser.parseText(" .... "));
    }

    @Test
    public void parseDispatchesOnType() {
        assertEquals(Value.number(30), ValueParser.parse("30 days", FieldType.NUMBER).orElseThrow());
        assertEquals(Value.text("INV-9"), ValueParser.parse("INV-9", FieldType.ID).orElseThrow());
        assertTrue(ValueParser.parse("xyz", FieldType.DATE).isEmpty());
    }
}
