import { Fragment, useState } from 'react';
import { api, type Anomaly } from '../api';
import { Badge, Loadable, Mono, PageHeader, useLoad } from '../ui';

export default function AnomaliesPage() {
  const anomalies = useLoad(api.anomalies);
  const [open, setOpen] = useState<string | null>(null);
  return (
    <>
      <PageHeader
        title="Anomalies"
        lede="Possible duplicate payments, unusual amounts and inconsistent invoices, most severe first. Select a row for the evidence and the AI investigation. Nothing is paid or blocked automatically."
        actions={<button onClick={anomalies.reload}>Refresh</button>}
      />
      <Loadable state={anomalies} empty={(a) => a.length === 0} emptyText="No anomalies detected.">
        {(list) => (
          <table className="fixed">
            <colgroup><col style={{ width: '5.5rem' }} /><col style={{ width: '9rem' }} /><col style={{ width: '12rem' }} /><col /><col style={{ width: '7.5rem' }} /></colgroup>
            <thead>
              <tr><th>Severity</th><th>Type</th><th>Document</th><th>What was found</th><th>Investigation</th></tr>
            </thead>
            <tbody>
              {list.map((a) => (
                <Fragment key={a.id}>
                  <tr className="clickable" aria-expanded={open === a.id}
                      onClick={() => setOpen(open === a.id ? null : a.id)}>
                    <td><Badge value={a.severity} /></td>
                    <td>{a.type.replace(/_/g, ' ').toLowerCase()}</td>
                    <td><Mono>{a.docId}</Mono></td>
                    <td className="one-line" title={a.description}>
                      <span className="chev">{open === a.id ? '▾' : '▸'}</span> {a.description}
                    </td>
                    <td><Badge value={a.investigationStatus} /></td>
                  </tr>
                  {open === a.id && (
                    <tr className="detail-row"><td colSpan={5}><AnomalyDetail a={a} /></td></tr>
                  )}
                </Fragment>
              ))}
            </tbody>
          </table>
        )}
      </Loadable>
    </>
  );
}

function AnomalyDetail({ a }: { a: Anomaly }) {
  return (
    <div className="detail">
      <p>{a.description}</p>
      {a.relatedDocs.length > 0 && <p className="sub">Related documents: {a.relatedDocs.join(', ')}</p>}
      {a.evidence.length > 0 && (
        <>
          <h4>Evidence</h4>
          <ul className="evidence">{a.evidence.map((e) => <li key={e}>{e}</li>)}</ul>
        </>
      )}
      {a.investigationSummary && (
        <>
          <h4>AI investigation <span className="sub">(advice only; a person decides)</span></h4>
          <Investigation text={a.investigationSummary} />
        </>
      )}
      <p className="sub">Detected by {a.detectionSource.toLowerCase()}</p>
    </div>
  );
}

/** Splits "Risk: ... Likely causes: a; b Checks: c; d" into a summary and two short lists. */
function Investigation({ text }: { text: string }) {
  const m = text.match(/^(.*?)\s*Likely causes:\s*(.*?)\s*Checks:\s*(.*)$/s);
  if (!m) return <p>{text}</p>;
  const items = (s: string) => s.split(/;\s+/).map((x) => x.replace(/[.;]+$/, '').trim()).filter(Boolean);
  return (
    <>
      <p>{m[1]}</p>
      <div className="two-lists">
        <div><h5>Likely causes</h5><ul>{items(m[2]).map((x) => <li key={x}>{x}</li>)}</ul></div>
        <div><h5>What to check</h5><ul>{items(m[3]).map((x) => <li key={x}>{x}</li>)}</ul></div>
      </div>
    </>
  );
}