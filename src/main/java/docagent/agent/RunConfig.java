package docagent.agent;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Settings for one run of the orchestrator.
 *
 * @param inbox              folder of incoming documents; not null
 * @param workers            number of agent worker threads; >= 1
 * @param globalBudgetMillis credit limit for the whole run, in thousandths; >= 0
 * @param queueCapacity      inbox capacity; >= 1
 * @param minDelayMs         smallest simulated arrival delay; >= 0
 * @param maxDelayMs         largest simulated arrival delay; >= minDelayMs
 * @param seed               random seed for the arrival delays
 */
public record RunConfig(Path inbox, int workers, long globalBudgetMillis, int queueCapacity,
                        long minDelayMs, long maxDelayMs, long seed) {

    /** @throws IllegalArgumentException if a numeric setting is out of range */
    public RunConfig {
        Objects.requireNonNull(inbox, "inbox");
        if (workers < 1 || queueCapacity < 1 || globalBudgetMillis < 0 || minDelayMs < 0 || maxDelayMs < minDelayMs) {
            throw new IllegalArgumentException("invalid run configuration");
        }
    }
}
