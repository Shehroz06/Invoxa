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
 * Most expensive and most reliable tool: reads table-style rows where a line starts with the
 * label and the value sits at the end, separated by dot leaders, two or more spaces, a tab or
 * a '|' ("Total ............ 1,462.50"). Because the label must start the row, prose that only
 * mentions the label is ignored, which is why this tool is trusted more for amounts and dates.
 *
 * <p>Thread safety: stateless.
 */
public final class LayoutTool implements ExtractionTool {

    /** The tool's name in the DSL. */
    public static final String NAME = "layout";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public long costMillis() {
        return 2000;
    }

    @Override
    public double prior(FieldType type) {
        return switch (type) {
            case MONEY, DATE, NUMBER -> 0.95;
            case TEXT, ID -> 0.75;
        };
    }

    /**
     * @return empty if no row starts with a label and ends with a parseable value; otherwise
     *         the first such row for the first label that has one, with confidence prior(type)
     *         if all rows agree and prior(type) - 0.20 if they disagree
     */
    @Override
    public Optional<FieldValue> extract(DocumentRecord doc, FieldSpec spec) {
        for (String label : spec.labels()) {
            Pattern row = Pattern.compile("(?i)^\\s*" + Pattern.quote(label)
                    + "\\s*:?\\s*(?:\\.{2,}|\\s{2,}|\\t+|\\|)\\s*(.+?)\\s*\\|?\\s*$");
            List<ToolSupport.Hit> hits = new ArrayList<>();
            for (int n = 1; n <= doc.lineCount(); n++) {
                Matcher m = row.matcher(doc.line(n));
                if (m.matches()) {
                    final String raw = m.group(1);
                    final int line = n;
                    ValueParser.parse(raw, spec.type()).ifPresent(v -> hits.add(new ToolSupport.Hit(raw, v, line)));
                }
            }
            if (!hits.isEmpty()) {
                double prior = prior(spec.type());
                return ToolSupport.best(hits, spec, doc, NAME, prior, prior - 0.20);
            }
        }
        return Optional.empty();
    }
}
