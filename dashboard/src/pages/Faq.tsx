import { PageHeader } from '../ui';

const FAQ: { page: string; items: [string, string][] }[] = [
  {
    page: 'General',
    items: [
      ['What does Invoxa do?', 'It reads invoices and contracts that arrive by folder, upload, Gmail or Google Drive, extracts the key values with evidence, checks them against policy rules, and sends anything doubtful to a person. It never pays, renews or terminates anything on its own.'],
      ['Which files can it read?', 'PDF, TXT and images (PNG, JPG, TIFF). Scanned PDFs and photos are read with OCR (Tesseract).'],
      ['Where do documents come from?', 'The watch folder, the upload endpoint, a Gmail inbox (attachments) and a Google Drive folder. New items are picked up within about 10 seconds.'],
    ],
  },
  {
    page: 'Documents',
    items: [
      ['What do approved, needs review and rejected mean?', 'Approved: every policy rule passed. Needs review: a rule raised a doubt and a person must decide. Rejected: a rule found a clear problem, e.g. a negative total.'],
      ['What is the evidence next to a value?', 'The page and line the value was read from, so you can check it against the original.'],
      ['Why does a scanned document go to review even if it looks fine?', 'Values read by OCR may contain misread characters. A scan with any warning or missing field is always sent to a person.'],
    ],
  },
  {
    page: 'Invoices & contracts',
    items: [
      ['What is the difference between verified and not verified?', 'Verified: approved automatically by the rules, or approved by a reviewer. Not verified yet: waiting in the review queue. Rejected: rejected by a rule or a reviewer.'],
      ['What is "Days left" on a contract?', 'Days until the contract ends. Warnings go out 30, 15 and 7 days before and on the end date. "Check expiry now" runs that check immediately.'],
    ],
  },
  {
    page: 'Review queue',
    items: [
      ['What happens when I approve?', 'Your decision and name are recorded and the document moves to Verified. No payment or external action is taken.'],
      ['Why do I need to give a reason to reject?', 'So the decision can be understood later. Rejections and clarification requests always need a comment.'],
      ['How do I check the values first?', 'Click "View document" on the task to see every value, its evidence and the audit trail.'],
    ],
  },
  {
    page: 'Anomalies',
    items: [
      ['What counts as an anomaly?', 'Possible duplicate invoices or payments, unusual amounts for a vendor, totals that do not add up, and suspicious dates.'],
      ['What does severity mean?', 'How much harm it could do if missed: critical (e.g. likely double payment), high, medium, low.'],
      ['What is the AI investigation?', 'A short written analysis with likely causes and what to check. It is advice only; a person decides.'],
    ],
  },
  {
    page: 'Activity',
    items: [
      ['What is the difference between Events and the Audit trail?', 'Events are things that happened to the platform (a file arrived, an email came in). The audit trail is every step taken on each document, including human decisions.'],
      ['Why do I sometimes see a "scheduled task" event?', 'The scheduler re-scans the watch folder every 30 seconds for files that were missed (e.g. added while the server was off). It only appears when it actually found something.'],
      ['What does "low confidence extraction" mean?', 'A value was read with low confidence; it is re-checked and sent for review if still unsure.'],
      ['What does "anomaly detected" mean?', 'A duplicate, unusual amount or inconsistency was found; it is investigated and flagged for a person.'],
      ['When does a "contract expiring" event appear?', 'A contract reached a warning point before its end date.'],
    ],
  },
];

export default function FaqPage() {
  return (
    <>
      <PageHeader title="FAQ" />
      {FAQ.map((s) => (
        <section key={s.page} className="panel faq">
          <h2>{s.page}</h2>
          {s.items.map(([q, a]) => (
            <details key={q}>
              <summary>{q}</summary>
              <p>{a}</p>
            </details>
          ))}
        </section>
      ))}
    </>
  );
}
