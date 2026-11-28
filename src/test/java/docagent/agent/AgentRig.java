package docagent.agent;

import docagent.TestDocs;
import docagent.adt.AuditTrail;
import docagent.adt.CostLedger;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.dsl.Interpreter;
import docagent.extract.DocumentClassifier;
import docagent.extract.EvidenceVerifier;
import docagent.extract.ToolPlanner;
import docagent.extract.ToolRegistry;

/** Test fixture: one agent wired to fresh shared stores and the real policies. */
public final class AgentRig {
    /** Shared audit trail. */
    public final AuditTrail audit = new AuditTrail();
    /** Shared review queue. */
    public final ReviewQueue reviews = new ReviewQueue();
    /** Shared result store. */
    public final ResultRepository results = new ResultRepository();
    /** Shared ledger. */
    public final CostLedger ledger;
    /** The agent. */
    public final DocumentAgent agent;

    /** @param ledgerMillis run budget in thousandths of a credit */
    public AgentRig(long ledgerMillis) {
        ledger = new CostLedger(ledgerMillis);
        agent = new DocumentAgent(new PolicySet(TestDocs.realPolicies()), ToolRegistry.standard(), new ToolPlanner(),
                new EvidenceVerifier(), DocumentClassifier.standard(), new Interpreter(), ledger, audit, reviews, results);
    }
}
