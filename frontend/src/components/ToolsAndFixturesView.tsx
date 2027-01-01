import { useState } from 'react';
import { Copy, FlaskConical, Printer } from 'lucide-react';
import type { PublicMeta, StaffUser, TicketView } from '../lib/types';
import { api, ApiError } from '../lib/api';
import { TicketSpecimen } from './TicketSpecimen';

interface ToolsProps {
  meta: PublicMeta | null;
  user: StaffUser | null;
}

export function ToolsAndFixturesView({ meta, user }: ToolsProps) {
  const [fixtures, setFixtures] = useState<{
    validCounter: TicketView;
    homeGroup: TicketView[];
    cancelled: TicketView;
    unreserved: TicketView;
    alteredJws: string;
    malformedInput: string;
  } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const handleGenerate = async () => {
    setBusy(true);
    setError(null);
    setNotice(null);
    try {
      const data = await api.generateFixtures();
      setFixtures(data);
      setNotice('Generated real ES256 fixtures through the live API (valid counter, 2-pax home group, cancelled, unreserved, altered signature, malformed input).');
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Sign in first to generate live fixtures.');
    } finally {
      setBusy(false);
    }
  };

  const copyText = (label: string, val: string) => {
    void navigator.clipboard.writeText(val);
    setNotice(`Copied ${label} to clipboard. Paste it into the Scanner view to test.`);
  };

  return (
    <div className="stack">
      <div className="row-between no-print">
        <div>
          <h1>Specimens, Fixtures &amp; Physical Test Pack</h1>
          <p className="text-sm">Local-only fixture generator using the real API &amp; ES256 signing pipeline, plus printable A4 and 80 mm test specimens.</p>
        </div>
        {meta?.demoEnabled && user && (
          <button className="btn btn-primary" disabled={busy} onClick={() => void handleGenerate()}>
            <FlaskConical size={16} /> {busy ? 'Generating…' : 'Generate Test Fixtures'}
          </button>
        )}
      </div>

      {!meta?.demoEnabled && (
        <div className="alert alert-amber">Demo fixture generator is disabled outside local demo mode.</div>
      )}
      {error && <div className="alert alert-red" role="alert">{error}</div>}
      {notice && <div className="alert alert-green no-print" role="status">{notice}</div>}

      {fixtures && (
        <div className="stack">
          <div className="card stack no-print">
            <h2>Copyable Token Scenarios (Paste into Scanner)</h2>
            <div className="grid-2">
              <div className="card-subtle stack" style={{ gap: 6 }}>
                <strong>1. Valid Counter Paper Ticket ({fixtures.validCounter.demoRef})</strong>
                <button className="btn btn-sm" onClick={() => copyText('valid counter JWS', fixtures.validCounter.jwsCompact)}>
                  <Copy size={14} /> Copy valid JWS
                </button>
              </div>
              <div className="card-subtle stack" style={{ gap: 6 }}>
                <strong>2. Altered Signature (1 char flipped)</strong>
                <button className="btn btn-sm btn-danger" onClick={() => copyText('altered JWS', fixtures.alteredJws)}>
                  <Copy size={14} /> Copy tampered JWS
                </button>
              </div>
              <div className="card-subtle stack" style={{ gap: 6 }}>
                <strong>3. Cancelled Ticket ({fixtures.cancelled.demoRef})</strong>
                <button className="btn btn-sm btn-amber" onClick={() => copyText('cancelled JWS', fixtures.cancelled.jwsCompact)}>
                  <Copy size={14} /> Copy cancelled JWS
                </button>
              </div>
              <div className="card-subtle stack" style={{ gap: 6 }}>
                <strong>4. Unreserved Journey ({fixtures.unreserved.demoRef})</strong>
                <button className="btn btn-sm" onClick={() => copyText('unreserved JWS', fixtures.unreserved.jwsCompact)}>
                  <Copy size={14} /> Copy unreserved JWS
                </button>
              </div>
              <div className="card-subtle stack" style={{ gap: 6 }}>
                <strong>5. Group Booking Home PDF (2 Pax, distinct entitlements)</strong>
                <div className="row">
                  {fixtures.homeGroup.map((t, i) => (
                    <button key={t.ticketId} className="btn btn-sm" onClick={() => copyText(`group pax ${i + 1} JWS`, t.jwsCompact)}>
                      <Copy size={14} /> Pax {i + 1} ({t.demoRef})
                    </button>
                  ))}
                </div>
              </div>
              <div className="card-subtle stack" style={{ gap: 6 }}>
                <strong>6. Malformed Input (Outside demo format)</strong>
                <button className="btn btn-sm" onClick={() => copyText('malformed input', fixtures.malformedInput)}>
                  <Copy size={14} /> Copy malformed text
                </button>
              </div>
            </div>
          </div>

          <div className="row-between no-print">
            <h2>Printable Specimen Pair (Counter 80 mm &amp; Home A4)</h2>
            <button className="btn" onClick={() => window.print()}><Printer size={15} /> Print Specimen Page</button>
          </div>
          <TicketSpecimen ticket={fixtures.validCounter} profile="THERMAL_80" />
          {fixtures.homeGroup[0] && <TicketSpecimen ticket={fixtures.homeGroup[0]} profile="A4_HOME" />}
        </div>
      )}

      <div className="card stack no-print">
        <h2>Honest Physical Test Protocol Summary</h2>
        <p className="text-sm">
          Full CSV results template and protocol live in <span className="mono">docs/PHYSICAL_TEST_PLAN.md</span> and <span className="mono">docs/PHYSICAL_TEST_RESULTS_TEMPLATE.csv</span>. Unmeasured lab/field cells stay blank — never populate generated-image metrics as physical print performance.
        </p>
        <div className="grid-3 text-sm">
          <div className="card-subtle"><strong>Print specimens:</strong> Clean original, photocopy, edited visible field, legitimate home reprint, faded thermal, crease, light moisture, worn handling, legitimately punched ticket.</div>
          <div className="card-subtle"><strong>Hold-out rule:</strong> For any experimental copy-sensitive patch, hold out entire tickets and at least one printer/device from calibration before reporting scores.</div>
          <div className="card-subtle"><strong>Metrics:</strong> Denominators, first-scan read rate, median &amp; p95 decision time, false alarms on genuine prints, missed copies, incorrect conflicts, inconclusive checks.</div>
        </div>
      </div>
    </div>
  );
}
