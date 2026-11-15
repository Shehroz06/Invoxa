package docagent.adt;

import docagent.model.AuditEvent;
import docagent.model.ExtractionResult;
import docagent.model.ReviewTicket;
import docagent.model.Status;
import org.junit.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests for the thread-safe shared ADTs: CostLedger (sequential behaviour), AuditTrail,
 * ReviewQueue and ResultRepository.
 *
 * CostLedger.tryCharge: cost 0, within limit, exactly the limit (boundary), over the limit,
 *                       negative; limit 0.
 * AuditTrail: one thread (sequence 1..n) / many threads at once (no lost or duplicate numbers).
 * ReviewQueue: empty poll, FIFO order, snapshot is a copy.
 * ResultRepository: new id, duplicate id, many threads adding distinct ids at once.
 */
public class SharedStoresTest {

    private static final int THREADS = 8;

    /** Starts n threads that wait for a common start signal, runs body in each, joins them. */
    static void race(int n, Runnable body) throws InterruptedException {
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Thread t = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                body.run();
            });
            t.start();
            threads.add(t);
        }
        go.countDown();
        for (Thread t : threads) {
            t.join();
        }
    }

    // ----------------------------------------------------------- CostLedger (single thread)

    @Test
    public void ledgerChargesUpToExactlyTheLimit() {
        CostLedger l = new CostLedger(1000);
        assertTrue(l.tryCharge(0));
        assertTrue(l.tryCharge(600));
        assertTrue(l.tryCharge(400));
        assertEquals(1000, l.spentMillis());
        assertFalse(l.tryCharge(1));
        assertEquals(1000, l.spentMillis());
        assertEquals(0, l.remainingMillis());
    }

    @Test
    public void zeroLimitLedgerOnlyAllowsFreeCalls() {
        CostLedger l = new CostLedger(0);
        assertTrue(l.tryCharge(0));
        assertFalse(l.tryCharge(1));
    }

    @Test(expected = IllegalArgumentException.class)
    public void negativeChargeIsRejected() {
        new CostLedger(10).tryCharge(-5);
    }

    // ----------------------------------------------------------- AuditTrail

    @Test
    public void auditNumbersEventsInOrder() {
        AuditTrail a = new AuditTrail();
        assertEquals(1, a.record("d", "t", "K", "").seq());
        assertEquals(2, a.record("d", "t", "K", "").seq());
        List<AuditEvent> snap = a.snapshot();
        a.record("d", "t", "K", "");
        assertEquals(2, snap.size());   // snapshot is a copy
    }

    @Test
    public void concurrentAuditHasNoLostOrDuplicateNumbers() throws InterruptedException {
        AuditTrail a = new AuditTrail();
        int perThread = 2000;
        race(THREADS, () -> {
            for (int i = 0; i < perThread; i++) {
                a.record("d", Thread.currentThread().getName(), "K", "");
            }
        });
        List<AuditEvent> events = a.snapshot();
        assertEquals(THREADS * perThread, events.size());
        for (int i = 0; i < events.size(); i++) {
            assertEquals(i + 1, events.get(i).seq());
        }
    }

    // ----------------------------------------------------------- ReviewQueue

    @Test
    public void reviewQueueIsFifo() {
        ReviewQueue q = new ReviewQueue();
        assertTrue(q.poll().isEmpty());
        q.submit(new ReviewTicket("a", "s", List.of("r"), Instant.EPOCH));
        q.submit(new ReviewTicket("b", "s", List.of("r"), Instant.EPOCH));
        List<ReviewTicket> snap = q.snapshot();
        assertEquals("a", q.poll().orElseThrow().docId());
        assertEquals(2, snap.size());
        assertEquals(1, q.size());
    }

    // ----------------------------------------------------------- ResultRepository

    private static ExtractionResult result(String id) {
        return new ExtractionResult(id, "s", "T", "p", Status.APPROVED, Map.of(), Map.of(),
                List.of(), List.of(), List.of(), null, 0, "w", 0);
    }

    @Test(expected = IllegalStateException.class)
    public void repositoryRefusesDuplicateIds() {
        ResultRepository r = new ResultRepository();
        r.add(result("x"));
        r.add(result("x"));
    }

    @Test
    public void concurrentAddsOfDistinctIdsAreAllKept() throws InterruptedException {
        ResultRepository r = new ResultRepository();
        int perThread = 500;
        java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();
        race(THREADS, () -> {
            for (int i = 0; i < perThread; i++) {
                r.add(result("doc-" + next.incrementAndGet()));
            }
        });
        assertEquals(THREADS * perThread, r.size());
        Set<String> ids = new HashSet<>();
        r.snapshot().forEach(x -> ids.add(x.docId()));
        assertEquals(THREADS * perThread, ids.size());
    }
}
