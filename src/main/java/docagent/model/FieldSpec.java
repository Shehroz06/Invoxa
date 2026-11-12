package docagent.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Immutable description of one field a policy wants extracted: its name, type, the labels
 * that introduce it in a document, an optional regular expression for its value, and the
 * extraction tools the agent may use for it.
 */
public final class FieldSpec {

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final String name;
    private final FieldType type;
    private final List<String> labels;
    private final String pattern;
    private final List<String> tools;

    // Abstraction function:
    //   AF(name, type, labels, pattern, tools) = the request "find the `type` field called `name`,
    //       which a document introduces with one of `labels` (most preferred first), whose value
    //       matches `pattern` if pattern != null, using only the tools named in `tools`".
    // Representation invariant:
    //   name matches [A-Za-z_][A-Za-z0-9_]*; type != null
    //   labels and tools are unmodifiable lists with no null or blank elements
    //   tools is non-empty and has no duplicates
    //   pattern == null or pattern is a valid Java regular expression
    // Safety from rep exposure:
    //   labels and tools are copied in the constructor into unmodifiable lists that no
    //   client holds a reference to, so returning them directly is safe. Other fields are
    //   immutable (String, enum).

    /**
     * Creates a field specification.
     *
     * @param name    identifier of the field; requires name to match [A-Za-z_][A-Za-z0-9_]*
     * @param type    the type of value the field holds; not null
     * @param labels  labels that introduce the field in a document, most preferred first;
     *                may be empty; no element may be null or blank
     * @param pattern a Java regular expression matching the field's value, or null for none
     * @param tools   names of the extraction tools allowed for this field, most preferred first;
     *                requires at least one, no null/blank elements and no duplicates
     * @throws IllegalArgumentException if a precondition on name, labels, pattern or tools is violated
     * @throws NullPointerException     if name, type, labels, tools or any element of them is null
     */
    public FieldSpec(String name, FieldType type, List<String> labels, String pattern, List<String> tools) {
        Objects.requireNonNull(name, "name");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("bad field name: " + name);
        }
        this.name = name;
        this.type = Objects.requireNonNull(type, "type");
        this.labels = copyNonBlank(labels, "labels");
        this.tools = copyNonBlank(tools, "tools");
        if (this.tools.isEmpty()) {
            throw new IllegalArgumentException("field " + name + " needs at least one tool");
        }
        if (new HashSet<>(this.tools).size() != this.tools.size()) {
            throw new IllegalArgumentException("field " + name + " lists a tool twice: " + this.tools);
        }
        if (pattern != null) {
            try {
                Pattern.compile(pattern);
            } catch (PatternSyntaxException e) {
                throw new IllegalArgumentException("field " + name + " has an invalid pattern: " + e.getDescription(), e);
            }
        }
        this.pattern = pattern;
        assert checkRep();
    }

    private static List<String> copyNonBlank(List<String> in, String what) {
        Objects.requireNonNull(in, what);
        List<String> out = new ArrayList<>(in.size());
        for (String s : in) {
            Objects.requireNonNull(s, what + " element");
            if (s.isBlank()) {
                throw new IllegalArgumentException(what + " contains a blank element");
            }
            out.add(s);
        }
        return Collections.unmodifiableList(out);
    }

    private boolean checkRep() {
        if (!NAME.matcher(name).matches() || type == null || tools.isEmpty()) {
            throw new AssertionError("FieldSpec rep invariant violated for " + name);
        }
        return true;
    }

    /** @return the field's identifier */
    public String name() {
        return name;
    }

    /** @return the type of value the field holds */
    public FieldType type() {
        return type;
    }

    /** @return the labels that introduce the field, most preferred first; unmodifiable */
    public List<String> labels() {
        return labels;
    }

    /** @return the value pattern, if the policy gave one */
    public Optional<String> pattern() {
        return Optional.ofNullable(pattern);
    }

    /** @return names of the tools allowed for this field, most preferred first; unmodifiable */
    public List<String> tools() {
        return tools;
    }

    /**
     * @param keepTools tool names to keep; not null
     * @return a copy of this spec whose tool list holds only the tools also in keepTools,
     *         in the same order
     * @throws IllegalArgumentException if no tool would remain
     */
    public FieldSpec withToolsLimitedTo(java.util.Set<String> keepTools) {
        List<String> kept = tools.stream().filter(keepTools::contains).toList();
        return new FieldSpec(name, type, labels, pattern, kept);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof FieldSpec f
                && f.name.equals(name) && f.type == type && f.labels.equals(labels)
                && Objects.equals(f.pattern, pattern) && f.tools.equals(tools);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, type, labels, pattern, tools);
    }

    @Override
    public String toString() {
        return name + ":" + type + tools;
    }
}
