package docagent.ai;

import docagent.model.DocumentRecord;
import docagent.model.ExtractionResult;
import docagent.model.FieldSpec;
import docagent.model.FieldValue;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Semantic helper used selectively by the deterministic Java agent. It only <i>proposes</i>:
 * field candidates (which the agent must still pass through {@code EvidenceVerifier}), a
 * document type (which must name an existing policy), or an advisory explanation for reviewers.
 * It can never approve, reject, set a status, or bypass policy rules.
 *
 * <p>Methods never throw for AI failures; failures are reported in the return value so the
 * pipeline falls back to deterministic behaviour. Implementations must be thread-safe.
 */
public interface AiAssistant {

    /**
     * Result of asking for field values.
     *
     * @param candidates unverified candidate values, grounded to a real document line
     * @param rejected   proposals that were discarded before verification, with reasons
     * @param failure    why the call failed, if it did (then candidates is empty)
     */
    record FieldProposals(List<FieldValue> candidates, List<String> rejected, Optional<String> failure) {
        /** Copies the lists. */
        public FieldProposals {
            candidates = List.copyOf(candidates);
            rejected = List.copyOf(rejected);
            Objects.requireNonNull(failure, "failure");
        }

        /** @return proposals for a failed call */
        public static FieldProposals failed(String why) {
            return new FieldProposals(List.of(), List.of(), Optional.of(why));
        }
    }

    /**
     * Classification proposal.
     *
     * @param type            proposed document type
     * @param modelConfidence model's self-reported confidence (audit only)
     * @param reason          the model's short reason
     */
    record TypeProposal(String type, double modelConfidence, String reason) {
    }

    /** @return whether AI calls can be made (key configured and not disabled) */
    boolean enabled();

    /** @return model name for audit records */
    String model();

    /**
     * @param doc     the document; not null
     * @param docType the classified type; not null
     * @param specs   the fields still needed; not null
     * @return candidates for some of the fields (never throws)
     */
    FieldProposals proposeFields(DocumentRecord doc, String docType, List<FieldSpec> specs);

    /**
     * @param doc   the document; not null
     * @param types allowed types (policy document types); not null
     * @return a proposal whose type is one of {@code types}, or empty (never throws)
     */
    Optional<TypeProposal> classify(DocumentRecord doc, Set<String> types);

    /**
     * @param result    an extraction result
     * @param lowFields description of the weak fields
     * @return an advisory explanation for a human reviewer, or empty (never throws)
     */
    Optional<String> explain(ExtractionResult result, String lowFields);

    /**
     * Asks for an advisory investigation of a detected financial anomaly: why it may be
     * suspicious, likely causes, and what a reviewer should check. It never decides anything.
     *
     * @param anomaly   one-line description of the anomaly; not null
     * @param evidence  the facts the deterministic rule used; not null
     * @param result    the document's extraction result; not null
     * @return a short structured summary, or empty if unavailable (never throws)
     */
    default Optional<String> investigate(String anomaly, List<String> evidence, ExtractionResult result) {
        return Optional.empty();
    }

    /** @return an assistant that is never enabled and never calls anything */
    static AiAssistant disabled() {
        return DisabledAiAssistant.INSTANCE;
    }
}

/** The no-op assistant used when Gemini is not configured. */
final class DisabledAiAssistant implements AiAssistant {
    static final DisabledAiAssistant INSTANCE = new DisabledAiAssistant();

    private DisabledAiAssistant() {
    }

    @Override
    public boolean enabled() {
        return false;
    }

    @Override
    public String model() {
        return "none";
    }

    @Override
    public FieldProposals proposeFields(DocumentRecord doc, String docType, List<FieldSpec> specs) {
        return FieldProposals.failed("AI assistant disabled");
    }

    @Override
    public Optional<TypeProposal> classify(DocumentRecord doc, Set<String> types) {
        return Optional.empty();
    }

    @Override
    public Optional<String> explain(ExtractionResult result, String lowFields) {
        return Optional.empty();
    }
}
