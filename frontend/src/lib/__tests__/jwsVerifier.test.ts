import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { evaluateOfflineScan, verifyCompactJwsOffline } from '../jwsVerifier';
import type { SigningKeyMeta, VerificationBundle } from '../types';

const fixturePath = resolve(__dirname, '../../../../tests/interop/es256-ticket-fixture.json');
const fixture = JSON.parse(readFileSync(fixturePath, 'utf-8')) as {
  kid: string;
  publicJwk: Record<string, unknown>;
  validCompactJws: string;
  tamperedCompactJws: string;
  expectedIssuer: string;
  expectedAudience: string;
};

const trustedKeys: SigningKeyMeta[] = [
  {
    kid: fixture.kid,
    algorithm: 'ES256',
    status: 'ACTIVE',
    validFrom: new Date(Date.now() - 60_000).toISOString(),
    publicJwkJson: JSON.stringify(fixture.publicJwk),
  },
];

function makeBundle(overrides: Partial<VerificationBundle> = {}): VerificationBundle {
  return {
    bundleVersion: 'BND-TEST-1',
    issuer: fixture.expectedIssuer,
    audience: fixture.expectedAudience,
    operatorName: 'Dakshin Rail Demo',
    disclaimer: 'DEMO • NOT VALID FOR TRAVEL',
    issuedAt: new Date(Date.now() - 60_000).toISOString(),
    expiresAt: new Date(Date.now() + 3600_000).toISOString(),
    clockSkewToleranceSeconds: 120,
    shift: {
      shiftId: 'SHF-1',
      staffId: 'stf-1',
      staffUsername: 'checker1',
      deviceId: 'DEV-CHECKER-01',
      serviceCode: 'DR-101',
      runId: 'DR-101-20270101',
      policyMode: 'ASSIGNED_MODE',
      startsAt: new Date(Date.now() - 60_000).toISOString(),
      endsAt: new Date(Date.now() + 3600_000).toISOString(),
      status: 'ACTIVE',
    },
    assignments: [
      {
        assignmentId: 'a-1',
        runId: 'DR-101-20270101',
        coachCode: 'C1',
        segmentFrom: 'KVR',
        segmentTo: 'GDP',
        deviceId: 'DEV-CHECKER-01',
        staffId: 'stf-1',
        staffUsername: 'checker1',
        assignmentVersion: 1,
        policyMode: 'ASSIGNED_MODE',
        isPrimary: true,
        status: 'ACTIVE',
        signatureJws: 'stub',
        validFrom: new Date(Date.now() - 60_000).toISOString(),
        validUntil: new Date(Date.now() + 3600_000).toISOString(),
      },
    ],
    publicKeys: trustedKeys,
    revokedDeviceIds: [],
    knownCancellations: [],
    knownBoardings: [],
    runLegIds: ['DR-101-20270101-L1', 'DR-101-20270101-L2'],
    serviceType: 'RESERVED',
    bundleSha256: 'abc',
    ...overrides,
  };
}

describe('Cross-platform ES256 JWS Verifier (Browser WebCrypto)', () => {
  it('verifies the shared Java/Browser ES256 fixture', async () => {
    const res = await verifyCompactJwsOffline(
      fixture.validCompactJws,
      trustedKeys,
      fixture.expectedIssuer,
      fixture.expectedAudience
    );
    expect(res.valid).toBe(true);
    expect(res.kid).toBe(fixture.kid);
    expect(res.claims?.jti).toBe('TKT-INTEROP-001');
  });

  it('rejects tampered signature bytes', async () => {
    const res = await verifyCompactJwsOffline(
      fixture.tamperedCompactJws,
      trustedKeys,
      fixture.expectedIssuer,
      fixture.expectedAudience
    );
    expect(res.valid).toBe(false);
    expect(res.code).toBe('ALTERED_SIGNATURE');
  });

  it('rejects malformed input outside demo format', async () => {
    const res = await verifyCompactJwsOffline(
      'HELLO-RANDOM-QR',
      trustedKeys,
      fixture.expectedIssuer,
      fixture.expectedAudience
    );
    expect(res.valid).toBe(false);
    expect(res.code).toBe('INVALID_FORMAT');
  });

  it('enforces assigned-device referral when non-primary checker scans offline', async () => {
    const out = await evaluateOfflineScan({
      eventId: 'EVT-NON-PRIMARY',
      jwsCompact: fixture.validCompactJws,
      action: 'BOARD',
      legId: 'DR-101-20270101-L1',
      bundle: makeBundle({
        shift: {
          ...makeBundle().shift,
          deviceId: 'DEV-CHECKER-02',
          staffUsername: 'checker2',
          policyMode: 'ASSIGNED_MODE',
        },
      }),
      deviceId: 'DEV-CHECKER-02',
      localEvents: [],
    });
    expect(out.ok).toBe(false);
    expect(out.result.resultCode).toBe('NON_PRIMARY_REFERRAL');
  });

  it('allows provisional offline boarding in UNRESTRICTED_BASELINE for comparison experiments', async () => {
    const out = await evaluateOfflineScan({
      eventId: 'EVT-BASELINE',
      jwsCompact: fixture.validCompactJws,
      action: 'BOARD',
      legId: 'DR-101-20270101-L1',
      bundle: makeBundle({
        shift: {
          ...makeBundle().shift,
          deviceId: 'DEV-CHECKER-02',
          staffUsername: 'checker2',
          policyMode: 'UNRESTRICTED_BASELINE',
        },
      }),
      deviceId: 'DEV-CHECKER-02',
      localEvents: [],
    });
    expect(out.ok).toBe(true);
    expect(out.result.resultCode).toBe('PROVISIONAL_OFFLINE_RECORDED');
    expect(out.result.syncStatus).toBe('PROVISIONAL_OFFLINE');
  });

  it('blocks stale/expired bundles from routine offline boarding', async () => {
    const out = await evaluateOfflineScan({
      eventId: 'EVT-STALE',
      jwsCompact: fixture.validCompactJws,
      action: 'BOARD',
      legId: 'DR-101-20270101-L1',
      bundle: makeBundle({ expiresAt: new Date(Date.now() - 60_000).toISOString() }),
      deviceId: 'DEV-CHECKER-01',
      localEvents: [],
    });
    expect(out.ok).toBe(false);
    expect(out.result.resultCode).toBe('STALE_BUNDLE_BLOCKED');
  });
});
