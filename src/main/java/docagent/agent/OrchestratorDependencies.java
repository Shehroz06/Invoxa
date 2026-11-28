package docagent.agent;

import docagent.adt.AuditTrail;
import docagent.adt.CostLedger;
import docagent.adt.ResultRepository;
import docagent.adt.ReviewQueue;
import docagent.ai.AiAssistant;
import docagent.anomaly.AnomalyDetectionAgent;
import docagent.anomaly.AnomalyDetector;
import docagent.notify.NotificationService;
import docagent.ai.AiUsageTracker;
import docagent.ai.GeminiAssistant;
import docagent.ai.GeminiClient;
import docagent.ai.GeminiExtractionTool;
import docagent.ai.GeminiService;
import docagent.config.PlatformConfig;
import docagent.dsl.Interpreter;
import docagent.extract.DocumentClassifier;
import docagent.extract.EvidenceVerifier;
import docagent.extract.ToolPlanner;
import docagent.extract.ToolRegistry;
import docagent.ingest.DocumentLoader;

import java.time.Clock;
import java.util.Objects;
import java.util.function.Function;

/**
 * Immutable dependency bundle injected into {@link Orchestrator}.
 * Eliminates hardcoded internal construction inside the orchestrator and allows callers and
 * tests to supply custom tools, classifiers, loaders, clocks, or agent factories.
 */
public final class OrchestratorDependencies {

    private final PlatformConfig config;
    private final ToolRegistry tools;
    private final ToolPlanner planner;
    private final EvidenceVerifier verifier;
    private final DocumentClassifier classifier;
    private final Interpreter interpreter;
    private final DocumentLoader loader;
    private final Clock clock;
    private final DocumentAgentFactory agentFactory;
    private final AiAssistant aiAssistant;
    private final AiUsageTracker aiUsage;
    private final Function<Clock, AnomalyDetectionAgent> anomalyAgentFactory;
    private final NotificationService notificationService;
    private final docagent.persist.PlatformStore store;

    private OrchestratorDependencies(Builder b) {
        this.store = b.store;   // null = each session keeps its own in-memory store
        this.notificationService = b.notificationService != null ? b.notificationService : NotificationService.auditOnly();
        this.anomalyAgentFactory = b.anomalyAgentFactory != null ? b.anomalyAgentFactory : AnomalyDetectionAgent::standard;
        this.config = Objects.requireNonNull(b.config, "config");
        this.planner = Objects.requireNonNull(b.planner, "planner");
        this.verifier = Objects.requireNonNull(b.verifier, "verifier");
        this.classifier = Objects.requireNonNull(b.classifier, "classifier");
        this.interpreter = Objects.requireNonNull(b.interpreter, "interpreter");
        this.loader = Objects.requireNonNull(b.loader, "loader");
        this.clock = Objects.requireNonNull(b.clock, "clock");
        PlatformConfig.GeminiSettings g = config.gemini();
        this.aiUsage = b.aiUsage != null ? b.aiUsage
                : new AiUsageTracker(g.maxCallsPerRun(), g.inputUsdPerMillion(), g.outputUsdPerMillion());
        if (b.aiAssistant != null) {
            this.aiAssistant = b.aiAssistant;
        } else if (b.geminiClient != null) {
            this.aiAssistant = new GeminiAssistant(b.geminiClient, aiUsage);
        } else if (g.isConfigured()) {
            this.aiAssistant = new GeminiAssistant(new GeminiService(g), aiUsage);
        } else {
            this.aiAssistant = AiAssistant.disabled();
        }
        // Default registry = regex/keyword/layout plus the Gemini adapter, so policies may name
        // "gemini" in `using` or `retry ... with gemini`. When Gemini is off the adapter finds nothing.
        this.tools = b.tools != null ? b.tools : ToolRegistry.withAi(new GeminiExtractionTool(aiAssistant));
        this.agentFactory = b.agentFactory != null ? b.agentFactory : defaultAgentFactory();
    }

    /** @return the AI assistant (disabled when no Gemini key is configured) */
    public AiAssistant aiAssistant() {
        return aiAssistant;
    }

    /** @return the Gemini usage tracker shared by this orchestrator's runs */
    public AiUsageTracker aiUsage() {
        return aiUsage;
    }

    /** @return the notification channel (default: audit-only, nothing is sent) */
    public NotificationService notificationService() {
        return notificationService;
    }

    /**
     * @return the durable store shared by all sessions (PostgreSQL, Phase 6), or empty: then each
     *         session uses its own in-memory store and sessions share nothing
     */
    public java.util.Optional<docagent.persist.PlatformStore> store() {
        return java.util.Optional.ofNullable(store);
    }

    /** @return standard production dependencies using {@link PlatformConfig#defaults()} */
    public static OrchestratorDependencies defaults() {
        return builder().build();
    }

    /** @return dependencies initialized with the supplied {@link PlatformConfig} */
    public static OrchestratorDependencies withConfig(PlatformConfig config) {
        return builder().config(config).build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public PlatformConfig config() {
        return config;
    }

    public ToolRegistry tools() {
        return tools;
    }

    public ToolPlanner planner() {
        return planner;
    }

    public EvidenceVerifier verifier() {
        return verifier;
    }

    public DocumentClassifier classifier() {
        return classifier;
    }

    public Interpreter interpreter() {
        return interpreter;
    }

    public DocumentLoader loader() {
        return loader;
    }

    public Clock clock() {
        return clock;
    }

    public DocumentAgentFactory agentFactory() {
        return agentFactory;
    }

    private DocumentAgentFactory defaultAgentFactory() {
        return new DocumentAgentFactory() {
            @Override
            public DocumentAgent create(PolicySet policies, CostLedger ledger, AuditTrail audit,
                                        ReviewQueue reviews, ResultRepository results) {
                return create(policies, ledger, audit, reviews, results, AnomalyDetector.none());
            }

            @Override
            public DocumentAgent create(PolicySet policies, CostLedger ledger, AuditTrail audit,
                                        ReviewQueue reviews, ResultRepository results, AnomalyDetector detector) {
                return new DocumentAgent(policies, tools, planner, verifier, classifier, interpreter,
                        ledger, audit, reviews, results, aiAssistant, detector);
            }
        };
    }

    /**
     * @return a fresh anomaly detection agent for one session (invoice history is per session;
     *         persistence across restarts is Phase 6)
     */
    public AnomalyDetectionAgent newAnomalyAgent() {
        return anomalyAgentFactory.apply(clock);
    }

    public static final class Builder {
        private PlatformConfig config = PlatformConfig.defaults();
        private ToolRegistry tools;
        private ToolPlanner planner = new ToolPlanner();
        private EvidenceVerifier verifier = new EvidenceVerifier();
        private DocumentClassifier classifier = DocumentClassifier.standard();
        private Interpreter interpreter = new Interpreter();
        private DocumentLoader loader = new DocumentLoader();
        private Clock clock = Clock.systemUTC();
        private DocumentAgentFactory agentFactory;
        private AiAssistant aiAssistant;
        private GeminiClient geminiClient;
        private AiUsageTracker aiUsage;
        private Function<Clock, AnomalyDetectionAgent> anomalyAgentFactory;
        private NotificationService notificationService;
        private docagent.persist.PlatformStore store;

        /** Sets the durable store, e.g. {@link docagent.persist.JdbcPlatformStore} (Phase 6). */
        public Builder store(docagent.persist.PlatformStore store) {
            this.store = Objects.requireNonNull(store, "store");
            return this;
        }

        /** Sets the notification channel, e.g. email via Gmail (Phase 5). */
        public Builder notificationService(NotificationService notificationService) {
            this.notificationService = Objects.requireNonNull(notificationService, "notificationService");
            return this;
        }

        private Builder() {
        }

        /** Supplies the per-session anomaly detection agent (default: standard rules). */
        public Builder anomalyAgentFactory(Function<Clock, AnomalyDetectionAgent> anomalyAgentFactory) {
            this.anomalyAgentFactory = Objects.requireNonNull(anomalyAgentFactory, "anomalyAgentFactory");
            return this;
        }

        /** Uses this assistant instead of one built from the Gemini settings. */
        public Builder aiAssistant(AiAssistant aiAssistant) {
            this.aiAssistant = Objects.requireNonNull(aiAssistant, "aiAssistant");
            return this;
        }

        /** Wraps this client (e.g. {@link docagent.ai.MockGeminiClient}) in a {@link GeminiAssistant}. */
        public Builder geminiClient(GeminiClient geminiClient) {
            this.geminiClient = Objects.requireNonNull(geminiClient, "geminiClient");
            return this;
        }

        /** Uses this usage tracker instead of one built from the Gemini settings. */
        public Builder aiUsage(AiUsageTracker aiUsage) {
            this.aiUsage = Objects.requireNonNull(aiUsage, "aiUsage");
            return this;
        }

        public Builder config(PlatformConfig config) {
            this.config = Objects.requireNonNull(config, "config");
            return this;
        }

        public Builder tools(ToolRegistry tools) {
            this.tools = Objects.requireNonNull(tools, "tools");
            return this;
        }

        public Builder planner(ToolPlanner planner) {
            this.planner = Objects.requireNonNull(planner, "planner");
            return this;
        }

        public Builder verifier(EvidenceVerifier verifier) {
            this.verifier = Objects.requireNonNull(verifier, "verifier");
            return this;
        }

        public Builder classifier(DocumentClassifier classifier) {
            this.classifier = Objects.requireNonNull(classifier, "classifier");
            return this;
        }

        public Builder interpreter(Interpreter interpreter) {
            this.interpreter = Objects.requireNonNull(interpreter, "interpreter");
            return this;
        }

        public Builder loader(DocumentLoader loader) {
            this.loader = Objects.requireNonNull(loader, "loader");
            return this;
        }

        public Builder clock(Clock clock) {
            this.clock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        public Builder agentFactory(DocumentAgentFactory agentFactory) {
            this.agentFactory = Objects.requireNonNull(agentFactory, "agentFactory");
            return this;
        }

        public OrchestratorDependencies build() {
            return new OrchestratorDependencies(this);
        }
    }
}
