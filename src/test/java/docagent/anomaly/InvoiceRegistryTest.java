package docagent.anomaly;

import org.junit.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests the {@link InvoiceRegistry} ADT: normalisation, idempotent registration, no rep exposure,
 * and the atomic check-and-register under concurrency (concurrent invoice comparisons).
 */
public class InvoiceRegistryTest {

    private static InvoiceFingerprint f(String doc, String no, String vendor, String total) {
        return new InvoiceFingerprint(doc, doc + ".pdf", Optional.ofNullable(no), Optional.ofNullable(vendor),
                Optional.ofNullable(total).map(BigDecimal::new), Optional.empty());
    }

    @Test
    public void keysIgnoreCasePunctuationAndCompanySuffixes() {
        assertEquals(Optional.of("INV1001"), f("a", "inv-1001", null, null).invoiceKey());
        assertEquals(Optional.of("acme supplies"), f("a", null, "ACME Supplies, Ltd.", null).vendorKey());
        assertEquals(Optional.empty(), f("a", "--", "Ltd.", null).invoiceKey());
        assertEquals(Optional.empty(), f("a", "--", "Ltd.", null).vendorKey());
        assertTrue(f("a", null, null, "10.0").sameTotalAs(f("b", null, null, "10.00")));
    }

    @Test
    public void registerReportsEarlierMatchesOnly() {
        InvoiceRegistry r = new InvoiceRegistry();
        assertTrue(r.register(f("d1", "INV-1", "Acme", "10")).sameNumber().isEmpty());
        InvoiceRegistry.Matches m = r.register(f("d2", "INV 1", "Globex", "20"));
        assertEquals(1, m.sameNumber().size());
        assertTrue(m.sameVendor().isEmpty());
        InvoiceRegistry.Matches again = r.register(f("d2", "INV 1", "Globex", "20"));   // idempotent
        assertEquals(1, again.sameNumber().size());
        assertEquals(2, r.size());
        try {
            again.sameNumber().clear();
            throw new AssertionError("returned list must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
            // ok: no rep exposure
        }
        assertEquals(1, r.register(f("d3", null, "acme ltd", "30")).sameVendor().size());
    }

    @Test
    public void concurrentDuplicatesAreDetectedExactlyOncePerPair() throws InterruptedException {
        int pairs = 200;
        List<InvoiceFingerprint> all = new ArrayList<>();
        for (int i = 0; i < pairs; i++) {
            all.add(f("a" + i, "INV-" + i, "Vendor " + i, "100"));
            all.add(f("b" + i, "INV-" + i, "Vendor " + i, "100"));
        }
        Collections.shuffle(all, new java.util.Random(42));
        InvoiceRegistry registry = new InvoiceRegistry();
        AtomicInteger sawDuplicate = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        for (InvoiceFingerprint x : all) {
            pool.execute(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (!registry.register(x).sameNumber().isEmpty()) {
                    sawDuplicate.incrementAndGet();
                }
            });
        }
        go.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        // With check-then-act split, both members of a pair could miss each other (count < pairs).
        assertEquals(pairs, sawDuplicate.get());
        assertEquals(2 * pairs, registry.size());
    }
}
