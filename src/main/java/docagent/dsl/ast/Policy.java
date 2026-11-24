package docagent.dsl.ast;

import docagent.model.FieldSpec;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Root of a policy's AST: everything one {@code policy ... for TYPE { ... }} block says.
 *
 * @param name         the policy's name; not null
 * @param docType      the document type it applies to (e.g. "INVOICE"); not null
 * @param budgetMillis credits each document may use, in thousandths; >= 0
 * @param threshold    minimum confidence for a field to count as found; in [0,1]
 * @param fields       fields to extract, in order; copied defensively
 * @param rules        business rules, in order; copied defensively
 */
public record Policy(String name, String docType, long budgetMillis, double threshold,
                     List<FieldSpec> fields, List<Rule> rules) {

    /** @throws IllegalArgumentException if budgetMillis or threshold is out of range */
    public Policy {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(docType, "docType");
        if (budgetMillis < 0) {
            throw new IllegalArgumentException("budget must be >= 0");
        }
        if (!(threshold >= 0 && threshold <= 1)) {
            throw new IllegalArgumentException("threshold must be in [0,1]");
        }
        fields = List.copyOf(fields);
        rules = List.copyOf(rules);
    }

    /**
     * @param fieldName a field name
     * @return the field declared with that name, if any
     */
    public Optional<FieldSpec> field(String fieldName) {
        return fields.stream().filter(f -> f.name().equals(fieldName)).findFirst();
    }
}
