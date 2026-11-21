package docagent.extract;

import docagent.model.DocumentRecord;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.FieldValue;
import org.junit.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests for the recursive ToolPlanner.
 *
 * Partitions:
 *   number of candidate tools: 0, 1, several
 *   threshold reachable by: the empty plan (threshold 0) / one tool / only a combination / nothing
 *   budget: 0, enough for some tools, enough for all
 *   cheapest sufficient tool is: first in policy order / later in policy order
 * Termination: the number of recursive calls never exceeds 2^(n+1) - 1.
 */
public class ToolPlannerTest {

    private static ExtractionTool tool(String name, long cost, double prior) {
        return new ExtractionTool() {
            @Override public String name() { return name; }
            @Override public long costMillis() { return cost; }
            @Override public double prior(FieldType type) { return prior; }
            @Override public Optional<FieldValue> extract(DocumentRecord doc, FieldSpec spec) { return Optional.empty(); }
            @Override public String toString() { return name; }
        };
    }

    private static final ExtractionTool CHEAP = tool("cheap", 500, 0.6);
    private static final ExtractionTool MID = tool("mid", 1000, 0.85);
    private static final ExtractionTool DEAR = tool("dear", 2000, 0.95);
    private final ToolPlanner planner = new ToolPlanner();

    @Test
    public void noCandidatesGivesEmptyPlanThatMissesThreshold() {
        ToolPlanner.Plan p = planner.plan(List.of(), FieldType.MONEY, 0.8, 10_000);
        assertTrue(p.tools().isEmpty());
        assertFalse(p.meetsThreshold());
    }

    @Test
    public void zeroThresholdIsMetByTheEmptyPlan() {
        ToolPlanner.Plan p = planner.plan(List.of(CHEAP, MID), FieldType.MONEY, 0.0, 10_000);
        assertTrue(p.meetsThreshold());
        assertTrue(p.tools().isEmpty());
    }

    @Test
    public void picksCheapestSingleToolThatIsGoodEnough() {
        ToolPlanner.Plan p = planner.plan(List.of(DEAR, MID, CHEAP), FieldType.MONEY, 0.8, 10_000);
        assertEquals(List.of(MID), p.tools());
        assertEquals(1000, p.costMillis());
        assertTrue(p.meetsThreshold());
    }

    @Test
    public void combinesToolsWhenNoSingleToolIsEnough() {
        // dear alone reaches 0.95 for 2.0 credits, but cheap+mid reach 1 - 0.4*0.15 = 0.94 for
        // only 1.5 credits, so the cheapest plan reaching 0.93 is cheap+mid.
        ToolPlanner.Plan p = planner.plan(List.of(DEAR, MID, CHEAP), FieldType.MONEY, 0.93, 10_000);
        assertEquals(List.of(CHEAP, MID), p.tools());   // ordered by cost
        assertEquals(1500, p.costMillis());
        assertEquals(0.94, p.expectedConfidence(), 1e-9);
    }

    @Test
    public void unreachableThresholdGivesMostConfidentAffordablePlan() {
        ToolPlanner.Plan p = planner.plan(List.of(CHEAP, MID), FieldType.MONEY, 0.99, 1_000);
        assertFalse(p.meetsThreshold());
        assertEquals(List.of(MID), p.tools());   // only one of them fits in 1.0 credit; mid is more confident
    }

    @Test
    public void zeroBudgetAffordsNothing() {
        ToolPlanner.Plan p = planner.plan(List.of(CHEAP), FieldType.MONEY, 0.5, 0);
        assertTrue(p.tools().isEmpty());
        assertFalse(p.meetsThreshold());
    }

    @Test
    public void recursionIsBoundedByTwoToTheNPlusOne() {
        List<ExtractionTool> many = List.of(tool("a", 100, 0.1), tool("b", 100, 0.1), tool("c", 100, 0.1),
                tool("d", 100, 0.1), tool("e", 100, 0.1), tool("f", 100, 0.1));
        ToolPlanner.Plan p = planner.plan(many, FieldType.TEXT, 0.999, 1_000_000);
        assertTrue(p.searchCalls() <= (1 << (many.size() + 1)) - 1);
        assertEquals(6, p.tools().size());   // all six still only reach 1 - 0.9^6 = 0.47
    }

    @Test(expected = IllegalArgumentException.class)
    public void thresholdAboveOneIsRejected() {
        planner.plan(List.of(CHEAP), FieldType.MONEY, 1.5, 100);
    }
}
