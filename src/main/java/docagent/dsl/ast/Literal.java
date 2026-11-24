package docagent.dsl.ast;

import docagent.model.Value;

import java.util.Objects;

/**
 * A constant: number, string, date or boolean.
 *
 * @param value the constant; not null and not MISSING
 */
public record Literal(Value value) implements Expr {

    /** @throws IllegalArgumentException if value is MISSING */
    public Literal {
        Objects.requireNonNull(value, "value");
        if (value.isMissing()) {
            throw new IllegalArgumentException("a literal cannot be MISSING");
        }
    }

    @Override
    public <R> R accept(ExprVisitor<R> visitor) {
        return visitor.visitLiteral(this);
    }
}
