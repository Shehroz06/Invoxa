import { useState } from 'react';
import { api, ApiError, type Decision, type ReviewTask } from '../api';
import { Badge, Loadable, Mono, PageHeader, ReadMore, fileName, useLoad, when } from '../ui';
import { DocumentDrawer } from './Documents';

const REVIEWER_KEY = 'invoxa.reviewer';

const LABEL: Record<Decision, string> = {
  APPROVE: 'Approve',
  REJECT: 'Reject',
  REQUEST_CLARIFICATION: 'Ask for clarification',
};

export default function ReviewsPage() {
  const [showAll, setShowAll] = useState(false);
  const tasks = useLoad(() => api.reviews(showAll), [showAll]);
  const [open, setOpen] = useState<string | null>(null);

  return (
    <>
      <PageHeader
        title="Review queue"
        lede="Documents the agents would not decide alone. Open a document to check its values, then approve, reject or ask for clarification. Approving never pays or sends anything."
        actions={<button onClick={tasks.reload}>Refresh</button>}
      />
      <div className="toolbar">
        <label className="inline checkbox">
          <input type="checkbox" checked={showAll} onChange={(e) => setShowAll(e.target.checked)} />
          Show decided tasks
        </label>
      </div>
      <Loadable state={tasks} empty={(t) => t.length === 0}
                emptyText={showAll ? 'No review tasks yet.' : 'Nothing waiting for review.'}>
        {(list) => (
          <div className="cards">
            {list.map((t) => <TaskCard key={t.id} task={t} onOpen={() => setOpen(t.docId)} onDone={tasks.reload} />)}
          </div>
        )}
      </Loadable>
      {open && <DocumentDrawer docId={open} onClose={() => setOpen(null)} />}
    </>
  );
}

function TaskCard({ task, onOpen, onDone }: { task: ReviewTask; onOpen: () => void; onDone: () => void }) {
  const [reviewer, setReviewer] = useState(localStorage.getItem(REVIEWER_KEY) ?? '');
  const [pending, setPending] = useState<Decision | null>(null);
  const [comment, setComment] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const needsComment = pending !== null && pending !== 'APPROVE';
  const nameOk = reviewer.trim().length >= 2;

  async function confirm() {
    if (!pending) return;
    localStorage.setItem(REVIEWER_KEY, reviewer.trim());
    setBusy(true);
    setError(null);
    try {
      await api.decide(task.id, pending, reviewer.trim(), comment.trim());
      setPending(null);
      onDone();
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'Could not save the decision.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <article className="card">
      <header>
        <div>
          <Mono>{task.docId}</Mono> <Badge value={task.status} />
          <div className="sub">{fileName(task.source)} · opened {when(task.createdAt)}</div>
        </div>
        <button onClick={onOpen}>View document</button>
      </header>
      <ul className="reasons">{task.reasons.map((r) => <li key={r}><ReadMore text={r} limit={200} /></li>)}</ul>

      {task.status === 'OPEN' ? (
        pending === null ? (
          <div className="decide">
            {(Object.keys(LABEL) as Decision[]).map((d) => (
              <button key={d} className={d === 'APPROVE' ? 'primary' : d === 'REJECT' ? 'danger' : ''}
                      onClick={() => { setPending(d); setComment(''); setError(null); }}>
                {LABEL[d]}
              </button>
            ))}
          </div>
        ) : (
          <div className="confirm" role="group" aria-label="Confirm decision">
            <p>
              <strong>{LABEL[pending]}</strong> <Mono>{task.docId}</Mono>?
              {pending === 'APPROVE' && ' This records your approval only; no payment or other action is taken.'}
            </p>
            <label className="field">Your name (saved with the decision)
              <input value={reviewer} placeholder="e.g. Sara Khan" maxLength={80} onChange={(e) => setReviewer(e.target.value)} />
            </label>
            <textarea placeholder={needsComment ? 'Reason (required)' : 'Comment (optional)'} value={comment}
                      maxLength={2000} onChange={(e) => setComment(e.target.value)} />
            {error && <div className="notice error" role="alert">{error}</div>}
            <div className="decide">
              <button className={pending === 'REJECT' ? 'danger' : 'primary'}
                      disabled={busy || !nameOk || (needsComment && comment.trim() === '')} onClick={confirm}>
                {busy ? 'Saving…' : 'Confirm'}
              </button>
              <button onClick={() => setPending(null)} disabled={busy}>Cancel</button>
            </div>
          </div>
        )
      ) : (
        <p className="decided">
          {task.status.replace('_', ' ').toLowerCase()} by <strong>{task.reviewer}</strong> on {when(task.decidedAt)}
          {task.comment && <><br /><q>{task.comment}</q></>}
        </p>
      )}
    </article>
  );
}
