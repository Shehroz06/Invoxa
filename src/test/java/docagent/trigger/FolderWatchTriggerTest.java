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
import java.time.Duration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests Trigger 2 ({@link FolderWatchTrigger}): detecting new files via {@code WatchService},
 * ignoring temp/unsupported files, waiting for file stability, and preventing duplicate processing.
 */
public class FolderWatchTriggerTest {

    @Test
    public void detectsNewSupportedFileIgnoresTempFilesAndPreventsDuplicates() throws Exception {
        Path watchDir = Files.createTempDirectory("docagent-watch-test");
        try (PipelineSession session = new Orchestrator().startSession(
                2, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { });
             FolderWatchTrigger watcher = new FolderWatchTrigger(
                     watchDir, Duration.ofMillis(40), false, session.dispatcher(), session.audit())) {
            watcher.start();
            assertTrue(watcher.isRunning());

            // Unsupported and temporary files must be ignored
            Files.writeString(watchDir.resolve(".hidden.txt"), "ignored");
            Files.writeString(watchDir.resolve("copying.pdf.tmp"), "partial");
            Files.writeString(watchDir.resolve("clip.gif"), "binary");

            // Write a partial file first, then complete it before stability finishes
            Path target = watchDir.resolve("invoice_acme_1001.txt");
            byte[] full = Files.readAllBytes(TestDocs.SOURCES.resolve("invoice_acme_1001.txt"));
            Files.write(target, new byte[] { full[0], full[1], full[2] });
            Thread.sleep(20);
            Files.write(target, full);

            long deadline = System.currentTimeMillis() + 5_000L;
            while (session.results().size() < 1 && System.currentTimeMillis() < deadline) {
                Thread.sleep(25);
            }
            assertEquals("Watched file should be processed once", 1, session.results().size());

            // Re-scanning the directory must not duplicate processing
            watcher.scanDirectory();
            RunReport report = session.awaitReport();
            assertEquals(1, report.results().size());
            assertEquals("invoice_acme_1001", report.results().get(0).docId());
            assertEquals(Status.APPROVED, report.results().get(0).status());
        } finally {
            deleteDir(watchDir);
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
