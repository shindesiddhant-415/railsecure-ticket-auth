import { useEffect, useState } from 'react';
import {
  Activity,
  ArrowRight,
  CheckCircle2,
  FileWarning,
  Printer,
  QrCode,
  ShieldCheck,
  WifiOff,
} from 'lucide-react';
import type { MetricsSummary, PublicMeta, StaffUser } from '../lib/types';
import { api } from '../lib/api';
import { formatIst } from '../lib/time';
import { RouteLine } from './RouteLine';

interface HomeViewProps {
  meta: PublicMeta | null;
  user: StaffUser | null;
  onNavigate: (tab: string) => void;
  onOpenLogin: () => void;
}

export function HomeView({ meta, user, onNavigate, onOpenLogin }: HomeViewProps) {
  const [metrics, setMetrics] = useState<MetricsSummary | null>(null);

  useEffect(() => {
    if (!user) return;
    api.reportingSummary().then(setMetrics).catch(() => setMetrics(null));
  }, [user]);

  return (
    <div className="stack" style={{ gap: 20 }}>
      {/* Hero */}
      <section className="card" style={{ padding: 24 }}>
        <div className="split-wide">
          <div className="stack">
            <div className="row">
              <span className="badge badge-teal">IC0000000192 Engineering Prototype</span>
              <span className="badge badge-amber">Independent Student Project</span>
            </div>
            <h1>Physical + Digital Printed Ticket Verification</h1>
            <p style={{ fontSize: '1.02rem' }}>
              RailSecure v2 combines ES256-signed credentials, visible field comparison, per-leg physical punch/stamp cells, and coach-assigned offline verification with honest conflict review — built locally for two phones, a laptop, and a printer.
            </p>
            <RouteLine stops={['KVR', 'NRM', 'VDH', 'GDP']} />
            <div className="row">
              {user ? (
                <>
                  <button className="btn btn-primary btn-lg" onClick={() => onNavigate('checker')}>
                    <QrCode size={18} /> Open Scanner <ArrowRight size={16} />
                  </button>
                  <button className="btn btn-lg" onClick={() => onNavigate('issuer')}>
                    <Printer size={18} /> Issue Demo Ticket
                  </button>
                </>
              ) : (
                <button className="btn btn-primary btn-lg" onClick={onOpenLogin}>
                  <ShieldCheck size={18} /> Try the demo <ArrowRight size={16} />
                </button>
              )}
              <button className="btn" onClick={() => onNavigate('tools')}>
                <FileWarning size={16} /> Fixtures &amp; Specimens
              </button>
            </div>
          </div>

          <div className="card-subtle stack">
            <h3>What this prototype tests (and what it does not claim)</h3>
            <ul style={{ margin: 0, paddingLeft: 18, color: 'var(--ink-secondary)', fontSize: '0.9rem' }}>
              <li>A valid signature authenticates the <strong>signed bytes</strong> — a photocopy carries the exact same bytes.</li>
              <li>Visible fields, route-line motif and per-leg punch cells pair with digital history to spot altered text or reuse.</li>
              <li>When offline, only the <strong>primary assigned device</strong> for a coach records routine provisional boarding; others inspect or refer.</li>
              <li>Conflicts are <strong>evidence to review</strong>, never automatic accusations.</li>
              <li>No claims of patentability, global novelty, perfect copy prevention, or verified nationwide throughput.</li>
            </ul>
          </div>
        </div>
      </section>

      {/* Live DB metrics (only when signed in — zero invented live traffic!) */}
      {user && metrics && (
        <section className="stack">
          <div className="row-between">
            <div className="row">
              <Activity size={18} color="var(--teal)" />
              <h2>Stored Event Metrics (Computed from PostgreSQL)</h2>
            </div>
            <span className="text-xs tabular">
              Replica: <strong className="mono">{metrics.replicaId}</strong> &bull; Key: <strong className="mono">{metrics.activeSigningKid}</strong> &bull; {formatIst(metrics.computedAt)}
            </span>
          </div>

          <div className="grid-4">
            <div className="card">
              <div className="kpi-label">Tickets Issued</div>
              <div className="kpi-value">{metrics.totalTicketsIssued}</div>
              <div className="text-xs tabular">{metrics.activeTickets} active &bull; {metrics.cancelledTickets} cancelled &bull; {metrics.reissuedTickets} reissued</div>
            </div>
            <div className="card">
              <div className="kpi-label">Scan Events</div>
              <div className="kpi-value">{metrics.totalScanEvents}</div>
              <div className="text-xs tabular">{metrics.inspectionsCount} inspections &bull; p50 {metrics.p50ScanLatencyMs}ms / p95 {metrics.p95ScanLatencyMs}ms</div>
            </div>
            <div className="card">
              <div className="kpi-label">Boarding Claims</div>
              <div className="kpi-value">{metrics.acceptedBoardings}</div>
              <div className="text-xs tabular">{metrics.conflictBoardings} conflict(s) pending review</div>
            </div>
            <div className="card">
              <div className="kpi-label">Open Review Cases</div>
              <div className="kpi-value">{metrics.openCases}</div>
              <div className="text-xs tabular">{metrics.resolvedCases} resolved &bull; Outbox PDF queue: {metrics.outboxPendingCount}</div>
            </div>
          </div>

          {metrics.policyComparison.length > 0 && (
            <div className="card">
              <h3 style={{ marginBottom: 8 }}>Offline Policy Comparison (Actual Stored Claims)</h3>
              <div className="table-wrap">
                <table>
                  <thead>
                    <tr>
                      <th>Policy Mode</th>
                      <th>Accepted Boardings</th>
                      <th>Conflict Claims</th>
                      <th>Total Claims</th>
                    </tr>
                  </thead>
                  <tbody>
                    {metrics.policyComparison.map((row) => (
                      <tr key={row.policyMode}>
                        <td className="mono">{row.policyMode}</td>
                        <td className="tabular">{row.acceptedCount}</td>
                        <td className="tabular">{row.conflictCount}</td>
                        <td className="tabular">{row.totalClaims}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}
        </section>
      )}

      {/* 3-Minute Guided Walkthrough */}
      <section className="card stack">
        <div className="row-between">
          <h2>Three-Minute Guided Demo Path</h2>
          <span className="badge badge-neutral">Local mode: {meta?.demoEnabled ? 'ON' : 'OFF'}</span>
        </div>
        <div className="grid-2">
          <div className="step-item">
            <div className="step-num">1</div>
            <div>
              <strong>Issue a Counter &amp; Home ticket</strong>
              <p className="text-sm">Sign in as <span className="mono">issuer</span> → Issuer Desk → issue a Counter Paper ticket (allocates unique stock serial) and a 2-passenger Home PDF booking (queued in transactional outbox).</p>
            </div>
          </div>
          <div className="step-item">
            <div className="step-num">2</div>
            <div>
              <strong>Inspect vs Validate Boarding</strong>
              <p className="text-sm">Sign in as <span className="mono">checker1</span> → Prepare Shift Bundle → scan twice in <em>Inspect</em> mode (zero false alarms), then switch to <em>Validate Boarding</em> and confirm leg 1 punch cell.</p>
            </div>
          </div>
          <div className="step-item">
            <div className="step-num">3</div>
            <div>
              <strong>Compare altered paper &amp; test offline</strong>
              <p className="text-sm">Open Specimens &amp; Tools → generate fixtures → test an altered JWS (rejected) and trigger <em>Print mismatch</em>. Toggle offline mode on two browser profiles (<span className="mono">checker1</span> &amp; <span className="mono">checker2</span>).</p>
            </div>
          </div>
          <div className="step-item">
            <div className="step-num">4</div>
            <div>
              <strong>Reconnect &amp; Supervisor review</strong>
              <p className="text-sm">Reconnect in either order, sync batches, then sign in as <span className="mono">supervisor</span> → open Cases to compare device vs server timestamps and resolve with immutable decision history.</p>
            </div>
          </div>
        </div>
        <div className="row text-xs">
          <CheckCircle2 size={14} color="var(--green)" /> ES256 signed on server, verified in both Java &amp; browser WebCrypto.
          <WifiOff size={14} color="var(--amber)" /> Works disconnected after shift bundle preparation.
        </div>
      </section>
    </div>
  );
}
