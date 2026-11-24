package docagent.dsl.ast;

import java.util.List;
import java.util.Objects;

/**
 * One business rule: {@code rule "name" when condition then action, action;}.
 *
 * @param name      the rule's name; not null
 * @param condition when the rule fires; not null
 * @param actions   what it does, in order; non-empty, copied defensively
 */
public record Rule(String name, Expr condition, List<Action> actions) {

    /** @throws IllegalArgumentException if actions is empty */
    public Rule {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(condition, "condition");
        actions = List.copyOf(actions);
        if (actions.isEmpty()) {
            throw new IllegalArgumentException("rule " + name + " has no actions");
        }
    }
}
