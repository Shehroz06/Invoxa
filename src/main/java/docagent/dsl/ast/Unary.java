package docagent.dsl.ast;

import java.util.Objects;

/**
 * A prefix operator applied to one operand: {@code not e} or {@code -e}.
 *
 * @param op      the operator; not null
 * @param operand the operand; not null
 */
public record Unary(Op op, Expr operand) implements Expr {

    /** Unary operators. */
    public enum Op {
        /** Logical negation. */
        NOT("not"),
        /** Arithmetic negation. */
        NEG("-");

        private final String symbol;

        Op(String symbol) {
            this.symbol = symbol;
        }

        /** @return the operator as written in the DSL */
        public String symbol() {
            return symbol;
        }
    }

    /** Checks both parts are present. */
    public Unary {
        Objects.requireNonNull(op, "op");
        Objects.requireNonNull(operand, "operand");
    }

    @Override
    public <R> R accept(ExprVisitor<R> visitor) {
        return visitor.visitUnary(this);
    }
}
