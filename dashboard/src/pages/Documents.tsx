import { useState } from 'react';
import { api } from '../api';
import { Badge, Loadable, Mono, PageHeader, ReadMore, fileName, useLoad, when } from '../ui';

export default function DocumentsPage() {
  const docs = useLoad(api.documents);
  const [filter, setFilter] = useState('');
  const [open, setOpen] = useState<string | null>(null);

  return (
    <>
      <PageHeader
        title="Documents"
        lede="Every processed document with its outcome. Select one to see each field and the line it came from."
        actions={<button onClick={docs.reload}>Refresh</button>}
      />
      <div className="toolbar">
        <input type="search" placeholder="Filter by id, type or status" value={filter}
               onChange={(e) => setFilter(e.target.value)} aria-label="Filter documents" />
      </div>
      <Loadable state={docs} empty={(d) => d.length === 0} emptyText="No documents processed yet.">
        {(list) => {
          const f = filter.trim().toLowerCase();
          const rows = list.filter((d) => !f || [d.docId, d.docType, d.status, d.source].some((x) => x.toLowerCase().includes(f)));
          return (
            <table>
              <thead>
                <tr><th>Document</th><th>Type</th><th>Status</th><th className="num">Fields</th><th>Why</th><th>Processed</th></tr>
              </thead>
              <tbody>
                {rows.map((d) => (
                  <tr key={d.docId} className="clickable" onClick={() => setOpen(d.docId)}>
                    <td><Mono>{d.docId}</Mono><div className="sub">{fileName(d.source)}</div></td>
                    <td>{d.docType.toLowerCase()}</td>
                    <td><Badge value={d.status} /></td>
                    <td className="num">{d.fieldCount}</td>
                    <td className="why"><ReadMore text={d.rejection ?? d.escalations[0] ?? d.flags[0] ?? ''} /></td>
                    <td className="nowrap">{when(d.processedAt)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          );
        }}
      </Loadable>
      {open && <DocumentDrawer docId={open} onClose={() => setOpen(null)} />}
    </>
  );
}

export function DocumentDrawer({ docId, onClose }: { docId: string; onClose: () => void }) {
  const detail = useLoad(() => api.document(docId), [docId]);
  return (
    <div className="drawer-backdrop" onClick={onClose}>
      <aside className="drawer" role="dialog" aria-label={`Document ${docId}`} onClick={(e) => e.stopPropagation()}>
        <button className="close" onClick={onClose} aria-label="Close">×</button>
        <Loadable state={detail}>
          {(d) => (
            <>
              <h2><Mono>{d.document.docId}</Mono></h2>
              <p className="sub">{d.document.source}</p>
              <p><Badge value={d.document.status} /> {d.document.docType.toLowerCase()} · policy {d.document.policy}</p>
              {d.document.rejection && <div className="notice error">{d.document.rejection}</div>}
              {[...d.document.escalations, ...d.document.flags].map((x) => <div key={x} className="notice warn">{x}</div>)}

              <h3>Verified fields</h3>
              <table className="compact">
                <thead><tr><th>Field</th><th>Value</th><th className="num">Conf.</th><th>Evidence</th></tr></thead>
                <tbody>
                  {d.fields.map((f) => (
                    <tr key={f.name}>
                      <td>{f.name}</td>
                      <td><strong>{f.value}</strong><div className="sub">{f.tool}</div></td>
                      <td className="num">{Math.round(f.confidence * 100)}%</td>
                      <td><span className="sub">p{f.evidence.page} l{f.evidence.line}</span> <q><ReadMore text={f.evidence.snippet} limit={80} /></q></td>
                    </tr>
                  ))}
                </tbody>
              </table>

              {d.anomalies.length > 0 && (
                <>
                  <h3>Anomalies</h3>
                  {d.anomalies.map((a) => (
                    <div key={a.id} className="notice warn"><Badge value={a.severity} /> {a.description}</div>
                  ))}
                </>
              )}

              {Object.keys(d.metadata).length > 0 && (
                <>
                  <h3>How it arrived</h3>
                  <dl className="facts">
                    {Object.entries(d.metadata).map(([k, v]) => (
                      <div key={k} className="fact-row"><dt>{k}</dt><dd>{v}</dd></div>
                    ))}
                  </dl>
                </>
              )}

              <h3>Audit trail</h3>
              <ol className="timeline">
                {[...d.audit].reverse().map((a) => (
                  <li key={a.seq + a.time}><span className="sub">{when(a.time)}</span> <strong>{a.kind}</strong> <span className="sub">{a.actor}</span><div><ReadMore text={a.detail} /></div></li>
                ))}
              </ol>
            </>
          )}
        </Loadable>
      </aside>
    </div>
  );
}
