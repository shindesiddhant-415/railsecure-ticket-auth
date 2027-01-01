import { useCallback, useEffect, useState } from 'react';
import { CheckCircle2, Clock, RefreshCw, RotateCcw, Scale } from 'lucide-react';
import type { CaseDetailResponse, CaseView, StaffUser } from '../lib/types';
import { api, ApiError } from '../lib/api';
import { formatIst, formatUtc } from '../lib/time';

interface SupervisorViewProps {
  user: StaffUser;
}

export function SupervisorView({ user }: SupervisorViewProps) {
  const [cases, setCases] = useState<CaseView[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [detail, setDetail] = useState<CaseDetailResponse | null>(null);
  const [statusFilter, setStatusFilter] = useState('');
  const [reasonFilter, setReasonFilter] = useState('');
  const [outcome, setOutcome] = useState('CONFIRMED_VALID_PASSENGER');
  const [decisionReason, setDecisionReason] = useState('');
  const [decisionNotes, setDecisionNotes] = useState('');
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const canResolve = user.role === 'SUPERVISOR' || user.role === 'ADMIN';

  const loadList = useCallback(async () => {
    try {
      const list = await api.listCases({
        status: statusFilter || undefined,
        reason: reasonFilter || undefined,
      });
      setCases(list);
      if (list.length > 0 && !selectedId) setSelectedId(list[0].caseId);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to load cases.');
    }
  }, [statusFilter, reasonFilter, selectedId]);

  const loadDetail = useCallback(async (id: string) => {
    try {
      setDetail(await api.getCaseDetail(id));
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to load case timeline.');
    }
  }, []);

  useEffect(() => {
    void loadList();
  }, [loadList]);

  useEffect(() => {
    if (selectedId) void loadDetail(selectedId);
  }, [selectedId, loadDetail]);

  const handleAction = async (kind: 'resolve' | 'reopen' | 'annotate') => {
    if (!detail || !decisionReason.trim()) {
      setError('A short reason is required for every supervisor decision.');
      return;
    }
    setBusy(true);
    setError(null);
    setNotice(null);
    try {
      if (kind === 'resolve') {
        await api.resolveCase(detail.caseInfo.caseId, outcome, decisionReason.trim(), decisionNotes.trim() || undefined);
        setNotice(`Case ${detail.caseInfo.caseNumber} resolved (${outcome}).`);
      } else if (kind === 'reopen') {
        await api.reopenCase(detail.caseInfo.caseId, decisionReason.trim(), decisionNotes.trim() || undefined);
        setNotice(`Case ${detail.caseInfo.caseNumber} reopened.`);
      } else {
        await api.annotateCase(detail.caseInfo.caseId, decisionReason.trim(), decisionNotes.trim() || decisionReason.trim());
        setNotice(`Annotation added to immutable decision history.`);
      }
      setDecisionReason('');
      setDecisionNotes('');
      await loadList();
      await loadDetail(detail.caseInfo.caseId);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Action failed.');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="stack">
      <div className="row-between">
        <div>
          <h1>Supervisor Review Queue</h1>
          <p className="text-sm">Compare device observed times vs server receipt times across reissues and offline sync. Conflicts are evidence to review — never automatic accusations.</p>
        </div>
        <button className="btn" onClick={() => void loadList()}><RefreshCw size={15} /> Refresh</button>
      </div>

      {error && <div className="alert alert-red" role="alert">{error}</div>}
      {notice && <div className="alert alert-green" role="status">{notice}</div>}

      <div className="card row">
        <select aria-label="Filter by status" style={{ width: 'auto' }} value={statusFilter} onChange={(e) => setStatusFilter(e.target.value)}>
          <option value="">All Statuses</option>
          <option value="OPEN">OPEN</option>
          <option value="IN_REVIEW">IN_REVIEW</option>
          <option value="REOPENED">REOPENED</option>
          <option value="RESOLVED">RESOLVED</option>
        </select>
        <select aria-label="Filter by reason" style={{ width: 'auto' }} value={reasonFilter} onChange={(e) => setReasonFilter(e.target.value)}>
          <option value="">All Reasons</option>
          <option value="DUPLICATE_BOARDING_CONFLICT">Duplicate Boarding Conflict</option>
          <option value="PRINT_MISMATCH">Print Mismatch</option>
          <option value="UNREADABLE_TICKET">Unreadable Ticket</option>
          <option value="PHYSICAL_MARK_ANOMALY">Physical Mark Anomaly</option>
          <option value="CANCELLATION_RACE">Cancellation Race</option>
          <option value="REVOKED_OR_STALE_DEVICE">Revoked / Stale Device</option>
          <option value="ALTERED_SIGNATURE">Altered Signature</option>
          <option value="REISSUED_CREDENTIAL_USED">Reissued Credential Used</option>
          <option value="CLOCK_ANOMALY">Clock Anomaly</option>
        </select>
        <span className="text-xs tabular">{cases.length} case(s) shown</span>
      </div>

      <div className="split-wide">
        <div className="card table-wrap" style={{ padding: 0 }}>
          <table>
            <thead>
              <tr>
                <th>Case</th>
                <th>Reason</th>
                <th>Status</th>
                <th>Updated (IST)</th>
              </tr>
            </thead>
            <tbody>
              {cases.map((c) => (
                <tr
                  key={c.caseId}
                  className="clickable"
                  onClick={() => setSelectedId(c.caseId)}
                  style={selectedId === c.caseId ? { background: 'var(--teal-soft)' } : undefined}
                >
                  <td>
                    <div className="mono" style={{ fontWeight: 700 }}>{c.caseNumber}</div>
                    <div className="text-xs">{c.serviceCode || '—'} &bull; {c.entitlementId || '—'}</div>
                  </td>
                  <td>
                    <div className="text-xs" style={{ fontWeight: 700 }}>{c.reason.replaceAll('_', ' ')}</div>
                    <span className={`badge ${c.severity === 'HIGH' ? 'badge-red' : c.severity === 'MEDIUM' ? 'badge-amber' : 'badge-neutral'}`}>{c.severity}</span>
                  </td>
                  <td>
                    <span className={`badge ${c.status === 'RESOLVED' ? 'badge-green' : c.status === 'OPEN' ? 'badge-red' : 'badge-amber'}`}>
                      {c.status}
                    </span>
                  </td>
                  <td className="text-xs tabular">{formatIst(c.updatedAt)}</td>
                </tr>
              ))}
              {cases.length === 0 && (
                <tr><td colSpan={4} className="text-sm">No review cases match these filters.</td></tr>
              )}
            </tbody>
          </table>
        </div>

        <div className="stack">
          {detail ? (
            <>
              <div className="card stack">
                <div className="row-between">
                  <div className="row">
                    <Scale size={18} color="var(--teal)" />
                    <h2>{detail.caseInfo.caseNumber} — {detail.caseInfo.reason.replaceAll('_', ' ')}</h2>
                  </div>
                  <span className={`badge ${detail.caseInfo.status === 'RESOLVED' ? 'badge-green' : 'badge-red'}`}>
                    {detail.caseInfo.status}
                  </span>
                </div>
                <p className="text-sm">{detail.caseInfo.summary}</p>
                <div className="row text-xs mono">
                  <span>Entitlement: {detail.caseInfo.entitlementId || '—'}</span>
                  <span>Leg: {detail.caseInfo.legId || '—'}</span>
                  <span>Ticket: {detail.caseInfo.ticketId || '—'}</span>
                </div>

                {canResolve && (
                  <div className="card-subtle stack" style={{ gap: 8 }}>
                    <h3>Record Decision (Immutable)</h3>
                    <div className="grid-2">
                      <div className="field">
                        <label htmlFor="sup-outcome">Resolution Outcome</label>
                        <select id="sup-outcome" value={outcome} onChange={(e) => setOutcome(e.target.value)}>
                          <option value="CONFIRMED_VALID_PASSENGER">Confirmed valid passenger</option>
                          <option value="STAFF_DOUBLE_SCAN_ERROR">Staff / device error (cleared)</option>
                          <option value="DUPLICATE_COPY_CONFIRMED">Duplicate / copy confirmed</option>
                          <option value="ALTERED_PRINT_ESCALATED">Altered print escalated</option>
                          <option value="UNVERIFIABLE_MANUAL_ASSIST">Unverifiable — manual assist</option>
                        </select>
                      </div>
                      <div className="field">
                        <label htmlFor="sup-reason">Reason (required)</label>
                        <input id="sup-reason" type="text" value={decisionReason} onChange={(e) => setDecisionReason(e.target.value)} placeholder="Short reason for decision" />
                      </div>
                    </div>
                    <div className="field">
                      <label htmlFor="sup-notes">Evidence Notes</label>
                      <textarea id="sup-notes" value={decisionNotes} onChange={(e) => setDecisionNotes(e.target.value)} placeholder="Notes comparing physical mark, device time & passenger statement" />
                    </div>
                    <div className="row">
                      {detail.caseInfo.status !== 'RESOLVED' ? (
                        <button className="btn btn-primary" disabled={busy} onClick={() => void handleAction('resolve')}>
                          <CheckCircle2 size={15} /> Resolve Case
                        </button>
                      ) : (
                        <button className="btn btn-amber" disabled={busy} onClick={() => void handleAction('reopen')}>
                          <RotateCcw size={15} /> Reopen Case
                        </button>
                      )}
                      <button className="btn" disabled={busy} onClick={() => void handleAction('annotate')}>Add Annotation</button>
                    </div>
                  </div>
                )}
              </div>

              {detail.claims.length > 0 && (
                <div className="card stack">
                  <h3>Boarding Claims Timeline (Device vs Server Time)</h3>
                  <div className="table-wrap">
                    <table>
                      <thead>
                        <tr>
                          <th>Ver / Device</th>
                          <th>Status</th>
                          <th>Observed (Device)</th>
                          <th>Received (Server)</th>
                        </tr>
                      </thead>
                      <tbody>
                        {detail.claims.map((cl) => (
                          <tr key={cl.claimId}>
                            <td className="text-xs">
                              <div className="mono">v{cl.credentialVersion} &bull; {cl.deviceId || 'online'}</div>
                              <div>{cl.staffUsername} ({cl.policyMode})</div>
                            </td>
                            <td>
                              <span className={`badge ${cl.status === 'ACCEPTED' ? 'badge-green' : 'badge-red'}`}>{cl.status}</span>
                            </td>
                            <td className="text-xs tabular">{formatUtc(cl.observedAt)}</td>
                            <td className="text-xs tabular">{formatUtc(cl.receivedAt)}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                </div>
              )}

              <div className="card stack">
                <div className="row">
                  <Clock size={16} color="var(--teal)" />
                  <h3>Immutable Decision History ({detail.decisions.length})</h3>
                </div>
                {detail.decisions.map((d) => (
                  <div key={d.decisionId} className="card-subtle" style={{ padding: 10 }}>
                    <div className="row-between">
                      <strong>{d.action} ({d.newStatus})</strong>
                      <span className="text-xs tabular">{formatIst(d.createdAt)}</span>
                    </div>
                    <div className="text-sm">{d.reason}</div>
                    {d.notes && <div className="text-xs">{d.notes}</div>}
                    <div className="text-xs mono">Actor: {d.actorUsername} {d.outcome ? `• Outcome: ${d.outcome}` : ''}</div>
                  </div>
                ))}
              </div>
            </>
          ) : (
            <div className="card text-sm">Select a review case from the queue to inspect timelines and decision history.</div>
          )}
        </div>
      </div>
    </div>
  );
}
