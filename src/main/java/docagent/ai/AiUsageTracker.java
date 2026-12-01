package docagent.ai;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe accounting of Gemini usage, kept separate from the extraction {@code CostLedger}
 * (which counts deterministic tool credits): calls, failures by kind, retries, tokens, and an
 * estimated USD cost. Also enforces a hard cap on calls per run.
 *
 * <p><b>Thread safety:</b> counters are {@link LongAdder}/{@link AtomicLong}; the call cap uses a
 * compare-and-set loop in {@link #tryAcquireCall()}, so concurrent workers can never exceed it.
 * {@link #snapshot()} is not an atomic cut across counters, which is fine for reporting.
 */
public final class AiUsageTracker {

    /**
     * Point-in-time copy of the counters.
     *
     * @param calls          calls started (successful or not)
     * @param successes      calls that returned an answer
     * @param failures       calls that failed after retries
     * @param retries        extra HTTP attempts beyond the first
     * @param skipped        calls not made because the call cap was reached
     * @param inputTokens    prompt tokens
     * @param outputTokens   output tokens
     * @param estimatedUsd   estimated cost
     * @param failuresByKind failure counts per {@link GeminiException.Kind}
     * @param callsByPurpose call counts per purpose (extract, classify, explain)
     */
    public record Snapshot(long calls, long successes, long failures, long retries, long skipped,
                           long inputTokens, long outputTokens, BigDecimal estimatedUsd,
                           Map<String, Long> failuresByKind, Map<String, Long> callsByPurpose) {
        /** Copies the maps. */
        public Snapshot {
            failuresByKind = Map.copyOf(failuresByKind);
            callsByPurpose = Map.copyOf(callsByPurpose);
        }

        /** @return this snapshot as a JSON object */
        public String toJson() {
            StringBuilder b = new StringBuilder("{\n");
            b.append("  \"calls\": ").append(calls).append(",\n");
            b.append("  \"successes\": ").append(successes).append(",\n");
            b.append("  \"failures\": ").append(failures).append(",\n");
            b.append("  \"retries\": ").append(retries).append(",\n");
            b.append("  \"skippedByCallCap\": ").append(skipped).append(",\n");
            b.append("  \"inputTokens\": ").append(inputTokens).append(",\n");
            b.append("  \"outputTokens\": ").append(outputTokens).append(",\n");
            b.append("  \"estimatedUsd\": ").append(estimatedUsd.toPlainString()).append(",\n");
            b.append("  \"failuresByKind\": ").append(mapJson(failuresByKind)).append(",\n");
            b.append("  \"callsByPurpose\": ").append(mapJson(callsByPurpose)).append("\n}\n");
            return b.toString();
        }

        private static String mapJson(Map<String, Long> m) {
            StringBuilder b = new StringBuilder("{");
            new TreeMap<>(m).forEach((k, v) -> b.append(b.length() > 1 ? ", " : "").append(Json.quote(k)).append(": ").append(v));
            return b.append('}').toString();
        }
    }

    private final int maxCalls;
    private final double inputUsdPerMillion;
    private final double outputUsdPerMillion;
    private final AtomicLong calls = new AtomicLong();
    private final LongAdder successes = new LongAdder();
    private final LongAdder failures = new LongAdder();
    private final LongAdder retries = new LongAdder();
    private final LongAdder skipped = new LongAdder();
    private final LongAdder inputTokens = new LongAdder();
    private final LongAdder outputTokens = new LongAdder();
    private final ConcurrentHashMap<String, LongAdder> failuresByKind = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> callsByPurpose = new ConcurrentHashMap<>();

    // Representation invariant: 0 <= calls <= maxCalls; successes + failures <= calls.

    /**
     * @param maxCalls            maximum calls allowed; >= 0
     * @param inputUsdPerMillion  price per million input tokens; >= 0
     * @param outputUsdPerMillion price per million output tokens; >= 0
     */
    public AiUsageTracker(int maxCalls, double inputUsdPerMillion, double outputUsdPerMillion) {
        if (maxCalls < 0 || !(inputUsdPerMillion >= 0) || !(outputUsdPerMillion >= 0)) {
            throw new IllegalArgumentException("invalid usage limits");
        }
        this.maxCalls = maxCalls;
        this.inputUsdPerMillion = inputUsdPerMillion;
        this.outputUsdPerMillion = outputUsdPerMillion;
    }

    /** @return a tracker with a generous cap and zero prices, for tests */
    public static AiUsageTracker unlimited() {
        return new AiUsageTracker(Integer.MAX_VALUE, 0, 0);
    }

    /**
     * Reserves one call against the cap.
     *
     * @param purpose what the call is for
     * @return true if the call may proceed; false (and counted as skipped) if the cap is reached
     */
    public boolean tryAcquireCall(String purpose) {
        while (true) {
            long now = calls.get();
            if (now >= maxCalls) {
                skipped.increment();
                return false;
            }
            if (calls.compareAndSet(now, now + 1)) {
                callsByPurpose.computeIfAbsent(purpose, k -> new LongAdder()).increment();
                return true;
            }
        }
    }

    /** Records a successful call. */
    public void recordSuccess(GeminiResponse r) {
        successes.increment();
        retries.add(r.attempts() - 1L);
        inputTokens.add(r.inputTokens());
        outputTokens.add(r.outputTokens());
    }

    /** Records a failed call. */
    public void recordFailure(GeminiException.Kind kind) {
        failures.increment();
        failuresByKind.computeIfAbsent(kind.name(), k -> new LongAdder()).increment();
    }

    /** @return a copy of the counters */
    public Snapshot snapshot() {
        long in = inputTokens.sum();
        long out = outputTokens.sum();
        BigDecimal usd = BigDecimal.valueOf(in).multiply(BigDecimal.valueOf(inputUsdPerMillion))
                .add(BigDecimal.valueOf(out).multiply(BigDecimal.valueOf(outputUsdPerMillion)))
                .divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.HALF_UP);
        Map<String, Long> fk = new TreeMap<>();
        failuresByKind.forEach((k, v) -> fk.put(k, v.sum()));
        Map<String, Long> cp = new TreeMap<>();
        callsByPurpose.forEach((k, v) -> cp.put(k, v.sum()));
        return new Snapshot(calls.get(), successes.sum(), failures.sum(), retries.sum(), skipped.sum(),
                in, out, usd, fk, cp);
    }
}
