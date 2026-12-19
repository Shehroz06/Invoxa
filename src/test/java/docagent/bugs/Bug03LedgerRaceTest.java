package docagent.bugs;

import docagent.adt.CostLedger;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * BUG-03 regression test: CostLedger.tryCharge was a check-then-act race. Two threads could
 * both see "enough credit left" and both add their cost, overspending the run budget.
 * See docs/bug-fix-log.md and docs/concurrency.md.
 *
 * The test races 8 threads that each spend 1 milli-credit at a time until the ledger refuses,
 * repeated for many rounds. Correct behaviour: exactly `limit` charges succeed in total and the
 * rep invariant (spent <= limit) is never violated (checked by assert checkRep() under -ea).
 */
public class Bug03LedgerRaceTest {

    private static final int THREADS = 8;
    private static final int ROUNDS = 300;
    private static final long LIMIT = 5_000;

    @Test
    public void concurrentChargesNeverOverspend() throws InterruptedException {
        for (int round = 0; round < ROUNDS; round++) {
            CostLedger ledger = new CostLedger(LIMIT);
            AtomicLong granted = new AtomicLong();
            ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
            CountDownLatch go = new CountDownLatch(1);
            List<Thread> threads = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                Thread th = new Thread(() -> {
                    try {
                        go.await();
                        while (ledger.tryCharge(1)) {
                            granted.incrementAndGet();
                        }
                    } catch (Throwable e) {
                        failures.add(e);
                    }
                });
                th.start();
                threads.add(th);
            }
            go.countDown();
            for (Thread th : threads) {
                th.join();
            }
            assertTrue("round " + round + ": " + failures.peek(), failures.isEmpty());
            assertEquals("round " + round + ": charges granted", LIMIT, granted.get());
            assertEquals("round " + round + ": credits spent", LIMIT, ledger.spentMillis());
        }
    }
}
