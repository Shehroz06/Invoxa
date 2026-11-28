package docagent.agent;

import docagent.adt.AuditTrail;
import docagent.model.DocumentRecord;
import docagent.model.ExtractionResult;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * A worker thread's job: take documents from the inbox and run the agent on each, until the
 * inbox says stop. Several workers run at once, each on its own document.
 */
public final class AgentWorker implements Runnable {

    private final String name;
    private final Inbox inbox;
    private final DocumentAgent agent;
    private final AuditTrail audit;
    private final Consumer<ExtractionResult> onProcessed;

    /**
     * @param name  worker name used in the audit trail, e.g. "agent-1"; non-blank
     * @param inbox where documents come from
     * @param agent the shared, thread-safe agent
     * @param audit the shared audit trail
     */
    public AgentWorker(String name, Inbox inbox, DocumentAgent agent, AuditTrail audit) {
        this(name, inbox, agent, audit, r -> { });
    }

    /**
     * Constructor with a post-processing hook invoked after each document finishes.
     */
    public AgentWorker(
            String name,
            Inbox inbox,
            DocumentAgent agent,
            AuditTrail audit,
            Consumer<ExtractionResult> onProcessed
    ) {
        this.name = Objects.requireNonNull(name);
        this.inbox = Objects.requireNonNull(inbox);
        this.agent = Objects.requireNonNull(agent);
        this.audit = Objects.requireNonNull(audit);
        this.onProcessed = Objects.requireNonNull(onProcessed);
    }

    @Override
    public void run() {
        int processed = 0;
        audit.record("-", name, "WORKER_START", "waiting for documents");
        try {
            while (true) {
                Optional<DocumentRecord> next = inbox.take();
                if (next.isEmpty()) {
                    break;
                }
                try {
                    ExtractionResult result = agent.process(next.get(), name);
                    onProcessed.accept(result);
                    processed++;
                } catch (RuntimeException e) {
                    // process() already turns document problems into escalations; this only
                    // catches e.g. a duplicate document id. Keep the worker alive.
                    audit.record(next.get().id(), name, "WORKER_ERROR", e.toString());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            audit.record("-", name, "WORKER_INTERRUPTED", "stopping early");
        }
        audit.record("-", name, "WORKER_STOP", processed + " document(s) processed");
    }
}
