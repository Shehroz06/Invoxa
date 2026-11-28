package docagent.agent;

import docagent.dsl.ast.Policy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Immutable lookup of policies by the document type they apply to.
 * Shared read-only by all worker threads (safe because it is immutable and Policy ASTs are immutable).
 */
public final class PolicySet {

    private final Map<String, Policy> byType;

    // Abstraction function: AF(byType) = "documents of type t are handled by policy byType[t]".
    // Representation invariant: for every entry (t, p): p.docType().equals(t).
    // Safety from rep exposure: byType is an unmodifiable copy; Policy is an immutable record.

    /**
     * @param policies policies with distinct document types; not null
     * @throws IllegalArgumentException if two policies share a document type
     */
    public PolicySet(List<Policy> policies) {
        Map<String, Policy> map = new LinkedHashMap<>();
        for (Policy p : policies) {
            if (map.put(p.docType(), p) != null) {
                throw new IllegalArgumentException("two policies for " + p.docType());
            }
        }
        this.byType = Collections.unmodifiableMap(map);
    }

    /**
     * @param docType a document type
     * @return the policy for that type, if any
     */
    public Optional<Policy> forType(String docType) {
        return Optional.ofNullable(byType.get(docType));
    }

    /** @return all policies; unmodifiable */
    public List<Policy> all() {
        return List.copyOf(byType.values());
    }

    /** @return the document types that have a policy, in registration order; unmodifiable */
    public java.util.Set<String> types() {
        return byType.keySet();
    }

    /** @return true if there are no policies */
    public boolean isEmpty() {
        return byType.isEmpty();
    }
}
