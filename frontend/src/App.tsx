import { useEffect, useState } from 'react';
import {
  FlaskConical,
  Home,
  LogOut,
  Printer,
  QrCode,
  Scale,
  Settings,
} from 'lucide-react';
import type { PublicMeta, RunDto, StaffUser } from './lib/types';
import { api, ensureCsrfCookie } from './lib/api';
import { t, type Locale } from './lib/i18n';
import { HomeView } from './components/HomeView';
import { LoginView } from './components/LoginView';
import { IssuerView } from './components/IssuerView';
import { CheckerView } from './components/CheckerView';
import { SupervisorView } from './components/SupervisorView';
import { AdminView } from './components/AdminView';
import { ToolsAndFixturesView } from './components/ToolsAndFixturesView';

type Tab = 'home' | 'issuer' | 'checker' | 'supervisor' | 'admin' | 'tools' | 'login';

export function App() {
  const [meta, setMeta] = useState<PublicMeta | null>(null);
  const [user, setUser] = useState<StaffUser | null>(null);
  const [runs, setRuns] = useState<RunDto[]>([]);
  const [locale, setLocale] = useState<Locale>('en');
  const [tab, setTab] = useState<Tab>(() => {
    const q = new URLSearchParams(window.location.search).get('view');
    if (q === 'checker' || q === 'issuer' || q === 'supervisor' || q === 'admin' || q === 'tools') return q;
    return 'home';
  });
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    void (async () => {
      try {
        await ensureCsrfCookie();
        const [m, me] = await Promise.all([
          api.getPublicMeta().catch(() => null),
          api.me().catch(() => null),
        ]);
        if (m) setMeta(m);
        if (me) {
          setUser(me);
          api.runs().then(setRuns).catch(() => {});
        }
      } finally {
        setLoading(false);
      }
    })();
  }, []);

  const handleLoginSuccess = (u: StaffUser) => {
    setUser(u);
    api.runs().then(setRuns).catch(() => {});
    if (u.role === 'CHECKER') setTab('checker');
    else if (u.role === 'ISSUER') setTab('issuer');
    else if (u.role === 'SUPERVISOR') setTab('supervisor');
    else if (u.role === 'ADMIN') setTab('admin');
    else setTab('home');
  };

  const handleLogout = async () => {
    try {
      await api.logout();
    } catch {
      // ignore if offline
    }
    setUser(null);
    setTab('home');
  };

  const navigate = (next: string) => {
    const target = next as Tab;
    if (!user && ['issuer', 'checker', 'supervisor', 'admin'].includes(target)) {
      setTab('login');
      return;
    }
    setTab(target);
  };

  return (
    <div className="app-shell">
      <a href="#main-content" className="skip-link">Skip to main content</a>
      <div className="demo-ribbon no-print" role="banner">
        {t(locale, 'disclaimer')}
      </div>

      <header className="topbar no-print">
        <button className="brand" onClick={() => setTab('home')} aria-label="RailSecure v2 home">
          <img src="/icon.svg" alt="" className="brand-mark" />
          <div>
            <div className="brand-title">RailSecure v2</div>
            <div className="brand-sub">{meta?.operatorName ?? 'Dakshin Rail Demo'}</div>
          </div>
        </button>

        <nav className="nav-links" aria-label="Primary navigation">
          <button className={`nav-btn ${tab === 'home' ? 'active' : ''}`} onClick={() => navigate('home')}>
            <Home size={15} /> {t(locale, 'navHome')}
          </button>
          <button className={`nav-btn ${tab === 'issuer' ? 'active' : ''}`} onClick={() => navigate('issuer')}>
            <Printer size={15} /> {t(locale, 'navIssuer')}
          </button>
          <button className={`nav-btn ${tab === 'checker' ? 'active' : ''}`} onClick={() => navigate('checker')}>
            <QrCode size={15} /> {t(locale, 'navChecker')}
          </button>
          <button className={`nav-btn ${tab === 'supervisor' ? 'active' : ''}`} onClick={() => navigate('supervisor')}>
            <Scale size={15} /> {t(locale, 'navSupervisor')}
          </button>
          <button className={`nav-btn ${tab === 'admin' ? 'active' : ''}`} onClick={() => navigate('admin')}>
            <Settings size={15} /> {t(locale, 'navAdmin')}
          </button>
          <button className={`nav-btn ${tab === 'tools' ? 'active' : ''}`} onClick={() => navigate('tools')}>
            <FlaskConical size={15} /> {t(locale, 'navAdapter')}
          </button>
        </nav>

        <div className="topbar-meta">
          <select
            aria-label="Language"
            value={locale}
            onChange={(e) => setLocale(e.target.value as Locale)}
            style={{ width: 'auto', minHeight: 32, padding: '2px 6px', fontSize: '0.8rem' }}
          >
            <option value="en">EN</option>
            <option value="hi">हिन्दी</option>
            <option value="mr">मराठी</option>
          </select>

          {user ? (
            <>
              <span className="badge badge-teal">{user.username} ({user.role})</span>
              <button className="btn btn-sm btn-ghost" style={{ color: '#fff' }} onClick={() => void handleLogout()}>
                <LogOut size={14} /> {t(locale, 'signOut')}
              </button>
            </>
          ) : (
            <button className="btn btn-sm" onClick={() => setTab('login')}>
              {t(locale, 'signIn')}
            </button>
          )}
        </div>
      </header>

      <main id="main-content" className="main-container">
        {loading ? (
          <div className="card text-sm">Loading RailSecure v2…</div>
        ) : tab === 'login' ? (
          <LoginView meta={meta} onSuccess={handleLoginSuccess} />
        ) : tab === 'issuer' && user ? (
          <IssuerView user={user} runs={runs} />
        ) : tab === 'checker' && user ? (
          <CheckerView user={user} runs={runs} />
        ) : tab === 'supervisor' && user ? (
          <SupervisorView user={user} />
        ) : tab === 'admin' && user ? (
          <AdminView user={user} runs={runs} />
        ) : tab === 'tools' ? (
          <ToolsAndFixturesView meta={meta} user={user} />
        ) : (
          <HomeView meta={meta} user={user} onNavigate={navigate} onOpenLogin={() => setTab('login')} />
        )}
      </main>

      <footer className="footer no-print">
        RailSecure v2 &bull; Independent student engineering prototype inspired by RailTech challenge IC0000000192 &bull; Fictional data only &bull; DEMO • NOT VALID FOR TRAVEL
      </footer>
    </div>
  );
}

export default App;
