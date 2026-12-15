package docagent;

import docagent.agent.Orchestrator;
import docagent.agent.OrchestratorDependencies;
import docagent.agent.PipelineSession;
import docagent.agent.PolicySet;
import docagent.agent.RunConfig;
import docagent.agent.RunReport;
import docagent.anomaly.AnomalyRepository;
import docagent.anomaly.AnomalySeverity;
import docagent.config.PlatformConfig;
import docagent.dsl.Diagnostic;
import docagent.dsl.ParseOutcome;
import docagent.dsl.PolicyParser;
import docagent.dsl.PrettyPrinter;
import docagent.dsl.ast.Policy;
import docagent.export.ResultExporter;
import docagent.extract.ToolRegistry;
import docagent.google.DriveClient;
import docagent.google.DriveTrigger;
import docagent.google.GmailClient;
import docagent.google.GmailTrigger;
import docagent.google.GoogleApiException;
import docagent.google.GoogleHttp;
import docagent.google.GoogleServices;
import docagent.google.PollingTrigger;
import docagent.google.ProcessedSourceStore;
import docagent.google.TokenStore;
import docagent.ingest.SamplePdfMaker;
import docagent.notify.EmailNotificationService;
import docagent.notify.NotificationService;
import docagent.model.AuditEvent;
import docagent.model.ExtractionResult;
import docagent.model.Status;
import docagent.trigger.DocumentUploadServer;
import docagent.trigger.FolderWatchTrigger;
import docagent.trigger.ScheduledAutomationTrigger;

import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Command-line entry point.
 * <pre>
 *   docagent run     [--inbox DIR] [--policies DIR] [--out DIR] [--workers N] [--budget CREDITS]
 *                    [--delay MIN-MAX] [--seed N] [--verbose | --quiet] [--strict]
 *   docagent serve   [--port N] [--watch DIR] [--uploads DIR] [--policies DIR] [--out DIR]
 *                    [--workers N] [--budget CREDITS] [--schedule-ms MS] [--low-conf 0.75]
 *   docagent check   FILE...        parse policy files, print diagnostics and the AST as DSL
 *   docagent samples [SOURCE_DIR] [INBOX_DIR]   build the demo PDFs
 * </pre>
 */
public final class Main {

    private static final Logger PDFBOX_LOG = Logger.getLogger("org.apache.pdfbox");
    private static final Set<String> SHOWN = Set.of("CLASSIFIED", "TOOL_HIT", "EVIDENCE_REJECTED", "FIELD_MISSING",
            "RETRY", "RULE_ESCALATE", "RULE_FLAG", "RULE_REJECT", "RULE_ERROR", "INTERNAL_ERROR", "LOAD_ERROR",
            "SKIPPED", "LOW_CONFIDENCE_ANALYSIS", "LOW_CONFIDENCE_ESCALATED", "SCHEDULED_TASK_COMPLETED",
            "WATCHER_DISPATCHED", "DONE", "AI_REQUEST", "AI_CLASSIFIED", "AI_REJECTED", "AI_DISAGREES",
            "AI_UNAVAILABLE", "AI_EXPLANATION", "AI_NO_RESULT", "ANOMALY", "ANOMALY_INVESTIGATION", "AI_INVESTIGATION",
            "ANOMALY_ESCALATED", "ANOMALY_QUEUED", "ANOMALY_CHECK_FAILED", "EMAIL_ATTACHMENT", "EMAIL_ATTACHMENT_SKIPPED",
            "EMAIL_ATTACHMENT_FAILED", "DRIVE_FILE", "DRIVE_FILE_SKIPPED", "DRIVE_FILE_FAILED", "GOOGLE_AUTH_FAILED",
            "POLL_FAILED", "NOTIFY_SENT", "NOTIFY_FAILED", "NOTIFY_DROPPED");

    private Main() {
    }

    /**
     * @param args command-line arguments, see class comment
     */
    public static void main(String[] args) {
        PDFBOX_LOG.setLevel(Level.OFF);   // PDFBox warns loudly about damaged files; we report them ourselves
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        if (args.length == 0) {
            usage(out);
            System.exit(2);
        }
        List<String> rest = List.of(args).subList(1, args.length);
        int code;
        try {
            code = switch (args[0]) {
                case "run" -> run(rest, out);
                case "serve" -> serve(rest, out);
                case "check" -> check(rest, out);
                case "samples" -> samples(rest, out);
                case "google-auth" -> googleAuth(out);
                case "google-check" -> googleCheck(out);
                case "db-migrate" -> OpsCommands.dbMigrate(out);
                case "contracts" -> OpsCommands.contracts(rest, out);
                default -> {
                    usage(out);
                    yield 2;
                }
            };
        } catch (IllegalArgumentException e) {
            out.println("error: " + e.getMessage());
            code = 2;
        } catch (IOException e) {
            out.println("I/O error: " + e.getMessage());
            code = 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.println("interrupted");
            code = 1;
        }
        System.exit(code);
    }

    private static void usage(PrintStream out) {
        out.println("usage:");
        out.println("  docagent run     [--inbox DIR] [--policies DIR] [--out DIR] [--workers N] [--budget CREDITS]");
        out.println("                   [--delay MIN-MAX] [--seed N] [--verbose | --quiet] [--strict]");
        out.println("  docagent serve   [--port N] [--watch DIR] [--uploads DIR] [--policies DIR] [--out DIR]");
        out.println("                   [--workers N] [--budget CREDITS] [--schedule-ms MS] [--low-conf THRESHOLD]");
        out.println("  docagent check   FILE...");
        out.println("  docagent samples [SOURCE_DIR] [INBOX_DIR]");
        out.println("  docagent google-auth    one-time Google sign-in (Gmail / Drive / email alerts)");
        out.println("  docagent google-check   test the Google connection");
        out.println("  docagent db-migrate     create/upgrade the PostgreSQL schema (DOCAGENT_DB_URL)");
        out.println("  docagent contracts [--today YYYY-MM-DD]   check stored contracts for expiry warnings");
    }

    // ------------------------------------------------------------------ google

    private static int googleAuth(PrintStream out) throws IOException {
        PlatformConfig.GoogleWorkspaceSettings g = PlatformConfig.fromEnvironment().googleWorkspace();
        try {
            GoogleServices google = GoogleServices.create(g, GoogleHttp.jdk(Duration.ofSeconds(10)), Clock.systemUTC());
            TokenStore.StoredToken t = google.authorizer(Clock.systemUTC())
                    .authorize(google.requiredScopes(), out, Duration.ofMinutes(5));
            out.println("Signed in. Granted: " + t.scopes());
            out.println("Token saved to " + google.tokenStore().file().toAbsolutePath() + " (keep it private; never commit it)");
            List<String> missing = google.requiredScopes().stream().filter(s -> !t.scopes().contains(s)).toList();
            if (!missing.isEmpty()) {
                out.println("warning: not granted " + missing + "; tick every permission on the consent screen and retry");
                return 1;
            }
            return 0;
        } catch (GoogleApiException e) {
            out.println("Google sign-in failed: " + e.getMessage());
            return 1;
        }
    }

    private static int googleCheck(PrintStream out) {
        PlatformConfig.GoogleWorkspaceSettings g = PlatformConfig.fromEnvironment().googleWorkspace();
        out.println("Gmail trigger : " + (g.gmailEnabled() ? "ON  query=\"" + g.gmailQuery() + "\" mailbox=" + g.mailbox() : "OFF (DOCAGENT_GMAIL_ENABLED)"));
        out.println("Drive trigger : " + (g.driveEnabled() ? "ON  folder=" + g.driveFolderId().get() : "OFF (DOCAGENT_DRIVE_FOLDER_ID)"));
        out.println("Email alerts  : " + (g.notifyEnabled() ? "ON  to=" + g.notifyEmailTo().get() + " kinds=" + g.notifyKinds() : "OFF (DOCAGENT_NOTIFY_EMAIL_TO)"));
        if (!g.anyEnabled()) {
            out.println("Nothing to check: no Google feature is enabled in .env");
            return 0;
        }
        try {
            GoogleServices google = GoogleServices.create(g, GoogleHttp.jdk(Duration.ofSeconds(10)), Clock.systemUTC());
            google.requireAuthorization();
            if (g.gmailEnabled()) {
                List<String> ids = google.gmail().listMessageIds(g.gmailQuery(), 5);
                out.println("Gmail OK      : " + ids.size() + " matching message(s) in the first page");
                for (String id : ids) {
                    GmailClient.Message m = google.gmail().getMessage(id);
                    out.println("  - " + m.receivedAt() + "  " + m.from() + "  \"" + m.subject() + "\"  "
                            + m.attachments().stream().map(GmailClient.Attachment::filename).toList());
                }
            }
            if (g.driveEnabled()) {
                List<DriveClient.DriveFile> files = google.drive().listFolder(g.driveFolderId().get());
                out.println("Drive OK      : " + files.size() + " file(s) in the folder");
                files.stream().limit(10).forEach(f -> out.println("  - " + f.name() + "  (" + f.mimeType() + ", " + f.size() + " bytes)"));
            }
            if (g.notifyEnabled()) {
                out.println("Email alerts  : authorized (gmail.send); a real message is sent only when a document needs attention");
            }
            return 0;
        } catch (GoogleApiException e) {
            out.println("Google check failed: " + e.getMessage());
            return 1;
        }
    }

    /** Starts the configured Google triggers; any problem is printed and the server runs without them. */
    private static List<PollingTrigger> startGoogleTriggers(PlatformConfig cfg, PipelineSession session, PrintStream out) {
        PlatformConfig.GoogleWorkspaceSettings g = cfg.googleWorkspace();
        List<PollingTrigger> started = new ArrayList<>();
        if (!g.gmailEnabled() && !g.driveEnabled()) {
            return started;
        }
        try {
            GoogleServices google = GoogleServices.create(g, GoogleHttp.jdk(Duration.ofSeconds(10)), Clock.systemUTC());
            google.requireAuthorization();
            ProcessedSourceStore processed = ProcessedSourceStore.open(g.tokensDirOrDefault().resolve("processed-sources.tsv"));
            long maxBytes = cfg.server().maxUploadBytes();
            if (g.gmailEnabled()) {
                started.add(new GmailTrigger(google.gmail(), g.gmailQuery(), g.gmailMaxMessages(), maxBytes,
                        g.downloadDir().resolve("gmail"), processed, session.dispatcher(), session.audit(), g.pollInterval()));
            }
            if (g.driveEnabled()) {
                started.add(new DriveTrigger(google.drive(), g.driveFolderId().get(), maxBytes,
                        g.downloadDir().resolve("drive"), processed, session.dispatcher(), session.audit(), g.pollInterval()));
            }
            started.forEach(PollingTrigger::start);
            out.println("Google      : " + started.stream().map(PollingTrigger::name).toList() + " polling every "
                    + g.pollInterval().toSeconds() + " s");
        } catch (GoogleApiException | IOException e) {
            out.println("Google      : OFF - " + e.getMessage());
        }
        return started;
    }

    /** @return the email channel if alerts are configured and authorized, else audit-only */
    private static NotificationService notificationService(PlatformConfig cfg, PrintStream out) {
        PlatformConfig.GoogleWorkspaceSettings g = cfg.googleWorkspace();
        if (!g.notifyEnabled()) {
            return NotificationService.auditOnly();
        }
        try {
            GoogleServices google = GoogleServices.create(g, GoogleHttp.jdk(Duration.ofSeconds(10)), Clock.systemUTC());
            google.requireAuthorization();
            NotificationService s = new EmailNotificationService(google.gmail(), g.notifyEmailTo().get());
            out.println("Email alerts: ON to " + g.notifyEmailTo().get() + " for " + g.notifyKinds());
            return s;
        } catch (GoogleApiException | IllegalArgumentException e) {
            out.println("Email alerts: OFF - " + e.getMessage());
            return NotificationService.auditOnly();
        }
    }

    // ------------------------------------------------------------------ run

    private static int run(List<String> args, PrintStream out) throws IOException, InterruptedException {
        PlatformConfig platformConfig = PlatformConfig.fromEnvironment();
        PlatformConfig.PipelineSettings defaults = platformConfig.pipeline();
        Map<String, String> opt = options(args, Set.of("--verbose", "--quiet", "--strict"));
        Path inbox = opt.containsKey("--inbox") ? Path.of(opt.get("--inbox")) : defaults.inboxDir();
        Path policyDir = opt.containsKey("--policies") ? Path.of(opt.get("--policies")) : defaults.policiesDir();
        Path outDir = opt.containsKey("--out") ? Path.of(opt.get("--out")) : defaults.outDir();
        int workers = opt.containsKey("--workers") ? Integer.parseInt(opt.get("--workers")) : defaults.workers();
        long budget = opt.containsKey("--budget")
                ? new BigDecimal(opt.get("--budget")).movePointRight(3).longValueExact()
                : defaults.globalBudgetMillis();
        long minDelay = defaults.minDelayMs();
        long maxDelay = defaults.maxDelayMs();
        if (opt.containsKey("--delay")) {
            String[] delay = opt.get("--delay").split("-");
            minDelay = Long.parseLong(delay[0]);
            maxDelay = Long.parseLong(delay[delay.length - 1]);
        }
        long seed = opt.containsKey("--seed") ? Long.parseLong(opt.get("--seed")) : defaults.seed();
        boolean verbose = opt.containsKey("--verbose");
        boolean quiet = opt.containsKey("--quiet");

        out.println("== Agentic Document Extraction ==");
        List<Policy> policies = loadPolicies(policyDir, out, opt.containsKey("--strict"));
        if (policies == null) {
            return 1;
        }
        RunConfig cfg = new RunConfig(inbox, workers, budget, defaults.queueCapacity(), minDelay, maxDelay, seed);
        out.println("inbox " + inbox + ", " + workers + " worker(s), run budget " + credits(budget) + " credits");
        out.println();

        OrchestratorDependencies.Builder deps = OrchestratorDependencies.builder().config(platformConfig)
                .loader(OpsCommands.documentLoader(out));
        try {
            OpsCommands.openStore(platformConfig, out).ifPresent(deps::store);
        } catch (docagent.persist.StoreException e) {
            out.println("database error: " + e.getMessage() + " (see docs/database.md)");
            return 1;
        }
        Orchestrator orchestrator = new Orchestrator(deps.build());
        out.println(aiStatus(orchestrator));
        RunReport report = orchestrator.run(cfg, new PolicySet(policies),
                e -> { if (!quiet && (verbose || SHOWN.contains(e.kind()))) out.println(line(e)); });

        out.println();
        summary(report, out);
        List<Path> written = new ArrayList<>(ResultExporter.export(report, outDir));
        written.add(writeAiUsage(orchestrator, outDir, out));
        written.add(writeAnomalies(report, outDir, out));
        out.println();
        written.forEach(p -> out.println("wrote " + p));
        return 0;
    }

    // ------------------------------------------------------------------ serve

    private static int serve(List<String> args, PrintStream out) throws IOException, InterruptedException {
        PlatformConfig base = PlatformConfig.fromEnvironment();
        Map<String, String> opt = options(args, Set.of("--verbose", "--quiet", "--strict"));
        int port = opt.containsKey("--port") ? Integer.parseInt(opt.get("--port")) : base.server().port();
        Path watchDir = opt.containsKey("--watch") ? Path.of(opt.get("--watch")) : base.server().watchDir();
        Path uploadDir = opt.containsKey("--uploads") ? Path.of(opt.get("--uploads")) : base.server().uploadDir();
        Path policyDir = opt.containsKey("--policies") ? Path.of(opt.get("--policies")) : base.pipeline().policiesDir();
        Path outDir = opt.containsKey("--out") ? Path.of(opt.get("--out")) : base.pipeline().outDir();
        int workers = opt.containsKey("--workers") ? Integer.parseInt(opt.get("--workers")) : base.pipeline().workers();
        long budget = opt.containsKey("--budget")
                ? new BigDecimal(opt.get("--budget")).movePointRight(3).longValueExact()
                : base.pipeline().globalBudgetMillis();
        long scheduleMs = opt.containsKey("--schedule-ms")
                ? Long.parseLong(opt.get("--schedule-ms"))
                : base.triggers().scheduleInterval().toMillis();
        double lowConf = opt.containsKey("--low-conf")
                ? Double.parseDouble(opt.get("--low-conf"))
                : base.triggers().lowConfidenceThreshold();
        boolean verbose = opt.containsKey("--verbose");
        boolean quiet = opt.containsKey("--quiet");

        PlatformConfig effective = new PlatformConfig(
                base.pipeline(),
                new PlatformConfig.ServerSettings(port, uploadDir, watchDir, base.server().maxUploadBytes()),
                new PlatformConfig.TriggerSettings(
                        lowConf,
                        base.triggers().watchStabilityDelay(),
                        Duration.ofMillis(scheduleMs),
                        base.triggers().scheduleInitialDelay()
                ),
                base.gemini(),
                base.googleWorkspace(),
                base.storage(),
                base.operations()
        );

        out.println("== Agentic Document Intelligence Server ==");
        List<Policy> policies = loadPolicies(policyDir, out, opt.containsKey("--strict"));
        if (policies == null) {
            return 1;
        }

        OrchestratorDependencies.Builder deps = OrchestratorDependencies.builder().config(effective)
                .notificationService(notificationService(effective, out))
                .loader(OpsCommands.documentLoader(out));
        try {
            OpsCommands.openStore(effective, out).ifPresent(deps::store);
        } catch (docagent.persist.StoreException e) {
            out.println("Storage    : OFF - " + e.getMessage());
            out.println("             continuing in memory; fix DOCAGENT_DB_* in .env (docs/database.md)");
        }
        Orchestrator orchestrator = new Orchestrator(deps.build());
        out.println(aiStatus(orchestrator));
        PipelineSession session = orchestrator.startSession(
                workers,
                budget,
                effective.pipeline().queueCapacity(),
                new PolicySet(policies),
                e -> { if (!quiet && (verbose || SHOWN.contains(e.kind()))) out.println(line(e)); }
        );

        DocumentUploadServer http = new DocumentUploadServer(
                port,
                uploadDir,
                effective.server().maxUploadBytes(),
                session.dispatcher(),
                session.results(),
                session.audit()
        );
        FolderWatchTrigger watcher = new FolderWatchTrigger(
                watchDir,
                effective.triggers().watchStabilityDelay(),
                true,
                session.dispatcher(),
                session.audit()
        );
        ScheduledAutomationTrigger scheduler = new ScheduledAutomationTrigger(
                "reconcile-watch-dir",
                effective.triggers().scheduleInitialDelay(),
                effective.triggers().scheduleInterval(),
                Optional.of(watchDir),
                session.dispatcher(),
                session.results(),
                session.reviews(),
                session.audit(),
                Clock.systemUTC()
        );

        CountDownLatch stopLatch = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(stopLatch::countDown, "serve-shutdown"));

        http.start();
        watcher.start();
        scheduler.start();
        List<PollingTrigger> googleTriggers = startGoogleTriggers(effective, session, out);
        Map<String, Object> triggerStatus = new java.util.LinkedHashMap<>();
        triggerStatus.put("watchFolder", watchDir.toAbsolutePath().normalize().toString());
        triggerStatus.put("uploadEndpoint", "/api/documents/upload");
        triggerStatus.put("scheduleMs", scheduleMs);
        triggerStatus.put("lowConfidenceThreshold", lowConf);
        triggerStatus.put("googleTriggers", googleTriggers.size());
        triggerStatus.put("ai", aiStatus(orchestrator));
        OpsCommands.startDashboard(effective, orchestrator, session, http, () -> triggerStatus, out);

        out.println("REST upload : POST http://localhost:" + http.port() + "/api/documents/upload");
        out.println("Event status: GET  http://localhost:" + http.port() + "/api/events/{eventId}");
        out.println("Doc result  : GET  http://localhost:" + http.port() + "/api/documents/{docId}");
        out.println("Watch folder: " + watchDir.toAbsolutePath().normalize());
        out.println("Low-conf thr: " + lowConf + " | Scheduler interval: " + scheduleMs + " ms");
        out.println("Press Ctrl+C to stop and export reports...");

        stopLatch.await();

        googleTriggers.forEach(PollingTrigger::close);
        scheduler.close();
        watcher.close();
        http.close();
        RunReport report = session.awaitReport();
        summary(report, out);
        ResultExporter.export(report, outDir);
        writeAiUsage(orchestrator, outDir, out);
        writeAnomalies(report, outDir, out);
        return 0;
    }

    private static String aiStatus(Orchestrator orchestrator) {
        OrchestratorDependencies d = orchestrator.dependencies();
        return d.aiAssistant().enabled()
                ? "Gemini      : ON (" + d.aiAssistant().model() + ", max " + d.config().gemini().maxCallsPerRun()
                  + " calls) - used only for UNKNOWN documents and weak fields; every value is evidence-checked"
                : "Gemini      : OFF (set GEMINI_API_KEY in .env to enable) - deterministic tools only";
    }

    private static Path writeAnomalies(RunReport report, Path outDir, PrintStream out) throws IOException {
        AnomalyRepository repo = new AnomalyRepository();
        report.anomalies().forEach(repo::add);
        Files.createDirectories(outDir);
        Path file = outDir.resolve("anomalies.json");
        Files.writeString(file, repo.toJson(), StandardCharsets.UTF_8);
        long review = report.anomalies().stream().filter(a -> a.severity().needsReview()).count();
        out.printf(Locale.ROOT, "Anomalies   : %d found, %d need review (%d critical)%n", report.anomalies().size(), review,
                report.anomalies().stream().filter(a -> a.severity() == AnomalySeverity.CRITICAL).count());
        return file;
    }

    private static Path writeAiUsage(Orchestrator orchestrator, Path outDir, PrintStream out) throws IOException {
        var usage = orchestrator.dependencies().aiUsage().snapshot();
        Files.createDirectories(outDir);
        Path file = outDir.resolve("ai_usage.json");
        Files.writeString(file, usage.toJson(), StandardCharsets.UTF_8);
        if (usage.calls() > 0 || usage.skipped() > 0) {
            out.printf(Locale.ROOT, "Gemini usage: %d call(s), %d ok, %d failed, %d retries, %d+%d tokens, ~$%s%n",
                    usage.calls(), usage.successes(), usage.failures(), usage.retries(),
                    usage.inputTokens(), usage.outputTokens(), usage.estimatedUsd().toPlainString());
        }
        return file;
    }

    private static List<Policy> loadPolicies(Path policyDir, PrintStream out, boolean strict) throws IOException {
        List<Policy> policies = new ArrayList<>();
        long errors = 0;
        try (Stream<Path> files = Files.list(policyDir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".policy")).sorted().toList()) {
                ParseOutcome o = new PolicyParser(ToolRegistry.knownToolNames()).parseFile(f);
                errors += o.errorCount();
                o.diagnostics().forEach(d -> out.println("  " + d));
                for (Policy p : o.policies()) {
                    out.printf("policy %-18s for %-9s %2d fields, %2d rules  (%s)%n",
                            p.name(), p.docType(), p.fields().size(), p.rules().size(), f.getFileName());
                    policies.add(p);
                }
            }
        }
        if (errors > 0 && strict) {
            out.println(errors + " policy error(s); stopping because of --strict");
            return null;
        }
        if (policies.isEmpty()) {
            out.println("no valid policies in " + policyDir);
            return null;
        }
        return policies;
    }

    private static String line(AuditEvent e) {
        return String.format(Locale.ROOT, "%4d [%-12s] %-20s %-15s %s", e.seq(), e.actor(), trim(e.docId(), 20), e.kind(), e.detail());
    }

    private static void summary(RunReport r, PrintStream out) {
        out.printf("%-22s %-10s %-13s %6s %-8s %s%n", "DOCUMENT", "TYPE", "STATUS", "COST", "WORKER", "REASON");
        for (ExtractionResult x : r.results()) {
            String reason = x.rejection().orElse(x.escalations().isEmpty()
                    ? (x.flags().isEmpty() ? "" : x.flags().get(0)) : x.escalations().get(0));
            out.printf("%-22s %-10s %-13s %6s %-8s %s%n", trim(x.docId(), 22), x.docType(), x.status(),
                    credits(x.costMillis()), x.worker().replace("inbox-stream", "stream"), trim(reason, 70));
        }
        out.printf("%n%d documents: %d approved, %d need review, %d rejected | credits %s of %s | %d workers, %d ms | %d audit events%n",
                r.results().size(), r.count(Status.APPROVED), r.count(Status.NEEDS_REVIEW), r.count(Status.REJECTED),
                credits(r.spentMillis()), credits(r.limitMillis()), r.workers(), r.elapsedMillis(), r.audit().size());
    }

    // ------------------------------------------------------------------ check

    private static int check(List<String> files, PrintStream out) throws IOException {
        if (files.isEmpty()) {
            throw new IllegalArgumentException("check needs at least one policy file");
        }
        PolicyParser parser = new PolicyParser(ToolRegistry.knownToolNames());
        long errors = 0;
        for (String f : files) {
            ParseOutcome o = parser.parseFile(Path.of(f));
            out.println("== " + f + ": " + o.policies().size() + " valid polic" + (o.policies().size() == 1 ? "y" : "ies")
                    + ", " + o.errorCount() + " error(s), " + (o.diagnostics().size() - o.errorCount()) + " warning(s)");
            o.diagnostics().forEach(d -> out.println("  " + d));
            for (Policy p : o.policies()) {
                out.println();
                out.println("-- AST of policy " + p.name() + " printed back as DSL (" + p.rules().size() + " rules):");
                out.print(PrettyPrinter.print(p));
            }
            errors += o.errorCount();
        }
        return errors > 0 ? 1 : 0;
    }

    // ------------------------------------------------------------------ samples

    private static int samples(List<String> args, PrintStream out) throws IOException {
        Path src = Path.of(args.size() > 0 ? args.get(0) : "samples/source");
        Path dst = Path.of(args.size() > 1 ? args.get(1) : "samples/inbox");
        for (Path p : SamplePdfMaker.make(src, dst)) {
            out.println("wrote " + p);
        }
        return 0;
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, String> options(List<String> args, Set<String> flags) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (flags.contains(a)) {
                m.put(a, "true");
            } else if (a.startsWith("--") && i + 1 < args.size()) {
                m.put(a, args.get(++i));
            } else {
                throw new IllegalArgumentException("unexpected argument " + a);
            }
        }
        return m;
    }

    private static String credits(long millis) {
        return BigDecimal.valueOf(millis).movePointLeft(3).stripTrailingZeros().toPlainString();
    }

    private static String trim(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
