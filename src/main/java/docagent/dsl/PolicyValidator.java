package docagent.dsl;

import docagent.dsl.ast.Action;
import docagent.dsl.ast.Binary;
import docagent.dsl.ast.Call;
import docagent.dsl.ast.ExprVisitor;
import docagent.dsl.ast.FieldRef;
import docagent.dsl.ast.Literal;
import docagent.dsl.ast.Policy;
import docagent.dsl.ast.Rule;
import docagent.dsl.ast.Unary;
import docagent.model.FieldSpec;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Static (semantic) checks on policies that parsed correctly: every name a rule uses must be
 * declared, every function must exist with the right number of arguments, every tool must be
 * registered, and names must not clash. A rule, field or policy that fails a check is left out
 * with an ERROR diagnostic, so nothing invalid ever reaches the interpreter.
 */
final class PolicyValidator {

    private final Set<String> knownTools;

    PolicyValidator(Set<String> knownTools) {
        this.knownTools = Set.copyOf(knownTools);
    }

    List<Policy> validate(List<Policy> policies, Map<Object, Integer> lines, String source, List<Diagnostic> out) {
        List<Policy> valid = new ArrayList<>();
        Set<String> names = new HashSet<>();
        Set<String> types = new HashSet<>();
        for (Policy p : policies) {
            int line = lines.getOrDefault(p, 0);
            if (!names.add(p.name())) {
                out.add(error(source, line, "duplicate policy name " + p.name() + "; this one is left out"));
                continue;
            }
            if (!types.add(p.docType())) {
                out.add(error(source, line, "a policy for " + p.docType() + " already exists; " + p.name() + " is left out"));
                continue;
            }
            valid.add(validatePolicy(p, lines, source, out));
        }
        return valid;
    }

    private Policy validatePolicy(Policy p, Map<Object, Integer> lines, String source, List<Diagnostic> out) {
        Map<String, FieldSpec> fields = new LinkedHashMap<>();
        for (FieldSpec f : p.fields()) {
            int line = lines.getOrDefault(f, 0);
            if (fields.containsKey(f.name())) {
                out.add(error(source, line, "field " + f.name() + " is declared twice; the second one is left out"));
                continue;
            }
            List<String> unknown = f.tools().stream().filter(t -> !knownTools.contains(t)).toList();
            for (String t : unknown) {
                out.add(error(source, line, "field " + f.name() + " uses unknown tool '" + t + "' (known: " + knownTools + ")"));
            }
            if (unknown.size() == f.tools().size()) {
                out.add(error(source, line, "field " + f.name() + " is left out: it has no usable tool"));
                continue;
            }
            fields.put(f.name(), unknown.isEmpty() ? f : f.withToolsLimitedTo(knownTools));
        }
        if (fields.isEmpty()) {
            out.add(new Diagnostic(source, Diagnostic.Severity.WARNING, lines.getOrDefault(p, 0), 1,
                    "policy " + p.name() + " extracts no fields"));
        }

        Set<String> derived = new HashSet<>();
        for (Rule r : p.rules()) {
            for (Action a : r.actions()) {
                if (a instanceof Action.SetVar s) {
                    derived.add(s.target());
                }
            }
        }

        List<Rule> rules = new ArrayList<>();
        Set<String> ruleNames = new HashSet<>();
        for (Rule r : p.rules()) {
            int line = lines.getOrDefault(r, 0);
            List<String> problems = new ArrayList<>();
            Checker checker = new Checker(fields.keySet(), derived, problems);
            r.condition().accept(checker);
            for (Action a : r.actions()) {
                if (a instanceof Action.SetVar s) {
                    if (fields.containsKey(s.target())) {
                        problems.add("set target '" + s.target() + "' is an extracted field and cannot be overwritten");
                    }
                    s.expr().accept(checker);
                } else if (a instanceof Action.Retry rt) {
                    if (!fields.containsKey(rt.field())) {
                        problems.add("retry names unknown field '" + rt.field() + "'");
                    }
                    if (!knownTools.contains(rt.tool())) {
                        problems.add("retry names unknown tool '" + rt.tool() + "'");
                    }
                }
            }
            if (!problems.isEmpty()) {
                for (String problem : problems) {
                    out.add(error(source, line, "rule \"" + r.name() + "\" left out: " + problem));
                }
                continue;
            }
            if (!ruleNames.add(r.name())) {
                out.add(new Diagnostic(source, Diagnostic.Severity.WARNING, line, 1, "duplicate rule name \"" + r.name() + "\""));
            }
            rules.add(r);
        }
        return new Policy(p.name(), p.docType(), p.budgetMillis(), p.threshold(), List.copyOf(fields.values()), rules);
    }

    private static Diagnostic error(String source, int line, String message) {
        return new Diagnostic(source, Diagnostic.Severity.ERROR, line, 1, message);
    }

    /** Visits an expression and records every undeclared name or bad call. */
    private static final class Checker implements ExprVisitor<Void> {
        private final Set<String> fields;
        private final Set<String> derived;
        private final List<String> problems;

        Checker(Set<String> fields, Set<String> derived, List<String> problems) {
            this.fields = fields;
            this.derived = derived;
            this.problems = problems;
        }

        @Override
        public Void visitLiteral(Literal e) {
            return null;
        }

        @Override
        public Void visitFieldRef(FieldRef e) {
            if (!fields.contains(e.name()) && !derived.contains(e.name())) {
                problems.add("unknown field '" + e.name() + "'");
            }
            return null;
        }

        @Override
        public Void visitUnary(Unary e) {
            return e.operand().accept(this);
        }

        @Override
        public Void visitBinary(Binary e) {
            e.left().accept(this);
            return e.right().accept(this);
        }

        @Override
        public Void visitCall(Call e) {
            Optional<Builtin> b = Builtin.lookup(e.function());
            if (b.isEmpty()) {
                problems.add("unknown function '" + e.function() + "'");
                return null;
            }
            if (e.args().size() != b.get().arity()) {
                problems.add(e.function() + "() takes " + b.get().arity() + " argument(s), not " + e.args().size());
                return null;
            }
            if (b.get().takesFieldName() && !(e.args().get(0) instanceof FieldRef)) {
                problems.add(e.function() + "() needs a field name as its argument");
                return null;
            }
            if (b.get() == Builtin.MATCHES && e.args().get(1) instanceof Literal lit
                    && lit.value().kind() == docagent.model.Value.Kind.TEXT) {
                try {
                    Pattern.compile(lit.value().asText());
                } catch (PatternSyntaxException ex) {
                    problems.add("invalid regular expression in matches(): " + ex.getDescription());
                }
            }
            for (var arg : e.args()) {
                arg.accept(this);
            }
            return null;
        }
    }
}
