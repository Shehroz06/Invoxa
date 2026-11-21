package docagent.extract;

import docagent.model.FieldType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Decides which extraction tools to run for a field, using a recursive search over subsets of
 * the allowed tools. Tools are treated as independent: a set of tools with priors p1..pk finds
 * the right value with combined confidence 1 - (1-p1)(1-p2)...(1-pk).
 *
 * <p><b>Recursion.</b> {@code explore(i, chosen, cost, miss)} decides about tool i:
 * <ul>
 *   <li>Base case 1: the tools chosen so far already reach the threshold. Record the plan and
 *       stop, because adding more tools can only add cost.</li>
 *   <li>Base case 2: i == number of tools. Nothing left to decide.</li>
 *   <li>Recursive case: explore with tool i included (if affordable), then without it.</li>
 * </ul>
 * <b>Termination:</b> every recursive call is made with i + 1, and i can never exceed the
 * number of tools n, where base case 2 stops. So the recursion depth is at most n and there
 * are at most 2^(n+1) - 1 calls. Policies allow a handful of tools per field, so n is tiny.
 *
 * <p>Thread safety: the planner has no fields; each call builds its own Search object.
 */
public final class ToolPlanner {

    private static final double EPS = 1e-9;

    /**
     * Result of planning.
     *
     * @param tools              the tools to run, cheapest first (ties keep policy order)
     * @param expectedConfidence combined prior confidence of the tools
     * @param costMillis         total cost of the tools
     * @param meetsThreshold     whether expectedConfidence reaches the threshold
     * @param searchCalls        how many recursive calls the search made
     */
    public record Plan(List<ExtractionTool> tools, double expectedConfidence, long costMillis,
                       boolean meetsThreshold, int searchCalls) {
        /** Copies the tool list. */
        public Plan {
            tools = List.copyOf(tools);
        }
    }

    /**
     * Plans which tools to run for one field.
     *
     * @param candidates   tools allowed for the field, in the policy's preference order; no duplicates
     * @param type         the field type (selects each tool's prior)
     * @param threshold    required combined confidence; requires 0 <= threshold <= 1
     * @param budgetMillis credits available, in thousandths; requires budgetMillis >= 0
     * @return if some affordable subset of candidates reaches the threshold: the cheapest such
     *         subset (among equally cheap ones, the most confident), with meetsThreshold = true.
     *         Otherwise: the affordable subset with the highest combined confidence (cheapest
     *         among equals), with meetsThreshold = false. "Affordable" means total cost <= budgetMillis.
     *         A threshold of 0 is met by the empty plan.
     * @throws IllegalArgumentException if threshold or budgetMillis is out of range
     */
    public Plan plan(List<ExtractionTool> candidates, FieldType type, double threshold, long budgetMillis) {
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(type, "type");
        if (!(threshold >= 0 && threshold <= 1)) {
            throw new IllegalArgumentException("threshold must be in [0,1]: " + threshold);
        }
        if (budgetMillis < 0) {
            throw new IllegalArgumentException("budget must be >= 0");
        }
        Search search = new Search(List.copyOf(candidates), type, threshold, budgetMillis);
        search.explore(0, new ArrayList<>(), 0L, 1.0);
        return search.result();
    }

    private static final class Search {
        private final List<ExtractionTool> tools;
        private final FieldType type;
        private final double threshold;
        private final long budget;

        private List<ExtractionTool> meeting;           // best plan reaching the threshold, or null
        private long meetingCost = Long.MAX_VALUE;
        private double meetingConf;
        private List<ExtractionTool> fallback = List.of();
        private long fallbackCost;
        private double fallbackConf;
        private int calls;

        Search(List<ExtractionTool> tools, FieldType type, double threshold, long budget) {
            this.tools = tools;
            this.type = type;
            this.threshold = threshold;
            this.budget = budget;
        }

        void explore(int i, List<ExtractionTool> chosen, long cost, double miss) {
            calls++;
            double conf = 1.0 - miss;
            if (conf > fallbackConf + EPS || (Math.abs(conf - fallbackConf) <= EPS && cost < fallbackCost)) {
                fallback = List.copyOf(chosen);
                fallbackConf = conf;
                fallbackCost = cost;
            }
            // Base case 1: threshold reached; more tools would only cost more.
            if (conf + EPS >= threshold) {
                if (cost < meetingCost || (cost == meetingCost && conf > meetingConf + EPS)) {
                    meeting = List.copyOf(chosen);
                    meetingCost = cost;
                    meetingConf = conf;
                }
                return;
            }
            // Base case 2: no tools left to decide about.
            if (i == tools.size()) {
                return;
            }
            // Pruning: this branch already costs at least as much as a plan that works.
            if (meeting != null && cost >= meetingCost) {
                return;
            }
            ExtractionTool tool = tools.get(i);
            // Recursive case A: use tool i, if we can pay for it.
            if (cost + tool.costMillis() <= budget) {
                chosen.add(tool);
                explore(i + 1, chosen, cost + tool.costMillis(), miss * (1.0 - tool.prior(type)));
                chosen.remove(chosen.size() - 1);
            }
            // Recursive case B: skip tool i.
            explore(i + 1, chosen, cost, miss);
        }

        Plan result() {
            boolean meets = meeting != null;
            List<ExtractionTool> picked = new ArrayList<>(meets ? meeting : fallback);
            picked.sort(Comparator.comparingLong(ExtractionTool::costMillis));   // stable: ties keep policy order
            return new Plan(picked, meets ? meetingConf : fallbackConf, meets ? meetingCost : fallbackCost, meets, calls);
        }
    }
}
