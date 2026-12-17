import { useState } from 'react';
import { api, type Contract, type RecordRow } from '../api';
import { Loadable, Mono, PageHeader, fileName, useLoad } from '../ui';

type Kind = 'invoice' | 'contract';
type Group = RecordRow['verification'];

const COLUMNS: Record<Kind, [string, string][]> = {
  invoice: [['invoice_no', 'Invoice no.'], ['vendor', 'Vendor'], ['invoice_date', 'Date'], ['due_date', 'Due'], ['total', 'Total']],
  contract: [['contract_id', 'Contract'], ['party_a', 'Party A'], ['party_b', 'Party B'], ['end_date', 'Ends'], ['contract_value', 'Value']],
};

const GROUPS: { id: Group; label: string; note: string }[] = [
  { id: 'VERIFIED', label: 'Verified', note: 'Passed every policy rule, or approved by a reviewer.' },
  { id: 'PENDING', label: 'Not verified yet', note: 'Waiting for a person in the review queue.' },
  { id: 'REJECTED', label: 'Rejected', note: 'Rejected by a policy rule or by a reviewer.' },
];

export default function RecordsPage() {
  const [kind, setKind] = useState<Kind>('invoice');
  const [group, setGroup] = useState<Group>('VERIFIED');
  const records = useLoad(() => api.records(kind), [kind]);
  const contracts = useLoad(api.contracts);
  const [checked, setChecked] = useState<string | null>(null);
  const daysLeft = (docId: string) => (contracts.data ?? []).find((c: Contract) => c.docId === docId)?.daysLeft ?? null;

  async function checkExpiry() {
    const r = await api.checkContracts();
    setChecked(r.newAlerts.length === 0 ? 'No new expiry warnings.' : r.newAlerts.map((a) => a.description).join(' '));
    contracts.reload();
  }

  return (
    <>
      <PageHeader
        title="Invoices & contracts"
        lede={kind === 'invoice'
          ? "Every invoice, split into verified, not yet verified and rejected. A reviewer's decision moves it between groups."
          : "Every contract by verification, with days until it ends. Expiry warnings go out at 30, 15 and 7 days; renewal or termination is always your decision."}
        actions={<>
          {kind === 'contract' && <button onClick={checkExpiry}>Check expiry now</button>}
          <button onClick={() => { records.reload(); contracts.reload(); }}>Refresh</button>
        </>}
      />
      <div className="tabs" role="tablist">
        {(['invoice', 'contract'] as Kind[]).map((k) => (
          <button key={k} role="tab" aria-selected={kind === k} className={kind === k ? 'tab on' : 'tab'}
                  onClick={() => setKind(k)}>{k === 'invoice' ? 'Invoices' : 'Contracts'}</button>
        ))}
      </div>
      <Loadable state={records}>
        {(list) => {
          const count = (g: Group) => list.filter((r) => r.verification === g).length;
          const rows = list.filter((r) => r.verification === group);
          const cols = COLUMNS[kind];
          return (
            <>
              <div className="segments">
                {GROUPS.map((g) => (
                  <button key={g.id} className={`segment ${g.id.toLowerCase()} ${group === g.id ? 'on' : ''}`}
                          onClick={() => setGroup(g.id)}>
                    <span className="segment-count">{count(g.id)}</span> {g.label}
                  </button>
                ))}
              </div>
              {checked && kind === 'contract' && <div className="notice muted">{checked}</div>}
              <p className="sub">{GROUPS.find((g) => g.id === group)!.note}</p>
              {rows.length === 0 ? (
                <div className="notice muted">No {kind}s here.</div>
              ) : (
                <table className="reg">
                  <thead>
                    <tr>
                      {cols.map(([, label]) => <th key={label} className={label === 'Total' || label === 'Value' ? 'num' : ''}>{label}</th>)}
                      {kind === 'contract' && <th className="num">Days left</th>}
                      <th>{group === 'VERIFIED' ? 'Verified by' : 'Why'}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {rows.map((r) => (
                      <tr key={r.docId}>
                        {cols.map(([key, label], i) => (
                          <td key={key} className={label === 'Total' || label === 'Value' ? 'num' : ''}>
                            {i === 0
                              ? <><strong>{r.values[key] ?? '-'}</strong><div className="sub"><Mono>{fileName(r.source)}</Mono></div></>
                              : r.values[key] ?? <span className="muted">-</span>}
                          </td>
                        ))}
                        {kind === 'contract' && <td className="num"><DaysLeft days={daysLeft(r.docId)} /></td>}
                        <td className="reason" title={r.reason}><span className="clamp">
                          {group === 'VERIFIED'
                            ? (r.by === 'policy' ? 'automatic (all rules passed)' : r.by)
                            : r.reason || '-'}</span>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </>
          );
        }}
      </Loadable>
    </>
  );
}

function DaysLeft({ days }: { days: number | null }) {
  if (days === null) return <span className="muted">-</span>;
  const tone = days <= 7 ? 'bad' : days <= 30 ? 'warn' : 'good';
  return <span className={`badge ${tone}`}>{days < 0 ? `ended ${-days}d ago` : days}</span>;
}