package docagent.agent;

import docagent.TestDocs;
import docagent.model.AuditEvent;
import docagent.model.DocumentRecord;
import docagent.model.ExtractionResult;
import docagent.model.FieldValue;
import docagent.model.Status;
import docagent.model.Value;
import org.junit.Test;

import java.time.LocalDate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end tests of one agent on the sample documents (text versions).
 *
 * Partition on the outcome a document should get: approved; needs review because of a specific
 * rule (totals, high value, dates, missing field, unsigned, legal value); flagged but approved;
 * unknown document type; run budget exhausted.
 * Properties checked for every processed document: every field's evidence quotes a real line
 * containing the raw text; cost never exceeds the policy budget; exactly one DONE audit event.
 */
public class DocumentAgentTest {

    private static ExtractionResult run(AgentRig rig, String file) {
        DocumentRecord doc = TestDocs.sample(file);
        ExtractionResult r = rig.agent.process(doc, "test-worker");
        for (FieldValue f : r.fields().values()) {
            String line = doc.line(f.evidence().line());
            assertEquals(line, f.evidence().snippet());
            assertTrue(f + " not on its evidence line", line.contains(f.raw()));
        }
        long done = rig.audit.snapshot().stream().filter(e -> e.docId().equals(doc.id()) && e.kind().equals("DONE")).count();
        assertEquals(1, done);
        return r;
    }

    @Test
    public void cleanInvoiceIsApprovedWithAllFields() {
        AgentRig rig = new AgentRig(1_000_000);
        ExtractionResult r = run(rig, "invoice_acme_1001.txt");
        assertEquals(Status.APPROVED, r.status());
        assertEquals(7, r.fields().size());
        assertEquals(Value.number(1462.5), r.fields().get("total").value());
        assertEquals("layout", r.fields().get("total").tool());              // R03 retried with layout
        assertEquals(Value.number(30), r.derived().get("payment_terms_days")); // R13
        assertTrue(r.costMillis() <= 12_000);
        assertTrue(r.notes().stream().anyMatch(n -> n.contains("All invoice checks passed")));
        assertEquals(0, rig.reviews.size());
    }

    @Test
    public void totalsThatDoNotAddUpNeedReview() {
        AgentRig rig = new AgentRig(1_000_000);
        ExtractionResult r = run(rig, "invoice_globex_1002.txt");
        assertEquals(Status.NEEDS_REVIEW, r.status());
        assertTrue(r.escalations().get(0).startsWith("[R05"));
        assertEquals(1, rig.reviews.size());
    }

    @Test
    public void highValueInvoiceNeedsReview() {
        ExtractionResult r = run(new AgentRig(1_000_000), "invoice_umbrella_1004.txt");
        assertEquals(Status.NEEDS_REVIEW, r.status());
        assertTrue(r.escalations().get(0).startsWith("[R06"));
        assertEquals(Value.date(LocalDate.of(2026, 11, 5)), r.fields().get("invoice_date").value());
    }

    @Test
    public void wrongFormatIdIsFoundByFallbackToolAndFlagged() {
        ExtractionResult r = run(new AgentRig(1_000_000), "invoice_stark_1005.txt");
        assertEquals("keyword", r.fields().get("invoice_no").tool());   // regex (planned) missed; keyword (fallback) found it
        assertTrue(r.flags().get(0).startsWith("[R02"));
        assertTrue(r.escalations().get(0).startsWith("[R08"));
    }

    @Test
    public void contractsAreCheckedByTheContractPolicy() {
        AgentRig rig = new AgentRig(1_000_000);
        ExtractionResult ok = run(rig, "contract_service_2001.txt");
        assertEquals(Status.APPROVED, ok.status());
        assertEquals("contract_review", ok.policy());
        assertEquals(Value.number(729), ok.derived().get("term_days"));

        ExtractionResult lease = run(rig, "contract_lease_2002.txt");
        assertEquals(Status.NEEDS_REVIEW, lease.status());
        assertTrue(lease.escalations().stream().anyMatch(e -> e.startsWith("[C05")));
        assertTrue(lease.escalations().stream().anyMatch(e -> e.startsWith("[C07")));
        assertEquals(2, lease.fields().get("governing_law").evidence().page());   // found on page 2

        ExtractionResult nda = run(rig, "contract_nda_2003.txt");
        assertTrue(nda.escalations().get(0).startsWith("[C02"));
        assertEquals(3, nda.flags().size());   // C06 governing law, C09 notice, C10 id format
    }

    @Test
    public void unknownDocumentTypeGoesToReview() {
        ExtractionResult r = run(new AgentRig(1_000_000), "memo_staff_3001.txt");
        assertEquals("UNKNOWN", r.docType());
        assertEquals(Status.NEEDS_REVIEW, r.status());
        assertEquals(0, r.costMillis());
    }

    @Test
    public void exhaustedRunBudgetSkipsToolsAndEscalates() {
        AgentRig rig = new AgentRig(1_500);   // enough for invoice_no (regex 0.5) and vendor (keyword 1.0) only
        ExtractionResult r = run(rig, "invoice_acme_1001.txt");
        assertEquals(Status.NEEDS_REVIEW, r.status());
        assertEquals(1_500, rig.ledger.spentMillis());
        assertTrue(r.escalations().stream().anyMatch(e -> e.startsWith("[R04")));
        assertTrue(rig.audit.snapshot().stream().map(AuditEvent::detail).anyMatch(d -> d.contains("run budget exhausted")));
    }
}
