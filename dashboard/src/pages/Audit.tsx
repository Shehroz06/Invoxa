import { useState, type FormEvent } from 'react';
import { api } from '../api';
import { Loadable, Mono, ReadMore, useLoad, when } from '../ui';

export default function AuditPage() {
  const [docId, setDocId] = useState('');
  const [applied, setApplied] = useState('');
  const audit = useLoad(() => api.audit(applied || undefined), [applied]);

  function submit(e: FormEvent) {
    e.preventDefault();
    setApplied(docId.trim());
  }

  return (
    <>
      <form className="toolbar" onSubmit={submit}>
        <input type="search" placeholder="Document id (e.g. invoice_acme_1001)" value={docId}
               onChange={(e) => setDocId(e.target.value)} aria-label="Filter by document id" />
        <button type="submit">Filter</button>
        <button type="button" onClick={audit.reload}>Refresh</button>
        {applied && <button type="button" className="link" onClick={() => { setDocId(''); setApplied(''); }}>Clear</button>}
      </form>
      <Loadable state={audit} empty={(a) => a.length === 0} emptyText="No audit records.">
        {(list) => (
          <table className="compact fixed">
            <colgroup><col style={{ width: '8.5rem' }} /><col style={{ width: '11rem' }} /><col style={{ width: '7.5rem' }} /><col style={{ width: '11rem' }} /><col /></colgroup>
            <thead><tr><th>When</th><th>Document</th><th>Actor</th><th>Kind</th><th>Detail</th></tr></thead>
            <tbody>
              {list.map((a, i) => (
                <tr key={i} className={a.actor.startsWith('human:') ? 'human' : ''}>
                  <td className="nowrap">{when(a.time)}</td>
                  <td><Mono>{a.docId}</Mono></td>
                  <td>{a.actor}</td>
                  <td className="kind"><strong>{a.kind}</strong></td>
                  <td className="why"><ReadMore text={a.detail} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Loadable>
    </>
  );
}
