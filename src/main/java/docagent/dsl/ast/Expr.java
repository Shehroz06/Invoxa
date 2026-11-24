package docagent.dsl.ast;

/**
 * An expression in a policy rule's condition or a {@code set} action. Expressions form an
 * immutable tree (the AST); every node is a record whose children are final.
 *
 * <p>Code as data: the interpreter, the static checker and the pretty-printer are all
 * {@link ExprVisitor}s over the same tree.
 */
public sealed interface Expr permits Literal, FieldRef, Unary, Binary, Call {

    /**
     * Double dispatch for the visitor pattern.
     *
     * @param visitor the visitor; not null
     * @param <R>     the visitor's result type
     * @return the visitor's result for this node
     */
    <R> R accept(ExprVisitor<R> visitor);
}
