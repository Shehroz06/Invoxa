package docagent.google;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Safe handling of external files and the ingestion memory. Partitions: name {plain, spaces,
 * path traversal, no extension with PDF/text MIME, unsupported}; content {real PDF header, fake PDF,
 * text, binary text, empty}; store {new key, known key, reloaded from file, concurrent claims, bad key}.
 */
public class SafeDownloadsTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void namesAreSanitisedAndTypesRestricted() {
        assertEquals(Optional.of("invoice_1001.pdf"), SafeDownloads.safeName("invoice 1001.pdf", "application/pdf"));
        assertEquals(Optional.of("passwd.txt"), SafeDownloads.safeName("../../etc/passwd.txt", "text/plain"));
        assertEquals(Optional.of("Scan_from_printer.pdf"), SafeDownloads.safeName("Scan from printer", "application/pdf"));
        assertEquals(Optional.of("notes.txt"), SafeDownloads.safeName("notes", "text/plain; charset=UTF-8"));
        assertEquals(Optional.empty(), SafeDownloads.safeName("clip.gif", "image/gif"));
        assertEquals(Optional.of("photo.png"), SafeDownloads.safeName("photo.png", "image/png"));   // read by OCR
        assertEquals(Optional.of("Scan.jpg"), SafeDownloads.safeName("Scan", "image/jpeg"));
        assertEquals(Optional.of("not a PNG image"), SafeDownloads.contentProblem("photo.png", new byte[]{1, 2, 3, 4}));
        assertEquals(Optional.empty(), SafeDownloads.contentProblem("photo.png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 13}));
        assertEquals(Optional.empty(), SafeDownloads.contentProblem("s.jpg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0}));
        assertEquals(Optional.empty(), SafeDownloads.safeName("Budget", "application/vnd.google-apps.spreadsheet"));
        String id = SafeDownloads.documentId("gmail", "18c2f3a9b7d1e5f00011", "0.1", "invoice_1001.pdf");
        assertEquals("gmail-18c2f3a9b7d1e5f0-0_1-invoice_1001", id);
        assertTrue(SafeDownloads.documentId("drive", "x".repeat(300), "v", "y".repeat(300) + ".pdf").length() <= 120);
    }

    @Test
    public void contentMustMatchTheExtension() {
        assertEquals(Optional.empty(), SafeDownloads.contentProblem("a.pdf", "%PDF-1.7\n...".getBytes(StandardCharsets.US_ASCII)));
        assertTrue(SafeDownloads.contentProblem("a.pdf", "MZ\u0090".getBytes(StandardCharsets.ISO_8859_1)).isPresent());
        assertEquals(Optional.empty(), SafeDownloads.contentProblem("a.txt", "Invoice".getBytes(StandardCharsets.UTF_8)));
        assertTrue(SafeDownloads.contentProblem("a.txt", new byte[]{65, 0, 66}).isPresent());
        assertTrue(SafeDownloads.contentProblem("a.txt", new byte[0]).isPresent());
    }

    @Test
    public void saveStaysInsideTheDirectory() throws Exception {
        Path dir = tmp.newFolder("dl").toPath();
        Path f = SafeDownloads.save(dir, "a.txt", "x".getBytes(StandardCharsets.UTF_8));
        assertEquals(dir.toAbsolutePath().normalize().resolve("a.txt"), f);
        try {
            SafeDownloads.save(dir, "../escape.txt", new byte[]{1});
            fail();
        } catch (IllegalArgumentException expected) {
            assertFalse(Files.exists(dir.getParent().resolve("escape.txt")));
        }
        try (var s = Files.list(dir)) {
            assertEquals(1, s.count());                          // no leftover temp files
        }
    }

    @Test
    public void storePersistsAndClaimsAtomically() throws Exception {
        Path file = tmp.getRoot().toPath().resolve("sub/processed.tsv");
        ProcessedSourceStore s = ProcessedSourceStore.open(file);
        assertTrue(s.markIfNew("gmail:m1:1", "from=a\tb\nc"));
        assertFalse(s.markIfNew("gmail:m1:1", "again"));
        ProcessedSourceStore reopened = ProcessedSourceStore.open(file);
        assertTrue(reopened.contains("gmail:m1:1"));
        assertEquals(Optional.of("from=a b c"), reopened.metadata("gmail:m1:1"));
        try {
            s.markIfNew("bad\tkey", "");
            fail();
        } catch (IllegalArgumentException expected) {
            // ok
        }

        ProcessedSourceStore shared = ProcessedSourceStore.open(tmp.getRoot().toPath().resolve("c.tsv"));
        AtomicInteger winners = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int i = 0; i < 400; i++) {
            String key = "k" + (i % 50);
            pool.execute(() -> {
                try {
                    if (shared.markIfNew(key, "m")) {
                        winners.incrementAndGet();
                    }
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(50, winners.get());
        assertEquals(50, Files.readAllLines(tmp.getRoot().toPath().resolve("c.tsv")).size());
    }
}
