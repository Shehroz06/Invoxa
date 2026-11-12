package docagent.model;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Testing strategy for Value.
 * Partition on kind: NUMBER, TEXT, DATE, BOOL, MISSING.
 * NUMBER: integer, decimal, same number with different trailing zeros, double input finite / NaN.
 * Accessors: matching kind, mismatching kind (IllegalStateException).
 * equals: same kind+payload, different kind, different payload.
 */
public class ValueTest {

    @Test
    public void numbersThatDifferOnlyInTrailingZerosAreEqual() {
        assertEquals(Value.number(new BigDecimal("1.50")), Value.number(new BigDecimal("1.5")));
        assertEquals(Value.number(new BigDecimal("100.00")).hashCode(), Value.number(100).hashCode());
        assertEquals("100", Value.number(new BigDecimal("100.00")).render());
    }

    @Test
    public void eachKindRendersReadably() {
        assertEquals("0.95", Value.number(0.95).render());
        assertEquals("Acme", Value.text("Acme").render());
        assertEquals("2026-11-02", Value.date(LocalDate.of(2026, 11, 2)).render());
        assertEquals("true", Value.bool(true).render());
        assertEquals("missing", Value.missing().render());
    }

    @Test
    public void accessorsReturnPayloadOfMatchingKind() {
        assertEquals(0, new BigDecimal("12.5").compareTo(Value.number(12.5).asNumber()));
        assertEquals("x", Value.text("x").asText());
        assertEquals(LocalDate.of(2026, 1, 1), Value.date(LocalDate.of(2026, 1, 1)).asDate());
        assertTrue(Value.bool(true).asBool());
        assertTrue(Value.missing().isMissing());
        assertFalse(Value.number(1).isMissing());
    }

    @Test(expected = IllegalStateException.class)
    public void accessorOfWrongKindThrows() {
        Value.text("12").asNumber();
    }

    @Test(expected = IllegalArgumentException.class)
    public void nanIsRejected() {
        Value.number(Double.NaN);
    }

    @Test
    public void equalityDependsOnKindAndPayload() {
        assertNotEquals(Value.text("1"), Value.number(1));
        assertNotEquals(Value.number(1), Value.number(2));
        assertSame(Value.missing(), Value.missing());
        assertSame(Value.bool(false), Value.bool(false));
    }
}
