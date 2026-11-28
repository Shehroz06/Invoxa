package docagent.agent;

import docagent.adt.AuditTrail;
import docagent.adt.CostLedger;
import docagent.adt.DocumentState;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.ai.AiAssistant;
import docagent.anomaly.AnomalyDetector;
import docagent.anomaly.AnomalyResult;
import docagent.dsl.Interpreter;
import docagent.dsl.ast.Action;
import docagent.dsl.ast.Policy;
import docagent.extract.DocumentClassifier;
import docagent.extract.EvidenceVerifier;
import docagent.extract.ExtractionTool;
import docagent.extract.ToolPlanner;
import docagent.extract.ToolRegistry;
import docagent.model.DocumentRecord;
import docagent.model.ExtractionResult;
import docagent.model.FieldSpec;
import docagent.model.FieldValue;
import docagent.model.ReviewTicket;
import docagent.model.Status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The agent: processes one document through the loop
 * <pre>
 *   perceive (document) -> classify -> for each field: plan tools -> act (run tool) -> verify evidence
 *   -> reason (DSL rules) -> adapt (retry a field with a stronger tool) -> decide (approve / review / reject)
 * </pre>
 * and records every step in the audit trail.
 *
 * <p><b>Thread safety:</b> one DocumentAgent is shared by all workers. All its fields are final
 * and point to objects that are immutable (PolicySet, ToolRegistry, ToolPlanner,
 * EvidenceVerifier, DocumentClassifier, Interpreter) or thread-safe (CostLedger, AuditTrail,
 * ReviewQueue, ResultRepository). Everything about one document (its DocumentState) is a local
 * variable of {@link #process}, so it is confined to the calling thread.
 */
public final class DocumentAgent {

    private final PolicySet policies;
    private final ToolRegistry tools;
    private final ToolPlanner planner;
    private final EvidenceVerifier verifier;
    private final DocumentClassifier classifier;
    private final Interpreter interpreter;
    private final CostLedger ledger;
    private final AuditTrail audit;
    private final ReviewQueue reviews;
    private final ResultRepository results;
    private final AiAssistant ai;
    private final AnomalyDetector anomalyDetector;

    /**
     * Creates an agent without AI assistance (deterministic tools only).
     *
     * @param policies    policies by document type
     * @param tools       available extraction tools
     * @param planner     tool planner
     * @param verifier    evidence verifier
     * @param classifier  document classifier
     * @param interpreter DSL interpreter
     * @param ledger      shared credit pool
     * @param audit       shared audit trail
     * @param reviews     shared review queue
     * @param results     shared result store
     */
    public DocumentAgent(PolicySet policies, ToolRegistry tools, ToolPlanner planner, EvidenceVerifier verifier,
                         DocumentClassifier classifier, Interpreter interpreter, CostLedger ledger,
                         AuditTrail audit, ReviewQueue reviews, ResultRepository results) {
        this(policies, tools, planner, verifier, classifier, interpreter, ledger, audit, reviews, results,
                AiAssistant.disabled());
    }

    /**
     * Creates an agent that may consult an AI assistant selectively: to classify documents the
     * keyword classifier cannot place, and to propose values for fields the deterministic tools
     * (and DSL retry rules) left missing or below the policy threshold. Every AI value is checked
     * by the EvidenceVerifier before use; the AI never decides the document's status.
     *
     * @param ai the AI assistant; not null (use {@link AiAssistant#disabled()} for none)
     */
    public DocumentAgent(PolicySet policies, ToolRegistry tools, ToolPlanner planner, EvidenceVerifier verifier,
                         DocumentClassifier classifier, Interpreter interpreter, CostLedger ledger,
                         AuditTrail audit, ReviewQueue reviews, ResultRepository results, AiAssistant ai) {
        this(policies, tools, planner, verifier, classifier, interpreter, ledger, audit, reviews, results, ai,
                AnomalyDetector.none());
    }

    /**
     * Creates an agent with AI assistance and financial anomaly detection (Phase 4). Anomalies
     * are detected after extraction and before the policy rules run; the policy decides what they
     * mean through the anomalies() and anomaly_severity() functions.
     *
     * @param anomalyDetector anomaly detector; not null (use {@link AnomalyDetector#none()} for none)
     */
    public DocumentAgent(PolicySet policies, ToolRegistry tools, ToolPlanner planner, EvidenceVerifier verifier,
                         DocumentClassifier classifier, Interpreter interpreter, CostLedger ledger,
                         AuditTrail audit, ReviewQueue reviews, ResultRepository results, AiAssistant ai,
                         AnomalyDetector anomalyDetector) {
        this.anomalyDetector = Objects.requireNonNull(anomalyDetector, "anomalyDetector");
        this.ai = Objects.requireNonNull(ai, "ai");
        this.policies = Objects.requireNonNull(policies);
        this.tools = Objects.requireNonNull(tools);
        this.planner = Objects.requireNonNull(planner);
        this.verifier = Objects.requireNonNull(verifier);
        this.classifier = Objects.requireNonNull(classifier);
        this.interpreter = Objects.requireNonNull(interpreter);
        this.ledger = Objects.requireNonNull(ledger);
        this.audit = Objects.requireNonNull(audit);
        this.reviews = Objects.requireNonNull(reviews);
        this.results = Objects.requireNonNull(results);
    }

    /**
     * Processes one document end to end. Never throws for a problem with the document or an
     * internal failure: such problems become an escalation, so the document still gets a result.
     *
     * @param doc    the document; not null; its id must not have been processed before
     * @param worker name of the calling worker, for the audit trail; non-blank
     * @return the result, which has also been stored in the ResultRepository and, if it needs
     *         review, submitted to the ReviewQueue
     * @throws IllegalStateException if a document with the same id was already processed
     */
    public ExtractionResult process(DocumentRecord doc, String worker) {
        long start = System.nanoTime();
        DocumentState state = null;
        String type = DocumentClassifier.UNKNOWN;
        String policyName = "-";
        try {
            audit.record(doc.id(), worker, "RECEIVED", doc.source() + " (" + doc.pageCount() + " page(s), " + doc.lineCount() + " lines)");
            type = classifier.classify(doc);
            if (DocumentClassifier.UNKNOWN.equals(type) && ai.enabled() && !policies.isEmpty()) {
                type = aiClassify(doc, worker).orElse(type);
            }
            Optional<Policy> policy = policies.forType(type);
            audit.record(doc.id(), worker, "CLASSIFIED", type + policy.map(p -> " -> policy " + p.name()).orElse(" -> no policy"));
            if (policy.isEmpty()) {
                state = new DocumentState(doc.id(), 0);
                state.escalate("No policy for document type " + type);
            } else {
                Policy p = policy.get();
                policyName = p.name();
                state = new DocumentState(doc.id(), p.budgetMillis());
                for (FieldSpec spec : p.fields()) {
                    extractField(doc, p, spec, state, worker);
                }
                StateRuleContext ctx = new StateRuleContext(state, worker, audit);
                for (Action.Retry r : new LinkedHashSet<>(interpreter.retryRequests(p, ctx))) {
                    retry(doc, p, r, state, worker);
                }
                if (ai.enabled()) {
                    aiFallback(doc, p, type, state, worker);
                }
                List<AnomalyResult> anomalies = detectAnomalies(doc, type, state, worker);
                Interpreter.Report report = interpreter.execute(p, new StateRuleContext(state, worker, audit, anomalies));
                for (String error : report.errors()) {
                    audit.record(doc.id(), worker, "RULE_ERROR", error);
                }
                if (doc.ocrPages() > 0) {
                    ocrNeedsHumanCheck(doc, p, state, worker);
                }
            }
        } catch (RuntimeException | AssertionError e) {
            // Safety net: a bug in a tool or rule must not kill the worker or lose the document.
            // AssertionError is caught on purpose so that failed runtime assertions (-ea) are
            // reported per document, which is how the bug-fix sprint localised its bugs.
            if (state == null) {
                state = new DocumentState(doc.id(), 0);
            }
            String message = "Internal error: " + e;
            state.escalate(message);
            audit.record(doc.id(), worker, "INTERNAL_ERROR", message);
        }
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        ExtractionResult result = state.snapshot(doc.source(), type, policyName, worker, elapsed);
        results.add(result);
        if (result.status() == Status.NEEDS_REVIEW) {
            reviews.submit(new ReviewTicket(doc.id(), doc.source(), result.escalations(), Instant.now()));
        }
        audit.record(doc.id(), worker, "DONE", result.status() + ", " + result.fields().size() + " field(s), "
                + credits(result.costMillis()) + " credits, " + elapsed + " ms");
        return result;
    }

    /**
     * A document read by OCR may contain misread characters (1 read as i, 0 as 6). On a typed PDF a
     * warning such as "invoice number format" is cosmetic; on a scan it usually means a misread.
     * So an OCR'd document that the policy would approve is sent to a person if any rule raised a
     * warning or any policy field was not found. Rejections and escalations are left as they are.
     */
    private void ocrNeedsHumanCheck(DocumentRecord doc, Policy policy, DocumentState state, String worker) {
        if (state.isRejected() || !state.escalations().isEmpty()) {
            return;
        }
        List<String> missing = policy.fields().stream().map(FieldSpec::name)
                .filter(n -> state.valueOf(n).isMissing()).toList();
        if (state.flags().isEmpty() && missing.isEmpty()) {
            return;
        }
        String why = "Read by OCR from a scan: confirm the values against the image ("
                + (state.flags().isEmpty() ? "" : "warnings: " + String.join("; ", state.flags()))
                + (state.flags().isEmpty() || missing.isEmpty() ? "" : "; ")
                + (missing.isEmpty() ? "" : "not found: " + String.join(", ", missing)) + ")";
        state.escalate(why);
        audit.record(doc.id(), worker, "OCR_REVIEW", why);
    }

    private void extractField(DocumentRecord doc, Policy policy, FieldSpec spec, DocumentState state, String worker) {
        List<ExtractionTool> allowed = tools.resolve(spec.tools());
        ToolPlanner.Plan plan = planner.plan(allowed, spec.type(), policy.threshold(), state.remainingMillis());
        audit.record(doc.id(), worker, "PLAN", spec.name() + ": " + names(plan.tools())
                + " (expected " + pct(plan.expectedConfidence()) + ", " + credits(plan.costMillis()) + " credits"
                + (plan.meetsThreshold() ? "" : ", cannot reach threshold") + ")");

        // Planned tools first, cheapest first; then the other allowed tools as fallbacks.
        List<ExtractionTool> attempts = new ArrayList<>(plan.tools());
        allowed.stream().filter(t -> !attempts.contains(t))
                .sorted(Comparator.comparingLong(ExtractionTool::costMillis)).forEach(attempts::add);

        FieldValue best = null;
        for (ExtractionTool tool : attempts) {
            if (best != null && best.confidence() + 1e-9 >= policy.threshold()) {
                break;
            }
            Optional<FieldValue> found = runTool(doc, spec, tool, state, worker);
            if (found.isPresent() && (best == null || found.get().confidence() > best.confidence())) {
                best = found.get();
            }
        }
        if (best != null) {
            state.putField(best);
        } else {
            audit.record(doc.id(), worker, "FIELD_MISSING", spec.name());
        }
    }

    private Optional<FieldValue> runTool(DocumentRecord doc, FieldSpec spec, ExtractionTool tool,
                                         DocumentState state, String worker) {
        if (!state.canAfford(tool.costMillis())) {
            audit.record(doc.id(), worker, "SKIPPED", spec.name() + " via " + tool.name() + ": document budget used up");
            return Optional.empty();
        }
        if (!ledger.tryCharge(tool.costMillis())) {
            audit.record(doc.id(), worker, "SKIPPED", spec.name() + " via " + tool.name() + ": run budget exhausted");
            return Optional.empty();
        }
        state.charge(tool.costMillis());
        Optional<FieldValue> found = tool.extract(doc, spec);
        if (found.isEmpty()) {
            audit.record(doc.id(), worker, "TOOL_MISS", spec.name() + " via " + tool.name());
            return Optional.empty();
        }
        Optional<String> problem = verifier.check(doc, found.get());
        if (problem.isPresent()) {
            audit.record(doc.id(), worker, "EVIDENCE_REJECTED", spec.name() + " via " + tool.name() + ": " + problem.get());
            return Optional.empty();
        }
        FieldValue v = found.get();
        audit.record(doc.id(), worker, "TOOL_HIT", spec.name() + " = " + v.value().render() + " via " + tool.name()
                + " (" + pct(v.confidence()) + ", " + v.evidence() + ")");
        return found;
    }

    private void retry(DocumentRecord doc, Policy policy, Action.Retry r, DocumentState state, String worker) {
        Optional<FieldSpec> spec = policy.field(r.field());
        Optional<ExtractionTool> tool = tools.get(r.tool());
        if (spec.isEmpty() || tool.isEmpty()) {
            return;   // cannot happen for validated policies
        }
        audit.record(doc.id(), worker, "RETRY", r.field() + " with " + r.tool());
        Optional<FieldValue> found = runTool(doc, spec.get(), tool.get(), state, worker);
        Optional<FieldValue> current = state.field(r.field());
        if (found.isPresent() && (current.isEmpty() || found.get().confidence() > current.get().confidence())) {
            state.putField(found.get());
        }
    }

    /**
     * Runs the financial anomaly checks on the verified fields, before the policy decides, so
     * rules can use anomalies() and anomaly_severity(). A failure here is audited and treated as
     * "no anomalies found" plus an escalation, never as an approval.
     */
    private List<AnomalyResult> detectAnomalies(DocumentRecord doc, String type, DocumentState state, String worker) {
        try {
            List<AnomalyResult> found = anomalyDetector.detect(doc.id(), doc.source(), type, state.fields());
            for (AnomalyResult a : found) {
                audit.record(doc.id(), worker, a.severity().needsReview() ? "ANOMALY" : "ANOMALY_RECORDED", a.summaryLine());
            }
            return found;
        } catch (RuntimeException e) {
            audit.record(doc.id(), worker, "ANOMALY_CHECK_FAILED", e.toString());
            state.escalate("Anomaly check failed: " + e.getClass().getSimpleName());
            return List.of();
        }
    }

    private Optional<String> aiClassify(DocumentRecord doc, String worker) {
        audit.record(doc.id(), worker, "AI_REQUEST", "classify via " + ai.model() + " (keyword classifier: UNKNOWN)");
        Optional<AiAssistant.TypeProposal> t = ai.classify(doc, policies.types());
        if (t.isEmpty()) {
            audit.record(doc.id(), worker, "AI_NO_RESULT", "classification: no usable type");
            return Optional.empty();
        }
        audit.record(doc.id(), worker, "AI_CLASSIFIED", t.get().type() + " (model says " + pct(t.get().modelConfidence())
                + ": " + t.get().reason() + ")");
        return Optional.of(t.get().type());
    }

    /**
     * Asks the AI for fields that are still missing or below the policy threshold after the
     * deterministic tools and DSL retries. Each candidate must pass the EvidenceVerifier.
     * Unsupported claims and disagreements with deterministic values escalate the document.
     */
    private void aiFallback(DocumentRecord doc, Policy policy, String type, DocumentState state, String worker) {
        List<FieldSpec> weak = new ArrayList<>();
        for (FieldSpec spec : policy.fields()) {
            Optional<FieldValue> cur = state.field(spec.name());
            if (cur.isEmpty() || cur.get().confidence() + 1e-9 < policy.threshold()) {
                weak.add(spec);
            }
        }
        if (weak.isEmpty()) {
            return;
        }
        audit.record(doc.id(), worker, "AI_REQUEST", "extract " + weak.stream().map(FieldSpec::name)
                .collect(Collectors.joining(", ")) + " via " + ai.model());
        AiAssistant.FieldProposals proposals = ai.proposeFields(doc, type, weak);
        if (proposals.failure().isPresent()) {
            // Graceful fallback: keep the deterministic result unchanged.
            audit.record(doc.id(), worker, "AI_UNAVAILABLE", proposals.failure().get());
            return;
        }
        for (String r : proposals.rejected()) {
            audit.record(doc.id(), worker, "AI_REJECTED", r);
            String field = r.contains(":") ? r.substring(0, r.indexOf(':')) : r;
            if (policy.field(field).isPresent()) {
                state.escalate("AI suggested an unsupported value for " + field);
            }
        }
        for (FieldValue candidate : proposals.candidates()) {
            Optional<String> problem = verifier.check(doc, candidate);
            if (problem.isPresent()) {
                audit.record(doc.id(), worker, "EVIDENCE_REJECTED", candidate.name() + " via "
                        + candidate.tool() + ": " + problem.get());
                state.escalate("AI suggested an unsupported value for " + candidate.name());
                continue;
            }
            Optional<FieldValue> current = state.field(candidate.name());
            if (current.isPresent() && !current.get().value().equals(candidate.value())) {
                audit.record(doc.id(), worker, "AI_DISAGREES", candidate.name() + ": " + current.get().tool() + " read "
                        + current.get().value().render() + ", " + candidate.tool() + " read " + candidate.value().render());
                state.escalate("Deterministic and AI extraction disagree on " + candidate.name());
                continue;
            }
            audit.record(doc.id(), worker, "TOOL_HIT", candidate.name() + " = " + candidate.value().render() + " via "
                    + candidate.tool() + " (" + pct(candidate.confidence()) + " after evidence check, "
                    + candidate.evidence() + ")");
            if (current.isEmpty() || candidate.confidence() > current.get().confidence()) {
                state.putField(candidate);
            }
        }
    }

    private static String names(List<ExtractionTool> list) {
        return list.isEmpty() ? "(none)" : list.stream().map(ExtractionTool::name).collect(Collectors.joining(" + "));
    }

    private static String pct(double confidence) {
        return String.format(Locale.ROOT, "%.0f%%", confidence * 100);
    }

    static String credits(long millis) {
        return BigDecimal.valueOf(millis).movePointLeft(3).stripTrailingZeros().toPlainString();
    }
}
