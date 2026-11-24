package docagent.dsl.ast;

import java.util.Objects;

/**
 * A reference to an extracted field (or a value computed by {@code set}) by name.
 *
 * @param name the field name; not null
 */
public record FieldRef(String name) implements Expr {

    /** Checks the name is present. */
    public FieldRef {
        Objects.requireNonNull(name, "name");
    }

    @Override
    public <R> R accept(ExprVisitor<R> visitor) {
        return visitor.visitFieldRef(this);
    }
}
