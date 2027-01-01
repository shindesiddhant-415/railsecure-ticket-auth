import { useCallback, useEffect, useState } from 'react';
import { KeyRound, RefreshCw, Shield, Smartphone, Users } from 'lucide-react';
import type {
  AuditEntry,
  CoachAssignmentView,
  EnrolledDevice,
  RunDto,
  SigningKeyMeta,
  StaffUser,
} from '../lib/types';
import { api, ApiError } from '../lib/api';
import { formatIst } from '../lib/time';

interface AdminViewProps {
  user: StaffUser;
  runs: RunDto[];
}

export function AdminView({ user, runs }: AdminViewProps) {
  const [tab, setTab] = useState<'assignments' | 'devices' | 'keys' | 'staff' | 'audit'>('assignments');
  const [staff, setStaff] = useState<StaffUser[]>([]);
  const [devices, setDevices] = useState<EnrolledDevice[]>([]);
  const [keys, setKeys] = useState<SigningKeyMeta[]>([]);
  const [assignments, setAssignments] = useState<CoachAssignmentView[]>([]);
  const [audit, setAudit] = useState<AuditEntry[]>([]);
  const [outbox, setOutbox] = useState<Array<Record<string, unknown>>>([]);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const [assignRun, setAssignRun] = useState(runs[0]?.runId || 'DR-101-20270101');
  const [assignCoach, setAssignCoach] = useState('C1');
  const [assignDevice, setAssignDevice] = useState('DEV-CHECKER-01');
  const [assignStaffId, setAssignStaffId] = useState('');
  const [assignException, setAssignException] = useState(false);
  const [assignReason, setAssignReason] = useState('Shift handover / rotation');

  const isAdmin = user.role === 'ADMIN';

  const loadAll = useCallback(async () => {
    try {
      const [s, d, k, a, au] = await Promise.all([
        api.listStaff(),
        api.listDevices(),
        api.listKeys(),
        api.listAssignments(),
        api.listAudit(80),
      ]);
      setStaff(s);
      setDevices(d);
      setKeys(k);
      setAssignments(a);
      setAudit(au);
      if (!assignStaffId && s.length > 0) {
        const ch = s.find((u) => u.role === 'CHECKER') ?? s[0];
        setAssignStaffId(ch.staffId);
      }
      if (isAdmin) {
        api.outboxJobs().then(setOutbox).catch(() => {});
      }
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Unable to load admin records.');
    }
  }, [assignStaffId, isAdmin]);

  useEffect(() => {
    void loadAll();
  }, [loadAll]);

  const handleAssignCoach = async () => {
    setError(null);
    setNotice(null);
    try {
      await api.assignCoach({
        runId: assignRun,
        coachCode: assignCoach,
        segmentFrom: 'KVR',
        segmentTo: 'GDP',
        deviceId: assignDevice,
        staffId: assignStaffId,
        policyMode: 'ASSIGNED_MODE',
        supervisorException: assignException,
        reason: assignReason,
      });
      setNotice(assignException ? 'Audited supervisor exception recorded.' : 'Coach primary assignment rotated & signed.');
      await loadAll();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Assignment failed.');
    }
  };

  const handleRevokeDevice = async (deviceId: string) => {
    setError(null);
    try {
      await api.revokeDevice(deviceId, 'Revoked via Admin console');
      setNotice(`Device ${deviceId} revoked. Active coach assignments deactivated.`);
      await loadAll();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Revocation failed.');
    }
  };

  const handleRotateKey = async () => {
    setError(null);
    try {
      const next = await api.rotateKey('Manual ES256 rotation via Admin console');
      setNotice(`Rotated active signing key to ${next.kid}. Previous key remains VERIFY_ONLY for graceful overlap.`);
      await loadAll();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Key rotation failed.');
    }
  };

  return (
    <div className="stack">
      <div className="row-between">
        <div>
          <h1>Administration &amp; Trust</h1>
          <p className="text-sm">Signed coach assignments, enrolled devices, ES256 public key metadata (never private keys), outbox health, and append-only audit logs.</p>
        </div>
        <button className="btn" onClick={() => void loadAll()}><RefreshCw size={15} /> Refresh</button>
      </div>

      {error && <div className="alert alert-red" role="alert">{error}</div>}
      {notice && <div className="alert alert-green" role="status">{notice}</div>}

      <div className="row">
        <button className={`btn ${tab === 'assignments' ? 'btn-primary' : ''}`} onClick={() => setTab('assignments')}>Coach Assignments</button>
        <button className={`btn ${tab === 'devices' ? 'btn-primary' : ''}`} onClick={() => setTab('devices')}><Smartphone size={15} /> Devices ({devices.length})</button>
        <button className={`btn ${tab === 'keys' ? 'btn-primary' : ''}`} onClick={() => setTab('keys')}><KeyRound size={15} /> Signing Keys</button>
        <button className={`btn ${tab === 'staff' ? 'btn-primary' : ''}`} onClick={() => setTab('staff')}><Users size={15} /> Staff</button>
        <button className={`btn ${tab === 'audit' ? 'btn-primary' : ''}`} onClick={() => setTab('audit')}><Shield size={15} /> Audit Log ({audit.length})</button>
      </div>

      {tab === 'assignments' && (
        <div className="stack">
          <div className="card stack">
            <h3>Assign / Hand Over Coach Primary Device</h3>
            <div className="grid-4">
              <div className="field">
                <label>Run</label>
                <select value={assignRun} onChange={(e) => setAssignRun(e.target.value)}>
                  {runs.map((r) => <option key={r.runId} value={r.runId}>{r.serviceCode} ({r.runId})</option>)}
                </select>
              </div>
              <div className="field">
                <label>Coach</label>
                <select value={assignCoach} onChange={(e) => setAssignCoach(e.target.value)}>
                  <option value="C1">C1</option><option value="C2">C2</option><option value="C3">C3</option>
                </select>
              </div>
              <div className="field">
                <label>Device</label>
                <select value={assignDevice} onChange={(e) => setAssignDevice(e.target.value)}>
                  {devices.map((d) => <option key={d.deviceId} value={d.deviceId}>{d.deviceId} ({d.status})</option>)}
                </select>
              </div>
              <div className="field">
                <label>Staff Member</label>
                <select value={assignStaffId} onChange={(e) => setAssignStaffId(e.target.value)}>
                  {staff.map((s) => <option key={s.staffId} value={s.staffId}>{s.username} ({s.role})</option>)}
                </select>
              </div>
            </div>
            <div className="row">
              <input style={{ flex: 1 }} type="text" value={assignReason} onChange={(e) => setAssignReason(e.target.value)} placeholder="Handover / exception reason" />
              <label className="row text-sm" style={{ cursor: 'pointer' }}>
                <input type="checkbox" checked={assignException} onChange={(e) => setAssignException(e.target.checked)} />
                Supervisor exception (keeps existing primary)
              </label>
              <button className="btn btn-primary" onClick={() => void handleAssignCoach()}>Sign &amp; Assign</button>
            </div>
          </div>

          <div className="card table-wrap" style={{ padding: 0 }}>
            <table>
              <thead>
                <tr><th>Run / Coach</th><th>Device</th><th>Staff</th><th>Ver</th><th>Status</th><th>Reason</th></tr>
              </thead>
              <tbody>
                {assignments.map((a) => (
                  <tr key={a.assignmentId}>
                    <td className="mono text-xs">{a.runId} • {a.coachCode}</td>
                    <td className="mono text-xs">{a.deviceId}</td>
                    <td className="text-xs">{a.staffUsername}</td>
                    <td className="tabular text-xs">v{a.assignmentVersion}</td>
                    <td><span className={`badge ${a.status === 'ACTIVE' ? 'badge-green' : a.status === 'SUPERVISOR_EXCEPTION' ? 'badge-amber' : 'badge-neutral'}`}>{a.status}</span></td>
                    <td className="text-xs">{a.reason}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {tab === 'devices' && (
        <div className="card table-wrap" style={{ padding: 0 }}>
          <table>
            <thead><tr><th>Device ID</th><th>Label</th><th>Owner</th><th>Status</th><th>Last Seen</th><th>Action</th></tr></thead>
            <tbody>
              {devices.map((d) => (
                <tr key={d.deviceId}>
                  <td className="mono" style={{ fontWeight: 700 }}>{d.deviceId}</td>
                  <td className="text-sm">{d.label}</td>
                  <td className="mono text-xs">{d.staffUsername}</td>
                  <td><span className={`badge ${d.status === 'ACTIVE' ? 'badge-green' : 'badge-red'}`}>{d.status}</span></td>
                  <td className="text-xs tabular">{formatIst(d.lastSeenAt)}</td>
                  <td>
                    {isAdmin && d.status === 'ACTIVE' ? (
                      <button className="btn btn-sm btn-danger" onClick={() => void handleRevokeDevice(d.deviceId)}>Revoke</button>
                    ) : <span className="text-xs">{d.revokedReason || '—'}</span>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {tab === 'keys' && (
        <div className="stack">
          <div className="card row-between">
            <div>
              <h3>ES256 Signing Keys (Public Metadata Only)</h3>
              <p className="text-xs">Private keys are persisted outside the database and are NEVER exposed by any API or UI.</p>
            </div>
            {isAdmin && <button className="btn btn-primary" onClick={() => void handleRotateKey()}>Rotate Active Key</button>}
          </div>
          <div className="card table-wrap" style={{ padding: 0 }}>
            <table>
              <thead><tr><th>Key ID (kid)</th><th>Alg</th><th>Status</th><th>Valid From</th><th>Notes</th></tr></thead>
              <tbody>
                {keys.map((k) => (
                  <tr key={k.kid}>
                    <td className="mono" style={{ fontWeight: 700 }}>{k.kid}</td>
                    <td className="mono text-xs">{k.algorithm}</td>
                    <td><span className={`badge ${k.status === 'ACTIVE' ? 'badge-green' : k.status === 'VERIFY_ONLY' ? 'badge-amber' : 'badge-red'}`}>{k.status}</span></td>
                    <td className="text-xs tabular">{formatIst(k.validFrom)}</td>
                    <td className="text-xs">{k.notes}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {isAdmin && outbox.length > 0 && (
            <div className="card">
              <h3 style={{ marginBottom: 8 }}>Recent Outbox Jobs (Home PDF Worker)</h3>
              <div className="table-wrap">
                <table>
                  <thead><tr><th>Ticket ID</th><th>Status</th><th>Attempts</th><th>Last Error</th></tr></thead>
                  <tbody>
                    {outbox.slice(0, 15).map((j, i) => (
                      <tr key={i}>
                        <td className="mono text-xs">{String(j.aggregate_id || '')}</td>
                        <td className="text-xs">{String(j.status || '')}</td>
                        <td className="tabular text-xs">{String(j.attempts || 0)}/{String(j.max_attempts || 5)}</td>
                        <td className="text-xs">{String(j.last_error || '—')}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}
        </div>
      )}

      {tab === 'staff' && (
        <div className="card table-wrap" style={{ padding: 0 }}>
          <table>
            <thead><tr><th>Username</th><th>Display Name</th><th>Email</th><th>Role</th><th>Active</th></tr></thead>
            <tbody>
              {staff.map((s) => (
                <tr key={s.staffId}>
                  <td className="mono" style={{ fontWeight: 700 }}>{s.username}</td>
                  <td>{s.displayName}</td>
                  <td className="text-xs">{s.email}</td>
                  <td><span className="badge badge-teal">{s.role}</span></td>
                  <td><span className={`badge ${s.active ? 'badge-green' : 'badge-red'}`}>{s.active ? 'ACTIVE' : 'DISABLED'}</span></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {tab === 'audit' && (
        <div className="card table-wrap" style={{ padding: 0 }}>
          <table>
            <thead><tr><th>ID</th><th>Time (IST)</th><th>Actor</th><th>Action</th><th>Resource</th><th>Reason / Corr ID</th></tr></thead>
            <tbody>
              {audit.map((entry) => (
                <tr key={entry.auditId}>
                  <td className="mono text-xs">{entry.auditId}</td>
                  <td className="text-xs tabular">{formatIst(entry.createdAt)}</td>
                  <td className="text-xs"><strong>{entry.actorUsername}</strong> ({entry.actorRole})</td>
                  <td className="mono text-xs">{entry.action}</td>
                  <td className="mono text-xs">{entry.resourceType}:{entry.resourceId?.slice(0, 10) || ''}</td>
                  <td className="text-xs">{entry.reason} <span className="mono" style={{ color: 'var(--ink-muted)' }}>[{entry.correlationId.slice(0, 8)}]</span></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
