package docagent.model;

import java.util.Objects;

/**
 * Immutable result of one successful extraction: the value an extraction tool found for a
 * field, how sure the tool is, and the evidence (page, line, source text) that supports it.
 */
public final class FieldValue {

    private final String name;
    private final FieldType type;
    private final String raw;
    private final Value value;
    private final double confidence;
    private final Evidence evidence;
    private final String tool;

    // Abstraction function:
    //   AF(name, type, raw, value, confidence, evidence, tool) = "tool `tool` read the text `raw`
    //       on the line described by `evidence`, interpreted it as the `type` value `value` for
    //       field `name`, and is `confidence` sure (0 = guess, 1 = certain) that it is right".
    // Representation invariant:
    //   all reference fields non-null; name and tool non-blank; raw non-blank
    //   value is not MISSING; 0.0 <= confidence <= 1.0
    // Safety from rep exposure:
    //   All fields are private, final and of immutable types (String, enum, Value, Evidence, double).

    /**
     * @param name       field name; non-blank
     * @param type       field type; not null
     * @param raw        the exact source text the value was read from; non-blank
     * @param value      the parsed value; not MISSING
     * @param confidence the tool's confidence; requires 0.0 <= confidence <= 1.0
     * @param evidence   where the value was found; not null
     * @param tool       name of the extraction tool; non-blank
     * @throws IllegalArgumentException if a precondition on blankness, value or confidence is violated
     * @throws NullPointerException     if any reference argument is null
     */
    public FieldValue(String name, FieldType type, String raw, Value value, double confidence,
                      Evidence evidence, String tool) {
        this.name = requireNonBlank(name, "name");
        this.type = Objects.requireNonNull(type, "type");
        this.raw = requireNonBlank(raw, "raw");
        this.value = Objects.requireNonNull(value, "value");
        if (value.isMissing()) {
            throw new IllegalArgumentException("an extracted value cannot be MISSING");
        }
        if (!(confidence >= 0.0 && confidence <= 1.0)) {
            throw new IllegalArgumentException("confidence must be in [0,1]: " + confidence);
        }
        this.confidence = confidence;
        this.evidence = Objects.requireNonNull(evidence, "evidence");
        this.tool = requireNonBlank(tool, "tool");
        assert checkRep();
    }

    private static String requireNonBlank(String s, String what) {
        Objects.requireNonNull(s, what);
        if (s.isBlank()) {
            throw new IllegalArgumentException(what + " is blank");
        }
        return s;
    }

    private boolean checkRep() {
        if (value.isMissing() || confidence < 0 || confidence > 1 || name.isBlank() || raw.isBlank()) {
            throw new AssertionError("FieldValue rep invariant violated for " + name);
        }
        return true;
    }

    /** @return the field name */
    public String name() {
        return name;
    }

    /** @return the field type */
    public FieldType type() {
        return type;
    }

    /** @return the exact source text the value was read from */
    public String raw() {
        return raw;
    }

    /** @return the parsed value, never MISSING */
    public Value value() {
        return value;
    }

    /** @return the tool's confidence, in [0,1] */
    public double confidence() {
        return confidence;
    }

    /** @return where in the document the value was found */
    public Evidence evidence() {
        return evidence;
    }

    /** @return the name of the tool that produced this value */
    public String tool() {
        return tool;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof FieldValue f && f.name.equals(name) && f.type == type && f.raw.equals(raw)
                && f.value.equals(value) && Double.compare(f.confidence, confidence) == 0
                && f.evidence.equals(evidence) && f.tool.equals(tool);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, type, raw, value, confidence, evidence, tool);
    }

    @Override
    public String toString() {
        return name + "=" + value.render() + " (" + tool + ", " + confidence + ", " + evidence + ")";
    }
}
