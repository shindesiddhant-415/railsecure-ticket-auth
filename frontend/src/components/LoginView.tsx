import { useState, type FormEvent } from 'react';
import { Lock, LogIn, Shield } from 'lucide-react';
import type { PublicMeta, StaffUser } from '../lib/types';
import { api, ApiError } from '../lib/api';

interface LoginViewProps {
  meta: PublicMeta | null;
  onSuccess: (user: StaffUser) => void;
}

export function LoginView({ meta, onSuccess }: LoginViewProps) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const doLogin = async (u: string, p: string) => {
    setError(null);
    setBusy(true);
    try {
      const user = await api.login(u, p);
      onSuccess(user);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Unable to reach server. Check that the backend is running.');
    } finally {
      setBusy(false);
    }
  };

  const handleSubmit = (e: FormEvent) => {
    e.preventDefault();
    void doLogin(username, password);
  };

  return (
    <div className="split-wide" style={{ maxWidth: 940, margin: '24px auto' }}>
      <div className="card stack">
        <div className="row">
          <Lock size={22} color="var(--teal)" />
          <h2>Staff Sign In</h2>
        </div>
        <p className="text-sm">
          Sign in with an HttpOnly session cookie (backed by PostgreSQL Spring Session for multi-replica support). No passwords or tokens are stored in browser storage.
        </p>

        {error && (
          <div className="alert alert-red" role="alert">
            <span>{error}</span>
          </div>
        )}

        <form onSubmit={handleSubmit} className="stack">
          <div className="field">
            <label htmlFor="login-user">Username</label>
            <input
              id="login-user"
              type="text"
              autoComplete="username"
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              required
              placeholder="e.g. checker1"
            />
          </div>
          <div className="field">
            <label htmlFor="login-pass">Password</label>
            <input
              id="login-pass"
              type="password"
              autoComplete="current-password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              required
            />
          </div>
          <button type="submit" className="btn btn-primary btn-lg" disabled={busy}>
            <LogIn size={18} /> {busy ? 'Signing in…' : 'Sign in'}
          </button>
        </form>
      </div>

      {meta?.demoEnabled && meta.demoAccounts.length > 0 && (
        <div className="card stack" style={{ background: 'var(--bg-subtle)' }}>
          <div className="row">
            <Shield size={20} color="var(--teal)" />
            <h3>Local Demo Accounts</h3>
          </div>
          <p className="text-xs">
            Enabled only when <span className="mono">RAILSECURE_DEMO_ENABLED=true</span>. Disabled outside local demo mode. Use separate browser profiles to test two checkers offline simultaneously.
          </p>
          <div className="stack" style={{ gap: 8 }}>
            {meta.demoAccounts.map((acc) => (
              <button
                key={acc.username}
                type="button"
                className="btn"
                style={{ justifyContent: 'space-between', textAlign: 'left', padding: '10px 12px' }}
                disabled={busy}
                onClick={() => {
                  setUsername(acc.username);
                  setPassword(acc.demoPassword);
                  void doLogin(acc.username, acc.demoPassword);
                }}
              >
                <div>
                  <div style={{ fontWeight: 700 }}>{acc.label}</div>
                  <div className="text-xs mono">{acc.username}</div>
                </div>
                <span className="badge badge-teal">{acc.role}</span>
              </button>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}
