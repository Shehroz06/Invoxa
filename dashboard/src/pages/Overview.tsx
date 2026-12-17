import { api, type Contract, type DocumentRow, type RecordRow, type ReviewTask } from '../api';
import { Loadable, PageHeader, Stat, useLoad } from '../ui';

export default function OverviewPage() {
  const overview = useLoad(api.overview);
  const invoices = useLoad(() => api.records('invoice'));
  const contracts = useLoad(() => api.records('contract'));
  const docs = useLoad(api.documents);
  const reviews = useLoad(() => api.reviews(false));
  const monitored = useLoad(api.contracts);

  return (
    <>
      <PageHeader
        title="Overview"
        lede="What the agents have processed, and what is waiting for a person."
        actions={<button onClick={() => { for (const x of [overview, invoices, contracts, docs, reviews, monitored]) x.reload(); }}>Refresh</button>}
      />
      <Loadable state={overview}>
        {(o) => (
          <>
            <section className="stats four">
              <Stat label="Processed today" value={today(docs.data)}
                    note={`${o.documents} in total`} />
              <Stat label="Waiting for review" value={o.openReviews} tone={o.openReviews > 0 ? 'warn' : ''}
                    note={oldestWaiting(reviews.data)} />
              <Stat label="Urgent anomalies" value={(o.anomaliesBySeverity.CRITICAL ?? 0) + (o.anomaliesBySeverity.HIGH ?? 0)}
                    tone={(o.anomaliesBySeverity.CRITICAL ?? 0) > 0 ? 'critical' : ''} note="critical or high" />
              <NextContract list={monitored.data} />
            </section>
            <section className="row-3">
              <div className="panel">
                <h2>Documents</h2>
                <Pie slices={docSlices(o.documents, invoices.data, contracts.data)} />
              </div>
              <div className="panel">
                <h2>Status</h2>
                <Pie slices={[
                  ['approved', o.byStatus.APPROVED ?? 0, '#1f6f50'],
                  ['needs review', o.byStatus.NEEDS_REVIEW ?? 0, '#d4a017'],
                  ['rejected', o.byStatus.REJECTED ?? 0, '#c0392b'],
                ]} />
              </div>
              <div className="panel">
                <h2>Anomalies</h2>
                <Pie slices={[
                  ['critical', o.anomaliesBySeverity.CRITICAL ?? 0, '#7a1f1a'],
                  ['high', o.anomaliesBySeverity.HIGH ?? 0, '#c0392b'],
                  ['medium', o.anomaliesBySeverity.MEDIUM ?? 0, '#d4a017'],
                  ['low', o.anomaliesBySeverity.LOW ?? 0, '#a9a49a'],
                ]} />
              </div>
            </section>
            <section className="stats two">
              <MonthBox title="Verified invoice amount" rows={invoices.data} amountKey="total" />
              <MonthBox title="Verified contract value" rows={contracts.data} amountKey="contract_value" />
            </section>
          </>
        )}
      </Loadable>
    </>
  );
}

/** Verified amount this calendar month, with the amount still waiting for review. */
function MonthBox(props: { title: string; rows: RecordRow[] | null; amountKey: string }) {
  const now = new Date();
  const month = (props.rows ?? []).filter((r) => {
    const d = new Date(r.processedAt);
    return d.getFullYear() === now.getFullYear() && d.getMonth() === now.getMonth();
  });
  const sum = (rows: RecordRow[]) => rows.reduce((s, r) => s + (Number(r.values[props.amountKey]) || 0), 0);
  const verified = month.filter((r) => r.verification === 'VERIFIED');
  const pending = month.filter((r) => r.verification === 'PENDING');
  const monthName = now.toLocaleString(undefined, { month: 'long' });
  return (
    <Stat label={`${props.title} in ${monthName}`} value={sum(verified).toLocaleString()}
          note={<>{pending.length} unverified · <strong>{sum(pending).toLocaleString()}</strong> waiting for review</>} />
  );
}
/** Invoices, contracts and other (unknown type, e.g. a memo). */
function docSlices(total: number, invoices: RecordRow[] | null, contracts: RecordRow[] | null): [string, number, string][] {
  const inv = invoices?.length ?? 0;
  const con = contracts?.length ?? 0;
  return [['invoices', inv, '#1f6f50'], ['contracts', con, '#3b6ea8'], ['other', Math.max(0, total - inv - con), '#a9a49a']];
}

/** A small donut chart with a legend; slices are [label, value, colour]. */
function Pie({ slices }: { slices: [string, number, string][] }) {
  const total = slices.reduce((s, [, v]) => s + v, 0);
  if (total === 0) return <p className="muted">None yet.</p>;
  const r = 15.915; // circumference 100, so each slice length is its percentage
  let offset = 25;
  return (
    <div className="pie">
      <svg viewBox="0 0 42 42" role="img" aria-label={slices.map(([l, v]) => `${l}: ${v}`).join(', ')}>
        {slices.filter(([, v]) => v > 0).map(([l, v, c]) => {
          const pct = (v / total) * 100;
          const el = <circle key={l} cx="21" cy="21" r={r} fill="none" stroke={c} strokeWidth="7"
                             strokeDasharray={`${pct} ${100 - pct}`} strokeDashoffset={offset} />;
          offset -= pct;
          return el;
        })}
        <text x="21" y="23.5" textAnchor="middle" className="pie-total">{total}</text>
      </svg>
      <ul className="legend">
        {slices.map(([l, v, c]) => <li key={l}><span className="dot" style={{ background: c }} />{l} <strong>{v}</strong></li>)}
      </ul>
    </div>
  );
}
function today(list: DocumentRow[] | null): number {
  const now = new Date().toDateString();
  return (list ?? []).filter((d) => new Date(d.processedAt).toDateString() === now).length;
}

/** "oldest waiting 3 h" for the longest-open review task. */
function oldestWaiting(list: ReviewTask[] | null): string | undefined {
  if (!list || list.length === 0) return undefined;
  const oldest = Math.min(...list.map((t) => new Date(t.createdAt).getTime()));
  const mins = Math.round((Date.now() - oldest) / 60000);
  const age = mins < 60 ? `${mins} min` : mins < 1440 ? `${Math.round(mins / 60)} h` : `${Math.round(mins / 1440)} days`;
  return `oldest waiting ${age}`;
}

/** The contract that ends soonest (and has not ended yet). */
function NextContract({ list }: { list: Contract[] | null }) {
  const next = (list ?? []).filter((c) => c.daysLeft !== null && c.daysLeft >= 0)
    .sort((a, b) => a.daysLeft! - b.daysLeft!)[0];
  if (!next) return <Stat label="Next contract ending" value="-" note="no active contracts" />;
  return (
    <Stat label="Next contract ending" value={`${next.daysLeft} days`} tone={next.daysLeft! <= 30 ? 'warn' : ''}
          note={`${next.contractId ?? next.docId} · ${next.endDate}`} />
  );
}