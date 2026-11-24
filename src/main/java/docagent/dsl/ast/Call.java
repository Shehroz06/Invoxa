package docagent.dsl.ast;

import java.util.List;
import java.util.Objects;

/**
 * A call to a built-in function, e.g. {@code days_between(invoice_date, due_date)}.
 *
 * @param function the function name; not null
 * @param args     the arguments, copied defensively; not null
 */
public record Call(String function, List<Expr> args) implements Expr {

    /** Copies the argument list so the node is immutable. */
    public Call {
        Objects.requireNonNull(function, "function");
        args = List.copyOf(args);
    }

    @Override
    public <R> R accept(ExprVisitor<R> visitor) {
        return visitor.visitCall(this);
    }
}
