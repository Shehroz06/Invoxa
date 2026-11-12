package docagent.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable final outcome for one document: what was extracted, what the policy rules
 * decided, and what it cost. This is what gets exported to JSON/CSV.
 */
public final class ExtractionResult {

    private final String docId;
    private final String source;
    private final String docType;
    private final String policy;
    private final Status status;
    private final Map<String, FieldValue> fields;
    private final Map<String, Value> derived;
    private final List<String> flags;
    private final List<String> escalations;
    private final List<String> notes;
    private final String rejection;
    private final long costMillis;
    private final String worker;
    private final long elapsedMillis;

    // Abstraction function:
    //   AF(...) = the agent `worker` processed document `docId` (from `source`), classified it as
    //       `docType`, applied policy `policy`, extracted `fields`, computed `derived`, raised
    //       `flags` and `escalations`, recorded `notes`, was rejected for `rejection` if non-null,
    //       reached decision `status`, spent costMillis/1000 credits and took elapsedMillis ms.
    // Representation invariant:
    //   all references non-null except rejection; costMillis >= 0; elapsedMillis >= 0
    //   status == REJECTED      <=> rejection != null
    //   status == NEEDS_REVIEW  <=> rejection == null && !escalations.isEmpty()
    //   every key k of fields maps to a FieldValue whose name() is k
    // Safety from rep exposure:
    //   Every collection is copied in the constructor and wrapped as unmodifiable; no client
    //   holds the copies, so getters can return them directly. Elements are immutable.

    /**
     * Creates a result. All collections are copied.
     *
     * @param docId         document id; non-blank
     * @param source        document source; non-blank
     * @param docType       classified type, e.g. "INVOICE" or "UNKNOWN"; non-blank
     * @param policy        name of the applied policy, or "-" if none; non-blank
     * @param status        the decision; must agree with rejection and escalations (see class RI)
     * @param fields        field name to extracted value; not null
     * @param derived       name to value computed by `set` actions; not null
     * @param flags         warnings; not null
     * @param escalations   reasons for human review; not null
     * @param notes         informational notes (accept/log actions); not null
     * @param rejection     rejection reason, or null if not rejected
     * @param costMillis    credits spent, in thousandths; >= 0
     * @param worker        name of the worker thread; non-blank
     * @param elapsedMillis processing time in ms; >= 0
     * @throws IllegalArgumentException if the status disagrees with rejection/escalations or a number is negative
     */
    public ExtractionResult(String docId, String source, String docType, String policy, Status status,
                            Map<String, FieldValue> fields, Map<String, Value> derived,
                            List<String> flags, List<String> escalations, List<String> notes,
                            String rejection, long costMillis, String worker, long elapsedMillis) {
        this.docId = Objects.requireNonNull(docId, "docId");
        this.source = Objects.requireNonNull(source, "source");
        this.docType = Objects.requireNonNull(docType, "docType");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.status = Objects.requireNonNull(status, "status");
        this.fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        this.derived = Collections.unmodifiableMap(new LinkedHashMap<>(derived));
        this.flags = List.copyOf(flags);
        this.escalations = List.copyOf(escalations);
        this.notes = List.copyOf(notes);
        this.rejection = rejection;
        this.costMillis = costMillis;
        this.worker = Objects.requireNonNull(worker, "worker");
        this.elapsedMillis = elapsedMillis;
        if (costMillis < 0 || elapsedMillis < 0) {
            throw new IllegalArgumentException("cost and elapsed time must be >= 0");
        }
        Status expected = rejection != null ? Status.REJECTED
                : !this.escalations.isEmpty() ? Status.NEEDS_REVIEW : Status.APPROVED;
        if (status != expected) {
            throw new IllegalArgumentException("status " + status + " disagrees with rejection/escalations (expected " + expected + ")");
        }
        assert checkRep();
    }

    private boolean checkRep() {
        for (Map.Entry<String, FieldValue> e : fields.entrySet()) {
            if (!e.getKey().equals(e.getValue().name())) {
                throw new AssertionError("ExtractionResult: field key " + e.getKey() + " holds " + e.getValue().name());
            }
        }
        return true;
    }

    /** @return the document id */
    public String docId() {
        return docId;
    }

    /** @return where the document came from */
    public String source() {
        return source;
    }

    /** @return the classified document type */
    public String docType() {
        return docType;
    }

    /** @return the applied policy's name, or "-" */
    public String policy() {
        return policy;
    }

    /** @return the decision */
    public Status status() {
        return status;
    }

    /** @return extracted fields by name, in extraction order; unmodifiable */
    public Map<String, FieldValue> fields() {
        return fields;
    }

    /** @return values computed by policy `set` actions; unmodifiable */
    public Map<String, Value> derived() {
        return derived;
    }

    /** @return warnings raised by policy rules; unmodifiable */
    public List<String> flags() {
        return flags;
    }

    /** @return reasons the document needs human review; unmodifiable */
    public List<String> escalations() {
        return escalations;
    }

    /** @return informational notes; unmodifiable */
    public List<String> notes() {
        return notes;
    }

    /** @return the rejection reason, if the document was rejected */
    public Optional<String> rejection() {
        return Optional.ofNullable(rejection);
    }

    /** @return credits spent, in thousandths of a credit */
    public long costMillis() {
        return costMillis;
    }

    /** @return the worker thread that processed the document */
    public String worker() {
        return worker;
    }

    /** @return processing time in milliseconds */
    public long elapsedMillis() {
        return elapsedMillis;
    }

    @Override
    public String toString() {
        return docId + " " + status + " " + fields.keySet();
    }
}
