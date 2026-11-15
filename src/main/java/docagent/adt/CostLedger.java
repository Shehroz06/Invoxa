package docagent.adt;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe shared pool of extraction credits for a whole run. Every tool call by every
 * agent must be paid for here first, so the run as a whole never overspends.
 *
 * <p><b>Thread safety argument:</b> {@code limitMillis} is final and immutable.
 * {@code spentMillis} is an AtomicLong, and every change to it goes through
 * {@link #tryCharge(long)}. See that method for why its check and its update cannot interleave
 * with another thread's.
 */
public final class CostLedger {

    private final long limitMillis;
    private final AtomicLong spentMillis = new AtomicLong();

    // Abstraction function:
    //   AF(limitMillis, spentMillis) = a pool of limitMillis/1000 credits, of which
    //                                  spentMillis/1000 have been consumed.
    // Representation invariant:
    //   0 <= spentMillis.get() <= limitMillis
    // Safety from rep exposure:
    //   Both fields are private and final; the AtomicLong is never returned, only its value.

    /**
     * @param limitMillis total credits available to the run, in thousandths; requires limitMillis >= 0
     * @throws IllegalArgumentException if limitMillis is negative
     */
    public CostLedger(long limitMillis) {
        if (limitMillis < 0) {
            throw new IllegalArgumentException("limit must be >= 0: " + limitMillis);
        }
        this.limitMillis = limitMillis;
        assert checkRep();
    }

    private boolean checkRep() {
        long spent = spentMillis.get();
        if (spent < 0 || spent > limitMillis) {
            throw new AssertionError("CostLedger RI violated: spent " + spent + " of limit " + limitMillis);
        }
        return true;
    }

    /**
     * Atomically spends credits if enough remain.
     *
     * @param costMillis the cost in thousandths; requires costMillis >= 0
     * @return true and records the spend iff spentMillis() + costMillis <= limitMillis() at the
     *         moment of the update; otherwise returns false and changes nothing
     * @throws IllegalArgumentException if costMillis is negative
     */
    public boolean tryCharge(long costMillis) {
        if (costMillis < 0) {
            throw new IllegalArgumentException("negative cost");
        }
        assert checkRep();
        // BUG-03 fix: the old code checked spentMillis.get() and then called addAndGet(); another
        // thread could charge between the check and the add, so both passed the check and the
        // ledger overspent. compareAndSet only succeeds if spentMillis still holds the value we
        // checked, so check and update now act as one atomic step. If another thread got in
        // first, we re-read and re-check. The loop is lock-free: a failed CAS means some other
        // thread's charge succeeded, so the system as a whole always makes progress.
        while (true) {
            long spent = spentMillis.get();
            if (spent + costMillis > limitMillis) {
                return false;
            }
            if (spentMillis.compareAndSet(spent, spent + costMillis)) {
                assert checkRep();
                return true;
            }
        }
    }

    /** @return credits spent so far, in thousandths */
    public long spentMillis() {
        return spentMillis.get();
    }

    /** @return the total credit limit, in thousandths */
    public long limitMillis() {
        return limitMillis;
    }

    /** @return credits still available, in thousandths; may be stale as soon as it returns */
    public long remainingMillis() {
        return limitMillis - spentMillis.get();
    }

    @Override
    public String toString() {
        return "CostLedger(" + spentMillis.get() + "/" + limitMillis + ")";
    }
}
