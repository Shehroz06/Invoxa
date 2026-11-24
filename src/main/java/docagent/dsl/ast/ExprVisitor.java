package docagent.dsl.ast;

/**
 * Operation over the expression AST (visitor pattern).
 *
 * @param <R> result type of the operation
 */
public interface ExprVisitor<R> {

    /** @param e a literal @return the result for e */
    R visitLiteral(Literal e);

    /** @param e a field reference @return the result for e */
    R visitFieldRef(FieldRef e);

    /** @param e a unary expression @return the result for e */
    R visitUnary(Unary e);

    /** @param e a binary expression @return the result for e */
    R visitBinary(Binary e);

    /** @param e a function call @return the result for e */
    R visitCall(Call e);
}
