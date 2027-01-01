import { compactVerify, decodeProtectedHeader, importJWK, type JWK } from 'jose';
import type { QueuedScanEvent, ScanResult, SigningKeyMeta, VerificationBundle } from './types';

export const EXPECTED_JWS_TYP = 'railsecure-demo+jws';
export const EXPECTED_ALG = 'ES256';
export const MAX_TOKEN_LENGTH = 4096;

export interface LocalVerifyOutput {
  ok: boolean;
  result: ScanResult;
  claims?: Record<string, unknown>;
}

/**
 * Verifies exact compact ES256 JWS bytes directly in the browser using WebCrypto (via jose).
 * - Uses ONLY locally cached public keys from the authenticated verification bundle.
 * - Never follows jku/x5u URLs or embedded JWKs from scanned content.
 * - Enforces ES256 algorithm allowlist, demo typ, issuer, audience & size bounds.
 */
export async function verifyCompactJwsOffline(
  rawInput: string,
  keys: SigningKeyMeta[],
  expectedIssuer: string,
  expectedAudience: string
): Promise<{
  valid: boolean;
  code: string;
  message: string;
  kid?: string;
  claims?: Record<string, unknown>;
}> {
  const token = rawInput.trim();
  if (!token) {
    return { valid: false, code: 'EMPTY_QR', message: 'Scanned token is empty.' };
  }
  if (token.length > MAX_TOKEN_LENGTH) {
    return { valid: false, code: 'PAYLOAD_TOO_LARGE', message: 'Token exceeds 4096 character demo limit.' };
  }
  const parts = token.split('.');
  if (parts.length !== 3) {
    return { valid: false, code: 'INVALID_FORMAT', message: 'Input is outside the RailSecure demo JWS format.' };
  }

  let header: Record<string, unknown>;
  try {
    header = decodeProtectedHeader(token) as Record<string, unknown>;
  } catch {
    return { valid: false, code: 'MALFORMED_JWS', message: 'Malformed JWS header.' };
  }

  if (header.alg !== EXPECTED_ALG) {
    return { valid: false, code: 'DISALLOWED_ALGORITHM', message: `Only ${EXPECTED_ALG} signatures are accepted.` };
  }
  if (header.jku || header.x5u || header.jwk) {
    return { valid: false, code: 'UNTRUSTED_KEY_REFERENCE', message: 'Embedded key URLs or JWKs are rejected.' };
  }
  if (header.typ !== EXPECTED_JWS_TYP) {
    return { valid: false, code: 'INVALID_TOKEN_TYPE', message: `Expected type ${EXPECTED_JWS_TYP}.` };
  }
  const kid = typeof header.kid === 'string' ? header.kid : '';
  if (!kid) {
    return { valid: false, code: 'MISSING_KID', message: 'Missing key identifier (kid).' };
  }

  const keyMeta = keys.find((k) => k.kid === kid && k.status !== 'REVOKED');
  if (!keyMeta) {
    return { valid: false, code: 'UNKNOWN_KEY', message: `Signing key '${kid}' is unknown, revoked, or missing from local bundle.`, kid };
  }

  try {
    const jwk = JSON.parse(keyMeta.publicJwkJson) as JWK;
    const cryptoKey = await importJWK(jwk, EXPECTED_ALG);
    const { payload } = await compactVerify(token, cryptoKey, { algorithms: [EXPECTED_ALG] });
    const claims = JSON.parse(new TextDecoder().decode(payload)) as Record<string, unknown>;
    if (claims.iss !== expectedIssuer) {
      return { valid: false, code: 'INVALID_ISSUER', message: 'Token issuer does not match demo allowlist.', kid };
    }
    if (claims.aud !== expectedAudience) {
      return { valid: false, code: 'INVALID_AUDIENCE', message: 'Token audience does not match this verifier.', kid };
    }
    return { valid: true, code: 'SIGNATURE_OK', message: 'Valid ES256 signature verified locally.', kid, claims };
  } catch {
    return { valid: false, code: 'ALTERED_SIGNATURE', message: 'ES256 signature verification failed (altered or corrupted bytes).', kid };
  }
}

/**
 * Full offline verification evaluation using cached VerificationBundle + device local history.
 * Strictly distinguishes provisional offline results from global online confirmation.
 */
export async function evaluateOfflineScan(params: {
  eventId: string;
  jwsCompact: string;
  action: 'INSPECT' | 'BOARD' | 'PRINT_MISMATCH' | 'CANNOT_READ';
  legId?: string;
  bundle: VerificationBundle;
  deviceId: string;
  localEvents: QueuedScanEvent[];
}): Promise<LocalVerifyOutput> {
  const { eventId, jwsCompact, action, bundle, deviceId, localEvents } = params;
  const now = new Date();
  const nowIso = now.toISOString();

  // Check if bundle itself is expired or device revoked in bundle
  const bundleExpired = now.getTime() > new Date(bundle.expiresAt).getTime();
  const deviceRevoked = bundle.revokedDeviceIds.includes(deviceId);

  if (action === 'CANNOT_READ') {
    return {
      ok: false,
      result: {
        eventId,
        replayed: false,
        resultCode: 'UNREADABLE_ESCALATED',
        authStatus: 'NOT_SCANNED',
        operationalStatus: 'REVIEW_REQUIRED',
        syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: 'Queued offline manual escalation — ticket unreadable.',
        guidance: 'Do not accept a typed reference as authenticity. Escalate when connected.',
        shouldApplyPhysicalMark: false,
        conflictDetected: false,
        legId: params.legId,
        observedAt: nowIso,
        clockSkewMs: 0,
        isOfflineResult: true,
      },
    };
  }

  const crypto = await verifyCompactJwsOffline(
    jwsCompact,
    bundle.publicKeys,
    bundle.issuer,
    bundle.audience
  );

  if (!crypto.valid || !crypto.claims) {
    return {
      ok: false,
      result: {
        eventId,
        replayed: false,
        resultCode: crypto.code,
        authStatus: crypto.code === 'UNKNOWN_KEY' ? 'UNKNOWN_KEY' : (crypto.code === 'ALTERED_SIGNATURE' ? 'INVALID' : 'MALFORMED'),
        operationalStatus: 'REVIEW_REQUIRED',
        syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: crypto.message,
        guidance: 'Offline check rejected this token. Do not authorize boarding.',
        shouldApplyPhysicalMark: false,
        conflictDetected: false,
        legId: params.legId,
        observedAt: nowIso,
        clockSkewMs: 0,
        isOfflineResult: true,
      },
    };
  }

  const claims = crypto.claims;
  const ticketId = String(claims.jti || '');
  const entId = String(claims.ent || '');
  const cver = Number(claims.cver || 1);
  const coach = String(claims.cch || '');
  const runId = String(claims.run || '');
  const legs = Array.isArray(claims.legs) ? claims.legs.map(String) : [];
  const legId = params.legId && legs.includes(params.legId) ? params.legId : legs[0];
  const markCell = legId ? `LEG ${legs.indexOf(legId) + 1} • ${legId}` : 'LEG 1';
  const expSec = Number(claims.exp || 0);

  if (deviceRevoked) {
    return {
      ok: false,
      claims,
      result: {
        eventId, replayed: false, resultCode: 'DEVICE_REVOKED', authStatus: 'VERIFIED',
        operationalStatus: 'REVIEW_REQUIRED', syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: 'This device is listed as revoked in the cached bundle.',
        guidance: 'Stop accepting boardings and contact a supervisor.',
        expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: false,
        ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
        clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
      },
    };
  }

  if (runId !== bundle.shift.runId) {
    return {
      ok: false,
      claims,
      result: {
        eventId, replayed: false, resultCode: 'WRONG_JOURNEY_RUN', authStatus: 'VERIFIED',
        operationalStatus: 'REVIEW_REQUIRED', syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: `Ticket is for run ${runId}, but this device is prepared for ${bundle.shift.runId}.`,
        guidance: 'Verify ticket manually or refresh shift bundle online.',
        expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: false,
        ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
        clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
      },
    };
  }

  const cancelled = bundle.knownCancellations.find((c) => c.ticketId === ticketId);
  if (cancelled) {
    return {
      ok: false,
      claims,
      result: {
        eventId, replayed: false, resultCode: cancelled.status === 'CANCELLED' ? 'TICKET_CANCELLED' : 'REISSUED_SUPERSEDED',
        authStatus: 'VERIFIED', operationalStatus: cancelled.status, syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: cancelled.status === 'CANCELLED'
          ? `Known cancellation in local bundle (${cancelled.cancelReason || 'cancelled'}).`
          : `Credential v${cver} was superseded by a newer reissue in local bundle.`,
        guidance: 'Do not board. Reconnect for authoritative status if passenger disputes.',
        expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: false,
        ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
        clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
      },
    };
  }

  if (expSec > 0 && now.getTime() / 1000 > expSec) {
    return {
      ok: false,
      claims,
      result: {
        eventId, replayed: false, resultCode: 'TICKET_EXPIRED', authStatus: 'VERIFIED',
        operationalStatus: 'EXPIRED', syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: 'Ticket validity window has expired.',
        guidance: 'Do not accept for boarding.',
        expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: false,
        ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
        clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
      },
    };
  }

  if (action === 'PRINT_MISMATCH') {
    return {
      ok: true,
      claims,
      result: {
        eventId, replayed: false, resultCode: 'PRINT_MISMATCH_REPORTED', authStatus: 'VERIFIED',
        operationalStatus: 'REVIEW_REQUIRED', syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: 'Print mismatch queued offline for supervisor review.',
        guidance: 'Hold calmly for review when connected. Digital signature matched, so visible print may be altered.',
        expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: false,
        ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
        clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
      },
    };
  }

  // Check known boardings from bundle & local device queue
  const priorBundleBoard = bundle.knownBoardings.find((b) => b.entitlementId === entId && b.legId === legId);
  const priorLocalBoard = localEvents.find(
    (e) =>
      e.action === 'BOARD' &&
      e.legId === legId &&
      e.serverResult?.entitlementId === entId
  );

  if (action === 'INSPECT') {
    return {
      ok: true,
      claims,
      result: {
        eventId, replayed: false,
        resultCode: bundleExpired ? 'STALE_BUNDLE_INSPECT' : (priorBundleBoard || priorLocalBoard ? 'INSPECT_BOARDED_OK' : 'VALID_OFFLINE_INSPECT'),
        authStatus: 'VERIFIED',
        operationalStatus: priorBundleBoard || priorLocalBoard ? 'ALREADY_BOARDED' : (bundleExpired ? 'REVIEW_REQUIRED' : 'ACTIVE'),
        syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: bundleExpired
          ? 'ES256 valid, but offline verification bundle is EXPIRED/STALE. Reconnect to refresh.'
          : (priorBundleBoard || priorLocalBoard
              ? `Valid ES256 • Local/bundle record shows already boarded on ${markCell}.`
              : `Valid ES256 offline inspection • Compare printed fields & visual ref ${String(claims.vref || '')}.`),
        guidance: 'Offline inspection never implies a global check. Sync when connected.',
        expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: false,
        ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
        clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
      },
    };
  }

  // BOARDING OFFLINE — enforce coach assignment policy!
  const policyMode = bundle.shift.policyMode;
  const activeAssignment = bundle.assignments.find(
    (a) => a.coachCode === coach && a.deviceId === deviceId && (a.status === 'ACTIVE' || a.status === 'SUPERVISOR_EXCEPTION')
  );
  const primaryOther = bundle.assignments.find(
    (a) => a.coachCode === coach && a.isPrimary && a.status === 'ACTIVE' && a.deviceId !== deviceId
  );

  if (bundleExpired) {
    return {
      ok: false,
      claims,
      result: {
        eventId, replayed: false, resultCode: 'STALE_BUNDLE_BLOCKED', authStatus: 'VERIFIED',
        operationalStatus: 'REVIEW_REQUIRED', syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: 'Offline verification bundle has expired. Refresh online before recording routine boarding.',
        guidance: 'You may still inspect or escalate to supervisor.',
        expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: false,
        ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
        clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
      },
    };
  }

  if (bundle.serviceType === 'UNRESERVED') {
    return {
      ok: true,
      claims,
      result: {
        eventId, replayed: false, resultCode: 'UNRESERVED_PROVISIONAL_REVIEW', authStatus: 'VERIFIED',
        operationalStatus: 'REVIEW_REQUIRED', syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: 'Unreserved service offline boarding queued for review under separate unreserved policy.',
        guidance: 'Reserve permanent physical mark for confirmed online boarding.',
        expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: false,
        ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
        clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
      },
    };
  }

  if (policyMode === 'ASSIGNED_MODE' && !activeAssignment && primaryOther) {
    return {
      ok: false,
      claims,
      result: {
        eventId, replayed: false, resultCode: 'NON_PRIMARY_REFERRAL', authStatus: 'VERIFIED',
        operationalStatus: 'REVIEW_REQUIRED', syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: `Assigned Mode: Coach ${coach} primary checker is ${primaryOther.staffUsername} (${primaryOther.deviceId}).`,
        guidance: `Refer passenger to ${primaryOther.staffUsername}, or request an audited supervisor exception to record provisional boarding.`,
        expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: false,
        ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
        clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
      },
    };
  }

  if (priorBundleBoard || priorLocalBoard) {
    return {
      ok: true,
      claims,
      result: {
        eventId, replayed: false, resultCode: 'LOCAL_REPEAT_CONFLICT', authStatus: 'VERIFIED',
        operationalStatus: 'CONFLICT', syncStatus: 'PROVISIONAL_OFFLINE',
        patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
        message: `Local/bundle history already contains a boarding claim for ${entId} on ${markCell}. Queued for supervisor review.`,
        guidance: 'Do NOT apply a permanent mark. Calmly escalate for supervisor timeline review.',
        expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: true,
        ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
        clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
      },
    };
  }

  return {
    ok: true,
    claims,
    result: {
      eventId, replayed: false, resultCode: 'PROVISIONAL_OFFLINE_RECORDED', authStatus: 'VERIFIED',
      operationalStatus: 'ACTIVE', syncStatus: 'PROVISIONAL_OFFLINE',
      patchStatus: 'PHYSICAL_CHECK_UNAVAILABLE',
      message: policyMode === 'UNRESTRICTED_BASELINE'
        ? `Provisional offline boarding saved (UNRESTRICTED BASELINE). Not yet globally confirmed.`
        : `Provisional offline boarding saved (PRIMARY device for coach ${coach}). Not yet globally confirmed.`,
      guidance: 'Reserve permanent punch/stamp for confirmed online boarding in this pilot. Sync when coverage returns.',
      expectedMarkCell: markCell, shouldApplyPhysicalMark: false, conflictDetected: false,
      ticketId, entitlementId: entId, credentialVersion: cver, legId, observedAt: nowIso,
      clockSkewMs: 0, isOfflineResult: true, verifiedClaims: claims,
    },
  };
}
