package docagent.extract;

import docagent.model.DocumentRecord;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.FieldValue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cheapest tool: scans every line for the field's value pattern (the policy's
 * {@code pattern "..."} clause). If the pattern has a capturing group, group 1 is the value.
 *
 * <p>Thread safety: the only state is a ConcurrentHashMap cache of compiled patterns;
 * Pattern objects are immutable and safe to share.
 */
public final class RegexTool implements ExtractionTool {

    /** The tool's name in the DSL. */
    public static final String NAME = "regex";

    private final ConcurrentMap<String, Pattern> cache = new ConcurrentHashMap<>();

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public long costMillis() {
        return 500;
    }

    @Override
    public double prior(FieldType type) {
        return type == FieldType.ID ? 0.80 : 0.60;
    }

    /**
     * @return empty if spec has no pattern or no line matches it with a parseable value;
     *         otherwise the first match, with confidence prior(type) if all matches agree and
     *         prior(type) - 0.25 if they disagree
     */
    @Override
    public Optional<FieldValue> extract(DocumentRecord doc, FieldSpec spec) {
        Optional<String> regex = spec.pattern();
        if (regex.isEmpty()) {
            return Optional.empty();
        }
        Pattern p = cache.computeIfAbsent(regex.get(), Pattern::compile);
        List<ToolSupport.Hit> hits = new ArrayList<>();
        for (int n = 1; n <= doc.lineCount(); n++) {
            Matcher m = p.matcher(doc.line(n));
            while (m.find()) {
                String raw = (m.groupCount() >= 1 && m.group(1) != null ? m.group(1) : m.group()).strip();
                if (raw.isEmpty()) {
                    continue;
                }
                final int line = n;
                ValueParser.parse(raw, spec.type()).ifPresent(v -> hits.add(new ToolSupport.Hit(raw, v, line)));
            }
        }
        double prior = prior(spec.type());
        return ToolSupport.best(hits, spec, doc, NAME, prior, prior - 0.25);
    }
}
