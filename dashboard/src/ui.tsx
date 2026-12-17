import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { ApiError } from './api';

/** Loads data on mount and on demand; exposes loading/error state. */
export function useLoad<T>(load: () => Promise<T>, deps: unknown[] = []) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<ApiError | Error | null>(null);
  const [loading, setLoading] = useState(true);
  const reload = useCallback(() => {
    setLoading(true);
    load()
      .then((d) => {
        setData(d);
        setError(null);
      })
      .catch((e: Error) => setError(e))
      .finally(() => setLoading(false));
  }, deps);
  useEffect(() => {
    reload();
  }, [reload]);
  return { data, error, loading, reload };
}

export function PageHeader(props: { title: string; lede?: string; actions?: ReactNode }) {
  return (
    <header className="page-header">
      <div>
        <h1>{props.title}</h1>
      </div>
      {props.actions && <div className="actions">{props.actions}</div>}
    </header>
  );
}

export function Loadable<T>(props: {
  state: { data: T | null; error: Error | null; loading: boolean };
  empty?: (d: T) => boolean;
  emptyText?: string;
  children: (d: T) => ReactNode;
}) {
  const { data, error, loading } = props.state;
  if (error) {
    const store = error instanceof ApiError && error.code === 'STORE_UNAVAILABLE';
    return (
      <div className="notice error" role="alert">
        <strong>{store ? 'Database unavailable.' : 'Could not load this view.'}</strong> {error.message}
      </div>
    );
  }
  if (data === null) {
    return <div className="notice muted">{loading ? 'Loading…' : 'No data.'}</div>;
  }
  if (props.empty?.(data)) {
    return <div className="notice muted">{props.emptyText ?? 'Nothing here yet.'}</div>;
  }
  return <>{props.children(data)}</>;
}

const TONE: Record<string, string> = {
  APPROVED: 'good',
  COMPLETED: 'good',
  SENT: 'good',
  NEEDS_REVIEW: 'warn',
  OPEN: 'warn',
  CLARIFICATION_REQUESTED: 'warn',
  MEDIUM: 'warn',
  PROCESSING: 'info',
  RECEIVED: 'info',
  QUEUED_FOR_REVIEW: 'info',
  REJECTED: 'bad',
  FAILED: 'bad',
  HIGH: 'bad',
  CRITICAL: 'critical',
  DROPPED: 'bad',
  LOW: 'muted',
};

export function Badge({ value }: { value: string | null | undefined }) {
  if (!value) return <span className="badge muted">-</span>;
  return <span className={`badge ${TONE[value] ?? 'muted'}`}>{value.replace(/_/g, ' ').toLowerCase()}</span>;
}

/** Shows the first `limit` characters with a "Read more" toggle for longer text. */
export function ReadMore({ text, limit = 120 }: { text: string | null | undefined; limit?: number }) {
  const [open, setOpen] = useState(false);
  if (!text) return null;
  if (text.length <= limit) return <>{text}</>;
  return (
    <>
      {open ? text : text.slice(0, limit).trimEnd() + '…'}{' '}
      <button type="button" className="link more" aria-expanded={open}
              onClick={(e) => { e.stopPropagation(); setOpen(!open); }}>
        {open ? 'Show less' : 'Read more'}
      </button>
    </>
  );
}

/** A list collapsed to its first item when long, with a "Read more" toggle. */
export function ReadMoreList({ items, limit = 1 }: { items: string[]; limit?: number }) {
  const [open, setOpen] = useState(false);
  if (items.length === 0) return null;
  const shown = open ? items : items.slice(0, limit);
  return (
    <>
      <ul className="evidence">{shown.map((e) => <li key={e}><ReadMore text={e} limit={90} /></li>)}</ul>
      {items.length > limit && (
        <button type="button" className="link more" onClick={(e) => { e.stopPropagation(); setOpen(!open); }}>
          {open ? 'Show less' : `Read more (${items.length - limit} more)`}
        </button>
      )}
    </>
  );
}

export function Mono({ children }: { children: ReactNode }) {
  return <code className="mono">{children}</code>;
}

export function when(iso: string | null | undefined): string {
  if (!iso) return '-';
  const d = new Date(iso);
  return d.toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
}

/** Last path segment of a file path or URL, for compact display. */
export function fileName(source: string): string {
  const parts = source.split(/[\\/]/);
  return parts[parts.length - 1] || source;
}

export function Stat(props: { label: string; value: ReactNode; note?: ReactNode; tone?: string }) {
  return (
    <div className={`stat ${props.tone ?? ''}`}>
      <div className="stat-label">{props.label}</div>
      <div className="stat-value">{props.value}</div>
      {props.note && <div className="stat-note">{props.note}</div>}
    </div>
  );
}
