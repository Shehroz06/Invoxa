package docagent.dsl.ast;

import java.util.Objects;

/**
 * A binary operator applied to two operands, e.g. {@code subtotal + tax} or {@code total > 0}.
 *
 * @param op    the operator; not null
 * @param left  the left operand; not null
 * @param right the right operand; not null
 */
public record Binary(Op op, Expr left, Expr right) implements Expr {

    /** Binary operators. */
    public enum Op {
        /** Multiplication. */ MUL("*"),
        /** Division. */ DIV("/"),
        /** Addition. */ ADD("+"),
        /** Subtraction. */ SUB("-"),
        /** Less than. */ LT("<"),
        /** Less than or equal. */ LE("<="),
        /** Greater than. */ GT(">"),
        /** Greater than or equal. */ GE(">="),
        /** Equal. */ EQ("=="),
        /** Not equal. */ NE("!="),
        /** Logical and (short-circuit). */ AND("and"),
        /** Logical or (short-circuit). */ OR("or");

        private final String symbol;

        Op(String symbol) {
            this.symbol = symbol;
        }

        /** @return the operator as written in the DSL */
        public String symbol() {
            return symbol;
        }

        /** @return true for the six comparison operators */
        public boolean isComparison() {
            return this == LT || this == LE || this == GT || this == GE || this == EQ || this == NE;
        }

        /** @return true for + - * / */
        public boolean isArithmetic() {
            return this == ADD || this == SUB || this == MUL || this == DIV;
        }

        /**
         * @param symbol an operator as written in the DSL
         * @return the operator with that symbol
         * @throws IllegalArgumentException if no operator has that symbol
         */
        public static Op fromSymbol(String symbol) {
            for (Op op : values()) {
                if (op.symbol.equals(symbol)) {
                    return op;
                }
            }
            throw new IllegalArgumentException("unknown operator " + symbol);
        }
    }

    /** Checks all parts are present. */
    public Binary {
        Objects.requireNonNull(op, "op");
        Objects.requireNonNull(left, "left");
        Objects.requireNonNull(right, "right");
    }

    @Override
    public <R> R accept(ExprVisitor<R> visitor) {
        return visitor.visitBinary(this);
    }
}
