package docagent;

import docagent.agent.Orchestrator;
import docagent.agent.PipelineSession;
import docagent.api.DashboardApi;
import docagent.api.JsonOut;
import docagent.api.StaticFiles;
import docagent.config.PlatformConfig;
import docagent.contract.ContractExpiryMonitor;
import docagent.persist.Database;
import docagent.persist.JdbcPlatformStore;
import docagent.persist.Migrator;
import docagent.persist.PlatformStore;
import docagent.persist.StoreException;
import docagent.trigger.DocumentUploadServer;

import java.io.PrintStream;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/** Phase 6 command-line helpers: database setup, contract checks and the dashboard API. */
final class OpsCommands {

    static final Path MIGRATIONS = Path.of("db/migrations");

    private OpsCommands() {
    }

    /**
     * Connects to PostgreSQL and applies pending migrations, if DOCAGENT_DB_URL is set.
     *
     * @return the store, or empty if no database is configured
     * @throws StoreException if a database is configured but cannot be used
     */
    /**
     * Builds the document loader, with Tesseract OCR when it is installed and not turned off
     * (DOCAGENT_OCR_ENABLED=false). Prints one status line.
     */
    static docagent.ingest.DocumentLoader documentLoader(PrintStream out) {
        docagent.config.EnvSource env = PlatformConfig.environment();
        if (env.get("DOCAGENT_OCR_ENABLED").map(String::strip).filter("false"::equalsIgnoreCase).isPresent()) {
            out.println("OCR        : OFF (DOCAGENT_OCR_ENABLED=false) - scans and images cannot be read");
            return new docagent.ingest.DocumentLoader();
        }
        String lang = env.get("DOCAGENT_OCR_LANG").map(String::strip).filter(s -> !s.isEmpty()).orElse("eng");
        Optional<docagent.ingest.TesseractOcr> t = docagent.ingest.TesseractOcr.find(env.get("DOCAGENT_TESSERACT_PATH"), lang);
        if (t.isEmpty()) {
            out.println("OCR        : OFF - Tesseract not found; scanned PDFs and images are rejected (docs/ocr.md)");
            return new docagent.ingest.DocumentLoader();
        }
        out.println("OCR        : ON  (" + t.get().name() + ", language " + lang + ")");
        return new docagent.ingest.DocumentLoader(Optional.of(t.get()));
    }

    static Optional<PlatformStore> openStore(PlatformConfig cfg, PrintStream out) {
        PlatformConfig.StorageSettings s = cfg.storage();
        if (!s.enabled()) {
            out.println("Storage    : in memory (set DOCAGENT_DB_URL to keep data in PostgreSQL)");
            return Optional.empty();
        }
        Database db = new Database(s.jdbcUrl().get(), s.username().orElse(""), s.password().orElse(""));
        List<Integer> applied = new Migrator(db, MIGRATIONS).migrate();
        out.println("Storage    : PostgreSQL " + s.jdbcUrl().get()
                + (applied.isEmpty() ? " (schema up to date)" : " (applied migration(s) " + applied + ")"));
        return Optional.of(new JdbcPlatformStore(db));
    }

    /** {@code db-migrate}: applies migrations and prints the table counts. */
    static int dbMigrate(PrintStream out) {
        PlatformConfig cfg = PlatformConfig.fromEnvironment();
        if (!cfg.storage().enabled()) {
            out.println("DOCAGENT_DB_URL is not set. See docs/database.md.");
            return 1;
        }
        try {
            PlatformStore store = openStore(cfg, out).orElseThrow();
            var o = store.overview(LocalDate.now());
            out.println("documents=" + o.documents() + " openReviews=" + o.openReviews() + " contracts=" + o.contracts()
                    + " events=" + o.events() + " notifications=" + o.notifications());
            return 0;
        } catch (StoreException e) {
            out.println("database error: " + e.getMessage());
            return 1;
        }
    }

    /**
     * {@code contracts [--today YYYY-MM-DD]}: checks stored contracts for 30/15/7/0-day windows,
     * opens a review task for each new warning and prints it. Never changes a contract.
     */
    static int contracts(List<String> args, PrintStream out) {
        PlatformConfig cfg = PlatformConfig.fromEnvironment();
        LocalDate today = LocalDate.now();
        for (int i = 0; i < args.size(); i++) {
            if ("--today".equals(args.get(i)) && i + 1 < args.size()) {
                today = LocalDate.parse(args.get(++i));
            }
        }
        try {
            Optional<PlatformStore> opened = openStore(cfg, out);
            if (opened.isEmpty()) {
                out.println("Contract monitoring needs the database (contracts are stored when documents are processed).");
                return 1;
            }
            PlatformStore store = opened.get();
            Clock clock = Clock.systemUTC();
            ContractExpiryMonitor monitor = new ContractExpiryMonitor(store, clock, a -> {
                out.println("  ! " + a.describe() + "  [window " + a.window() + " days]");
                store.openReviewTask(a.contract().docId(), a.contract().source(),
                        List.of(a.describe() + ". Decide: renew, renegotiate or let it end (no automatic action is taken)."),
                        clock.instant());
            });
            out.println("Checking " + store.contracts().size() + " contract(s) as of " + today + " ...");
            List<ContractExpiryMonitor.Alert> alerts = monitor.checkOn(today);
            out.println(alerts.isEmpty() ? "No new warnings." : alerts.size() + " new warning(s); review tasks opened.");
            return 0;
        } catch (StoreException e) {
            out.println("database error: " + e.getMessage());
            return 1;
        }
    }

    /**
     * Adds the dashboard API and the built dashboard to the HTTP server and starts the scheduled
     * contract check.
     */
    static void startDashboard(PlatformConfig cfg, Orchestrator orchestrator, PipelineSession session,
                               DocumentUploadServer http, Supplier<Map<String, Object>> triggers, PrintStream out) {
        PlatformConfig.OperationsSettings ops = cfg.operations();
        String token = ops.apiToken().orElseGet(OpsCommands::randomToken);
        Supplier<Map<String, Object>> status = () -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>(triggers.get());
            m.put("store", JsonOut.obj("kind", session.store().kind(), "written", session.writer().written(),
                    "failed", session.writer().failed(), "dropped", session.writer().dropped()));
            m.put("contractCheckMinutes", ops.contractCheckInterval().toMinutes());
            return m;
        };
        http.addContext(DashboardApi.PREFIX, new DashboardApi(session.store(), session.audit(), session.contracts(),
                () -> orchestrator.dependencies().aiUsage().snapshot().toJson(), status, Clock.systemUTC(), token));
        StaticFiles files = new StaticFiles(ops.dashboardDir());
        http.addContext("/", files);
        session.contracts().start(ops.contractCheckInterval(), msg -> out.println("[contracts] " + msg));

        out.println("Dashboard  : http://localhost:" + http.port() + "/"
                + (files.available() ? "" : "  (not built yet: cd dashboard; npm install; npm run build)"));
        out.println("Dashboard API: http://localhost:" + http.port() + DashboardApi.PREFIX + "...  (docs/api.md)");
        if (ops.apiToken().isPresent()) {
            out.println("API token  : from DOCAGENT_API_TOKEN");
        } else {
            out.println("API token  : " + token + "   (generated for this run; set DOCAGENT_API_TOKEN to keep one)");
        }
        out.println("Contracts  : expiry check every " + ops.contractCheckInterval().toMinutes()
                + " min (30/15/7/0-day warnings; never renews or terminates)");
    }

    private static String randomToken() {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
}
