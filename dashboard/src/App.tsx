import { useEffect, useState, type FormEvent } from 'react';
import { api, auth, ApiError } from './api';
import OverviewPage from './pages/Overview';
import DocumentsPage from './pages/Documents';
import ReviewsPage from './pages/Reviews';
import AnomaliesPage from './pages/Anomalies';
import RecordsPage from './pages/Records';
import ActivityPage from './pages/Activity';
import FaqPage from './pages/Faq';

const SECTIONS = [
  { id: 'overview', label: 'Overview' },
  { id: 'documents', label: 'Documents' },
  { id: 'records', label: 'Invoices & contracts' },
  { id: 'reviews', label: 'Review queue' },
  { id: 'anomalies', label: 'Anomalies' },
  { id: 'activity', label: 'Activity' },
  { id: 'faq', label: 'FAQ' },
] as const;
type Section = (typeof SECTIONS)[number]['id'];

function currentSection(): Section {
  const h = window.location.hash.replace('#', '');
  return (SECTIONS.find((s) => s.id === h.split('/')[0])?.id ?? 'overview') as Section;
}

function Login({ onDone }: { onDone: (store: string) => void }) {
  const [token, setToken] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const r = await api.login(token.trim());
      auth.set(token.trim());
      onDone(r.store);
    } catch (err) {
      setError(err instanceof ApiError && err.status === 401
        ? 'That token was not accepted.'
        : 'Cannot reach the server. Is "dev.ps1 serve" running?');
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="login">
      <form onSubmit={submit} className="login-card">
        <div className="brand-mark">IX</div>
        <h1>Invoxa operations</h1>
        <p className="lede">
          Enter the API token. It is printed by <code>dev.ps1 serve</code> at start, or set as
          <code> DOCAGENT_API_TOKEN</code> in <code>.env</code>.
        </p>
        <label htmlFor="token">API token</label>
        <input id="token" type="password" autoComplete="off" value={token}
               onChange={(e) => setToken(e.target.value)} autoFocus />
        {error && <div className="notice error" role="alert">{error}</div>}
        <button className="primary" disabled={busy || token.trim().length < 16}>
          {busy ? 'Checking…' : 'Open dashboard'}
        </button>
        <p className="fine">The token stays in this browser tab only and is cleared when you close it.</p>
      </form>
    </main>
  );
}

export default function App() {
  const [store, setStore] = useState<string | null>(null);
  const [checked, setChecked] = useState(false);
  const [section, setSection] = useState<Section>(currentSection());

  useEffect(() => {
    const onHash = () => setSection(currentSection());
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  }, []);

  useEffect(() => {
    const t = auth.get();
    if (!t) {
      setChecked(true);
      return;
    }
    api.login(t)
      .then((r) => setStore(r.store))
      .catch(() => auth.clear())
      .finally(() => setChecked(true));
  }, []);

  if (!checked) return null;
  if (!store) return <Login onDone={setStore} />;

  const page = {
    overview: <OverviewPage />,
    documents: <DocumentsPage />,
    records: <RecordsPage />,
    reviews: <ReviewsPage />,
    anomalies: <AnomaliesPage />,
    activity: <ActivityPage />,
    faq: <FaqPage />,
  }[section];

  return (
    <div className="shell">
      <nav className="sidebar" aria-label="Sections">
        <div className="brand">
          <div className="brand-mark">IX</div>
          <div>
            <div className="brand-name">Invoxa</div>
          </div>
        </div>
        <ul>
          {SECTIONS.map((s) => (
            <li key={s.id}>
              <a href={'#' + s.id} aria-current={section === s.id ? 'page' : undefined}>{s.label}</a>
            </li>
          ))}
        </ul>
        <div className="sidebar-foot">
          <button className="link" onClick={() => { auth.clear(); setStore(null); }}>Sign out</button>
        </div>
      </nav>
      <main className="content" key={section}>{page}</main>
    </div>
  );
}
