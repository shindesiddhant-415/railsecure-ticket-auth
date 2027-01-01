import { useCallback, useEffect, useState, type FormEvent } from 'react';
import {
  Ban,
  Package,
  Printer,
  RefreshCw,
  RotateCcw,
  Search,
  Ticket,
} from 'lucide-react';
import type { RunDto, StaffUser, StockSheetDto, TicketView } from '../lib/types';
import { api, ApiError } from '../lib/api';
import { formatIstShort } from '../lib/time';
import { TicketSpecimen } from './TicketSpecimen';

interface IssuerViewProps {
  user: StaffUser;
  runs: RunDto[];
}

export function IssuerView({ user, runs }: IssuerViewProps) {
  const [subTab, setSubTab] = useState<'issue' | 'tickets' | 'stock'>('issue');
  const [runId, setRunId] = useState(runs[0]?.runId || 'DR-101-20270101');
  const [channel, setChannel] = useState<'COUNTER_PAPER' | 'HOME_PDF'>('COUNTER_PAPER');
  const [travelClass, setTravelClass] = useState('2S');
  const [coachCode, setCoachCode] = useState('C1');
  const [paxCount, setPaxCount] = useState(1);
  const [paxNames, setPaxNames] = useState('Demo Passenger 1');
  const [extRef, setExtRef] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [printProfile, setPrintProfile] = useState<'A4_HOME' | 'THERMAL_80'>('THERMAL_80');

  const [tickets, setTickets] = useState<TicketView[]>([]);
  const [selected, setSelected] = useState<TicketView | null>(null);
  const [searchQ, setSearchQ] = useState('');
  const [stock, setStock] = useState<StockSheetDto[]>([]);

  const [actionReason, setActionReason] = useState('');

  const canIssue = user.role === 'ISSUER' || user.role === 'ADMIN';

  const loadTickets = useCallback(async (q?: string) => {
    try {
      const list = await api.searchTickets(q);
      setTickets(list);
      if (!selected && list.length > 0) setSelected(list[0]);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to load tickets.');
    }
  }, [selected]);

  const loadStock = useCallback(async () => {
    try {
      setStock(await api.listStock());
    } catch {
      // ignore if forbidden
    }
  }, []);

  useEffect(() => {
    void loadTickets();
    void loadStock();
  }, [loadTickets, loadStock]);

  useEffect(() => {
    if (runs.length > 0 && !runs.some((r) => r.runId === runId)) {
      setRunId(runs[0].runId);
    }
  }, [runs, runId]);

  const selectedRun = runs.find((r) => r.runId === runId);

  const handleIssue = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      const labels = paxNames
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean);
      const idemKey = `UI-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
      const res = await api.issueBooking(
        {
          externalBookingRef: extRef.trim() || undefined,
          runId,
          travelClass,
          coachCode,
          passengerCount: paxCount,
          passengerLabels: labels,
          channel,
        },
        idemKey
      );
      setNotice(
        `Issued ${res.tickets.length} ticket(s) for booking ${res.externalBookingRef} via ${channel}.` +
          (res.replayed ? ' (Idempotent replay — zero duplicate tickets created.)' : '')
      );
      setPrintProfile(channel === 'COUNTER_PAPER' ? 'THERMAL_80' : 'A4_HOME');
      setSelected(res.tickets[0] ?? null);
      setExtRef('');
      await loadTickets();
      await loadStock();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Issuance failed.');
    } finally {
      setBusy(false);
    }
  };

  const handleCancel = async (t: TicketView) => {
    if (!actionReason.trim()) {
      setError('Enter a reason before cancelling a ticket.');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const updated = await api.cancelTicket(t.ticketId, actionReason.trim());
      setSelected(updated);
      setActionReason('');
      setNotice(`Ticket ${t.demoRef} cancelled with reason logged to audit history.`);
      await loadTickets(searchQ);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Cancellation failed.');
    } finally {
      setBusy(false);
    }
  };

  const handleReissue = async (t: TicketView) => {
    if (!actionReason.trim()) {
      setError('Enter a reason before reissuing a ticket.');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const next = await api.reissueTicket(t.ticketId, actionReason.trim(), t.channel);
      setSelected(next);
      setActionReason('');
      setNotice(`Reissued credential v${next.credentialVersion} (${next.demoRef}). Same stable entitlement ${next.entitlementId} & boarding history preserved.`);
      await loadTickets(searchQ);
      await loadStock();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Reissue failed.');
    } finally {
      setBusy(false);
    }
  };

  const handleReprint = async (t: TicketView) => {
    try {
      const updated = await api.reprintTicket(t.ticketId);
      setSelected(updated);
      window.print();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to log reprint.');
    }
  };

  const handleMarkStock = async (serial: string, status: 'DAMAGED' | 'VOIDED') => {
    setBusy(true);
    setError(null);
    try {
      await api.updateStock(serial, status, status === 'DAMAGED' ? 'Jammed/damaged demo sheet' : 'Voided at counter');
      setNotice(`Stock sheet ${serial} marked ${status}.`);
      await loadStock();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Stock update failed.');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="stack">
      <div className="row-between no-print">
        <div>
          <h1>Issuer Desk</h1>
          <p className="text-sm">Issue fictional counter paper &amp; home PDF credentials, manage reprints/reissues, and track controlled stock serials.</p>
        </div>
        <div className="row">
          <button className={`btn ${subTab === 'issue' ? 'btn-primary' : ''}`} onClick={() => setSubTab('issue')}>
            <Ticket size={16} /> Issue Ticket
          </button>
          <button className={`btn ${subTab === 'tickets' ? 'btn-primary' : ''}`} onClick={() => { setSubTab('tickets'); void loadTickets(searchQ); }}>
            <Search size={16} /> Search &amp; Manage ({tickets.length})
          </button>
          <button className={`btn ${subTab === 'stock' ? 'btn-primary' : ''}`} onClick={() => { setSubTab('stock'); void loadStock(); }}>
            <Package size={16} /> Counter Stock
          </button>
        </div>
      </div>

      {error && <div className="alert alert-red no-print" role="alert">{error}</div>}
      {notice && <div className="alert alert-green no-print" role="status">{notice}</div>}

      {subTab === 'issue' && (
        <div className="split-wide">
          <form onSubmit={handleIssue} className="card stack no-print">
            <h2>New Demo Booking</h2>
            {!canIssue && (
              <div className="alert alert-amber text-sm">
                Your role ({user.role}) is read-only for issuing. Sign in as <span className="mono">issuer</span> or <span className="mono">admin</span> to issue tickets.
              </div>
            )}
            <div className="grid-2">
              <div className="field">
                <label htmlFor="iss-run">Service Run</label>
                <select id="iss-run" value={runId} onChange={(e) => setRunId(e.target.value)}>
                  {runs.map((r) => (
                    <option key={r.runId} value={r.runId}>
                      {r.serviceCode} — {r.serviceName} ({r.originCode}→{r.destinationCode}, {r.serviceType})
                    </option>
                  ))}
                </select>
              </div>
              <div className="field">
                <label htmlFor="iss-channel">Channel</label>
                <select
                  id="iss-channel"
                  value={channel}
                  onChange={(e) => {
                    const ch = e.target.value as 'COUNTER_PAPER' | 'HOME_PDF';
                    setChannel(ch);
                    setPrintProfile(ch === 'COUNTER_PAPER' ? 'THERMAL_80' : 'A4_HOME');
                  }}
                >
                  <option value="COUNTER_PAPER">Counter Paper (80 mm + controlled stock serial)</option>
                  <option value="HOME_PDF">Home-Printed PDF (A4 + async outbox PDF)</option>
                </select>
              </div>
            </div>

            <div className="grid-3">
              <div className="field">
                <label htmlFor="iss-class">Class</label>
                <select id="iss-class" value={travelClass} onChange={(e) => setTravelClass(e.target.value)}>
                  <option value="2S">2S</option>
                  <option value="SL">SL</option>
                  <option value="3A">3A</option>
                  <option value="GEN">GEN (Unreserved)</option>
                </select>
              </div>
              <div className="field">
                <label htmlFor="iss-coach">Coach</label>
                <select id="iss-coach" value={coachCode} onChange={(e) => setCoachCode(e.target.value)}>
                  {(selectedRun?.coaches ?? ['C1', 'C2', 'GEN']).map((c) => (
                    <option key={c} value={c}>{c}</option>
                  ))}
                </select>
              </div>
              <div className="field">
                <label htmlFor="iss-pax">Passengers (1–6)</label>
                <input
                  id="iss-pax"
                  type="number"
                  min={1}
                  max={6}
                  value={paxCount}
                  onChange={(e) => setPaxCount(Number(e.target.value))}
                />
              </div>
            </div>

            <div className="field">
              <label htmlFor="iss-names">Passenger Names (comma-separated, fictional)</label>
              <input
                id="iss-names"
                type="text"
                value={paxNames}
                onChange={(e) => setPaxNames(e.target.value)}
                placeholder="Kavya Menon, Dev Patel"
              />
            </div>

            <div className="field">
              <label htmlFor="iss-ref">External Booking Ref (optional — auto-generated if blank)</label>
              <input
                id="iss-ref"
                type="text"
                value={extRef}
                onChange={(e) => setExtRef(e.target.value)}
                placeholder="e.g. DRB-DEMO123"
              />
            </div>

            <button type="submit" className="btn btn-primary btn-lg" disabled={busy || !canIssue}>
              <Printer size={18} /> {busy ? 'Signing & Committing…' : 'Issue Signed Demo Ticket'}
            </button>

            <p className="text-xs">
              Each passenger receives a separate opaque entitlement ID and ES256-signed credential. Home PDFs are rendered asynchronously by the transactional outbox worker.
            </p>
          </form>

          <div className="stack">
            <div className="row-between no-print">
              <h3>Preview &amp; Print Profile</h3>
              <select
                aria-label="Print layout profile"
                style={{ width: 'auto' }}
                value={printProfile}
                onChange={(e) => setPrintProfile(e.target.value as 'A4_HOME' | 'THERMAL_80')}
              >
                <option value="THERMAL_80">80 mm Counter Thermal</option>
                <option value="A4_HOME">A4 Home Print</option>
              </select>
            </div>
            {selected ? (
              <TicketSpecimen
                ticket={selected}
                profile={printProfile}
                onReprint={() => void handleReprint(selected)}
              />
            ) : (
              <div className="card text-sm">Issue a ticket to preview the A4 / 80 mm specimen.</div>
            )}
          </div>
        </div>
      )}

      {subTab === 'tickets' && (
        <div className="split-wide">
          <div className="card stack no-print">
            <div className="row">
              <input
                type="text"
                aria-label="Search tickets"
                value={searchQ}
                onChange={(e) => setSearchQ(e.target.value)}
                placeholder="Search by demo ref, ticket ID, entitlement, passenger…"
              />
              <button className="btn" onClick={() => void loadTickets(searchQ)}>
                <Search size={16} /> Search
              </button>
              <button className="btn" onClick={() => void loadTickets(searchQ)} title="Refresh">
                <RefreshCw size={16} />
              </button>
            </div>

            <div className="table-wrap">
              <table>
                <thead>
                  <tr>
                    <th>Ref / Ver</th>
                    <th>Passenger / Route</th>
                    <th>Channel</th>
                    <th>Status</th>
                    <th>PDF</th>
                  </tr>
                </thead>
                <tbody>
                  {tickets.map((t) => (
                    <tr
                      key={t.ticketId}
                      className="clickable"
                      onClick={() => {
                        setSelected(t);
                        setPrintProfile(t.channel === 'COUNTER_PAPER' ? 'THERMAL_80' : 'A4_HOME');
                      }}
                      style={selected?.ticketId === t.ticketId ? { background: 'var(--teal-soft)' } : undefined}
                    >
                      <td>
                        <div className="mono" style={{ fontWeight: 700 }}>{t.demoRef}</div>
                        <div className="text-xs">v{t.credentialVersion} {t.isCurrent ? '(current)' : '(old)'}</div>
                      </td>
                      <td>
                        <div style={{ fontWeight: 600 }}>{t.passengerLabel}</div>
                        <div className="text-xs">{t.originCode}→{t.destinationCode} &bull; {t.coachCode}/{t.seatLabel}</div>
                      </td>
                      <td className="text-xs">{t.channel === 'COUNTER_PAPER' ? 'Counter' : 'Home PDF'}</td>
                      <td>
                        <span className={`badge ${t.status === 'ISSUED' ? 'badge-green' : t.status === 'CANCELLED' ? 'badge-red' : 'badge-amber'}`}>
                          {t.status}
                        </span>
                      </td>
                      <td className="text-xs">{t.pdfStatus}</td>
                    </tr>
                  ))}
                  {tickets.length === 0 && (
                    <tr><td colSpan={5} className="text-sm">No demo tickets match this filter.</td></tr>
                  )}
                </tbody>
              </table>
            </div>
          </div>

          {selected && (
            <div className="stack">
              <div className="card stack no-print">
                <div className="row-between">
                  <h3>Manage {selected.demoRef} (v{selected.credentialVersion})</h3>
                  <span className="text-xs tabular">Issued {formatIstShort(selected.issuedAt)}</span>
                </div>
                <div className="field">
                  <label htmlFor="ticket-reason">Reason (required for Cancel / Reissue)</label>
                  <input
                    id="ticket-reason"
                    type="text"
                    value={actionReason}
                    onChange={(e) => setActionReason(e.target.value)}
                    placeholder="e.g. Damaged printout / passenger request"
                  />
                </div>
                <div className="row">
                  <button
                    className="btn btn-amber"
                    disabled={busy || !selected.isCurrent || selected.status === 'CANCELLED' || !canIssue}
                    onClick={() => void handleReissue(selected)}
                  >
                    <RotateCcw size={15} /> Reissue (preserve entitlement)
                  </button>
                  <button
                    className="btn btn-danger"
                    disabled={busy || selected.status !== 'ISSUED' || !canIssue}
                    onClick={() => void handleCancel(selected)}
                  >
                    <Ban size={15} /> Cancel ticket
                  </button>
                  {selected.channel === 'HOME_PDF' && selected.pdfStatus === 'PRINT_FAILED' && (
                    <button className="btn" onClick={() => void api.replayPdf(selected.ticketId)}>
                      Replay PDF Job
                    </button>
                  )}
                </div>
              </div>
              <TicketSpecimen
                ticket={selected}
                profile={printProfile}
                onReprint={() => void handleReprint(selected)}
              />
            </div>
          )}
        </div>
      )}

      {subTab === 'stock' && (
        <div className="card stack no-print">
          <div className="row-between">
            <div>
              <h2>Controlled Counter Stock Serials</h2>
              <p className="text-xs">Each stock sheet is bound once to a counter-issued credential. Mark jammed sheets DAMAGED or VOIDED to maintain accountability.</p>
            </div>
            <button className="btn" onClick={() => void loadStock()}><RefreshCw size={15} /> Refresh</button>
          </div>
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Stock Serial</th>
                  <th>Batch</th>
                  <th>Status</th>
                  <th>Ticket ID</th>
                  <th>Reason</th>
                  <th>Actions</th>
                </tr>
              </thead>
              <tbody>
                {stock.slice(0, 40).map((s) => (
                  <tr key={s.stockSerial}>
                    <td className="mono" style={{ fontWeight: 700 }}>{s.stockSerial}</td>
                    <td className="text-xs mono">{s.batchCode}</td>
                    <td>
                      <span className={`badge ${s.status === 'AVAILABLE' ? 'badge-green' : s.status === 'ISSUED' ? 'badge-teal' : 'badge-red'}`}>
                        {s.status}
                      </span>
                    </td>
                    <td className="mono text-xs">{s.ticketId || '—'}</td>
                    <td className="text-xs">{s.reason || '—'}</td>
                    <td>
                      {s.status === 'AVAILABLE' && canIssue ? (
                        <div className="row" style={{ gap: 4 }}>
                          <button className="btn btn-sm" onClick={() => void handleMarkStock(s.stockSerial, 'DAMAGED')}>Mark Damaged</button>
                          <button className="btn btn-sm btn-danger" onClick={() => void handleMarkStock(s.stockSerial, 'VOIDED')}>Void</button>
                        </div>
                      ) : <span className="text-xs">—</span>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}
    </div>
  );
}
