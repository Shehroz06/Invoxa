package docagent.contract;

import docagent.adt.AuditTrail;
import docagent.event.AttributesPayload;
import docagent.event.EventHandler;
import docagent.event.EventType;
import docagent.event.PlatformEvent;
import docagent.notify.Notification;
import docagent.notify.NotificationCenter;
import docagent.persist.PersistenceWriter;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Handles CONTRACT_EXPIRING events: audits the warning, opens a human review task and sends a
 * notification. It takes no action on the contract itself; renewal or termination is always a
 * human decision.
 */
public final class ContractExpiryHandler implements EventHandler {

    private static final String ACTOR = "contract-monitor";

    private final AuditTrail audit;
    private final PersistenceWriter writer;
    private final NotificationCenter notifications;
    private final Clock clock;

    /** All arguments not null. */
    public ContractExpiryHandler(AuditTrail audit, PersistenceWriter writer, NotificationCenter notifications,
                                 Clock clock) {
        this.audit = Objects.requireNonNull(audit, "audit");
        this.writer = Objects.requireNonNull(writer, "writer");
        this.notifications = Objects.requireNonNull(notifications, "notifications");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** @return a CONTRACT_EXPIRING event for an alert; one event per contract and window */
    public static PlatformEvent event(ContractExpiryMonitor.Alert a) {
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("description", a.describe());
        attrs.put("window", String.valueOf(a.window()));
        attrs.put("daysLeft", String.valueOf(a.daysLeft()));
        attrs.put("endDate", a.contract().endDate().orElseThrow().toString());
        attrs.put("source", a.contract().source());
        a.contract().renewalClause().ifPresent(c -> attrs.put("renewalClause", c));
        return PlatformEvent.builder(EventType.CONTRACT_EXPIRING, ACTOR,
                        AttributesPayload.forDocument(a.contract().docId(), attrs))
                .idempotencyKey("contract-expiring:" + a.contract().docId() + ":" + a.window())
                .build();
    }

    @Override
    public void handle(PlatformEvent event) {
        AttributesPayload p = (AttributesPayload) event.payload();
        String docId = p.documentId().orElseThrow();
        Map<String, String> a = p.attributes();
        String description = a.getOrDefault("description", "contract " + docId + " is expiring");
        int window = Integer.parseInt(a.getOrDefault("window", "30"));
        audit.record(docId, ACTOR, "CONTRACT_EXPIRING", description + " - no automatic action taken");

        String reason = description + ". Decide: renew, renegotiate or let it end (no automatic action is taken)."
                + (a.containsKey("renewalClause") ? " Renewal clause: " + a.get("renewalClause") : "");
        String source = a.getOrDefault("source", docId);
        writer.submit("contract review task " + docId,
                s -> s.openReviewTask(docId, source, List.of(reason), clock.instant()));

        notifications.submit(new Notification(Notification.Kind.CONTRACT_EXPIRING,
                window <= 7 ? Notification.Priority.HIGH : Notification.Priority.NORMAL, docId,
                "Contract expiring: " + description,
                reason + "\n\nOpen the dashboard review queue to record your decision.",
                "contract-expiring:" + docId + ":" + window));
    }
}
