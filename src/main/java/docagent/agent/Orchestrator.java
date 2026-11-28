package docagent.agent;

import docagent.adt.AuditTrail;
import docagent.adt.CostLedger;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.event.DocumentPayload;
import docagent.event.EventDispatcher;
import docagent.event.EventHandler;
import docagent.event.EventRouter;
import docagent.event.EventStatusTracker;
import docagent.event.EventType;
import docagent.event.EventValidator;
import docagent.event.FilePayload;
import docagent.event.IdempotencyGuard;
import docagent.model.AuditEvent;
import docagent.model.DocumentRecord;
import docagent.anomaly.AnomalyDetectionAgent;
import docagent.anomaly.AnomalyRepository;
import docagent.model.ExtractionResult;
import docagent.trigger.AnomalyInvestigationHandler;
import docagent.trigger.AnomalyTrigger;
import docagent.trigger.LowConfidenceAnalysisHandler;
import docagent.trigger.LowConfidenceTrigger;

import docagent.notify.Notification;
import docagent.notify.NotificationCenter;
import docagent.notify.NotificationTrigger;

import docagent.anomaly.InvoiceFingerprint;
import docagent.contract.ContractExpiryHandler;
import docagent.contract.ContractExpiryMonitor;
import docagent.contract.ContractRecords;
import docagent.persist.ContentHash;
import docagent.persist.InMemoryPlatformStore;
import docagent.persist.PersistenceWriter;
import docagent.persist.PlatformStore;
import docagent.persist.StoreException;
import docagent.persist.StoreModels.NotificationRecord;

import java.nio.file.Path;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Dependency-injected orchestrator that wires the event router, idempotency guard, bounded
 * {@link Inbox}, worker thread pool, and {@link DocumentAgent} instances:
 * <pre>
 *   Trigger / DocumentStream --PlatformEvent--> EventDispatcher --DocumentRecord--> Inbox --> [agent-1 .. agent-N]
 *                                                                                                | shared ADTs:
 *                                                                                                | CostLedger, AuditTrail,
 *                                                                                                | ReviewQueue, ResultRepository
 * </pre>
 */
public final class Orchestrator {

    private final OrchestratorDependencies deps;

    /**
     * Creates an orchestrator with default production dependencies.
     */
    public Orchestrator() {
        this(OrchestratorDependencies.defaults());
    }

    /**
     * Creates an orchestrator with explicitly injected dependencies.
     *
     * @param dependencies injected collaborators; not null
     */
    public Orchestrator(OrchestratorDependencies dependencies) {
        this.deps = Objects.requireNonNull(dependencies, "dependencies");
    }

    /**
     * @return the injected dependencies used by this orchestrator
     */
    public OrchestratorDependencies dependencies() {
        return deps;
    }

    /**
     * Starts an event-driven {@link PipelineSession} with live worker threads ready to process
     * {@code DOCUMENT_LOADED}, {@code DOCUMENT_DISCOVERED}, and {@code DOCUMENT_UPLOADED} events.
     *
     * @param workers            number of worker threads; >= 1
     * @param globalBudgetMillis shared run credit budget in thousandths; >= 0
     * @param queueCapacity      bounded inbox capacity; >= 1
     * @param policies           policies by document type; not null
     * @param listener           audit listener; not null
     * @return running session that accepts events and produces a {@link RunReport} on close
     */
    public PipelineSession startSession(
            int workers,
            long globalBudgetMillis,
            int queueCapacity,
            PolicySet policies,
            Consumer<AuditEvent> listener
    ) {
        if (workers < 1 || queueCapacity < 1 || globalBudgetMillis < 0) {
            throw new IllegalArgumentException("invalid session settings");
        }
        Objects.requireNonNull(policies, "policies");
        Objects.requireNonNull(listener, "listener");

        // Phase 6: everything the session produces is also written to the durable store, on a
        // background writer thread so a slow or unavailable database never blocks the agents.
        // Without a configured database each session keeps its own in-memory store, so sessions stay
        // independent (as before Phase 6); with one, history and duplicates span restarts.
        boolean durable = deps.store().isPresent();
        PlatformStore store = deps.store().orElseGet(InMemoryPlatformStore::new);
        Set<String> sessionDocs = ConcurrentHashMap.newKeySet();
        String sessionId = UUID.randomUUID().toString().substring(0, 13);
        PersistenceWriter writer = new PersistenceWriter(store, sessionId,
                msg -> System.err.println("[store] " + msg));
        AuditTrail audit = new AuditTrail(deps.clock(), e -> {
            listener.accept(e);
            writer.audit(e);
        });
        CostLedger ledger = new CostLedger(globalBudgetMillis);
        ReviewQueue reviews = new ReviewQueue();
        ResultRepository results = new ResultRepository();
        AnomalyDetectionAgent anomalyAgent = deps.newAnomalyAgent();
        AnomalyRepository anomalies = anomalyAgent.repository();
        if (durable) {
            restoreInvoiceHistory(store, anomalyAgent, audit);
        }
        DocumentAgent agent = deps.agentFactory().create(policies, ledger, audit, reviews, results, anomalyAgent);
        Inbox inbox = new Inbox(queueCapacity);

        // facts known at ingestion, needed when the result is saved (removed once saved)
        Map<String, String> hashes = new ConcurrentHashMap<>();
        Map<String, Map<String, String>> metadata = new ConcurrentHashMap<>();
        Map<String, String> renewalClauses = new ConcurrentHashMap<>();
        results.subscribe(r -> {
            Instant at = deps.clock().instant();
            Optional<String> hash = Optional.ofNullable(hashes.remove(r.docId()));
            Map<String, String> meta = Optional.ofNullable(metadata.remove(r.docId())).orElse(Map.of());
            Optional<String> renewal = Optional.ofNullable(renewalClauses.remove(r.docId()));
            writer.submit("document " + r.docId(), s -> s.saveDocument(r, hash, meta, at));
            ContractRecords.fromResult(r, renewal, at)
                    .ifPresent(c -> writer.submit("contract " + r.docId(), s -> s.saveContract(c)));
        });
        reviews.subscribe(t -> writer.submit("review task " + t.docId(),
                s -> s.openReviewTask(t.docId(), t.source(), t.reasons(), t.createdAt())));
        anomalies.subscribe(a -> writer.submit("anomaly " + a.anomalyId(), s -> s.saveAnomaly(a)));

        EventRouter router = new EventRouter();
        EventHandler ingestHandler = event -> {
            DocumentRecord doc = extractDocument(event, audit);
            String hash = ContentHash.of(doc);
            if (durable && event.type() != EventType.DOCUMENT_LOADED) {
                // a trigger (folder, upload, Gmail, Drive) may deliver a file seen before a restart;
                // documents of this session are left to the existing per-session idempotency rules
                Optional<String> known = knownContent(store, hash, audit);
                if (known.isPresent() && !known.get().equals(doc.id()) && !sessionDocs.contains(known.get())) {
                    audit.record(doc.id(), event.source(), "DUPLICATE_CONTENT_SKIPPED",
                            "same content as already processed document " + known.get());
                    return;
                }
            }
            sessionDocs.add(doc.id());
            hashes.put(doc.id(), hash);
            metadata.put(doc.id(), Map.of("trigger", event.type().name(), "event_source", event.source(),
                    "event_id", event.eventId(), "received_at", doc.receivedAt().toString()));
            ContractRecords.renewalClause(doc).ifPresent(c -> renewalClauses.put(doc.id(), c));
            inbox.put(doc);
            audit.record(doc.id(), event.source(), "QUEUED", doc.source());
        };
        router.register(EventType.DOCUMENT_LOADED, ingestHandler);
        router.register(EventType.DOCUMENT_DISCOVERED, ingestHandler);
        router.register(EventType.DOCUMENT_UPLOADED, ingestHandler);
        router.register(EventType.EMAIL_RECEIVED, ingestHandler);
        router.register(EventType.DRIVE_DOCUMENT_ADDED, ingestHandler);
        router.register(EventType.LOW_CONFIDENCE_EXTRACTION,
                new LowConfidenceAnalysisHandler(results, reviews, audit, deps.clock(), deps.aiAssistant()));
        router.register(EventType.ANOMALY_DETECTED,
                new AnomalyInvestigationHandler(anomalies, results, reviews, audit, deps.clock(), deps.aiAssistant()));
        router.register(EventType.SCHEDULED_TASK,
                event -> audit.record("-", event.source(), "SCHEDULED_EVENT_HANDLED", event.payload().summary()));

        NotificationCenter notifications = new NotificationCenter(deps.notificationService(),
                notificationKinds(deps.config().googleWorkspace().notifyKinds()), audit);
        notifications.subscribe((n, outcome) -> {
            NotificationRecord rec = new NotificationRecord(n.documentId(), n.kind().name(), n.priority().name(),
                    notifications.channel(), outcome, n.subject(), n.dedupKey(), deps.clock().instant());
            writer.submit("notification " + n.dedupKey(), s -> s.saveNotification(rec));
        });
        router.register(EventType.CONTRACT_EXPIRING,
                new ContractExpiryHandler(audit, writer, notifications, deps.clock()));

        EventStatusTracker tracker = new EventStatusTracker(deps.clock());
        tracker.subscribe(rec -> writer.submit("event " + rec.eventId(), s -> s.saveEvent(rec)));
        EventDispatcher dispatcher = new EventDispatcher(
                router,
                new IdempotencyGuard(),
                tracker,
                new EventValidator(),
                audit,
                true
        );

        LowConfidenceTrigger lowConfidenceTrigger = new LowConfidenceTrigger(
                deps.config().triggers().lowConfidenceThreshold(),
                dispatcher
        );

        AnomalyTrigger anomalyTrigger = new AnomalyTrigger(anomalies, dispatcher);
        NotificationTrigger notificationTrigger = new NotificationTrigger(notifications, anomalies);
        Consumer<ExtractionResult> afterEachDocument = r -> {
            anomalyTrigger.inspect(r);
            lowConfidenceTrigger.inspect(r);
            notificationTrigger.inspect(r);
        };

        long start = System.nanoTime();
        ExecutorService pool = Executors.newFixedThreadPool(workers, named("agent-"));
        for (int i = 1; i <= workers; i++) {
            pool.execute(new AgentWorker("agent-" + i, inbox, agent, audit, afterEachDocument));
        }
        ContractExpiryMonitor contracts = new ContractExpiryMonitor(store, deps.clock(),
                alert -> dispatcher.dispatch(ContractExpiryHandler.event(alert)));
        return new PipelineSession(workers, start, inbox, pool, dispatcher, ledger, audit, reviews, results, anomalies,
                notifications, writer, contracts);
    }

    /**
     * Loads invoices stored by earlier runs into the duplicate detector, so a duplicate invoice
     * is caught even when the original was processed before a restart. A store failure is
     * audited and detection continues with this session's invoices only.
     */
    private static void restoreInvoiceHistory(PlatformStore store, AnomalyDetectionAgent agent, AuditTrail audit) {
        try {
            List<InvoiceFingerprint> history = store.invoiceHistory();
            history.forEach(agent.registry()::register);
            if (!history.isEmpty()) {
                audit.record("-", "store", "HISTORY_RESTORED", history.size() + " earlier invoice(s) from " + store.kind());
            }
        } catch (StoreException e) {
            audit.record("-", "store", "STORE_UNAVAILABLE", "invoice history not loaded: " + e.getMessage());
        }
    }

    /** @return the id of an already stored document with this content; empty if none or store down */
    private static Optional<String> knownContent(PlatformStore store, String hash, AuditTrail audit) {
        try {
            return store.findDocumentByContentHash(hash);
        } catch (StoreException e) {
            audit.record("-", "store", "STORE_UNAVAILABLE", "duplicate-content check skipped: " + e.getMessage());
            return Optional.empty();
        }
    }

    /** Maps configured names to kinds; unknown names are ignored. */
    private static Set<Notification.Kind> notificationKinds(Set<String> names) {
        Set<Notification.Kind> kinds = EnumSet.noneOf(Notification.Kind.class);
        for (Notification.Kind k : Notification.Kind.values()) {
            if (names.contains(k.name())) {
                kinds.add(k);
            }
        }
        return kinds;
    }

    /**
     * Runs the agents over every document in {@code cfg.inbox()} using the event-driven pipeline.
     *
     * @param cfg      run settings; not null
     * @param policies the policies; not null
     * @param listener receives every audit event as it happens (must be fast; called under the
     *                 audit trail's lock); not null
     * @return the run report
     * @throws InterruptedException if the calling thread is interrupted while waiting
     */
    public RunReport run(RunConfig cfg, PolicySet policies, Consumer<AuditEvent> listener) throws InterruptedException {
        Objects.requireNonNull(cfg, "cfg");
        PipelineSession session = startSession(
                cfg.workers(), cfg.globalBudgetMillis(), cfg.queueCapacity(), policies, listener);

        Inbox streamInbox = new Inbox(cfg.queueCapacity());
        // DocumentStream uses session.dispatcher() directly, which routes DOCUMENT_LOADED to the session inbox.
        Thread producer = new Thread(
                new DocumentStream(
                        cfg.inbox(),
                        deps.loader(),
                        streamInbox,
                        session.audit(),
                        session.reviews(),
                        session.results(),
                        session.dispatcher(),
                        cfg.minDelayMs(),
                        cfg.maxDelayMs(),
                        cfg.seed()
                ),
                "inbox-stream"
        );
        producer.start();
        producer.join();
        return session.awaitReport();
    }

    private DocumentRecord extractDocument(docagent.event.PlatformEvent event, AuditTrail audit) throws Exception {
        if (event.payload() instanceof DocumentPayload dp) {
            return dp.document();
        }
        if (event.payload() instanceof FilePayload fp) {
            Path file = fp.file();
            docagent.ingest.DocumentLoader.Loaded detail = deps.loader().loadDetailed(file);
            DocumentRecord loaded = detail.document().withReceivedAt(deps.clock().instant());
            if (detail.ocrPages() > 0) {
                String id = fp.documentId().orElse(loaded.id());
                audit.record(id, event.source(), "OCR_APPLIED", detail.ocrPages() + " of " + loaded.pages().size()
                        + " page(s) read by OCR (" + detail.ocrEngine().orElse("?") + "); values come from a scan, check them carefully");
            }
            if (fp.documentId().isPresent() && !fp.documentId().get().equals(loaded.id())) {
                return new DocumentRecord(fp.documentId().get(), loaded.source(), loaded.pages(), loaded.receivedAt(), loaded.ocrPages());
            }
            return loaded;
        }
        throw new IllegalArgumentException("Unsupported payload for document ingestion: " + event.payload().getClass().getSimpleName());
    }

    private static ThreadFactory named(String prefix) {
        AtomicInteger n = new AtomicInteger();
        return r -> new Thread(r, prefix + "thread-" + n.incrementAndGet());
    }
}
