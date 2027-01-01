import { useEffect, useMemo, useRef } from 'react';
import { AlertTriangle, Download, Printer, ShieldCheck } from 'lucide-react';
import type { TicketView } from '../lib/types';
import { computeQrPrintMetrics, renderQrCanvas } from '../lib/qrTools';
import { formatIstShort } from '../lib/time';
import { RouteLine } from './RouteLine';

interface TicketSpecimenProps {
  ticket: TicketView;
  profile?: 'A4_HOME' | 'THERMAL_80';
  highlightLegId?: string;
  isProvisionalMark?: boolean;
  onPrint?: () => void;
  onReprint?: () => void;
  showActions?: boolean;
}

export function TicketSpecimen({
  ticket,
  profile = 'A4_HOME',
  highlightLegId,
  isProvisionalMark = false,
  onPrint,
  onReprint,
  showActions = true,
}: TicketSpecimenProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const metrics = useMemo(
    () => computeQrPrintMetrics(ticket.jwsCompact, profile),
    [ticket.jwsCompact, profile]
  );

  useEffect(() => {
    if (!canvasRef.current) return;
    renderQrCanvas(canvasRef.current, ticket.jwsCompact, profile === 'THERMAL_80' ? 220 : 210).catch(() => {});
  }, [ticket.jwsCompact, profile]);

  const isCounter = ticket.channel === 'COUNTER_PAPER';
  const stops = useMemo(() => {
    const base = [ticket.originCode];
    if (ticket.legIds.length > 1) base.push('MID');
    base.push(ticket.destinationCode);
    return base;
  }, [ticket.originCode, ticket.destinationCode, ticket.legIds.length]);

  const handleDownloadQrPng = () => {
    if (!canvasRef.current) return;
    const link = document.createElement('a');
    link.download = `railsecure-qr-${ticket.demoRef}-v${ticket.credentialVersion}.png`;
    link.href = canvasRef.current.toDataURL('image/png');
    link.click();
  };

  return (
    <div className={`stack print-only-sheet ${profile === 'THERMAL_80' ? 'print-profile-thermal80' : 'print-profile-a4'}`}>
      <div className="ticket-specimen" aria-label={`Demo ticket ${ticket.demoRef}`}>
        <div className="ticket-specimen-banner">
          DEMO • NOT VALID FOR TRAVEL &nbsp;|&nbsp;{' '}
          {isCounter ? 'CONTROLLED COUNTER PAPER SPECIMEN' : 'HOME-PRINTED PDF CHANNEL'}
        </div>

        <div className="ticket-specimen-body">
          <div className="row-between" style={{ marginBottom: 8 }}>
            <div>
              <div className="text-xs" style={{ fontWeight: 700, color: 'var(--teal)' }}>
                DAKSHIN RAIL DEMO (INDEPENDENT PROTOTYPE)
              </div>
              <h3 style={{ fontSize: profile === 'THERMAL_80' ? '0.95rem' : '1.15rem' }}>
                {ticket.serviceCode} • {ticket.serviceName}
              </h3>
            </div>
            <div style={{ textAlign: 'right' }}>
              <div className="ticket-field-label">Short Demo Ref</div>
              <div className="mono" style={{ fontWeight: 800, fontSize: '1.1rem', color: 'var(--teal)' }}>
                {ticket.demoRef}
              </div>
              <div className="text-xs">Visual Ref: <strong>{ticket.visualRef}</strong></div>
            </div>
          </div>

          <RouteLine stops={stops} compact={profile === 'THERMAL_80'} />

          <div
            style={{
              display: 'grid',
              gridTemplateColumns: profile === 'THERMAL_80' ? '1fr' : '1.45fr 1fr',
              gap: 14,
              alignItems: 'start',
            }}
          >
            <div className="stack" style={{ gap: 8 }}>
              <div className="ticket-field-grid">
                <div>
                  <div className="ticket-field-label">Passenger (Fictional)</div>
                  <div className="ticket-field-val">{ticket.passengerLabel}</div>
                </div>
                <div>
                  <div className="ticket-field-label">Class / Coach / Seat</div>
                  <div className="ticket-field-val tabular">
                    {ticket.travelClass} • {ticket.coachCode} • {ticket.seatLabel}
                  </div>
                </div>
                <div>
                  <div className="ticket-field-label">Valid From</div>
                  <div className="text-sm tabular">{formatIstShort(ticket.validFrom)}</div>
                </div>
                <div>
                  <div className="ticket-field-label">Valid Until</div>
                  <div className="text-sm tabular">{formatIstShort(ticket.validUntil)}</div>
                </div>
                <div>
                  <div className="ticket-field-label">Credential Version</div>
                  <div className="text-sm">
                    <strong>v{ticket.credentialVersion}</strong>{' '}
                    <span className={`badge ${ticket.status === 'ISSUED' ? 'badge-green' : ticket.status === 'CANCELLED' ? 'badge-red' : 'badge-amber'}`}>
                      {ticket.status}
                    </span>
                  </div>
                </div>
                <div>
                  <div className="ticket-field-label">Entitlement ID (Stable)</div>
                  <div className="mono text-xs" style={{ color: 'var(--ink-primary)', fontWeight: 700 }}>
                    {ticket.entitlementId}
                  </div>
                </div>
              </div>

              {isCounter && (
                <div className="card-subtle" style={{ padding: 9, borderStyle: 'dashed' }}>
                  <div className="row-between">
                    <div>
                      <div className="ticket-field-label">Controlled Stock Serial (One-Time Use)</div>
                      <div className="mono" style={{ fontWeight: 800, color: 'var(--teal)' }}>
                        {ticket.stockSerial || 'UNASSIGNED'}
                      </div>
                    </div>
                    <span className="badge badge-amber">Tamper-Evident Strip Zone</span>
                  </div>
                  <div className="text-xs" style={{ marginTop: 4 }}>
                    Pilot notes: trial destructive adhesive across this serial zone. Never serve controlled artwork as a freely reprintable PDF.
                  </div>
                </div>
              )}

              <div className="text-xs">
                Key ID: <span className="mono">{ticket.jwsKid}</span> &bull; Prints: <span className="tabular">{ticket.printCount}</span> &bull; PDF: <strong>{ticket.pdfStatus}</strong>
              </div>
            </div>

            {/* QR Zone with strict 4-module quiet zone */}
            <div style={{ textAlign: 'center' }}>
              <div
                style={{
                  background: '#ffffff',
                  border: '1px solid var(--border-strong)',
                  borderRadius: 6,
                  padding: 8,
                  display: 'inline-block',
                }}
              >
                <canvas
                  ref={canvasRef}
                  className="qr-canvas"
                  aria-label={`ES256 signed QR code for ticket ${ticket.demoRef}`}
                  style={{ display: 'block', maxWidth: '100%', height: 'auto', imageRendering: 'pixelated' }}
                />
              </div>
              <div className="text-xs" style={{ marginTop: 5 }}>
                ES256 JWS &bull; {metrics.moduleCount}×{metrics.moduleCount} modules &bull; {metrics.quietZoneModules}-module quiet zone
              </div>
              <div className="text-xs tabular">
                {profile === 'THERMAL_80' ? '80mm Thermal (203 DPI)' : 'A4 Home (300 DPI)'}: ~{metrics.dotsPerModule} dots/module
              </div>

              {isCounter && (
                <div className="patch-box" style={{ marginTop: 8 }}>
                  <strong>Experimental Copy-Sensitive Patch Zone</strong>
                  <div>Clear of QR quiet zone &bull; Status: PHYSICAL_CHECK_UNAVAILABLE (uncalibrated)</div>
                </div>
              )}
            </div>
          </div>

          {/* Physical leg marking cells OUTSIDE QR quiet zone */}
          <div style={{ marginTop: 12 }}>
            <div className="ticket-field-label">
              Physical Leg-Marking Cells (Punch / Indelible Stamp ONLY after confirmed boarding)
            </div>
            <div className="leg-cells">
              {ticket.legIds.map((legId, idx) => {
                const isTarget = highlightLegId === legId;
                return (
                  <div
                    key={legId}
                    className={`leg-cell ${isTarget ? (isProvisionalMark ? 'provisional-mark' : 'active-mark') : ''}`}
                  >
                    <div className="row-between">
                      <strong>LEG {idx + 1}</strong>
                      <span className="mono" aria-hidden="true">⊕</span>
                    </div>
                    <div className="mono text-xs">{legId}</div>
                    <div className="text-xs" style={{ marginTop: 3 }}>
                      {isTarget
                        ? (isProvisionalMark ? 'Provisional — DO NOT punch yet' : '✓ Confirmed — punch/stamp here')
                        : '☐ Unmarked'}
                    </div>
                  </div>
                );
              })}
            </div>
          </div>

          {!isCounter && (
            <div className="text-xs" style={{ marginTop: 10 }}>
              <strong>Home PDF Notice:</strong> Two clean prints of the same PDF can look identical. Authenticity depends on the ES256 signature, credential version, assigned checker, leg history and review flow — never on guessing which sheet printed first.
            </div>
          )}
        </div>
      </div>

      {metrics.warning && (
        <div className="alert alert-amber no-print" role="status">
          <AlertTriangle size={18} style={{ flexShrink: 0 }} />
          <span className="text-sm">{metrics.warning}</span>
        </div>
      )}

      {showActions && (
        <div className="row no-print">
          <button
            className="btn btn-primary"
            onClick={() => {
              onReprint?.();
              if (onPrint) onPrint();
              else window.print();
            }}
          >
            <Printer size={16} /> Print ({profile === 'THERMAL_80' ? '80 mm' : 'A4'})
          </button>
          <button className="btn" onClick={handleDownloadQrPng}>
            <Download size={16} /> Download QR PNG (for scan tests)
          </button>
          {ticket.channel === 'HOME_PDF' && ticket.pdfStatus === 'READY_TO_PRINT' && (
            <a
              className="btn"
              href={`/api/v1/tickets/${encodeURIComponent(ticket.ticketId)}/pdf`}
              target="_blank"
              rel="noreferrer"
            >
              <ShieldCheck size={16} /> Download Server A4 PDF
            </a>
          )}
        </div>
      )}
    </div>
  );
}
