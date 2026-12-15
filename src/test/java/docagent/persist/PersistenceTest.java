package docagent.persist;

import docagent.model.AuditEvent;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Migration scanning/splitting, the background writer, and connection settings. */
public class PersistenceTest {

    @Test
    public void statementsAreSplitAtLineEndSemicolonsAndCommentsDropped() {
        List<String> s = Migrator.statements("-- comment\nCREATE TABLE a (x INT);\n\nCREATE INDEX i\n  ON a (x);\n-- end\n");
        assertEquals(List.of("CREATE TABLE a (x INT)", "CREATE INDEX i\n  ON a (x)"), s);
    }

    @Test
    public void theShippedSchemaHasEveryRequiredTable() throws IOException {
        String sql = Files.readString(Path.of("db/migrations/V1__init.sql"));
        for (String table : List.of("documents", "document_metadata", "extracted_fields", "evidence", "processing_results",
                "events", "anomalies", "review_tasks", "audit_records", "notification_history", "contract_records")) {
            assertTrue(table, sql.contains("CREATE TABLE " + table + " ("));
        }
        assertTrue(Migrator.statements(sql).size() > 20);
    }

    @Test
    public void migrationsAreOrderedByVersionAndDuplicatesRejected() throws IOException {
        Path dir = Files.createTempDirectory("migrations");
        try {
            Files.writeString(dir.resolve("V10__later.sql"), "SELECT 1;");
            Files.writeString(dir.resolve("V2__second.sql"), "SELECT 1;");
            Files.writeString(dir.resolve("notes.txt"), "ignored");
            assertEquals(List.of(2, 10), Migrator.scan(dir).stream().map(Migrator.Migration::version).toList());
            Files.writeString(dir.resolve("V2__again.sql"), "SELECT 1;");
            try {
                Migrator.scan(dir);
                fail("duplicate version accepted");
            } catch (StoreException e) {
                assertTrue(e.getMessage().contains("V2"));
            }
        } finally {
            try (var s = Files.list(dir)) {
                for (Path p : s.toList()) {
                    Files.delete(p);
                }
            }
            Files.delete(dir);
        }
    }

    @Test
    public void databaseRejectsNonPostgresUrlsAndHidesThePassword() {
        try {
            new Database("jdbc:mysql://x/y", "u", "p");
            fail("non-PostgreSQL URL accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        assertFalse(new Database("jdbc:postgresql://localhost:5432/db", "u", "s3cret").toString().contains("s3cret"));
    }

    @Test
    public void unreachableDatabaseIsATransientFailure() {
        Database db = new Database("jdbc:postgresql://127.0.0.1:1/none", "u", "p");
        try {
            db.connect();
            fail("connected to nothing");
        } catch (StoreException e) {
            assertTrue(e.isTransient());
        }
    }

    /** Store that fails a configurable number of times with a transient error. */
    private static final class FlakyStore extends ForwardingStore {
        final AtomicInteger failuresLeft;
        final boolean transientFailures;
        final List<String> saved = new CopyOnWriteArrayList<>();
        final AtomicInteger auditBatches = new AtomicInteger();

        FlakyStore(int failures, boolean transientFailures) {
            super(new InMemoryPlatformStore());
            this.failuresLeft = new AtomicInteger(failures);
            this.transientFailures = transientFailures;
        }

        @Override
        public void saveAudit(String sessionId, List<AuditEvent> events) {
            if (failuresLeft.getAndDecrement() > 0) {
                throw new StoreException("connection refused", transientFailures, null);
            }
            auditBatches.incrementAndGet();
            events.forEach(e -> saved.add(e.kind()));
            super.saveAudit(sessionId, events);
        }
    }

    private static AuditEvent ev(long seq) {
        return new AuditEvent(seq, Instant.EPOCH, "d", "a", "K" + seq, "x");
    }

    @Test
    public void writerRetriesTransientFailuresAndFlushesOnClose() {
        FlakyStore store = new FlakyStore(2, true);
        List<String> errors = new CopyOnWriteArrayList<>();
        PersistenceWriter w = new PersistenceWriter(store, "s1", errors::add);
        for (int i = 1; i <= 50; i++) {
            w.audit(ev(i));
        }
        w.close();
        assertEquals(50, store.saved.size());
        assertEquals(50, store.audit(100, Optional.empty()).size());
        assertTrue("events were batched", store.auditBatches.get() < 50);
        assertTrue(errors.isEmpty());
        assertEquals(0, w.failed());
    }

    @Test
    public void writerReportsPermanentFailuresAndKeepsGoing() {
        List<String> errors = new CopyOnWriteArrayList<>();
        PersistenceWriter w = new PersistenceWriter(new InMemoryPlatformStore(), "s1", errors::add);
        w.submit("broken", s -> {
            throw new StoreException("constraint violated", false, null);
        });
        w.submit("fine", s -> s.openReviewTask("d", "d.txt", List.of("r"), Instant.EPOCH));
        w.close();
        assertEquals(1, w.failed());
        assertEquals(1, w.written());
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).contains("broken"));
        assertFalse("closed writer accepts nothing", w.submit("late", s -> { }));
        assertEquals(1, w.dropped());
    }
}
