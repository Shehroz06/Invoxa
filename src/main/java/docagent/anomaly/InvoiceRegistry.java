package docagent.anomaly;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe history of every invoice seen, indexed by normalised invoice number and by
 * normalised vendor, so a new invoice can be compared with earlier ones.
 *
 * <p><b>Why one lock:</b> "find earlier invoices that match" and "add this invoice" must be one
 * atomic step. Otherwise two copies of the same invoice processed at the same moment by two
 * workers could each look, see nothing, and both be approved (the same check-then-act race as
 * BUG-03). With the lock exactly one of them sees the other.
 */
public final class InvoiceRegistry {

    /**
     * What {@link #register} found.
     *
     * @param sameNumber earlier invoices with the same invoice key
     * @param sameVendor earlier invoices with the same vendor key (any number)
     */
    public record Matches(List<InvoiceFingerprint> sameNumber, List<InvoiceFingerprint> sameVendor) {
        /** Copies the lists. */
        public Matches {
            sameNumber = List.copyOf(sameNumber);
            sameVendor = List.copyOf(sameVendor);
        }
    }

    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, InvoiceFingerprint> byDocument = new LinkedHashMap<>();     // guarded by lock
    private final Map<String, List<InvoiceFingerprint>> byNumber = new LinkedHashMap<>(); // guarded by lock
    private final Map<String, List<InvoiceFingerprint>> byVendor = new LinkedHashMap<>(); // guarded by lock

    // Abstraction function:
    //   AF(byDocument, byNumber, byVendor) = the set of invoices processed so far,
    //   { byDocument[d] | d in keys(byDocument) }, in the order they were registered.
    // Representation invariant:
    //   for every (d, f) in byDocument: f.documentId().equals(d)
    //   for every (k, list) in byNumber: list non-empty, every f in list has f.invoiceKey() == k and
    //       byDocument[f.documentId()] == f
    //   same for byVendor with vendorKey()
    //   every f in byDocument with an invoiceKey (vendorKey) appears exactly once in byNumber (byVendor)
    // Safety from rep exposure:
    //   maps and lists are private and never returned; register() returns new immutable lists of
    //   immutable fingerprints.
    // Thread safety:
    //   all three maps are only read or written while holding lock.

    // Must be called with the lock held.
    private boolean checkRep() {
        int numbered = 0;
        int vendored = 0;
        for (Map.Entry<String, InvoiceFingerprint> e : byDocument.entrySet()) {
            InvoiceFingerprint f = e.getValue();
            if (!f.documentId().equals(e.getKey())) {
                throw new AssertionError("InvoiceRegistry RI: key/id mismatch for " + e.getKey());
            }
            numbered += f.invoiceKey().isPresent() ? 1 : 0;
            vendored += f.vendorKey().isPresent() ? 1 : 0;
        }
        numbered -= checkIndex(byNumber, true);
        vendored -= checkIndex(byVendor, false);
        if (numbered != 0 || vendored != 0) {
            throw new AssertionError("InvoiceRegistry RI: index sizes do not match byDocument");
        }
        return true;
    }

    private int checkIndex(Map<String, List<InvoiceFingerprint>> index, boolean byNo) {
        int n = 0;
        for (Map.Entry<String, List<InvoiceFingerprint>> e : index.entrySet()) {
            if (e.getValue().isEmpty()) {
                throw new AssertionError("InvoiceRegistry RI: empty bucket " + e.getKey());
            }
            for (InvoiceFingerprint f : e.getValue()) {
                String key = (byNo ? f.invoiceKey() : f.vendorKey()).orElse(null);
                if (!e.getKey().equals(key) || byDocument.get(f.documentId()) != f) {
                    throw new AssertionError("InvoiceRegistry RI: misplaced " + f.documentId());
                }
                n++;
            }
        }
        return n;
    }

    /**
     * Atomically finds earlier invoices that share this invoice's number or vendor, then adds
     * this invoice. Registering the same document id again changes nothing and still reports the
     * other matches (so reprocessing is idempotent).
     *
     * @param f the invoice; not null
     * @return earlier matching invoices, oldest first, never including f's own document
     */
    public Matches register(InvoiceFingerprint f) {
        Objects.requireNonNull(f, "f");
        lock.lock();
        try {
            assert checkRep();
            List<InvoiceFingerprint> sameNo = others(byNumber, f.invoiceKey().orElse(null), f);
            List<InvoiceFingerprint> sameVendor = others(byVendor, f.vendorKey().orElse(null), f);
            if (!byDocument.containsKey(f.documentId())) {
                byDocument.put(f.documentId(), f);
                f.invoiceKey().ifPresent(k -> byNumber.computeIfAbsent(k, x -> new ArrayList<>()).add(f));
                f.vendorKey().ifPresent(k -> byVendor.computeIfAbsent(k, x -> new ArrayList<>()).add(f));
            }
            assert checkRep();
            return new Matches(sameNo, sameVendor);
        } finally {
            lock.unlock();
        }
    }

    private static List<InvoiceFingerprint> others(Map<String, List<InvoiceFingerprint>> index, String key,
                                                   InvoiceFingerprint self) {
        if (key == null) {
            return List.of();
        }
        return index.getOrDefault(key, List.of()).stream()
                .filter(x -> !x.documentId().equals(self.documentId()))
                .toList();
    }

    /** @return number of invoices registered */
    public int size() {
        lock.lock();
        try {
            return byDocument.size();
        } finally {
            lock.unlock();
        }
    }
}
