package docagent.persist;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable rows returned by {@link PlatformStore} queries. Collections are copied on construction.
 */
public final class StoreModels {

    private StoreModels() {
    }

    /** One processed document. */
    public record DocumentRow(String docId, String source, String docType, String policy, String status,
                              int fieldCount, List<String> escalations, List<String> flags, Optional<String> rejection,
                              String worker, long costMillis, Instant processedAt) {
        /** Copies lists. */
        public DocumentRow {
            Objects.requireNonNull(docId, "docId");
            escalations = List.copyOf(escalations);
            flags = List.copyOf(flags);
            Objects.requireNonNull(rejection, "rejection");
            Objects.requireNonNull(processedAt, "processedAt");
        }
    }

    /** One verified field with its evidence. */
    public record FieldRow(String name, String type, String raw, String value, double confidence, String tool,
                           int page, int line, String snippet) {
    }

    /** A document with its fields and notes. */
    public record DocumentDetail(DocumentRow document, List<FieldRow> fields, List<String> notes,
                                 Map<String, String> metadata) {
        /** Copies collections. */
        public DocumentDetail {
            fields = List.copyOf(fields);
            notes = List.copyOf(notes);
            metadata = Map.copyOf(metadata);
        }
    }

    /** A human decision on a review task. Approving never pays anything; it records the decision. */
    public enum ReviewDecision {
        APPROVE("APPROVED"), REJECT("REJECTED"), REQUEST_CLARIFICATION("CLARIFICATION_REQUESTED");

        private final String status;

        ReviewDecision(String status) {
            this.status = status;
        }

        /** @return the task status after this decision */
        public String status() {
            return status;
        }
    }

    /** A review task. Status is OPEN until a human decides. */
    public record ReviewTask(long id, String docId, String source, List<String> reasons, String status,
                             Instant createdAt, Optional<Instant> decidedAt, Optional<String> reviewer,
                             Optional<String> comment) {
        /** Copies lists. */
        public ReviewTask {
            reasons = List.copyOf(reasons);
            Objects.requireNonNull(decidedAt, "decidedAt");
            Objects.requireNonNull(reviewer, "reviewer");
            Objects.requireNonNull(comment, "comment");
        }

        /** @return true while no decision has been made */
        public boolean isOpen() {
            return "OPEN".equals(status);
        }
    }

    /** A notification attempt. */
    public record NotificationRecord(String docId, String kind, String priority, String channel, String outcome,
                                     String subject, String dedupKey, Instant at) {
    }

    /**
     * A contract under expiry monitoring.
     *
     * @param lastWarningDays smallest warning window already announced (30, 15, 7), if any
     */
    public record ContractRecord(String docId, Optional<String> contractId, String source, Optional<String> partyA,
                                 Optional<String> partyB, Optional<LocalDate> startDate, Optional<LocalDate> endDate,
                                 Optional<Integer> noticeDays, Optional<BigDecimal> value,
                                 Optional<String> renewalClause, Optional<Integer> lastWarningDays, Instant updatedAt) {
        /** Validates. */
        public ContractRecord {
            Objects.requireNonNull(docId, "docId");
            Objects.requireNonNull(source, "source");
            for (Optional<?> o : List.of(contractId, partyA, partyB, startDate, endDate, noticeDays, value,
                    renewalClause, lastWarningDays)) {
                Objects.requireNonNull(o, "optional field");
            }
            Objects.requireNonNull(updatedAt, "updatedAt");
        }

        /** @return a copy that records an announced warning window */
        public ContractRecord withWarning(int days, Instant at) {
            return new ContractRecord(docId, contractId, source, partyA, partyB, startDate, endDate, noticeDays, value,
                    renewalClause, Optional.of(days), at);
        }
    }

    /**
     * Dashboard overview counters.
     */
    public record Overview(long documents, Map<String, Long> byStatus, long openReviews,
                           Map<String, Long> anomaliesBySeverity, long contracts, long contractsExpiringIn30Days,
                           long events, long notifications, String storage) {
        /** Copies maps. */
        public Overview {
            byStatus = Map.copyOf(byStatus);
            anomaliesBySeverity = Map.copyOf(anomaliesBySeverity);
        }
    }
}
