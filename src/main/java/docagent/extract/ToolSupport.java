package docagent.extract;

import docagent.model.DocumentRecord;
import docagent.model.Evidence;
import docagent.model.FieldSpec;
import docagent.model.FieldValue;
import docagent.model.Value;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Helpers shared by the extraction tools. Stateless. */
final class ToolSupport {

    private ToolSupport() {
    }

    /**
     * One place a tool found a candidate value.
     *
     * @param raw   the source text the value was read from (a substring of the line)
     * @param value the parsed value
     * @param line  the 1-based line number
     */
    record Hit(String raw, Value value, int line) {
    }

    /**
     * @param label a label such as "Invoice No"
     * @return a case-insensitive pattern that finds label as a whole phrase (not inside a longer word)
     */
    static Pattern labelPattern(String label) {
        return Pattern.compile("(?i)(?<![A-Za-z0-9])" + Pattern.quote(label) + "(?![A-Za-z0-9])");
    }

    /**
     * @param hits        candidates in document order
     * @param spec        the field
     * @param doc         the document
     * @param tool        the tool's name
     * @param single      confidence when every candidate agrees
     * @param conflicting confidence when candidates disagree
     * @return empty if hits is empty; otherwise the first hit as a FieldValue, with confidence
     *         `single` if all hits have the same value and `conflicting` otherwise
     */
    static Optional<FieldValue> best(List<Hit> hits, FieldSpec spec, DocumentRecord doc, String tool,
                                     double single, double conflicting) {
        if (hits.isEmpty()) {
            return Optional.empty();
        }
        long distinct = hits.stream().map(Hit::value).distinct().count();
        Hit first = hits.get(0);
        double confidence = distinct == 1 ? single : conflicting;
        Evidence evidence = new Evidence(doc.pageOf(first.line()), first.line(), doc.line(first.line()));
        return Optional.of(new FieldValue(spec.name(), spec.type(), first.raw(), first.value(),
                confidence, evidence, tool));
    }
}
