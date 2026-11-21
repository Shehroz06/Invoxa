package docagent.extract;

import docagent.model.DocumentRecord;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.FieldValue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mid-cost tool: finds a line containing one of the field's labels and reads the value that
 * follows the label ("Invoice No: INV-1001"). When a line starts with the label and has nothing
 * after it, the value is read from the next non-blank line (form layout). Labels are tried in
 * the policy's order and the first label that yields a value wins.
 *
 * <p>Thread safety: stateless.
 */
public final class KeywordTool implements ExtractionTool {

    /** The tool's name in the DSL. */
    public static final String NAME = "keyword";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public long costMillis() {
        return 1000;
    }

    @Override
    public double prior(FieldType type) {
        return 0.85;
    }

    /**
     * @return empty if no label is followed by a parseable value; otherwise the first value
     *         found for the first label that yields one, with confidence 0.85 if every line
     *         carrying that label agrees and 0.60 if they disagree
     */
    @Override
    public Optional<FieldValue> extract(DocumentRecord doc, FieldSpec spec) {
        for (String label : spec.labels()) {
            Pattern lp = ToolSupport.labelPattern(label);
            List<ToolSupport.Hit> hits = new ArrayList<>();
            for (int n = 1; n <= doc.lineCount(); n++) {
                String line = doc.line(n);
                Matcher m = lp.matcher(line);
                if (!m.find()) {
                    continue;
                }
                String rest = ValueParser.stripSeparators(line.substring(m.end()));
                int valueLine = n;
                if (rest.isEmpty()) {
                    boolean labelStartsLine = line.substring(0, m.start()).isBlank();
                    int next = nextNonBlank(doc, n);
                    if (!labelStartsLine || next < 0) {
                        continue;
                    }
                    rest = doc.line(next).strip();
                    valueLine = next;
                }
                final String raw = rest;
                final int at = valueLine;
                ValueParser.parse(raw, spec.type()).ifPresent(v -> hits.add(new ToolSupport.Hit(raw, v, at)));
            }
            if (!hits.isEmpty()) {
                return ToolSupport.best(hits, spec, doc, NAME, 0.85, 0.60);
            }
        }
        return Optional.empty();
    }

    // The first non-blank line among the two lines after n, or -1.
    private static int nextNonBlank(DocumentRecord doc, int n) {
        for (int k = n + 1; k <= Math.min(n + 2, doc.lineCount()); k++) {
            if (!doc.line(k).isBlank()) {
                return k;
            }
        }
        return -1;
    }
}
