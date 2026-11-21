package docagent.extract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable lookup of extraction tools by name. Shared read-only by all workers.
 */
public final class ToolRegistry {

    private final Map<String, ExtractionTool> tools;

    // Abstraction function:
    //   AF(tools) = the set of tools the agent may use, where tools[n] is the tool named n.
    // Representation invariant:
    //   for every entry (n, t): t.name().equals(n)
    // Safety from rep exposure:
    //   tools is an unmodifiable copy made in the constructor; names() returns an unmodifiable view.
    // Thread safety:
    //   immutable after construction (final field, unmodifiable map) and the tools themselves are
    //   required to be thread-safe.

    /**
     * @param list the tools; not null; names must be unique
     * @throws IllegalArgumentException if two tools share a name
     */
    public ToolRegistry(List<ExtractionTool> list) {
        Map<String, ExtractionTool> map = new LinkedHashMap<>();
        for (ExtractionTool t : list) {
            Objects.requireNonNull(t, "tool");
            if (map.put(t.name(), t) != null) {
                throw new IllegalArgumentException("duplicate tool name: " + t.name());
            }
        }
        this.tools = Collections.unmodifiableMap(map);
    }

    /** @return a registry with the regex, keyword and layout tools */
    public static ToolRegistry standard() {
        return new ToolRegistry(List.of(new RegexTool(), new KeywordTool(), new LayoutTool()));
    }

    /**
     * @param aiTool the AI extraction tool (named "gemini"); not null
     * @return the standard tools plus aiTool
     */
    public static ToolRegistry withAi(ExtractionTool aiTool) {
        return new ToolRegistry(List.of(new RegexTool(), new KeywordTool(), new LayoutTool(), aiTool));
    }

    /** @return names of every tool a policy may refer to, including the optional "gemini" tool */
    public static java.util.Set<String> knownToolNames() {
        java.util.Set<String> names = new java.util.LinkedHashSet<>(standard().names());
        names.add("gemini");
        return java.util.Collections.unmodifiableSet(names);
    }

    /**
     * @param name a tool name
     * @return the tool with that name, if registered
     */
    public Optional<ExtractionTool> get(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    /** @return the registered tool names, in registration order; unmodifiable */
    public Set<String> names() {
        return tools.keySet();
    }

    /**
     * @param names tool names
     * @return the registered tools among names, in the given order (unknown names are skipped)
     */
    public List<ExtractionTool> resolve(List<String> names) {
        List<ExtractionTool> out = new ArrayList<>();
        for (String n : names) {
            ExtractionTool t = tools.get(n);
            if (t != null) {
                out.add(t);
            }
        }
        return out;
    }
}
