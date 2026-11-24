package docagent.dsl;

import docagent.dsl.ast.Policy;

import java.util.List;

/**
 * What came out of reading policy source: the policies that survived checking, and every
 * problem found along the way.
 *
 * @param policies    valid policies (possibly with some rules/fields left out); copied
 * @param diagnostics syntax and semantic problems in source order; copied
 */
public record ParseOutcome(List<Policy> policies, List<Diagnostic> diagnostics) {

    /** Copies both lists. */
    public ParseOutcome {
        policies = List.copyOf(policies);
        diagnostics = List.copyOf(diagnostics);
    }

    /** @return true iff any diagnostic is an ERROR */
    public boolean hasErrors() {
        return errorCount() > 0;
    }

    /** @return the number of ERROR diagnostics */
    public long errorCount() {
        return diagnostics.stream().filter(d -> d.severity() == Diagnostic.Severity.ERROR).count();
    }
}
