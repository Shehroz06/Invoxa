package docagent.google;

import docagent.TestDocs;
import docagent.adt.AuditTrail;
import docagent.agent.Orchestrator;
import docagent.agent.PipelineSession;
import docagent.agent.PolicySet;
import docagent.agent.RunReport;
import docagent.model.AuditEvent;
import docagent.model.ExtractionResult;
import docagent.model.Status;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Gmail and Drive triggers end-to-end with fake clients and a real pipeline session:
 * new attachment / file is processed; second poll, restart and concurrent polls do not duplicate;
 * disguised or oversized files are skipped; auth failures pause the trigger; transient failures
 * are retried; a new Drive version is processed again.
 */
public class GoogleTriggersTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static byte[] sample(String name) throws Exception {
        return Files.readAllBytes(Path.of("samples", name));
    }

    /** Fake mailbox. */
    static final class FakeGmail implements GmailClient {
        final Map<String, Message> messages = new HashMap<>();
        final Map<String, byte[]> data = new HashMap<>();
        final AtomicInteger downloads = new AtomicInteger();
        volatile GoogleApiException failList;
        volatile GoogleApiException failDownloadOnce;

        void add(String id, String filename, String mime, byte[] bytes) {
            Attachment a = new Attachment("1", "att-" + id, filename, mime, bytes.length);
            messages.put(id, new Message(id, "t-" + id, "billing@vendor.example", "Invoice " + id,
                    Instant.parse("2026-12-19T08:00:00Z"), List.of(a)));
            data.put(id, bytes);
        }

        @Override
        public List<String> listMessageIds(String query, int max) throws GoogleApiException {
            if (failList != null) {
                throw failList;
            }
            return new ArrayList<>(new java.util.TreeSet<>(messages.keySet()));
        }

        @Override
        public Message getMessage(String id) {
            return messages.get(id);
        }

        @Override
        public byte[] downloadAttachment(String id, Attachment a, long max) throws GoogleApiException {
            GoogleApiException f = failDownloadOnce;
            if (f != null) {
                failDownloadOnce = null;
                throw f;
            }
            downloads.incrementAndGet();
            return data.get(id);
        }

        @Override
        public String send(String to, String subject, String body) {
            return "x";
        }
    }

    private PipelineSession session() {
        return new Orchestrator().startSession(2, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { });
    }

    private GmailTrigger gmailTrigger(FakeGmail g, ProcessedSourceStore store, PipelineSession s) throws Exception {
        return new GmailTrigger(g, "has:attachment", 25, 1_000_000, tmp.getRoot().toPath().resolve("gmail"), store,
                s.dispatcher(), s.audit(), Duration.ofSeconds(60));
    }

    private static List<String> kinds(RunReport r) {
        return r.audit().stream().map(AuditEvent::kind).toList();
    }

    @Test
    public void emailAttachmentIsProcessedOnceAcrossPollsAndRestarts() throws Exception {
        FakeGmail g = new FakeGmail();
        g.add("m1", "invoice_acme_1001.pdf", "application/pdf", sample("inbox/invoice_acme_1001.pdf"));
        g.add("m2", "Invoice Initech.txt", "text/plain", sample("source/invoice_initech_1003.txt"));
        Path storeFile = tmp.getRoot().toPath().resolve("google/processed.tsv");

        RunReport first;
        try (PipelineSession s = session()) {
            GmailTrigger t = gmailTrigger(g, ProcessedSourceStore.open(storeFile), s);
            assertEquals(2, t.pollNow());
            assertEquals(0, t.pollNow());                        // second poll: nothing new
            first = s.awaitReport();
        }
        assertEquals(2, first.results().size());
        ExtractionResult acme = first.results().stream().filter(r -> r.docId().startsWith("gmail-m1-1-"))
                .findFirst().orElseThrow();
        assertEquals(Status.APPROVED, acme.status());
        assertTrue(kinds(first).contains("EMAIL_ATTACHMENT"));
        AuditEvent meta = first.audit().stream().filter(e -> e.kind().equals("EMAIL_ATTACHMENT")).findFirst().orElseThrow();
        assertTrue(meta.detail().contains("email=m1") && meta.detail().contains("from=billing@vendor.example"));
        assertEquals(2, g.downloads.get());

        try (PipelineSession s = session()) {                   // "restart": new session, same store file
            assertEquals(0, gmailTrigger(g, ProcessedSourceStore.open(storeFile), s).pollNow());
            assertTrue(s.awaitReport().results().isEmpty());
        }
        assertEquals(2, g.downloads.get());
        assertTrue(Files.readString(storeFile).contains("gmail:m1:1\tdoc=gmail-m1-1-invoice_acme_1001"));
    }

    @Test
    public void concurrentPollsDoNotIngestTwice() throws Exception {
        FakeGmail g = new FakeGmail();
        for (int i = 0; i < 6; i++) {
            g.add("m" + i, "inv" + i + ".txt", "text/plain", ("Invoice No: INV-" + i + "\nTotal: 10.00\n").getBytes(StandardCharsets.UTF_8));
        }
        ProcessedSourceStore store = ProcessedSourceStore.inMemory();
        try (PipelineSession s = session()) {
            GmailTrigger t = gmailTrigger(g, store, s);
            ExecutorService pool = Executors.newFixedThreadPool(4);
            List<java.util.concurrent.Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                fs.add(pool.submit(t::pollNow));
            }
            int total = 0;
            for (var f : fs) {
                total += f.get();
            }
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
            assertEquals(6, total);
            assertEquals(6, s.awaitReport().results().size());
        }
    }

    @Test
    public void disguisedAndUnsupportedAttachmentsAreSkipped() throws Exception {
        FakeGmail g = new FakeGmail();
        g.add("m1", "invoice.pdf", "application/pdf", "MZ this is an exe".getBytes(StandardCharsets.US_ASCII));
        g.add("m2", "photo.png", "image/png", new byte[30_000]);          // big enough to be a scan, but not a PNG
        g.add("m5", "logo.png", "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 1, 2});   // a logo: ignored
        g.add("m4", "clip.gif", "image/gif", new byte[]{'G', 'I', 'F', '8'});
        g.add("m3", "../../etc/passwd.txt", "text/plain", "Invoice No: A-1\n".getBytes(StandardCharsets.UTF_8));
        try (PipelineSession s = session()) {
            GmailTrigger t = gmailTrigger(g, ProcessedSourceStore.inMemory(), s);
            assertEquals(1, t.pollNow());
            RunReport r = s.awaitReport();
            assertTrue(r.audit().stream().anyMatch(e -> e.kind().equals("EMAIL_ATTACHMENT_SKIPPED")
                    && e.detail().contains("not a PDF")));
            assertTrue("an image with the wrong bytes is skipped", r.audit().stream().anyMatch(e -> e.kind().equals("EMAIL_ATTACHMENT_SKIPPED")
                    && e.detail().contains("not a PNG")));
            assertEquals(1, r.results().size());
            assertTrue(r.results().get(0).docId().startsWith("gmail-m3-1-passwd"));
        }
        try (var files = Files.list(tmp.getRoot().toPath().resolve("gmail"))) {
            assertEquals(1, files.count());                     // nothing written outside, no exe saved
        }
    }

    @Test
    public void authFailurePausesAndTransientFailureRetries() throws Exception {
        FakeGmail g = new FakeGmail();
        g.add("m1", "a.txt", "text/plain", "Invoice No: Z-1\n".getBytes(StandardCharsets.UTF_8));
        try (PipelineSession s = session()) {
            GmailTrigger t = gmailTrigger(g, ProcessedSourceStore.inMemory(), s);
            g.failDownloadOnce = new GoogleApiException(GoogleApiException.Kind.SERVER_ERROR, "503", 503);
            assertEquals(0, t.pollNow());                        // failed, not marked
            assertEquals(1, t.pollNow());                        // retried and processed
            g.failList = new GoogleApiException(GoogleApiException.Kind.AUTH_REVOKED, "revoked; run google-auth", 400);
            assertEquals(0, t.pollNow());
            assertTrue(t.isPaused());
            g.failList = null;
            assertEquals(0, t.pollNow());                        // stays paused until restart
            RunReport r = s.awaitReport();
            assertEquals(1, r.audit().stream().filter(e -> e.kind().equals("GOOGLE_AUTH_FAILED")).count());
            assertTrue(kinds(r).contains("EMAIL_ATTACHMENT_FAILED"));
        }
        try (PipelineSession s = session()) {
            GmailTrigger t = gmailTrigger(g, ProcessedSourceStore.inMemory(), s);
            g.failList = new GoogleApiException(GoogleApiException.Kind.NETWORK, "timeout", 0);
            assertEquals(0, t.pollNow());
            assertFalse(t.isPaused());
            assertTrue(t.lastError().contains("timeout"));
            s.awaitReport();
        }
    }

    /** Fake Drive folder. */
    static final class FakeDrive implements DriveClient {
        final List<DriveFile> files = new ArrayList<>();
        final Map<String, byte[]> data = new HashMap<>();

        @Override
        public List<DriveFile> listFolder(String folderId) {
            return List.copyOf(files);
        }

        @Override
        public byte[] download(DriveFile file, long maxBytes) {
            return data.get(file.id() + file.version());
        }
    }

    @Test
    public void driveFilesAndNewVersionsAreProcessedOncePerVersion() throws Exception {
        FakeDrive d = new FakeDrive();
        byte[] v1 = sample("source/invoice_acme_1001.txt");
        DriveClient.DriveFile f1 = new DriveClient.DriveFile("fileA1", "Acme invoice", "text/plain", v1.length,
                Instant.parse("2026-12-18T10:00:00Z"), Optional.of("md5-1"));
        d.files.add(f1);
        d.data.put("fileA1md5-1", v1);
        d.files.add(new DriveClient.DriveFile("folder9", "Archive", "application/vnd.google-apps.folder", 0,
                Instant.EPOCH, Optional.empty()));
        ProcessedSourceStore store = ProcessedSourceStore.inMemory();
        try (PipelineSession s = session()) {
            DriveTrigger t = new DriveTrigger(d, "folder123", 1_000_000, tmp.getRoot().toPath().resolve("drive"), store,
                    s.dispatcher(), s.audit(), Duration.ofSeconds(60));
            assertEquals(1, t.pollNow());
            assertEquals(0, t.pollNow());
            byte[] v2 = new String(v1, StandardCharsets.UTF_8).replace("1001", "1001-B").getBytes(StandardCharsets.UTF_8);
            d.files.set(0, new DriveClient.DriveFile("fileA1", "Acme invoice", "text/plain", v2.length,
                    Instant.parse("2026-12-19T10:00:00Z"), Optional.of("md5-2")));
            d.data.put("fileA1md5-2", v2);
            assertEquals(1, t.pollNow());                        // edited file = new version
            RunReport r = s.awaitReport();
            assertEquals(2, r.results().size());
            assertTrue(r.results().stream().allMatch(x -> x.docId().startsWith("drive-fileA1-")));
            assertEquals(2, r.audit().stream().filter(e -> e.kind().equals("DRIVE_FILE")).count());
        }
    }

    @Test
    public void triggerRunsOnItsOwnThreadAndStops() throws Exception {
        FakeGmail g = new FakeGmail();
        g.add("m1", "a.txt", "text/plain", "Invoice No: Q-1\n".getBytes(StandardCharsets.UTF_8));
        AuditTrail audit;
        try (PipelineSession s = session()) {
            GmailTrigger t = gmailTrigger(g, ProcessedSourceStore.inMemory(), s);
            t.start();
            long end = System.currentTimeMillis() + 5000;
            while (g.downloads.get() == 0 && System.currentTimeMillis() < end) {
                Thread.sleep(20);
            }
            t.close();
            audit = s.audit();
            s.awaitReport();
        }
        assertEquals(1, g.downloads.get());
        assertTrue(audit.snapshot().stream().anyMatch(e -> e.kind().equals("TRIGGER_STOPPED")));
    }
}
