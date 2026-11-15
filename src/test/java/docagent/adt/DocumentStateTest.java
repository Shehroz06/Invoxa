package docagent.adt;

import docagent.model.Evidence;
import docagent.model.ExtractionResult;
import docagent.model.FieldType;
import docagent.model.FieldValue;
import docagent.model.Status;
import docagent.model.Value;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests for the DocumentState ADT (run with -ea so checkRep() runs on every call).
 *
 * charge(): cost 0 / within budget / exactly the remaining budget (boundary) / one more than the
 *           remaining budget / negative.
 * putField(): new field / replacing a field / name clashes with a derived value.
 * setDerived(): new / clashes with a field / MISSING value.
 * flag/escalate/note: first message / duplicate message / blank message.
 * status(): no messages / escalation only / rejection (+ escalation): rejection wins.
 * Rep exposure (whitebox): mutating what getters return must not change the state;
 *           snapshot() must not change when the state changes later.
 */
public class DocumentStateTest {

    private static FieldValue fv(String name, double conf) {
        return new FieldValue(name, FieldType.MONEY, "10", Value.number(10), conf, new Evidence(1, 1, "x 10"), "keyword");
    }

    @Test
    public void chargeUpToExactlyTheBudget() {
        DocumentState s = new DocumentState("d", 3000);
        s.charge(0);
        s.charge(1000);
        assertTrue(s.canAfford(2000));
        s.charge(2000);
        assertEquals(3000, s.spentMillis());
        assertEquals(0, s.remainingMillis());
        assertFalse(s.canAfford(1));
    }

    @Test
    public void chargeOverBudgetIsRefusedAndChangesNothing() {
        DocumentState s = new DocumentState("d", 1000);
        s.charge(500);
        try {
            s.charge(501);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertEquals(500, s.spentMillis());
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void negativeChargeIsRefused() {
        new DocumentState("d", 1000).charge(-1);
    }

    @Test
    public void putFieldReplacesEarlierValue() {
        DocumentState s = new DocumentState("d", 0);
        s.putField(fv("total", 0.85));
        s.putField(fv("total", 0.95));
        assertEquals(0.95, s.field("total").orElseThrow().confidence(), 1e-9);
        assertEquals(1, s.fields().size());
    }

    @Test(expected = IllegalArgumentException.class)
    public void derivedValueCannotOverwriteAField() {
        DocumentState s = new DocumentState("d", 0);
        s.putField(fv("total", 0.9));
        s.setDerived("total", Value.number(1));
    }

    @Test(expected = IllegalArgumentException.class)
    public void derivedValueCannotBeMissing() {
        new DocumentState("d", 0).setDerived("x", Value.missing());
    }

    @Test
    public void valueOfLooksAtFieldsThenDerivedThenMissing() {
        DocumentState s = new DocumentState("d", 0);
        s.putField(fv("total", 0.9));
        s.setDerived("days", Value.number(30));
        assertEquals(Value.number(10), s.valueOf("total"));
        assertEquals(Value.number(30), s.valueOf("days"));
        assertTrue(s.valueOf("nothing").isMissing());
    }

    @Test
    public void duplicateMessagesAreRecordedOnce() {
        DocumentState s = new DocumentState("d", 0);
        s.flag("f");
        s.flag("f");
        s.escalate("e");
        s.escalate("e");
        assertEquals(List.of("f"), s.flags());
        assertEquals(List.of("e"), s.escalations());
    }

    @Test(expected = IllegalArgumentException.class)
    public void blankMessageIsRefused() {
        new DocumentState("d", 0).flag("  ");
    }

    @Test
    public void statusFollowsRejectionThenEscalation() {
        DocumentState s = new DocumentState("d", 0);
        assertEquals(Status.APPROVED, s.status());
        s.escalate("check me");
        assertEquals(Status.NEEDS_REVIEW, s.status());
        s.reject("bad");
        s.reject("ignored second reason");
        assertEquals(Status.REJECTED, s.status());
        assertEquals("bad", s.snapshot("s", "T", "p", "w", 0).rejection().orElseThrow());
    }

    @Test
    public void gettersDoNotExposeTheRep() {
        DocumentState s = new DocumentState("d", 0);
        s.putField(fv("total", 0.9));
        s.flag("f");
        Map<String, FieldValue> fields = s.fields();
        fields.clear();
        assertEquals(1, s.fields().size());
        try {
            s.flags().add("sneaky");
            fail("flags() must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
            assertEquals(List.of("f"), s.flags());
        }
    }

    @Test
    public void snapshotIsIndependentOfLaterChanges() {
        DocumentState s = new DocumentState("d", 1000);
        s.putField(fv("total", 0.9));
        ExtractionResult r = s.snapshot("s", "INVOICE", "p", "w", 1);
        s.escalate("later");
        s.putField(fv("tax", 0.9));
        s.charge(100);
        assertEquals(Status.APPROVED, r.status());
        assertEquals(1, r.fields().size());
        assertEquals(0, r.costMillis());
    }
}
