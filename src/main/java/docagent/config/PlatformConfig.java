package docagent.config;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable, environment-backed configuration for the Document Intelligence platform.
 * Separates runtime settings and future integration placeholders from business logic, and
 * ensures secrets are never hardcoded or exposed in {@code toString()}.
 */
public final class PlatformConfig {

    /**
     * Core document-processing pipeline defaults.
     */
    public record PipelineSettings(
            Path inboxDir,
            Path policiesDir,
            Path outDir,
            int workers,
            long globalBudgetMillis,
            int queueCapacity,
            long minDelayMs,
            long maxDelayMs,
            long seed
    ) {
        public PipelineSettings {
            Objects.requireNonNull(inboxDir, "inboxDir");
            Objects.requireNonNull(policiesDir, "policiesDir");
            Objects.requireNonNull(outDir, "outDir");
            if (workers < 1) {
                throw new IllegalArgumentException("workers must be >= 1: " + workers);
            }
            if (globalBudgetMillis < 0) {
                throw new IllegalArgumentException("globalBudgetMillis must be >= 0: " + globalBudgetMillis);
            }
            if (queueCapacity < 1) {
                throw new IllegalArgumentException("queueCapacity must be >= 1: " + queueCapacity);
            }
            if (minDelayMs < 0 || maxDelayMs < minDelayMs) {
                throw new IllegalArgumentException("invalid delay range: " + minDelayMs + ".." + maxDelayMs);
            }
        }
    }

    /**
     * Configuration placeholders for HTTP triggers and directory monitoring (Phase 2+).
     */
    public record ServerSettings(int port, Path uploadDir, Path watchDir, long maxUploadBytes) {
        public ServerSettings {
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("port must be in 1..65535: " + port);
            }
            Objects.requireNonNull(uploadDir, "uploadDir");
            Objects.requireNonNull(watchDir, "watchDir");
            if (maxUploadBytes < 1) {
                throw new IllegalArgumentException("maxUploadBytes must be >= 1: " + maxUploadBytes);
            }
        }
    }

    /**
     * Gemini integration settings (Phase 3). The API key is masked in {@code toString()}.
     *
     * @param apiKey               GEMINI_API_KEY; empty disables Gemini (deterministic-only mode)
     * @param model                model name, e.g. gemini-2.5-flash
     * @param timeout              per-attempt HTTP timeout
     * @param maxRetries           retries after the first attempt for timeouts, 429 and 5xx
     * @param baseUrl              API base URL (overridable for proxies/tests)
     * @param maxCallsPerRun       hard cap on Gemini calls per orchestrator; >= 0
     * @param inputUsdPerMillion   estimated price per million input tokens; >= 0
     * @param outputUsdPerMillion  estimated price per million output tokens; >= 0
     */
    public record GeminiSettings(Optional<String> apiKey, String model, Duration timeout, int maxRetries,
                                 String baseUrl, int maxCallsPerRun,
                                 double inputUsdPerMillion, double outputUsdPerMillion) {
        /** Default API base URL. */
        public static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com";

        public GeminiSettings {
            Objects.requireNonNull(apiKey, "apiKey");
            apiKey = apiKey.filter(s -> !s.isBlank());
            if (model == null || model.isBlank()) {
                throw new IllegalArgumentException("model must be non-blank");
            }
            Objects.requireNonNull(timeout, "timeout");
            if (timeout.isNegative() || timeout.isZero()) {
                throw new IllegalArgumentException("timeout must be positive");
            }
            if (maxRetries < 0) {
                throw new IllegalArgumentException("maxRetries must be >= 0");
            }
            if (baseUrl == null || !(baseUrl.startsWith("https://") || baseUrl.startsWith("http://"))) {
                throw new IllegalArgumentException("baseUrl must be an http(s) URL");
            }
            if (maxCallsPerRun < 0) {
                throw new IllegalArgumentException("maxCallsPerRun must be >= 0");
            }
            if (!(inputUsdPerMillion >= 0) || !(outputUsdPerMillion >= 0)) {
                throw new IllegalArgumentException("token prices must be >= 0");
            }
        }

        /** Phase 1 constructor, kept for compatibility; uses default URL, call cap and prices. */
        public GeminiSettings(Optional<String> apiKey, String model, Duration timeout, int maxRetries) {
            this(apiKey, model, timeout, maxRetries, DEFAULT_BASE_URL, 200, 0.30, 2.50);
        }

        public boolean isConfigured() {
            return apiKey.isPresent();
        }

        @Override
        public String toString() {
            return "GeminiSettings[apiKey=" + (apiKey.isPresent() ? "***" : "<unset>")
                    + ", model=" + model + ", timeout=" + timeout + ", maxRetries=" + maxRetries
                    + ", maxCallsPerRun=" + maxCallsPerRun + "]";
        }
    }

    /**
     * Gmail, Google Drive and email-notification settings (Phase 5). A feature is on only when
     * configured: Gmail when {@code gmailEnabled}, Drive when a folder id is set, email alerts when a
     * recipient is set. Secrets are not stored here: the OAuth client secret file and the token
     * directory live outside the source tree.
     *
     * @param credentialsPath  OAuth client secret JSON (Desktop app)
     * @param tokensDir        where the refresh token is stored (default data/google)
     * @param gmailMailbox     mailbox user id (default "me")
     * @param driveFolderId    watched Drive folder id
     * @param gmailEnabled     poll Gmail for attachments
     * @param gmailQuery       Gmail search query for candidate emails
     * @param gmailMaxMessages messages examined per poll
     * @param pollInterval     delay between Gmail / Drive polls
     * @param downloadDir      where attachments and Drive files are saved
     * @param notifyEmailTo    recipient of email notifications
     * @param notifyKinds      notification kinds to send (names of Notification.Kind)
     */
    public record GoogleWorkspaceSettings(
            Optional<Path> credentialsPath,
            Optional<Path> tokensDir,
            Optional<String> gmailMailbox,
            Optional<String> driveFolderId,
            boolean gmailEnabled,
            String gmailQuery,
            int gmailMaxMessages,
            Duration pollInterval,
            Path downloadDir,
            Optional<String> notifyEmailTo,
            Set<String> notifyKinds
    ) {
        /** Default Gmail query: recent mail with a PDF or text attachment. */
        public static final String DEFAULT_GMAIL_QUERY = "has:attachment newer_than:7d (filename:pdf OR filename:txt OR filename:png OR filename:jpg OR filename:jpeg OR filename:tif OR filename:tiff)";
        /** Default notification kinds (PROCESSED is off to avoid one email per document). */
        public static final Set<String> DEFAULT_NOTIFY_KINDS =
                Set.of("EXTRACTION_FAILED", "ANOMALY", "PENDING_REVIEW", "ESCALATION", "CONTRACT_EXPIRING");

        public GoogleWorkspaceSettings {
            Objects.requireNonNull(credentialsPath, "credentialsPath");
            Objects.requireNonNull(tokensDir, "tokensDir");
            Objects.requireNonNull(gmailMailbox, "gmailMailbox");
            Objects.requireNonNull(driveFolderId, "driveFolderId");
            if (gmailQuery == null || gmailQuery.isBlank()) {
                throw new IllegalArgumentException("gmailQuery must not be blank");
            }
            if (gmailMaxMessages < 1 || gmailMaxMessages > 500) {
                throw new IllegalArgumentException("gmailMaxMessages must be in 1..500");
            }
            if (pollInterval.toSeconds() < 10) {
                throw new IllegalArgumentException("poll interval must be at least 10 seconds");
            }
            Objects.requireNonNull(downloadDir, "downloadDir");
            Objects.requireNonNull(notifyEmailTo, "notifyEmailTo");
            notifyKinds = Set.copyOf(notifyKinds);
        }

        /** Pre-Phase-5 constructor: all Google features off. */
        public GoogleWorkspaceSettings(Optional<Path> credentialsPath, Optional<Path> tokensDir,
                                       Optional<String> gmailMailbox, Optional<String> driveFolderId) {
            this(credentialsPath, tokensDir, gmailMailbox, driveFolderId, false, DEFAULT_GMAIL_QUERY, 25,
                    Duration.ofSeconds(60), Path.of("data/google-inbox"), Optional.empty(), DEFAULT_NOTIFY_KINDS);
        }

        /** @return true if the Drive trigger is configured */
        public boolean driveEnabled() {
            return driveFolderId.isPresent();
        }

        /** @return true if email notifications are configured */
        public boolean notifyEnabled() {
            return notifyEmailTo.isPresent();
        }

        /** @return true if any feature needs Google authorization */
        public boolean anyEnabled() {
            return gmailEnabled || driveEnabled() || notifyEnabled();
        }

        /** @return the token directory, default data/google */
        public Path tokensDirOrDefault() {
            return tokensDir.orElse(Path.of("data/google"));
        }

        /** @return the mailbox, default "me" */
        public String mailbox() {
            return gmailMailbox.orElse("me");
        }
    }

    /**
     * Phase 6 operations settings. The API token is masked in {@code toString()}.
     *
     * @param apiToken              bearer token for the dashboard API; empty = a random one is generated at start
     * @param contractCheckInterval how often contract expiry is checked
     * @param dashboardDir          built dashboard served at /
     */
    public record OperationsSettings(Optional<String> apiToken, Duration contractCheckInterval, Path dashboardDir) {
        public OperationsSettings {
            Objects.requireNonNull(apiToken, "apiToken");
            apiToken = apiToken.map(String::strip).filter(s -> !s.isEmpty());
            if (apiToken.isPresent() && apiToken.get().length() < 16) {
                throw new IllegalArgumentException("DOCAGENT_API_TOKEN must be at least 16 characters");
            }
            if (contractCheckInterval.toMinutes() < 1) {
                throw new IllegalArgumentException("contract check interval must be at least 1 minute");
            }
            Objects.requireNonNull(dashboardDir, "dashboardDir");
        }

        /** @return defaults: generated token, check every 12 hours, dashboard/dist */
        public static OperationsSettings defaults() {
            return new OperationsSettings(Optional.empty(), Duration.ofHours(12), Path.of("dashboard/dist"));
        }

        @Override
        public String toString() {
            return "OperationsSettings[apiToken=" + (apiToken.isPresent() ? "***" : "<generated>")
                    + ", contractCheckInterval=" + contractCheckInterval + ", dashboardDir=" + dashboardDir + "]";
        }
    }

    /**
     * PostgreSQL connection settings (Phase 6); enabled when the URL is set. Password is masked in {@code toString()}.
     */
    public record StorageSettings(Optional<String> jdbcUrl, Optional<String> username, Optional<String> password) {
        public StorageSettings {
            Objects.requireNonNull(jdbcUrl, "jdbcUrl");
            Objects.requireNonNull(username, "username");
            Objects.requireNonNull(password, "password");
        }

        /** @return true if a database URL is configured */
        public boolean enabled() {
            return jdbcUrl.isPresent() && !jdbcUrl.get().isBlank();
        }

        @Override
        public String toString() {
            return "StorageSettings[jdbcUrl=" + jdbcUrl.orElse("<unset>")
                    + ", username=" + username.orElse("<unset>")
                    + ", password=" + (password.isPresent() ? "***" : "<unset>") + "]";
        }
    }

    /**
     * Configuration for Phase 2 real-world event triggers (low-confidence threshold,
     * directory watcher stability delay, and scheduled reconciliation cadence).
     */
    public record TriggerSettings(
            double lowConfidenceThreshold,
            Duration watchStabilityDelay,
            Duration scheduleInterval,
            Duration scheduleInitialDelay
    ) {
        public TriggerSettings {
            if (!(lowConfidenceThreshold >= 0.0 && lowConfidenceThreshold <= 1.0)) {
                throw new IllegalArgumentException(
                        "lowConfidenceThreshold must be in [0,1]: " + lowConfidenceThreshold);
            }
            Objects.requireNonNull(watchStabilityDelay, "watchStabilityDelay");
            Objects.requireNonNull(scheduleInterval, "scheduleInterval");
            Objects.requireNonNull(scheduleInitialDelay, "scheduleInitialDelay");
            if (watchStabilityDelay.isNegative()) {
                throw new IllegalArgumentException("watchStabilityDelay must be >= 0");
            }
            if (scheduleInterval.isNegative() || scheduleInterval.isZero()) {
                throw new IllegalArgumentException("scheduleInterval must be positive");
            }
            if (scheduleInitialDelay.isNegative()) {
                throw new IllegalArgumentException("scheduleInitialDelay must be >= 0");
            }
        }

        public static TriggerSettings defaults() {
            return new TriggerSettings(
                    0.75,
                    Duration.ofMillis(150),
                    Duration.ofSeconds(30),
                    Duration.ofSeconds(5)
            );
        }
    }

    private final PipelineSettings pipeline;
    private final ServerSettings server;
    private final TriggerSettings triggers;
    private final GeminiSettings gemini;
    private final GoogleWorkspaceSettings googleWorkspace;
    private final StorageSettings storage;
    private final OperationsSettings operations;

    public PlatformConfig(
            PipelineSettings pipeline,
            ServerSettings server,
            GeminiSettings gemini,
            GoogleWorkspaceSettings googleWorkspace,
            StorageSettings storage
    ) {
        this(pipeline, server, TriggerSettings.defaults(), gemini, googleWorkspace, storage);
    }

    public PlatformConfig(
            PipelineSettings pipeline,
            ServerSettings server,
            TriggerSettings triggers,
            GeminiSettings gemini,
            GoogleWorkspaceSettings googleWorkspace,
            StorageSettings storage
    ) {
        this(pipeline, server, triggers, gemini, googleWorkspace, storage, OperationsSettings.defaults());
    }

    public PlatformConfig(
            PipelineSettings pipeline,
            ServerSettings server,
            TriggerSettings triggers,
            GeminiSettings gemini,
            GoogleWorkspaceSettings googleWorkspace,
            StorageSettings storage,
            OperationsSettings operations
    ) {
        this.operations = Objects.requireNonNull(operations, "operations");
        this.pipeline = Objects.requireNonNull(pipeline, "pipeline");
        this.server = Objects.requireNonNull(server, "server");
        this.triggers = Objects.requireNonNull(triggers, "triggers");
        this.gemini = Objects.requireNonNull(gemini, "gemini");
        this.googleWorkspace = Objects.requireNonNull(googleWorkspace, "googleWorkspace");
        this.storage = Objects.requireNonNull(storage, "storage");
    }

    /**
     * @return configuration loaded from OS environment variables, then from the {@code .env} file
     *         in the working directory (or the file named by DOCAGENT_ENV_FILE), with safe defaults.
     *         Real environment variables win over .env entries.
     */
    public static PlatformConfig fromEnvironment() {
        return fromEnvironment(environment());
    }

    /**
     * Accepts a Drive folder id or a pasted folder link
     * ({@code https://drive.google.com/drive/folders/<ID>?usp=...}).
     *
     * @param raw the configured value
     * @return the folder id
     * @throws IllegalArgumentException if it is neither
     */
    static String driveFolderId(String raw) {
        String s = raw.strip();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^https://drive\\.google\\.com/drive/(?:u/\\d+/)?folders/([A-Za-z0-9_-]+)(?:[?#].*)?$").matcher(s);
        if (m.matches()) {
            return m.group(1);
        }
        if (!s.matches("[A-Za-z0-9_-]{10,100}")) {
            throw new IllegalArgumentException("DOCAGENT_DRIVE_FOLDER_ID must be a folder id or a drive.google.com folder link");
        }
        return s;
    }

    /** @return OS environment variables layered over the {@code .env} file */
    public static EnvSource environment() {
        EnvSource system = EnvSource.system();
        Path envFile = Path.of(system.get("DOCAGENT_ENV_FILE").orElse(".env"));
        return EnvSource.layered(system, EnvSource.dotenv(envFile));
    }

    /**
     * Loads configuration from the given environment source with defaults for unset variables.
     *
     * @param env environment variable lookup; not null
     * @return validated immutable configuration
     */
    public static PlatformConfig fromEnvironment(EnvSource env) {
        Objects.requireNonNull(env, "env");

        Path inbox = Path.of(env.get("DOCAGENT_INBOX_DIR").orElse("samples/inbox"));
        Path policies = Path.of(env.get("DOCAGENT_POLICIES_DIR").orElse("policies"));
        Path out = Path.of(env.get("DOCAGENT_OUT_DIR").orElse("out"));
        int workers = parseInt(env, "DOCAGENT_WORKERS", 4);
        long budgetMillis = parseBudgetMillis(env, "DOCAGENT_BUDGET_CREDITS", "300");
        int queueCapacity = parseInt(env, "DOCAGENT_QUEUE_CAPACITY", 8);
        long minDelay = parseLong(env, "DOCAGENT_MIN_DELAY_MS", 40L);
        long maxDelay = parseLong(env, "DOCAGENT_MAX_DELAY_MS", 160L);
        long seed = parseLong(env, "DOCAGENT_SEED", 7L);

        PipelineSettings pipeline = new PipelineSettings(
                inbox, policies, out, workers, budgetMillis, queueCapacity, minDelay, maxDelay, seed);

        int port = parseInt(env, "DOCAGENT_PORT", 8080);
        Path uploadDir = Path.of(env.get("DOCAGENT_UPLOAD_DIR").orElse("data/uploads"));
        Path watchDir = Path.of(env.get("DOCAGENT_WATCH_DIR").orElse("data/watch"));
        long maxUploadBytes = parseLong(env, "DOCAGENT_MAX_UPLOAD_BYTES", 10L * 1024 * 1024);
        ServerSettings server = new ServerSettings(port, uploadDir, watchDir, maxUploadBytes);

        Optional<String> geminiKey = env.get("GEMINI_API_KEY");
        String geminiModel = env.get("GEMINI_MODEL").orElse("gemini-2.5-flash");
        long geminiTimeoutMs = parseLong(env, "GEMINI_TIMEOUT_MS", 15_000L);
        int geminiMaxRetries = parseInt(env, "GEMINI_MAX_RETRIES", 2);
        GeminiSettings gemini = new GeminiSettings(
                geminiKey, geminiModel, Duration.ofMillis(geminiTimeoutMs), geminiMaxRetries,
                env.get("GEMINI_BASE_URL").orElse(GeminiSettings.DEFAULT_BASE_URL),
                parseInt(env, "GEMINI_MAX_CALLS_PER_RUN", 200),
                parseDouble(env, "GEMINI_INPUT_USD_PER_MTOK", 0.30),
                parseDouble(env, "GEMINI_OUTPUT_USD_PER_MTOK", 2.50));

        GoogleWorkspaceSettings google = new GoogleWorkspaceSettings(
                env.get("GOOGLE_CREDENTIALS_PATH").map(Path::of),
                env.get("GOOGLE_TOKENS_DIR").map(Path::of),
                env.get("DOCAGENT_GMAIL_MAILBOX"),
                env.get("DOCAGENT_DRIVE_FOLDER_ID").map(PlatformConfig::driveFolderId),
                Boolean.parseBoolean(env.get("DOCAGENT_GMAIL_ENABLED").orElse("false").strip()),
                env.get("DOCAGENT_GMAIL_QUERY").orElse(GoogleWorkspaceSettings.DEFAULT_GMAIL_QUERY),
                parseInt(env, "DOCAGENT_GMAIL_MAX_MESSAGES", 25),
                Duration.ofSeconds(parseLong(env, "DOCAGENT_GOOGLE_POLL_SECONDS", 60L)),
                Path.of(env.get("DOCAGENT_GOOGLE_DOWNLOAD_DIR").orElse("data/google-inbox")),
                env.get("DOCAGENT_NOTIFY_EMAIL_TO"),
                env.get("DOCAGENT_NOTIFY_KINDS")
                        .map(s -> java.util.Arrays.stream(s.split(",")).map(String::strip)
                                .map(x -> x.toUpperCase(java.util.Locale.ROOT)).filter(x -> !x.isEmpty())
                                .collect(java.util.stream.Collectors.toSet()))
                        .orElse(GoogleWorkspaceSettings.DEFAULT_NOTIFY_KINDS)
        );

        StorageSettings storage = new StorageSettings(
                env.get("DOCAGENT_DB_URL"),
                env.get("DOCAGENT_DB_USER"),
                env.get("DOCAGENT_DB_PASSWORD")
        );

        double lowConf = parseDouble(env, "DOCAGENT_LOW_CONFIDENCE_THRESHOLD", 0.75);
        long watchStabilityMs = parseLong(env, "DOCAGENT_WATCH_STABILITY_MS", 150L);
        long scheduleIntervalMs = parseLong(env, "DOCAGENT_SCHEDULE_INTERVAL_MS", 30_000L);
        long scheduleInitialMs = parseLong(env, "DOCAGENT_SCHEDULE_INITIAL_DELAY_MS", 5_000L);
        TriggerSettings triggers = new TriggerSettings(
                lowConf,
                Duration.ofMillis(watchStabilityMs),
                Duration.ofMillis(scheduleIntervalMs),
                Duration.ofMillis(scheduleInitialMs)
        );

        OperationsSettings operations = new OperationsSettings(env.get("DOCAGENT_API_TOKEN"),
                Duration.ofMinutes(parseLong(env, "DOCAGENT_CONTRACT_CHECK_MINUTES", 720L)),
                Path.of(env.get("DOCAGENT_DASHBOARD_DIR").orElse("dashboard/dist")));

        return new PlatformConfig(pipeline, server, triggers, gemini, google, storage, operations);
    }

    /** @return default configuration without consulting process environment variables */
    public static PlatformConfig defaults() {
        return fromEnvironment(name -> Optional.empty());
    }

    public PipelineSettings pipeline() {
        return pipeline;
    }

    public ServerSettings server() {
        return server;
    }

    public TriggerSettings triggers() {
        return triggers;
    }

    public GeminiSettings gemini() {
        return gemini;
    }

    public GoogleWorkspaceSettings googleWorkspace() {
        return googleWorkspace;
    }

    public StorageSettings storage() {
        return storage;
    }

    public OperationsSettings operations() {
        return operations;
    }

    private static int parseInt(EnvSource env, String key, int defaultValue) {
        Optional<String> raw = env.get(key);
        if (raw.isEmpty()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.get());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + key + ": " + raw.get(), e);
        }
    }

    private static long parseLong(EnvSource env, String key, long defaultValue) {
        Optional<String> raw = env.get(key);
        if (raw.isEmpty()) {
            return defaultValue;
        }
        try {
            return Long.parseLong(raw.get());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid long for " + key + ": " + raw.get(), e);
        }
    }

    private static double parseDouble(EnvSource env, String key, double defaultValue) {
        Optional<String> raw = env.get(key);
        if (raw.isEmpty()) {
            return defaultValue;
        }
        try {
            return Double.parseDouble(raw.get());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid double for " + key + ": " + raw.get(), e);
        }
    }

    private static long parseBudgetMillis(EnvSource env, String key, String defaultCredits) {
        String raw = env.get(key).orElse(defaultCredits);
        try {
            return new BigDecimal(raw).movePointRight(3).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Invalid credit budget for " + key + ": " + raw, e);
        }
    }

    @Override
    public String toString() {
        return "PlatformConfig[pipeline=" + pipeline
                + ", server=" + server
                + ", gemini=" + gemini
                + ", googleWorkspace=" + googleWorkspace
                + ", storage=" + storage + "]";
    }
}
