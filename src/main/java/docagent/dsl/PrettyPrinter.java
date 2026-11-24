package docagent.dsl;

import docagent.dsl.ast.Action;
import docagent.dsl.ast.Binary;
import docagent.dsl.ast.Call;
import docagent.dsl.ast.Expr;
import docagent.dsl.ast.ExprVisitor;
import docagent.dsl.ast.FieldRef;
import docagent.dsl.ast.Literal;
import docagent.dsl.ast.Policy;
import docagent.dsl.ast.Rule;
import docagent.dsl.ast.Unary;
import docagent.model.FieldSpec;
import docagent.model.Value;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Turns an AST back into DSL source ("code as data": the policy is a data structure we can
 * print, inspect and re-parse). Binary expressions are fully parenthesised, so for every policy
 * p, parsing print(p) gives back an AST equal to p.
 */
public final class PrettyPrinter {

    private PrettyPrinter() {
    }

    /**
     * @param p a policy
     * @return DSL source that parses to a policy equal to p
     */
    public static String print(Policy p) {
        StringBuilder sb = new StringBuilder();
        sb.append("policy ").append(p.name()).append(" for ").append(p.docType()).append(" {\n");
        sb.append("    budget ").append(BigDecimal.valueOf(p.budgetMillis()).movePointLeft(3).stripTrailingZeros().toPlainString()).append(";\n");
        sb.append("    threshold ").append(BigDecimal.valueOf(p.threshold()).stripTrailingZeros().toPlainString()).append(";\n\n");
        for (FieldSpec f : p.fields()) {
            sb.append("    ").append(print(f)).append('\n');
        }
        if (!p.rules().isEmpty()) {
            sb.append('\n');
        }
        for (Rule r : p.rules()) {
            sb.append(print(r)).append('\n');
        }
        return sb.append("}\n").toString();
    }

    /**
     * @param f a field specification
     * @return its DSL declaration
     */
    public static String print(FieldSpec f) {
        StringBuilder sb = new StringBuilder("field ").append(f.name()).append(" : ")
                .append(f.type().name().toLowerCase(Locale.ROOT));
        if (!f.labels().isEmpty()) {
            sb.append(" label ").append(f.labels().stream().map(PrettyPrinter::quote).collect(Collectors.joining(", ")));
        }
        f.pattern().ifPresent(pat -> sb.append(" pattern ").append(quote(pat)));
        return sb.append(" using ").append(String.join(", ", f.tools())).append(';').toString();
    }

    /**
     * @param r a rule
     * @return its DSL source, indented by four spaces
     */
    public static String print(Rule r) {
        return "    rule " + quote(r.name()) + "\n        when " + print(r.condition())
                + "\n        then " + r.actions().stream().map(PrettyPrinter::print).collect(Collectors.joining(", ")) + ";";
    }

    /**
     * @param a an action
     * @return its DSL source
     */
    public static String print(Action a) {
        if (a instanceof Action.Escalate x) {
            return "escalate " + quote(x.message());
        } else if (a instanceof Action.Flag x) {
            return "flag " + quote(x.message());
        } else if (a instanceof Action.Reject x) {
            return "reject " + quote(x.message());
        } else if (a instanceof Action.Accept x) {
            return x.message().isEmpty() ? "accept" : "accept " + quote(x.message());
        } else if (a instanceof Action.Retry x) {
            return "retry " + x.field() + " with " + x.tool();
        } else if (a instanceof Action.SetVar x) {
            return "set " + x.target() + " = " + print(x.expr());
        } else if (a instanceof Action.Log x) {
            return "log " + quote(x.message());
        }
        throw new IllegalArgumentException("unknown action " + a);
    }

    /**
     * @param e an expression
     * @return its DSL source, with every binary operation in parentheses
     */
    public static String print(Expr e) {
        return e.accept(PRINTER);
    }

    private static final ExprVisitor<String> PRINTER = new ExprVisitor<>() {
        @Override
        public String visitLiteral(Literal e) {
            Value v = e.value();
            return v.kind() == Value.Kind.TEXT ? quote(v.asText()) : v.render();
        }

        @Override
        public String visitFieldRef(FieldRef e) {
            return e.name();
        }

        @Override
        public String visitUnary(Unary e) {
            return e.op() == Unary.Op.NOT ? "(not " + e.operand().accept(this) + ")" : "-" + e.operand().accept(this);
        }

        @Override
        public String visitBinary(Binary e) {
            return "(" + e.left().accept(this) + " " + e.op().symbol() + " " + e.right().accept(this) + ")";
        }

        @Override
        public String visitCall(Call e) {
            return e.function() + "(" + e.args().stream().map(a -> a.accept(this)).collect(Collectors.joining(", ")) + ")";
        }
    };

    // Inverse of AstBuilder.unquote: a backslash is doubled only where unquote would otherwise
    // read it as an escape (before " or \ or at the end), so regexes like INV-\d print as written.
    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') {
                sb.append("\\\"");
            } else if (c == '\\' && (i + 1 == s.length() || s.charAt(i + 1) == '"' || s.charAt(i + 1) == '\\')) {
                sb.append("\\\\");
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString();
    }
}
