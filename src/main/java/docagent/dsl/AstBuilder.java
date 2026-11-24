package docagent.dsl;

import docagent.dsl.ast.Action;
import docagent.dsl.ast.Binary;
import docagent.dsl.ast.Call;
import docagent.dsl.ast.Expr;
import docagent.dsl.ast.FieldRef;
import docagent.dsl.ast.Literal;
import docagent.dsl.ast.Policy;
import docagent.dsl.ast.Rule;
import docagent.dsl.ast.Unary;
import docagent.dsl.gen.DocPolicyBaseVisitor;
import docagent.dsl.gen.DocPolicyParser;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.Value;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Walks ANTLR's parse tree with a visitor and builds the immutable AST ({@link Policy},
 * {@link Rule}, {@link Expr}, {@link Action}).
 *
 * <p><b>Error recovery.</b> After a syntax error ANTLR still returns a parse tree, but parts of
 * it may be missing (a null child, or a "conjured" token that was never in the source). Each
 * field, rule and policy is built inside its own try/catch: if its part of the tree is
 * incomplete, that one element is left out with a diagnostic and building continues with the
 * next element. The application never crashes on a bad policy file.
 */
final class AstBuilder extends DocPolicyBaseVisitor<Object> {

    private static final long DEFAULT_BUDGET_MILLIS = 5000;
    private static final double DEFAULT_THRESHOLD = 0.8;

    private final String source;
    private final List<Diagnostic> diagnostics;
    private final Map<Object, Integer> lines = new IdentityHashMap<>();

    /** Abandons the element being built. */
    private static final class Skip extends RuntimeException {
        Skip(String message) {
            super(message, null, false, false);
        }
    }

    AstBuilder(String source, List<Diagnostic> diagnostics) {
        this.source = source;
        this.diagnostics = diagnostics;
    }

    /** @return source line of each built FieldSpec, Rule and Policy (by identity) */
    Map<Object, Integer> lines() {
        return lines;
    }

    /**
     * @param program the parse tree
     * @return every policy that could be built
     */
    List<Policy> build(DocPolicyParser.ProgramContext program) {
        List<Policy> out = new ArrayList<>();
        for (DocPolicyParser.PolicyContext pc : program.policy()) {
            try {
                Policy p = policy(pc);
                lines.put(p, pc.getStart().getLine());
                out.add(p);
            } catch (RuntimeException e) {
                error(pc.getStart(), "policy left out: " + reason(e));
            }
        }
        return out;
    }

    private Policy policy(DocPolicyParser.PolicyContext ctx) {
        String name = text(ctx.name, "policy name");
        String docType = text(ctx.docType, "document type");
        long budget = DEFAULT_BUDGET_MILLIS;
        double threshold = DEFAULT_THRESHOLD;
        for (DocPolicyParser.SettingContext s : ctx.setting()) {
            try {
                if (s instanceof DocPolicyParser.BudgetSettingContext b) {
                    budget = number(b.NUM(), "budget").movePointRight(3).setScale(0, RoundingMode.HALF_UP).longValueExact();
                } else if (s instanceof DocPolicyParser.ThresholdSettingContext t) {
                    double v = number(t.NUM(), "threshold").doubleValue();
                    if (v < 0 || v > 1) {
                        throw new Skip("threshold must be between 0 and 1, got " + v);
                    }
                    threshold = v;
                }
            } catch (RuntimeException e) {
                error(s.getStart(), "setting ignored: " + reason(e));
            }
        }
        List<FieldSpec> fields = new ArrayList<>();
        for (DocPolicyParser.FieldDeclContext f : ctx.fieldDecl()) {
            try {
                FieldSpec spec = field(f);
                lines.put(spec, f.getStart().getLine());
                fields.add(spec);
            } catch (RuntimeException e) {
                error(f.getStart(), "field left out: " + reason(e));
            }
        }
        List<Rule> rules = new ArrayList<>();
        for (DocPolicyParser.PolicyRuleContext r : ctx.policyRule()) {
            try {
                Rule rule = rule(r);
                lines.put(rule, r.getStart().getLine());
                rules.add(rule);
            } catch (RuntimeException e) {
                error(r.getStart(), "rule left out: " + reason(e));
            }
        }
        return new Policy(name, docType, budget, threshold, fields, rules);
    }

    private FieldSpec field(DocPolicyParser.FieldDeclContext ctx) {
        requireComplete(ctx);
        String name = text(ctx.name, "field name");
        if (ctx.fieldType() == null) {
            throw new Skip("missing field type");
        }
        FieldType type = FieldType.valueOf(ctx.fieldType().getText().toUpperCase(Locale.ROOT));
        List<String> labels = new ArrayList<>();
        if (ctx.labelList() != null) {
            for (TerminalNode s : ctx.labelList().STR()) {
                labels.add(string(s, "label"));
            }
        }
        String pattern = ctx.patternSpec() == null ? null : string(ctx.patternSpec().STR(), "pattern");
        if (ctx.toolList() == null) {
            throw new Skip("missing 'using' tool list");
        }
        List<String> tools = new ArrayList<>();
        for (TerminalNode t : ctx.toolList().IDENT()) {
            tools.add(text(t, "tool name"));
        }
        return new FieldSpec(name, type, labels, pattern, tools);
    }

    private Rule rule(DocPolicyParser.PolicyRuleContext ctx) {
        requireComplete(ctx);
        String name = unquote(text(ctx.name, "rule name"));
        Expr condition = expr(ctx.cond);
        List<Action> actions = new ArrayList<>();
        for (DocPolicyParser.ActionContext a : ctx.action()) {
            actions.add(action(a));
        }
        if (actions.isEmpty()) {
            throw new Skip("rule \"" + name + "\" has no action");
        }
        return new Rule(name, condition, actions);
    }

    private Action action(DocPolicyParser.ActionContext ctx) {
        requireComplete(ctx);
        if (ctx instanceof DocPolicyParser.EscalateActionContext c) {
            return new Action.Escalate(string(c.STR(), "message"));
        } else if (ctx instanceof DocPolicyParser.FlagActionContext c) {
            return new Action.Flag(string(c.STR(), "message"));
        } else if (ctx instanceof DocPolicyParser.RejectActionContext c) {
            return new Action.Reject(string(c.STR(), "message"));
        } else if (ctx instanceof DocPolicyParser.AcceptActionContext c) {
            return new Action.Accept(c.STR() == null ? "" : string(c.STR(), "message"));
        } else if (ctx instanceof DocPolicyParser.RetryActionContext c) {
            return new Action.Retry(text(c.target, "field to retry"), text(c.tool, "tool name"));
        } else if (ctx instanceof DocPolicyParser.SetActionContext c) {
            return new Action.SetVar(text(c.target, "target name"), expr(c.expr()));
        } else if (ctx instanceof DocPolicyParser.LogActionContext c) {
            return new Action.Log(string(c.STR(), "message"));
        }
        throw new Skip("unrecognised action");
    }

    // ------------------------------------------------------------- expressions

    private Expr expr(DocPolicyParser.ExprContext ctx) {
        if (ctx == null) {
            throw new Skip("incomplete expression");
        }
        requireComplete(ctx);
        Object result = visit(ctx);
        if (!(result instanceof Expr e)) {
            throw new Skip("incomplete expression near '" + ctx.getText() + "'");
        }
        return e;
    }

    @Override
    public Object visitNegExpr(DocPolicyParser.NegExprContext ctx) {
        return new Unary(Unary.Op.NEG, expr(ctx.expr()));
    }

    @Override
    public Object visitNotExpr(DocPolicyParser.NotExprContext ctx) {
        return new Unary(Unary.Op.NOT, expr(ctx.expr()));
    }

    @Override
    public Object visitMulExpr(DocPolicyParser.MulExprContext ctx) {
        return binary(ctx.op, ctx.expr(0), ctx.expr(1));
    }

    @Override
    public Object visitAddExpr(DocPolicyParser.AddExprContext ctx) {
        return binary(ctx.op, ctx.expr(0), ctx.expr(1));
    }

    @Override
    public Object visitCmpExpr(DocPolicyParser.CmpExprContext ctx) {
        return binary(ctx.op, ctx.expr(0), ctx.expr(1));
    }

    @Override
    public Object visitAndExpr(DocPolicyParser.AndExprContext ctx) {
        return new Binary(Binary.Op.AND, expr(ctx.expr(0)), expr(ctx.expr(1)));
    }

    @Override
    public Object visitOrExpr(DocPolicyParser.OrExprContext ctx) {
        return new Binary(Binary.Op.OR, expr(ctx.expr(0)), expr(ctx.expr(1)));
    }

    private Expr binary(Token op, DocPolicyParser.ExprContext left, DocPolicyParser.ExprContext right) {
        return new Binary(Binary.Op.fromSymbol(text(op, "operator")), expr(left), expr(right));
    }

    @Override
    public Object visitCallExpr(DocPolicyParser.CallExprContext ctx) {
        List<Expr> args = new ArrayList<>();
        for (DocPolicyParser.ExprContext a : ctx.expr()) {
            args.add(expr(a));
        }
        return new Call(text(ctx.fn, "function name"), args);
    }

    @Override
    public Object visitFieldExpr(DocPolicyParser.FieldExprContext ctx) {
        return new FieldRef(text(ctx.IDENT(), "field name"));
    }

    @Override
    public Object visitNumExpr(DocPolicyParser.NumExprContext ctx) {
        return new Literal(Value.number(number(ctx.NUM(), "number")));
    }

    @Override
    public Object visitStrExpr(DocPolicyParser.StrExprContext ctx) {
        return new Literal(Value.text(string(ctx.STR(), "string")));
    }

    @Override
    public Object visitDateExpr(DocPolicyParser.DateExprContext ctx) {
        String t = text(ctx.DATE_LIT(), "date");
        try {
            return new Literal(Value.date(LocalDate.parse(t)));
        } catch (DateTimeParseException e) {
            throw new Skip("invalid date " + t);
        }
    }

    @Override
    public Object visitBoolExpr(DocPolicyParser.BoolExprContext ctx) {
        return new Literal(Value.bool("true".equals(ctx.getText())));
    }

    @Override
    public Object visitParenExpr(DocPolicyParser.ParenExprContext ctx) {
        return expr(ctx.expr());
    }

    // ------------------------------------------------------------- helpers

    private static void requireComplete(ParserRuleContext ctx) {
        if (ctx.exception != null) {
            throw new Skip("it has a syntax error");
        }
    }

    private static String text(Token t, String what) {
        if (t == null || t.getTokenIndex() < 0) {
            throw new Skip("missing " + what);
        }
        return t.getText();
    }

    private static String text(TerminalNode n, String what) {
        return text(n == null ? null : n.getSymbol(), what);
    }

    private static BigDecimal number(TerminalNode n, String what) {
        return new BigDecimal(text(n, what));
    }

    private static String string(TerminalNode n, String what) {
        return unquote(text(n, what));
    }

    /**
     * @param quoted a STR token's text including its quotes
     * @return the string's content, with \" and \\ turned into " and \; any other backslash is
     *         kept as is, so regex escapes such as \d need no doubling
     */
    static String unquote(String quoted) {
        String body = quoted.substring(1, quoted.length() - 1);
        StringBuilder sb = new StringBuilder(body.length());
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\\' && i + 1 < body.length() && (body.charAt(i + 1) == '"' || body.charAt(i + 1) == '\\')) {
                sb.append(body.charAt(++i));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String reason(RuntimeException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private void error(Token at, String message) {
        diagnostics.add(new Diagnostic(source, Diagnostic.Severity.ERROR,
                at == null ? 0 : at.getLine(), at == null ? 0 : at.getCharPositionInLine() + 1, message));
    }
}
