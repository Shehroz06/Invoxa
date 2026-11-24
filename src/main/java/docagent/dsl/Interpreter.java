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
import docagent.model.Value;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Executes a policy's AST against one document (the DSL execution engine).
 *
 * <p><b>Semantics.</b>
 * <ul>
 *   <li>Rules run top to bottom, once each. A rule fires when its condition is true; its
 *       actions are applied immediately, so later rules see earlier escalations, flags and
 *       {@code set} values.</li>
 *   <li>A missing field makes arithmetic results missing and comparisons false. Guard with
 *       {@code present(x)} / {@code missing(x)}. A condition that is missing does not fire.</li>
 *   <li>{@code and}/{@code or} short-circuit; a missing operand counts as false.</li>
 *   <li>{@code retry} actions are collected by {@link #retryRequests} in a pre-pass, before
 *       {@link #execute} runs; execute ignores them. This bounds retries to one round.</li>
 *   <li>A rule that hits a type error or division by zero is skipped and reported; the other
 *       rules still run.</li>
 * </ul>
 *
 * <p>Thread safety: the only shared state is a ConcurrentHashMap cache of immutable compiled
 * Patterns; everything else lives on the calling thread's stack (a new Evaluator per call).
 */
public final class Interpreter {

    private static final ConcurrentMap<String, Pattern> REGEX_CACHE = new ConcurrentHashMap<>();

    /**
     * What one execute() call did.
     *
     * @param fired  names of the rules that fired, in order
     * @param errors one message per rule that was skipped because of an evaluation error
     */
    public record Report(List<String> fired, List<String> errors) {
        /** Copies both lists. */
        public Report {
            fired = List.copyOf(fired);
            errors = List.copyOf(errors);
        }
    }

    /**
     * Pre-pass: evaluates the conditions of rules that contain a retry action, without
     * changing anything.
     *
     * @param policy the policy; not null
     * @param ctx    the document context; not null
     * @return the retry actions of every such rule whose condition is true, in rule order
     */
    public List<Action.Retry> retryRequests(Policy policy, RuleContext ctx) {
        List<Action.Retry> out = new ArrayList<>();
        Evaluator ev = new Evaluator(ctx);
        for (Rule rule : policy.rules()) {
            List<Action.Retry> retries = rule.actions().stream()
                    .filter(a -> a instanceof Action.Retry).map(a -> (Action.Retry) a).toList();
            if (retries.isEmpty()) {
                continue;
            }
            try {
                if (fires(rule.condition().accept(ev))) {
                    out.addAll(retries);
                }
            } catch (RuleError e) {
                // reported when execute() reaches the same rule
            }
        }
        return out;
    }

    /**
     * Runs every rule of the policy in order and applies the actions of those that fire
     * (except retry, see class comment).
     *
     * @param policy the policy; not null
     * @param ctx    the document context; not null
     * @return which rules fired and which were skipped with an error
     */
    public Report execute(Policy policy, RuleContext ctx) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(ctx, "ctx");
        List<String> fired = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        Evaluator ev = new Evaluator(ctx);
        for (Rule rule : policy.rules()) {
            try {
                if (!fires(rule.condition().accept(ev))) {
                    continue;
                }
                fired.add(rule.name());
                for (Action action : rule.actions()) {
                    apply(rule.name(), action, ev, ctx);
                }
            } catch (RuleError e) {
                errors.add("rule \"" + rule.name() + "\" skipped: " + e.getMessage());
            }
        }
        return new Report(fired, errors);
    }

    /**
     * @param expr an expression; not null
     * @param ctx  the document context; not null
     * @return the expression's value
     * @throws RuleError on a type error or division by zero
     */
    public Value evaluate(Expr expr, RuleContext ctx) {
        return expr.accept(new Evaluator(ctx));
    }

    private static boolean fires(Value condition) {
        if (condition.isMissing()) {
            return false;
        }
        if (condition.kind() != Value.Kind.BOOL) {
            throw new RuleError("condition is " + condition.kind() + ", not true/false");
        }
        return condition.asBool();
    }

    private static void apply(String rule, Action action, Evaluator ev, RuleContext ctx) {
        if (action instanceof Action.Escalate a) {
            ctx.escalate(rule, a.message());
        } else if (action instanceof Action.Flag a) {
            ctx.flag(rule, a.message());
        } else if (action instanceof Action.Reject a) {
            ctx.reject(rule, a.message());
        } else if (action instanceof Action.Accept a) {
            ctx.note(rule, a.message().isEmpty() ? "accepted" : "accepted: " + a.message());
        } else if (action instanceof Action.Log a) {
            ctx.note(rule, a.message());
        } else if (action instanceof Action.SetVar a) {
            Value v = a.expr().accept(ev);
            if (!v.isMissing()) {
                ctx.setDerived(a.target(), v);
            }
        }
        // Action.Retry: handled by the agent after retryRequests(); nothing to do here.
    }

    /** Evaluates expressions for one document. One instance per call; never shared. */
    private static final class Evaluator implements ExprVisitor<Value> {

        private final RuleContext ctx;

        Evaluator(RuleContext ctx) {
            this.ctx = ctx;
        }

        @Override
        public Value visitLiteral(Literal e) {
            return e.value();
        }

        @Override
        public Value visitFieldRef(FieldRef e) {
            return ctx.value(e.name());
        }

        @Override
        public Value visitUnary(Unary e) {
            Value v = e.operand().accept(this);
            if (v.isMissing()) {
                return v;
            }
            return switch (e.op()) {
                case NOT -> Value.bool(!bool(v, "not"));
                case NEG -> Value.number(num(v, "-").negate());
            };
        }

        @Override
        public Value visitBinary(Binary e) {
            Binary.Op op = e.op();
            if (op == Binary.Op.AND) {
                return Value.bool(truthy(e.left().accept(this), "and") && truthy(e.right().accept(this), "and"));
            }
            if (op == Binary.Op.OR) {
                return Value.bool(truthy(e.left().accept(this), "or") || truthy(e.right().accept(this), "or"));
            }
            Value l = e.left().accept(this);
            Value r = e.right().accept(this);
            if (op.isArithmetic()) {
                if (l.isMissing() || r.isMissing()) {
                    return Value.missing();
                }
                BigDecimal a = num(l, op.symbol());
                BigDecimal b = num(r, op.symbol());
                return switch (op) {
                    case ADD -> Value.number(a.add(b));
                    case SUB -> Value.number(a.subtract(b));
                    case MUL -> Value.number(a.multiply(b));
                    case DIV -> {
                        if (b.signum() == 0) {
                            throw new RuleError("division by zero");
                        }
                        yield Value.number(a.divide(b, MathContext.DECIMAL64));
                    }
                    default -> throw new AssertionError(op);
                };
            }
            // comparison
            if (l.isMissing() || r.isMissing()) {
                return Value.bool(false);
            }
            if (l.kind() != r.kind()) {
                throw new RuleError("cannot compare " + l.kind() + " with " + r.kind() + " using " + op.symbol());
            }
            int c = switch (l.kind()) {
                case NUMBER -> l.asNumber().compareTo(r.asNumber());
                case DATE -> l.asDate().compareTo(r.asDate());
                case TEXT -> l.asText().compareTo(r.asText());
                case BOOL -> {
                    if (op != Binary.Op.EQ && op != Binary.Op.NE) {
                        throw new RuleError("booleans can only be compared with == and !=");
                    }
                    yield Boolean.compare(l.asBool(), r.asBool());
                }
                case MISSING -> throw new AssertionError("handled above");
            };
            return Value.bool(switch (op) {
                case LT -> c < 0;
                case LE -> c <= 0;
                case GT -> c > 0;
                case GE -> c >= 0;
                case EQ -> c == 0;
                case NE -> c != 0;
                default -> throw new AssertionError(op);
            });
        }

        @Override
        public Value visitCall(Call e) {
            Builtin b = Builtin.lookup(e.function())
                    .orElseThrow(() -> new RuleError("unknown function " + e.function()));
            List<Expr> args = e.args();
            if (args.size() != b.arity()) {
                throw new RuleError(e.function() + "() takes " + b.arity() + " argument(s)");
            }
            if (b.takesFieldName()) {
                if (!(args.get(0) instanceof FieldRef f)) {
                    throw new RuleError(e.function() + "() needs a field name");
                }
                return switch (b) {
                    case MISSING -> Value.bool(ctx.value(f.name()).isMissing());
                    case PRESENT -> Value.bool(!ctx.value(f.name()).isMissing());
                    case CONFIDENCE -> Value.number(ctx.confidence(f.name()));
                    default -> throw new AssertionError(b);
                };
            }
            List<Value> v = new ArrayList<>();
            for (Expr a : args) {
                v.add(a.accept(this));
            }
            return switch (b) {
                case MATCHES -> v.get(0).isMissing() ? Value.bool(false)
                        : Value.bool(regex(text(v.get(1), "matches")).matcher(v.get(0).render()).matches());
                case CONTAINS -> v.get(0).isMissing() || v.get(1).isMissing() ? Value.bool(false)
                        : Value.bool(v.get(0).render().toLowerCase(Locale.ROOT)
                                .contains(v.get(1).render().toLowerCase(Locale.ROOT)));
                case LEN -> v.get(0).isMissing() ? Value.missing() : Value.number(v.get(0).render().length());
                case ABS -> v.get(0).isMissing() ? Value.missing() : Value.number(num(v.get(0), "abs").abs());
                case MIN -> anyMissing(v) ? Value.missing() : Value.number(num(v.get(0), "min").min(num(v.get(1), "min")));
                case MAX -> anyMissing(v) ? Value.missing() : Value.number(num(v.get(0), "max").max(num(v.get(1), "max")));
                case DAYS_BETWEEN -> anyMissing(v) ? Value.missing()
                        : Value.number(ChronoUnit.DAYS.between(date(v.get(0)), date(v.get(1))));
                case COST -> Value.number(BigDecimal.valueOf(ctx.costMillis()).movePointLeft(3));
                case BUDGET -> Value.number(BigDecimal.valueOf(ctx.budgetMillis()).movePointLeft(3));
                case FLAGS -> Value.number(ctx.flagCount());
                case ESCALATIONS -> Value.number(ctx.escalationCount());
                case ANOMALIES -> Value.number(ctx.anomalyCount());
                case ANOMALY_SEVERITY -> Value.number(ctx.maxAnomalySeverity());
                default -> throw new AssertionError(b);
            };
        }

        private static boolean anyMissing(List<Value> vs) {
            return vs.stream().anyMatch(Value::isMissing);
        }

        private static boolean truthy(Value v, String op) {
            return !v.isMissing() && bool(v, op);
        }

        private static boolean bool(Value v, String op) {
            if (v.kind() != Value.Kind.BOOL) {
                throw new RuleError("'" + op + "' needs true/false, got " + v.kind());
            }
            return v.asBool();
        }

        private static BigDecimal num(Value v, String op) {
            if (v.kind() != Value.Kind.NUMBER) {
                throw new RuleError("'" + op + "' needs a number, got " + v.kind() + " " + v);
            }
            return v.asNumber();
        }

        private static String text(Value v, String fn) {
            if (v.kind() != Value.Kind.TEXT) {
                throw new RuleError(fn + "() needs text, got " + v.kind());
            }
            return v.asText();
        }

        private static java.time.LocalDate date(Value v) {
            if (v.kind() != Value.Kind.DATE) {
                throw new RuleError("days_between() needs dates, got " + v.kind());
            }
            return v.asDate();
        }

        private static Pattern regex(String re) {
            try {
                return REGEX_CACHE.computeIfAbsent(re, Pattern::compile);
            } catch (PatternSyntaxException e) {
                throw new RuleError("invalid regular expression: " + e.getDescription());
            }
        }
    }
}
