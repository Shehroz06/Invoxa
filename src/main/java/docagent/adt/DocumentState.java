package docagent.adt;

import docagent.model.ExtractionResult;
import docagent.model.FieldValue;
import docagent.model.Status;
import docagent.model.Value;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Mutable ADT for the in-progress review of one document: the best value found so far for
 * each field, the credits spent against the document's budget, and the flags, escalations,
 * notes and rejection the policy rules produced.
 *
 * <p><b>Thread safety:</b> not thread-safe by design. A DocumentState is created and used by
 * exactly one AgentWorker thread and never published to another thread (thread confinement).
 * The only thing that leaves the worker is the immutable {@link ExtractionResult} snapshot.
 */
public final class DocumentState {

    private final String docId;
    private final long budgetMillis;
    private long spentMillis;
    private final Map<String, FieldValue> fields = new LinkedHashMap<>();
    private final Map<String, Value> derived = new LinkedHashMap<>();
    private final List<String> flags = new ArrayList<>();
    private final List<String> escalations = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();
    private String rejection;

    // Abstraction function:
    //   AF(docId, budgetMillis, spentMillis, fields, derived, flags, escalations, notes, rejection) =
    //     the review of document `docId` that has used spentMillis of its budgetMillis credits
    //     (both in thousandths of a credit), currently believes field k has value fields[k],
    //     has computed derived[k] for each derived name k, has raised warnings `flags`, needs
    //     human review for each reason in `escalations`, has recorded `notes`, and has been
    //     rejected for reason `rejection` if rejection != null.
    // Representation invariant:
    //   docId non-blank
    //   0 <= spentMillis <= budgetMillis
    //   for every entry (k, v) of fields: v != null and v.name().equals(k)
    //   no name is a key of both fields and derived; no derived value is MISSING
    //   flags, escalations and notes contain no null or blank strings and no duplicates
    //   rejection == null or rejection is non-blank
    // Safety from rep exposure:
    //   Every field is private; collection fields are final and never returned directly.
    //   Getters return unmodifiable copies (List.copyOf / Map.copyOf or a fresh LinkedHashMap),
    //   so clients cannot change the rep. FieldValue, Value and String are immutable, so
    //   sharing the elements is safe.

    /**
     * Starts the review of a document.
     *
     * @param docId        the document's id; non-blank
     * @param budgetMillis the credits the document may use, in thousandths; requires budgetMillis >= 0
     * @throws IllegalArgumentException if docId is blank or budgetMillis is negative
     */
    public DocumentState(String docId, long budgetMillis) {
        Objects.requireNonNull(docId, "docId");
        if (docId.isBlank()) {
            throw new IllegalArgumentException("docId is blank");
        }
        if (budgetMillis < 0) {
            throw new IllegalArgumentException("budget must be >= 0: " + budgetMillis);
        }
        this.docId = docId;
        this.budgetMillis = budgetMillis;
        assert checkRep();
    }

    /**
     * Checks the representation invariant.
     *
     * @return true (so it can be used as {@code assert checkRep();})
     * @throws AssertionError describing the first violated clause
     */
    private boolean checkRep() {
        if (docId == null || docId.isBlank()) {
            throw new AssertionError("RI: docId blank");
        }
        if (spentMillis < 0 || spentMillis > budgetMillis) {
            throw new AssertionError("RI: spent " + spentMillis + " outside [0, " + budgetMillis + "]");
        }
        for (Map.Entry<String, FieldValue> e : fields.entrySet()) {
            if (e.getValue() == null || !e.getValue().name().equals(e.getKey())) {
                throw new AssertionError("RI: field key " + e.getKey() + " does not match its value");
            }
            if (derived.containsKey(e.getKey())) {
                throw new AssertionError("RI: " + e.getKey() + " is both a field and a derived value");
            }
        }
        for (Value v : derived.values()) {
            if (v == null || v.isMissing()) {
                throw new AssertionError("RI: derived value is missing");
            }
        }
        checkMessages(flags, "flags");
        checkMessages(escalations, "escalations");
        checkMessages(notes, "notes");
        if (rejection != null && rejection.isBlank()) {
            throw new AssertionError("RI: blank rejection");
        }
        return true;
    }

    private static void checkMessages(List<String> list, String what) {
        if (list.stream().anyMatch(s -> s == null || s.isBlank())) {
            throw new AssertionError("RI: " + what + " holds a null or blank message");
        }
        if (list.stream().distinct().count() != list.size()) {
            throw new AssertionError("RI: " + what + " holds a duplicate");
        }
    }

    /** @return true if a policy rule rejected the document */
    public boolean isRejected() {
        return rejection != null;
    }

    /** @return the document id */
    public String docId() {
        assert checkRep();
        return docId;
    }

    /** @return the document's credit budget, in thousandths */
    public long budgetMillis() {
        assert checkRep();
        return budgetMillis;
    }

    /** @return credits spent so far, in thousandths; 0 <= result <= budgetMillis() */
    public long spentMillis() {
        assert checkRep();
        return spentMillis;
    }

    /** @return budgetMillis() - spentMillis() */
    public long remainingMillis() {
        assert checkRep();
        return budgetMillis - spentMillis;
    }

    /**
     * @param costMillis a cost in thousandths; requires costMillis >= 0
     * @return true iff spending costMillis would keep spentMillis() within the budget
     * @throws IllegalArgumentException if costMillis is negative
     */
    public boolean canAfford(long costMillis) {
        assert checkRep();
        if (costMillis < 0) {
            throw new IllegalArgumentException("negative cost");
        }
        return costMillis <= budgetMillis - spentMillis;
    }

    /**
     * Records that the agent spent credits on this document.
     *
     * @param costMillis a cost in thousandths; requires 0 <= costMillis and canAfford(costMillis)
     * @throws IllegalArgumentException if costMillis is negative or not affordable
     */
    public void charge(long costMillis) {
        assert checkRep();
        if (!canAfford(costMillis)) {
            throw new IllegalArgumentException("cost " + costMillis + " exceeds remaining " + remainingMillis());
        }
        spentMillis += costMillis;
        assert checkRep();
    }

    /**
     * Stores the best value for a field, replacing any earlier value for the same field.
     *
     * @param value an extracted value; not null; value.name() must not be a derived name
     * @throws IllegalArgumentException if value.name() is already used by a derived value
     */
    public void putField(FieldValue value) {
        assert checkRep();
        Objects.requireNonNull(value, "value");
        if (derived.containsKey(value.name())) {
            throw new IllegalArgumentException(value.name() + " is already a derived value");
        }
        fields.put(value.name(), value);
        assert checkRep();
    }

    /**
     * @param name a field name
     * @return the current value of field `name`, if one was extracted
     */
    public Optional<FieldValue> field(String name) {
        assert checkRep();
        return Optional.ofNullable(fields.get(name));
    }

    /** @return a snapshot of the extracted fields in extraction order; changing it does not affect this state */
    public Map<String, FieldValue> fields() {
        assert checkRep();
        return new LinkedHashMap<>(fields);
    }

    /**
     * Stores a value computed by a policy `set` action, replacing any earlier one.
     *
     * @param name  name of the derived value; must not be an extracted field's name
     * @param value the value; not null and not MISSING
     * @throws IllegalArgumentException if name is a field name or value is MISSING
     */
    public void setDerived(String name, Value value) {
        assert checkRep();
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(value, "value");
        if (fields.containsKey(name)) {
            throw new IllegalArgumentException(name + " is an extracted field and cannot be overwritten");
        }
        if (value.isMissing()) {
            throw new IllegalArgumentException("cannot store a missing derived value");
        }
        derived.put(name, value);
        assert checkRep();
    }

    /**
     * @param name a field or derived name
     * @return the field's value if extracted, else the derived value if set, else MISSING
     */
    public Value valueOf(String name) {
        assert checkRep();
        FieldValue f = fields.get(name);
        if (f != null) {
            return f.value();
        }
        return derived.getOrDefault(name, Value.missing());
    }

    /**
     * Adds a warning; adding the same message twice has no further effect.
     *
     * @param message non-blank warning text
     * @throws IllegalArgumentException if message is blank
     */
    public void flag(String message) {
        assert checkRep();
        addOnce(flags, message);
        assert checkRep();
    }

    /**
     * Marks the document as needing human review for the given reason; repeated reasons are ignored.
     *
     * @param reason non-blank reason
     * @throws IllegalArgumentException if reason is blank
     */
    public void escalate(String reason) {
        assert checkRep();
        addOnce(escalations, reason);
        assert checkRep();
    }

    /**
     * Records an informational note; repeated notes are ignored.
     *
     * @param note non-blank note
     * @throws IllegalArgumentException if note is blank
     */
    public void note(String note) {
        assert checkRep();
        addOnce(notes, note);
        assert checkRep();
    }

    /**
     * Rejects the document. The first rejection reason wins; later calls are ignored.
     *
     * @param reason non-blank reason
     * @throws IllegalArgumentException if reason is blank
     */
    public void reject(String reason) {
        assert checkRep();
        requireMessage(reason);
        if (rejection == null) {
            rejection = reason;
        }
        assert checkRep();
    }

    private static void addOnce(List<String> list, String message) {
        requireMessage(message);
        if (!list.contains(message)) {
            list.add(message);
        }
    }

    private static void requireMessage(String message) {
        Objects.requireNonNull(message, "message");
        if (message.isBlank()) {
            throw new IllegalArgumentException("message is blank");
        }
    }

    /** @return copy of the warnings, in the order raised */
    public List<String> flags() {
        assert checkRep();
        return List.copyOf(flags);
    }

    /** @return copy of the escalation reasons, in the order raised */
    public List<String> escalations() {
        assert checkRep();
        return List.copyOf(escalations);
    }

    /** @return copy of the notes, in the order recorded */
    public List<String> notes() {
        assert checkRep();
        return List.copyOf(notes);
    }

    /**
     * @return REJECTED if reject() was called, else NEEDS_REVIEW if any escalation was raised,
     *         else APPROVED
     */
    public Status status() {
        assert checkRep();
        if (rejection != null) {
            return Status.REJECTED;
        }
        return escalations.isEmpty() ? Status.APPROVED : Status.NEEDS_REVIEW;
    }

    /**
     * Freezes the current state into an immutable result.
     *
     * @param source        the document's source; non-blank
     * @param docType       the classified type; non-blank
     * @param policyName    the applied policy, or "-"; non-blank
     * @param worker        the worker thread's name; non-blank
     * @param elapsedMillis processing time; >= 0
     * @return an ExtractionResult holding copies of this state's data; later changes to this
     *         state do not affect it
     */
    public ExtractionResult snapshot(String source, String docType, String policyName, String worker, long elapsedMillis) {
        assert checkRep();
        return new ExtractionResult(docId, source, docType, policyName, status(), fields, derived,
                flags, escalations, notes, rejection, spentMillis, worker, elapsedMillis);
    }

    @Override
    public String toString() {
        return "DocumentState(" + docId + ", " + status() + ", spent " + spentMillis + "/" + budgetMillis + ")";
    }
}
