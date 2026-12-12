package docagent.notify;

import docagent.TestDocs;
import docagent.adt.AuditTrail;
import docagent.agent.Orchestrator;
import docagent.agent.OrchestratorDependencies;
import docagent.agent.PipelineSession;
import docagent.agent.PolicySet;
import docagent.agent.RunReport;
import docagent.config.PlatformConfig;
import docagent.event.DocumentPayload;
import docagent.event.EventType;
import docagent.event.PlatformEvent;
import docagent.google.GmailClient;
import docagent.ingest.DocumentLoader;
import docagent.model.AuditEvent;
import org.junit.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Notifications: what is sent for which outcome, deduplication, disabled kinds, delivery failure
 * never reaching the agent, and the end-to-end duplicate-invoice alert.
 */
public class NotificationTest {

    /** Records deliveries; can be told to fail. */
    static final class Recorder implements NotificationService {
        final List<Notification> sent = Collections.synchronizedList(new ArrayList<>());
        volatile boolean fail;

        @Override
        public String channel() {
            return "test";
        }

        @Override
        public void deliver(Notification n) throws Exception {
            if (fail) {
                throw new java.io.IOException("SMTP down");
            }
            sent.add(n);
        }
    }

    private static Notification n(Notification.Kind k, String key) {
        return new Notification(k, Notification.Priority.NORMAL, "doc", "subject", "body", key);
    }

    @Test
    public void centerDeduplicatesFiltersAndSurvivesFailures() {
        Recorder rec = new Recorder();
        AuditTrail audit = new AuditTrail();
        NotificationCenter c = new NotificationCenter(rec, EnumSet.of(Notification.Kind.ANOMALY,
                Notification.Kind.ESCALATION), audit);
        assertTrue(c.submit(n(Notification.Kind.ANOMALY, "a1")));
        assertFalse(c.submit(n(Notification.Kind.ANOMALY, "a1")));          // duplicate
        assertFalse(c.submit(n(Notification.Kind.PROCESSED, "p1")));         // kind disabled
        assertFalse(c.submit(null));
        rec.fail = false;
        c.close();
        assertEquals(1, rec.sent.size());
        List<String> kinds = audit.snapshot().stream().map(AuditEvent::kind).toList();
        assertTrue(kinds.contains("NOTIFY_SENT"));
        assertTrue(kinds.contains("NOTIFY_DUPLICATE"));

        Recorder broken = new Recorder();
        broken.fail = true;
        AuditTrail audit2 = new AuditTrail();
        NotificationCenter c2 = new NotificationCenter(broken, EnumSet.allOf(Notification.Kind.class), audit2);
        assertTrue(c2.submit(n(Notification.Kind.ESCALATION, "e1")));        // no exception for the caller
        c2.close();
        AuditEvent failed = audit2.snapshot().stream().filter(e -> e.kind().equals("NOTIFY_FAILED")).findFirst().orElseThrow();
        assertTrue(failed.detail().contains("SMTP down"));
        assertFalse(c2.submit(n(Notification.Kind.ESCALATION, "e2")));       // closed: dropped and audited
        assertTrue(audit2.snapshot().stream().anyMatch(e -> e.kind().equals("NOTIFY_DROPPED")));
    }

    @Test
    public void emailChannelValidatesRecipientAndMarksUrgentMail() throws Exception {
        List<String> subjects = new ArrayList<>();
        GmailClient gmail = new GmailClient() {
            @Override
            public List<String> listMessageIds(String q, int m) {
                return List.of();
            }

            @Override
            public Message getMessage(String id) {
                return null;
            }

            @Override
            public byte[] downloadAttachment(String id, Attachment a, long max) {
                return new byte[0];
            }

            @Override
            public String send(String to, String subject, String body) {
                subjects.add(to + "|" + subject + "|" + body.contains("never approves or pays"));
                return "id";
            }
        };
        try {
            new EmailNotificationService(gmail, "not-an-address");
            throw new AssertionError("accepted a bad address");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        new EmailNotificationService(gmail, "ap@corp.example").deliver(new Notification(Notification.Kind.ESCALATION,
                Notification.Priority.HIGH, "d", "Possible duplicate payment", "b", "k"));
        assertEquals(List.of("ap@corp.example|[URGENT] [DocAgent] Possible duplicate payment|true"), subjects);
    }

    private static PipelineSession session(Recorder rec, Set<String> kinds) {
        PlatformConfig base = PlatformConfig.defaults();
        PlatformConfig.GoogleWorkspaceSettings g = base.googleWorkspace();
        PlatformConfig cfg = new PlatformConfig(base.pipeline(), base.server(), base.triggers(), base.gemini(),
                new PlatformConfig.GoogleWorkspaceSettings(g.credentialsPath(), g.tokensDir(), g.gmailMailbox(),
                        g.driveFolderId(), false, g.gmailQuery(), 25, g.pollInterval(), g.downloadDir(),
                        Optional.of("ap@corp.example"), kinds), base.storage());
        return new Orchestrator(OrchestratorDependencies.builder().config(cfg).notificationService(rec).build())
                .startSession(1, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { });
    }

    @Test
    public void duplicateInvoiceProducesOneUrgentAlertAndReviewAlert() throws Exception {
        Recorder rec = new Recorder();
        RunReport r;
        try (PipelineSession s = session(rec, PlatformConfig.GoogleWorkspaceSettings.DEFAULT_NOTIFY_KINDS)) {
            for (String f : List.of("a1_northwind_5001.txt", "a2_northwind_5001_resent.txt")) {
                s.dispatch(PlatformEvent.create(EventType.DOCUMENT_LOADED, "test", new DocumentPayload(
                        new DocumentLoader().load(Path.of("samples", "anomaly-demo", f)))));
            }
            r = s.awaitReport();
        }
        List<Notification> sent = new ArrayList<>(rec.sent);
        assertEquals(1, sent.stream().filter(x -> x.kind() == Notification.Kind.ESCALATION
                && x.priority() == Notification.Priority.HIGH
                && x.subject().startsWith("Possible duplicate payment")).count());
        assertEquals(1, sent.stream().filter(x -> x.kind() == Notification.Kind.PENDING_REVIEW).count());
        assertTrue(sent.stream().noneMatch(x -> x.kind() == Notification.Kind.PROCESSED));   // off by default
        assertTrue(sent.stream().allMatch(x -> x.documentId().equals("a2_northwind_5001_resent")));
        assertTrue(r.audit().stream().anyMatch(e -> e.kind().equals("NOTIFY_SENT")));
    }

    @Test
    public void unreadableDocumentAndRejectionAreReported() throws Exception {
        Recorder rec = new Recorder();
        try (PipelineSession s = session(rec, Set.of("EXTRACTION_FAILED", "ESCALATION", "PROCESSED"))) {
            for (String f : List.of("memo_staff_3001.pdf", "invoice_acme_1001.pdf")) {
                s.dispatch(PlatformEvent.create(EventType.DOCUMENT_LOADED, "test", new DocumentPayload(
                        new DocumentLoader().load(Path.of("samples", "inbox", f)))));
            }
            s.awaitReport();
        }
        List<Notification> sent = new ArrayList<>(rec.sent);
        assertTrue(sent.stream().anyMatch(x -> x.kind() == Notification.Kind.EXTRACTION_FAILED
                && x.documentId().equals("memo_staff_3001")));
        assertTrue(sent.stream().anyMatch(x -> x.kind() == Notification.Kind.PROCESSED
                && x.documentId().equals("invoice_acme_1001")));
    }
}
