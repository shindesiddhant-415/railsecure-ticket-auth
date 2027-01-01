import { useCallback, useEffect, useRef, useState } from 'react';
import {
  AlertTriangle,
  Camera,
  CameraOff,
  CheckCircle2,
  ClipboardCheck,
  Flashlight,
  Keyboard,
  RefreshCw,
  ShieldAlert,
  Upload,
  Wifi,
  WifiOff,
} from 'lucide-react';
import type { QueuedScanEvent, RunDto, ScanResult, StaffUser, VerificationBundle } from '../lib/types';
import { api, ApiError } from '../lib/api';
import { evaluateOfflineScan } from '../lib/jwsVerifier';
import { enqueueScanEvent, listEventsForOwner, loadBundle, saveBundle } from '../lib/offlineDb';
import { decodeQrFromFile, decodeQrFromImageData } from '../lib/qrTools';
import { syncPendingQueue } from '../lib/syncEngine';
import { formatIstShort, getOrCreateDeviceId } from '../lib/time';
import { RouteLine } from './RouteLine';

interface CheckerViewProps {
  user: StaffUser;
  runs: RunDto[];
}

export function CheckerView({ user, runs }: CheckerViewProps) {
  const deviceId = getOrCreateDeviceId(user.username);
  const [runId, setRunId] = useState(runs[0]?.runId || 'DR-101-20270101');
  const [policyMode, setPolicyMode] = useState<'ASSIGNED_MODE' | 'UNRESTRICTED_BASELINE'>('ASSIGNED_MODE');
  const [bundle, setBundle] = useState<(VerificationBundle & { savedAt: string }) | null>(null);
  const [selectedLegId, setSelectedLegId] = useState<string>('');
  const [action, setAction] = useState<'INSPECT' | 'BOARD'>('INSPECT');
  const [simulatedOffline, setSimulatedOffline] = useState(false);
  const [browserOnline, setBrowserOnline] = useState(navigator.onLine);

  const [cameraActive, setCameraActive] = useState(false);
  const [cameraError, setCameraError] = useState<string | null>(null);
  const [torchOn, setTorchOn] = useState(false);
  const [torchSupported, setTorchSupported] = useState(false);

  const [handheldInput, setHandheldInput] = useState('');
  const [manualRef, setManualRef] = useState('');
  const [notes, setNotes] = useState('');
  const [lastResult, setLastResult] = useState<ScanResult | null>(null);
  const [queue, setQueue] = useState<QueuedScanEvent[]>([]);
  const [syncMessage, setSyncMessage] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [pendingBoardToken, setPendingBoardToken] = useState<{ jws?: string; ref?: string; method: 'CAMERA' | 'IMAGE_IMPORT' | 'HANDHELD' | 'MANUAL_REF' | 'FIXTURE' } | null>(null);
  const lastScanRef = useRef<{ payload: string; at: number }>({ payload: '', at: 0 });

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const scanTimerRef = useRef<number | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const isOnline = browserOnline && !simulatedOffline;
  const selectedRun = runs.find((r) => r.runId === runId);
  const pendingCount = queue.filter((e) => e.status === 'PENDING').length;

  const refreshLocalQueue = useCallback(async () => {
    const rows = await listEventsForOwner(user.staffId, deviceId);
    setQueue(rows);
  }, [user.staffId, deviceId]);

  useEffect(() => {
    void refreshLocalQueue();
    loadBundle(user.staffId, deviceId).then((b) => {
      if (b) {
        setBundle(b);
        setPolicyMode(b.shift.policyMode);
        if (b.runLegIds.length > 0) setSelectedLegId(b.runLegIds[0]);
      }
    });
  }, [user.staffId, deviceId, refreshLocalQueue]);

  useEffect(() => {
    if (!selectedLegId && selectedRun?.legs.length) {
      setSelectedLegId(selectedRun.legs[0].legId);
    }
  }, [selectedRun, selectedLegId]);

  // Listen to browser online/offline & service worker sync trigger
  useEffect(() => {
    const onOnline = () => { setBrowserOnline(true); if (!simulatedOffline) void handleSyncNow(); };
    const onOffline = () => setBrowserOnline(false);
    const onMsg = (ev: MessageEvent) => {
      if (ev.data?.type === 'TRIGGER_SYNC' && !simulatedOffline) void handleSyncNow();
    };
    window.addEventListener('online', onOnline);
    window.addEventListener('offline', onOffline);
    navigator.serviceWorker?.addEventListener('message', onMsg);
    return () => {
      window.removeEventListener('online', onOnline);
      window.removeEventListener('offline', onOffline);
      navigator.serviceWorker?.removeEventListener('message', onMsg);
    };
  });

  // Always stop camera when unmounting or leaving view
  const stopCamera = useCallback(() => {
    if (scanTimerRef.current) {
      window.clearInterval(scanTimerRef.current);
      scanTimerRef.current = null;
    }
    if (streamRef.current) {
      streamRef.current.getTracks().forEach((t) => t.stop());
      streamRef.current = null;
    }
    if (videoRef.current) videoRef.current.srcObject = null;
    setCameraActive(false);
    setTorchOn(false);
    setTorchSupported(false);
  }, []);

  useEffect(() => stopCamera, [stopCamera]);

  const handlePrepareShift = async () => {
    setBusy(true);
    setSyncMessage(null);
    setCameraError(null);
    try {
      await api.enrollDevice(deviceId, `${user.displayName} (${deviceId})`, 'PWA');
      const nextBundle = await api.prepareBundle(deviceId, runId, policyMode);
      await saveBundle(user.staffId, deviceId, nextBundle);
      const loaded = await loadBundle(user.staffId, deviceId);
      setBundle(loaded ?? null);
      if (nextBundle.runLegIds.length > 0) setSelectedLegId(nextBundle.runLegIds[0]);
      setSyncMessage(`Bundle ${nextBundle.bundleVersion} cached locally. Device is Ready offline.`);
    } catch (err) {
      setSyncMessage(err instanceof ApiError ? err.message : 'Failed to prepare offline bundle.');
    } finally {
      setBusy(false);
    }
  };

  const executeScan = async (
    targetAction: 'INSPECT' | 'BOARD' | 'PRINT_MISMATCH' | 'CANNOT_READ',
    inputMethod: 'CAMERA' | 'IMAGE_IMPORT' | 'HANDHELD' | 'MANUAL_REF' | 'FIXTURE',
    opts: { jwsCompact?: string; demoRef?: string; physicalMarkStatus?: string }
  ) => {
    // Prevent accidental rapid duplicate scans within 1.5s
    const key = `${targetAction}:${opts.jwsCompact || opts.demoRef || 'none'}`;
    if (targetAction !== 'PRINT_MISMATCH' && key === lastScanRef.current.payload && Date.now() - lastScanRef.current.at < 1500) {
      return;
    }
    lastScanRef.current = { payload: key, at: Date.now() };

    const eventId = `EVT-${deviceId.slice(0, 8)}-${Date.now()}-${Math.random().toString(36).slice(2, 6).toUpperCase()}`;
    const observedAt = new Date().toISOString();
    setBusy(true);

    try {
      if (isOnline) {
        const res = await api.verifyOnline({
          eventId,
          jwsCompact: opts.jwsCompact,
          demoRef: opts.demoRef,
          action: targetAction,
          inputMethod,
          legId: selectedLegId || undefined,
          deviceId,
          shiftId: bundle?.shift.shiftId,
          bundleVersion: bundle?.bundleVersion,
          policyMode,
          physicalMarkStatus: opts.physicalMarkStatus,
          observedAt,
          notes: notes.trim() || undefined,
          sourceMode: 'ONLINE',
        });
        setLastResult(res);
        setPendingBoardToken(null);
      } else {
        if (!bundle) {
          setSyncMessage('No offline verification bundle cached. Go online and click "Prepare shift bundle" first.');
          return;
        }
        if (!opts.jwsCompact && targetAction !== 'CANNOT_READ') {
          setSyncMessage('Offline mode requires a scanned ES256 JWS QR code (short demo refs are online-only).');
          return;
        }
        const evalOut = await evaluateOfflineScan({
          eventId,
          jwsCompact: opts.jwsCompact || '',
          action: targetAction,
          legId: selectedLegId || undefined,
          bundle,
          deviceId,
          localEvents: queue,
        });

        // Durably persist to IndexedDB BEFORE displaying success!
        await enqueueScanEvent({
          eventId,
          staffId: user.staffId,
          deviceId,
          shiftId: bundle.shift.shiftId,
          bundleVersion: bundle.bundleVersion,
          policyMode: bundle.shift.policyMode,
          action: targetAction,
          inputMethod,
          jwsCompact: opts.jwsCompact,
          legId: evalOut.result.legId,
          physicalMarkStatus: opts.physicalMarkStatus,
          observedAt,
          notes: notes.trim() || undefined,
          status: 'PENDING',
          attempts: 0,
          serverResult: evalOut.result,
        });
        await refreshLocalQueue();
        setLastResult(evalOut.result);
        setPendingBoardToken(null);
      }
    } catch (err) {
      // Network loss mid-request → fall back safely to offline queue if JWS present!
      if (!opts.jwsCompact) {
        setSyncMessage(err instanceof ApiError ? err.message : 'Verification request failed.');
      } else if (bundle) {
        const evalOut = await evaluateOfflineScan({
          eventId,
          jwsCompact: opts.jwsCompact,
          action: targetAction,
          legId: selectedLegId || undefined,
          bundle,
          deviceId,
          localEvents: queue,
        });
        await enqueueScanEvent({
          eventId,
          staffId: user.staffId,
          deviceId,
          shiftId: bundle.shift.shiftId,
          bundleVersion: bundle.bundleVersion,
          policyMode: bundle.shift.policyMode,
          action: targetAction,
          inputMethod,
          jwsCompact: opts.jwsCompact,
          legId: evalOut.result.legId,
          observedAt,
          notes: notes.trim() || undefined,
          status: 'PENDING',
          attempts: 0,
          serverResult: evalOut.result,
        });
        await refreshLocalQueue();
        setLastResult(evalOut.result);
        setSyncMessage('Network interrupted — event saved durably to offline queue.');
      } else {
        setSyncMessage(err instanceof Error ? err.message : 'Network error.');
      }
    } finally {
      setBusy(false);
    }
  };

  const handleDecodedPayload = (
    payload: string,
    method: 'CAMERA' | 'IMAGE_IMPORT' | 'HANDHELD' | 'FIXTURE'
  ) => {
    const trimmed = payload.trim();
    if (!trimmed) return;
    if (action === 'BOARD') {
      // Confirm action before committing a boarding claim (per policy!)
      setPendingBoardToken({ jws: trimmed, method });
      return;
    }
    void executeScan('INSPECT', method, { jwsCompact: trimmed });
  };

  const startCamera = async () => {
    setCameraError(null);
    if (!navigator.mediaDevices?.getUserMedia) {
      setCameraError('Camera API unavailable in this browser context (HTTPS or localhost required). Use Image Import or Handheld Scanner below.');
      return;
    }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: { ideal: 'environment' } },
        audio: false,
      });
      streamRef.current = stream;
      if (videoRef.current) {
        videoRef.current.srcObject = stream;
        await videoRef.current.play();
      }
      const track = stream.getVideoTracks()[0];
      const caps = track?.getCapabilities?.() as { torch?: boolean } | undefined;
      setTorchSupported(Boolean(caps?.torch));
      setCameraActive(true);

      const canvas = document.createElement('canvas');
      const ctx = canvas.getContext('2d', { willReadFrequently: true });
      scanTimerRef.current = window.setInterval(() => {
        const video = videoRef.current;
        if (!video || video.readyState < 2 || !ctx) return;
        canvas.width = video.videoWidth;
        canvas.height = video.videoHeight;
        ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
        const decoded = decodeQrFromImageData(ctx.getImageData(0, 0, canvas.width, canvas.height));
        if (decoded) {
          stopCamera();
          handleDecodedPayload(decoded, 'CAMERA');
        }
      }, 280);
    } catch (err) {
      setCameraError(
        err instanceof DOMException && err.name === 'NotAllowedError'
          ? 'Camera permission denied. Allow camera access in browser settings or use Image Import below.'
          : 'Could not open rear camera. Use Image Import or Handheld Scanner instead.'
      );
      stopCamera();
    }
  };

  const toggleTorch = async () => {
    const track = streamRef.current?.getVideoTracks()[0];
    if (!track) return;
    try {
      await track.applyConstraints({ advanced: [{ torch: !torchOn } as MediaTrackConstraintSet] });
      setTorchOn((prev) => !prev);
    } catch {
      setTorchSupported(false);
    }
  };

  const handleImageImport = async (file?: File) => {
    if (!file) return;
    setCameraError(null);
    try {
      const decoded = await decodeQrFromFile(file);
      if (!decoded) {
        setCameraError('No readable QR code found in that image. Try higher contrast or use "Cannot read" escalation.');
        return;
      }
      handleDecodedPayload(decoded, 'IMAGE_IMPORT');
    } catch {
      setCameraError('Unable to read image file.');
    }
  };

  const handleSyncNow = async () => {
    setBusy(true);
    const summary = await syncPendingQueue(user.staffId, deviceId);
    await refreshLocalQueue();
    setBusy(false);
    if (summary.error) {
      setSyncMessage(`Sync notice: ${summary.error}`);
    } else if (summary.attempted === 0) {
      setSyncMessage('All local events are already synced.');
    } else {
      setSyncMessage(`Synced ${summary.synced}, conflicts flagged ${summary.conflicts}, rejected ${summary.rejected} (of ${summary.attempted}).`);
    }
  };

  const resClaims = lastResult?.ticket
    ? {
        origin: lastResult.ticket.originCode,
        dest: lastResult.ticket.destinationCode,
        pax: lastResult.ticket.passengerLabel,
        svc: lastResult.ticket.serviceCode,
        cls: lastResult.ticket.travelClass,
        coach: lastResult.ticket.coachCode,
        seat: lastResult.ticket.seatLabel,
        vref: lastResult.ticket.visualRef,
        cver: lastResult.ticket.credentialVersion,
        validUntil: lastResult.ticket.validUntil,
        channel: lastResult.ticket.channel,
        stock: lastResult.ticket.stockSerial,
      }
    : lastResult?.verifiedClaims
    ? {
        origin: String(lastResult.verifiedClaims.org || ''),
        dest: String(lastResult.verifiedClaims.dst || ''),
        pax: String(lastResult.verifiedClaims.pax || ''),
        svc: String(lastResult.verifiedClaims.svc || ''),
        cls: String(lastResult.verifiedClaims.cls || ''),
        coach: String(lastResult.verifiedClaims.cch || ''),
        seat: String(lastResult.verifiedClaims.seat || ''),
        vref: String(lastResult.verifiedClaims.vref || ''),
        cver: Number(lastResult.verifiedClaims.cver || 1),
        validUntil: lastResult.verifiedClaims.exp ? new Date(Number(lastResult.verifiedClaims.exp) * 1000).toISOString() : '',
        channel: String(lastResult.verifiedClaims.ch || ''),
        stock: lastResult.verifiedClaims.stk ? String(lastResult.verifiedClaims.stk) : undefined,
      }
    : null;

  const isResultGood =
    lastResult &&
    ['VALID_CONFIRMED', 'VALID_REPEAT_INSPECTION', 'VALID_BOARDED_CONFIRMED', 'INSPECT_BOARDED_OK', 'VALID_OFFLINE_INSPECT', 'PROVISIONAL_OFFLINE_RECORDED'].includes(
      lastResult.resultCode
    );
  const isResultAlert =
    lastResult &&
    ['ALREADY_BOARDED_CONFLICT', 'TICKET_CANCELLED', 'ALTERED_SIGNATURE', 'UNKNOWN_KEY', 'DEVICE_REVOKED', 'LOCAL_REPEAT_CONFLICT'].includes(
      lastResult.resultCode
    );

  return (
    <div className="stack">
      {/* Compact Shift & Connectivity Status Bar */}
      <div className="card row-between" style={{ padding: 12 }}>
        <div className="row">
          <span className={`badge ${isOnline ? 'badge-green' : 'badge-amber'}`}>
            {isOnline ? <Wifi size={13} /> : <WifiOff size={13} />}
            {isOnline ? 'Online' : simulatedOffline ? 'Simulated Offline' : 'Offline'}
          </span>
          {bundle ? (
            <span className="badge badge-teal">Ready offline &bull; {bundle.shift.policyMode === 'ASSIGNED_MODE' ? 'Assigned' : 'Baseline'}</span>
          ) : (
            <span className="badge badge-neutral">No offline bundle</span>
          )}
          <span className="text-xs mono">Device: {deviceId}</span>
        </div>

        <div className="row">
          <button
            className={`btn btn-sm ${simulatedOffline ? 'btn-amber' : ''}`}
            onClick={() => setSimulatedOffline((p) => !p)}
            title="Test disconnected verification without unplugging Wi-Fi"
          >
            {simulatedOffline ? 'Go Online' : 'Simulate Offline'}
          </button>
          <button className="btn btn-sm btn-primary" disabled={busy || !isOnline} onClick={() => void handleSyncNow()}>
            <RefreshCw size={14} /> Sync now ({pendingCount})
          </button>
        </div>
      </div>

      {syncMessage && <div className="alert alert-teal text-sm" role="status">{syncMessage}</div>}

      <div className="split-wide">
        {/* LEFT: Scanner & Controls */}
        <div className="stack">
          <div className="card stack">
            <div className="row-between">
              <h2>Shift &amp; Mode</h2>
              <button className="btn btn-sm" disabled={busy || !isOnline} onClick={() => void handlePrepareShift()}>
                <ClipboardCheck size={14} /> Prepare shift bundle
              </button>
            </div>

            <div className="grid-3">
              <div className="field">
                <label htmlFor="chk-run">Run</label>
                <select id="chk-run" value={runId} onChange={(e) => setRunId(e.target.value)}>
                  {runs.map((r) => (
                    <option key={r.runId} value={r.runId}>{r.serviceCode} ({r.originCode}→{r.destinationCode})</option>
                  ))}
                </select>
              </div>
              <div className="field">
                <label htmlFor="chk-leg">Journey Leg</label>
                <select id="chk-leg" value={selectedLegId} onChange={(e) => setSelectedLegId(e.target.value)}>
                  {(selectedRun?.legs ?? []).map((l) => (
                    <option key={l.legId} value={l.legId}>L{l.legSeq}: {l.fromCode}→{l.toCode}</option>
                  ))}
                </select>
              </div>
              <div className="field">
                <label htmlFor="chk-policy">Offline Policy</label>
                <select id="chk-policy" value={policyMode} onChange={(e) => setPolicyMode(e.target.value as 'ASSIGNED_MODE' | 'UNRESTRICTED_BASELINE')}>
                  <option value="ASSIGNED_MODE">Assigned Mode (primary only)</option>
                  <option value="UNRESTRICTED_BASELINE">Unrestricted Baseline (experiment)</option>
                </select>
              </div>
            </div>

            <div className="mode-toggle" role="radiogroup" aria-label="Verification action">
              <button
                type="button"
                className={`mode-pill ${action === 'INSPECT' ? 'selected' : ''}`}
                onClick={() => { setAction('INSPECT'); setPendingBoardToken(null); }}
              >
                Inspect (repeatable)
              </button>
              <button
                type="button"
                className={`mode-pill ${action === 'BOARD' ? 'selected' : ''}`}
                onClick={() => setAction('BOARD')}
              >
                Validate boarding (1×/leg)
              </button>
            </div>
          </div>

          {/* Camera / Image / Handheld Scanner */}
          <div className="card stack">
            <div className="scanner-frame">
              <video ref={videoRef} className="scanner-video" muted playsInline style={{ display: cameraActive ? 'block' : 'none' }} />
              {cameraActive && <div className="scanner-reticle" aria-hidden="true" />}
              {!cameraActive && (
                <div style={{ textAlign: 'center', padding: 20 }}>
                  <Camera size={34} style={{ opacity: 0.7, marginBottom: 6 }} />
                  <div className="text-sm" style={{ color: '#d7e7ec' }}>Rear camera ready &bull; stops automatically when leaving view</div>
                </div>
              )}
            </div>

            {cameraError && (
              <div className="alert alert-amber text-sm" role="alert">
                <AlertTriangle size={16} style={{ flexShrink: 0 }} />
                <span>{cameraError}</span>
              </div>
            )}

            <div className="row">
              {!cameraActive ? (
                <button className="btn btn-primary btn-lg" onClick={() => void startCamera()}>
                  <Camera size={18} /> Start Camera
                </button>
              ) : (
                <>
                  <button className="btn btn-danger btn-lg" onClick={stopCamera}>
                    <CameraOff size={18} /> Stop Camera
                  </button>
                  {torchSupported && (
                    <button className="btn btn-lg" onClick={() => void toggleTorch()}>
                      <Flashlight size={18} /> {torchOn ? 'Torch Off' : 'Torch On'}
                    </button>
                  )}
                </>
              )}
              <input
                ref={fileInputRef}
                type="file"
                accept="image/*"
                style={{ display: 'none' }}
                onChange={(e) => void handleImageImport(e.target.files?.[0])}
              />
              <button className="btn btn-lg" onClick={() => fileInputRef.current?.click()}>
                <Upload size={18} /> Import QR Image
              </button>
            </div>

            <div className="field">
              <label htmlFor="chk-handheld">
                <Keyboard size={14} style={{ verticalAlign: 'middle', marginRight: 4 }} />
                Handheld Scanner / Paste Compact JWS Token
              </label>
              <div className="row" style={{ flexWrap: 'nowrap' }}>
                <input
                  id="chk-handheld"
                  type="text"
                  value={handheldInput}
                  onChange={(e) => setHandheldInput(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter' && handheldInput.trim()) {
                      e.preventDefault();
                      handleDecodedPayload(handheldInput, 'HANDHELD');
                      setHandheldInput('');
                    }
                  }}
                  placeholder="Scan with USB/BT reader or paste eyJ..."
                />
                <button
                  className="btn btn-primary"
                  disabled={!handheldInput.trim() || busy}
                  onClick={() => {
                    handleDecodedPayload(handheldInput, 'HANDHELD');
                    setHandheldInput('');
                  }}
                >
                  Verify
                </button>
              </div>
            </div>

            <div className="field">
              <label htmlFor="chk-ref">Online Short Demo Ref Lookup (online-only)</label>
              <div className="row" style={{ flexWrap: 'nowrap' }}>
                <input
                  id="chk-ref"
                  type="text"
                  value={manualRef}
                  onChange={(e) => setManualRef(e.target.value.toUpperCase())}
                  placeholder="e.g. ABCD1234"
                />
                <button
                  className="btn"
                  disabled={!manualRef.trim() || !isOnline || busy}
                  onClick={() => {
                    if (action === 'BOARD') setPendingBoardToken({ ref: manualRef.trim(), method: 'MANUAL_REF' });
                    else void executeScan('INSPECT', 'MANUAL_REF', { demoRef: manualRef.trim() });
                  }}
                >
                  Lookup
                </button>
              </div>
            </div>

            <div className="row">
              <button
                className="btn btn-sm btn-danger"
                disabled={busy}
                onClick={() => void executeScan('CANNOT_READ', 'MANUAL_REF', {})}
              >
                Cannot read (escalate)
              </button>
              <input
                type="text"
                aria-label="Optional inspection note"
                value={notes}
                onChange={(e) => setNotes(e.target.value)}
                placeholder="Optional note (e.g. faded print, crease)"
                style={{ flex: 1, minHeight: 32 }}
              />
            </div>
          </div>

          {pendingBoardToken && (
            <div className="alert alert-amber" role="dialog" aria-label="Confirm boarding claim">
              <AlertTriangle size={20} style={{ flexShrink: 0 }} />
              <div className="stack" style={{ gap: 8, width: '100%' }}>
                <strong>Confirm boarding claim for leg {selectedLegId}?</strong>
                <span className="text-sm">Validate boarding consumes this passenger&apos;s one-time leg entitlement ({isOnline ? 'authoritative online check' : 'provisional offline record'}).</span>
                <div className="row">
                  <button
                    className="btn btn-primary btn-sm"
                    disabled={busy}
                    onClick={() => void executeScan('BOARD', pendingBoardToken.method, {
                      jwsCompact: pendingBoardToken.jws,
                      demoRef: pendingBoardToken.ref,
                    })}
                  >
                    Confirm Boarding
                  </button>
                  <button className="btn btn-sm" onClick={() => setPendingBoardToken(null)}>Cancel</button>
                </div>
              </div>
            </div>
          )}
        </div>

        {/* RIGHT: Verification Decision & Physical Comparison */}
        <div className="stack">
          {lastResult ? (
            <div className="card stack">
              <div
                className={`alert ${isResultAlert ? 'alert-red' : isResultGood ? 'alert-green' : 'alert-amber'}`}
                role="status"
                aria-live="polite"
              >
                {isResultAlert ? <ShieldAlert size={22} /> : isResultGood ? <CheckCircle2 size={22} /> : <AlertTriangle size={22} />}
                <div>
                  <div style={{ fontWeight: 800, fontSize: '1.05rem' }}>{lastResult.resultCode.replaceAll('_', ' ')}</div>
                  <div>{lastResult.message}</div>
                </div>
              </div>

              {/* Separate Authenticity / Operational / Sync / Patch Badges */}
              <div className="grid-2" style={{ gap: 8 }}>
                <div className="card-subtle" style={{ padding: 10 }}>
                  <div className="ticket-field-label">Digital Auth (ES256)</div>
                  <strong>{lastResult.authStatus}</strong>
                </div>
                <div className="card-subtle" style={{ padding: 10 }}>
                  <div className="ticket-field-label">Operational Status</div>
                  <strong>{lastResult.operationalStatus}</strong>
                </div>
                <div className="card-subtle" style={{ padding: 10 }}>
                  <div className="ticket-field-label">Sync State</div>
                  <strong>{lastResult.syncStatus}</strong>
                </div>
                <div className="card-subtle" style={{ padding: 10 }}>
                  <div className="ticket-field-label">Physical Patch Check</div>
                  <strong className="text-xs">{lastResult.patchStatus}</strong>
                </div>
              </div>

              {resClaims && (
                <div className="ticket-specimen" style={{ padding: 12 }}>
                  <div className="row-between">
                    <div className="text-xs" style={{ fontWeight: 700, color: 'var(--teal)' }}>
                      COMPARE AGAINST PRINTED PAPER TICKET
                    </div>
                    <span className="badge badge-teal">Visual Ref: {resClaims.vref}</span>
                  </div>
                  <RouteLine stops={[resClaims.origin, resClaims.dest]} compact />
                  <div className="ticket-field-grid">
                    <div>
                      <div className="ticket-field-label">Passenger</div>
                      <div className="ticket-field-val">{resClaims.pax}</div>
                    </div>
                    <div>
                      <div className="ticket-field-label">Service / Class / Seat</div>
                      <div className="ticket-field-val tabular">{resClaims.svc} • {resClaims.cls} • {resClaims.coach}/{resClaims.seat}</div>
                    </div>
                    <div>
                      <div className="ticket-field-label">Channel / Version</div>
                      <div className="text-sm">{resClaims.channel} &bull; v{resClaims.cver}</div>
                    </div>
                    <div>
                      <div className="ticket-field-label">Valid Until</div>
                      <div className="text-sm tabular">{formatIstShort(resClaims.validUntil)}</div>
                    </div>
                  </div>
                  {resClaims.stock && (
                    <div className="text-xs" style={{ marginTop: 6 }}>
                      Expected Controlled Stock Serial: <strong className="mono">{resClaims.stock}</strong>
                    </div>
                  )}
                </div>
              )}

              {lastResult.expectedMarkCell && (
                <div className={`alert ${lastResult.shouldApplyPhysicalMark ? 'alert-green' : 'alert-teal'} text-sm`}>
                  <ClipboardCheck size={18} style={{ flexShrink: 0 }} />
                  <div>
                    <strong>Leg Mark Cell: {lastResult.expectedMarkCell}</strong>
                    <div>{lastResult.guidance}</div>
                  </div>
                </div>
              )}

              {lastResult.ticketId && (
                <div className="row">
                  <button
                    className="btn btn-sm btn-danger"
                    disabled={busy}
                    onClick={() => void executeScan('PRINT_MISMATCH', 'MANUAL_REF', {
                      jwsCompact: lastResult.ticket?.jwsCompact,
                      demoRef: lastResult.ticket?.demoRef,
                    })}
                  >
                    Report Print Mismatch
                  </button>
                  <button
                    className="btn btn-sm btn-amber"
                    disabled={busy}
                    onClick={() => void executeScan('INSPECT', 'MANUAL_REF', {
                      jwsCompact: lastResult.ticket?.jwsCompact,
                      demoRef: lastResult.ticket?.demoRef,
                      physicalMarkStatus: 'TORN_OR_DAMAGED',
                    })}
                  >
                    Flag Torn / Missing Mark
                  </button>
                  {lastResult.shouldApplyPhysicalMark && (
                    <button
                      className="btn btn-sm btn-primary"
                      disabled={busy}
                      onClick={() => {
                        void (async () => {
                          setBusy(true);
                          try {
                            await api.confirmPhysicalMark(lastResult.eventId, 'MARKED_CONFIRMED', notes.trim() || undefined);
                            setSyncMessage(`Physical punch/stamp persisted in database for ${lastResult.expectedMarkCell}.`);
                          } catch (err) {
                            setSyncMessage(err instanceof ApiError ? err.message : 'Could not persist mark confirmation.');
                          } finally {
                            setBusy(false);
                          }
                        })();
                      }}
                    >
                      Mark Applied ✓
                    </button>
                  )}
                </div>
              )}

              {lastResult.caseId && (
                <div className="text-xs mono">Review Case Linked: {lastResult.caseId}</div>
              )}
            </div>
          ) : (
            <div className="card text-sm">
              Scan a QR code, import an image, use a handheld scanner, or look up a short demo ref to inspect the signed record side-by-side with the printed ticket.
            </div>
          )}

          {/* Local IndexedDB Queue */}
          <div className="card stack">
            <div className="row-between">
              <h3>Device Offline Queue ({queue.length})</h3>
              <span className="text-xs">Isolated to {user.username} / {deviceId}</span>
            </div>
            {queue.length === 0 ? (
              <p className="text-xs">No offline events recorded on this device.</p>
            ) : (
              <div className="table-wrap">
                <table>
                  <thead>
                    <tr>
                      <th>Event</th>
                      <th>Action</th>
                      <th>Status</th>
                      <th>Observed (IST)</th>
                    </tr>
                  </thead>
                  <tbody>
                    {queue.slice(0, 12).map((ev) => (
                      <tr key={ev.eventId}>
                        <td className="mono text-xs">{ev.eventId.slice(-10)}</td>
                        <td className="text-xs">{ev.action}</td>
                        <td>
                          <span className={`badge ${ev.status === 'SYNCED' ? 'badge-green' : ev.status === 'CONFLICT_FLAGGED' ? 'badge-red' : 'badge-amber'}`}>
                            {ev.status}
                          </span>
                        </td>
                        <td className="text-xs tabular">{formatIstShort(ev.observedAt)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
