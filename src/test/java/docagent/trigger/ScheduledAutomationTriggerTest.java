package docagent.trigger;

import docagent.TestDocs;
import docagent.agent.Orchestrator;
import docagent.agent.PipelineSession;
import docagent.agent.PolicySet;
import docagent.agent.RunReport;
import docagent.model.Status;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests Trigger 4 ({@link ScheduledAutomationTrigger}): reconciliation of missed files,
 * scheduled event emission, overlap/duplicate prevention, and failure recording.
 */
public class ScheduledAutomationTriggerTest {

    @Test
    public void scheduledTaskReconcilesUnprocessedFilesAndRecordsExecution() throws Exception {
        Path reconcileDir = Files.createTempDirectory("docagent-sched-test");
        Files.copy(TestDocs.SOURCES.resolve("invoice_acme_1001.txt"),
                reconcileDir.resolve("invoice_acme_1001.txt"));
        try (PipelineSession session = new Orchestrator().startSession(
                2, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { });
             ScheduledAutomationTrigger scheduler = new ScheduledAutomationTrigger(
                     "reconcile",
                     Duration.ofMillis(10),
                     Duration.ofMillis(50),
                     Optional.of(reconcileDir),
                     session.dispatcher(),
                     session.results(),
                     session.reviews(),
                     session.audit(),
                     Clock.systemUTC())) {

            scheduler.start();
            long deadline = System.currentTimeMillis() + 5_000L;
            while ((session.results().size() < 1 || scheduler.history().isEmpty())
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(25);
            }

            RunReport report = session.awaitReport();
            assertEquals(1, report.results().size());
            assertEquals(Status.APPROVED, report.results().get(0).status());
            assertTrue(scheduler.history().stream().anyMatch(h -> h.status().equals("COMPLETED")));
            assertTrue(report.audit().stream().anyMatch(e -> e.kind().equals("SCHEDULED_TASK_COMPLETED")));
        } finally {
            deleteDir(reconcileDir);
        }
    }

    @Test
    public void preventsOverlappingAndDuplicateTickExecutionsAndSurvivesActionFailures() throws Exception {
        try (PipelineSession session = new Orchestrator().startSession(
                1, 100_000L, 4, new PolicySet(TestDocs.realPolicies()), e -> { })) {

            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            ScheduledAutomationTrigger overlapScheduler = new ScheduledAutomationTrigger(
                    "overlap-check",
                    Duration.ofSeconds(10),
                    Duration.ofSeconds(10),
                    Optional.empty(),
                    session.dispatcher(),
                    session.results(),
                    session.reviews(),
                    session.audit(),
                    Clock.systemUTC(),
                    () -> {
                        entered.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });

            ExecutorService exec = Executors.newSingleThreadExecutor();
            Future<ScheduledAutomationTrigger.TaskExecutionRecord> first = exec.submit(() -> overlapScheduler.executeTick(1));
            entered.await();
            ScheduledAutomationTrigger.TaskExecutionRecord overlapped = overlapScheduler.executeTick(2);
            assertEquals("SKIPPED", overlapped.status());
            release.countDown();
            assertEquals("COMPLETED", first.get().status());
            // Re-running the exact same tick number must be deduplicated by EventDispatcher
            ScheduledAutomationTrigger.TaskExecutionRecord duplicateTick = overlapScheduler.executeTick(1);
            assertEquals("DUPLICATE", duplicateTick.status());
            exec.shutdownNow();
            overlapScheduler.close();

            // Failure in extraAction is recorded cleanly without throwing
            ScheduledAutomationTrigger failingScheduler = new ScheduledAutomationTrigger(
                    "failing-task",
                    Duration.ofSeconds(10),
                    Duration.ofSeconds(10),
                    Optional.empty(),
                    session.dispatcher(),
                    session.results(),
                    session.reviews(),
                    session.audit(),
                    Clock.systemUTC(),
                    () -> { throw new IllegalStateException("reconciliation boom"); });

            ScheduledAutomationTrigger.TaskExecutionRecord failed = failingScheduler.triggerOnceNow();
            assertEquals("FAILED", failed.status());
            assertTrue(failed.detail().contains("reconciliation boom"));
            failingScheduler.close();

            RunReport report = session.awaitReport();
            assertTrue(report.audit().stream().anyMatch(e -> e.kind().equals("SCHEDULED_SKIPPED")));
            assertTrue(report.audit().stream().anyMatch(e -> e.kind().equals("SCHEDULED_TASK_FAILED")));
        }
    }

    private static void deleteDir(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var s = Files.list(dir)) {
            for (Path p : s.toList()) {
                Files.deleteIfExists(p);
            }
        }
        Files.deleteIfExists(dir);
    }
}
