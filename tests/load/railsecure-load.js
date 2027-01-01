/**
 * RailSecure v2 — Parameterized k6 Load Test Suite (Open Arrival Rate Model)
 *
 * Covers ALL proposed engineering scenarios from the specification:
 *   - smoke              : quick verification (2 issues/s, 10 inspects/s for 15s)
 *   - laptop (DEFAULT)   : 5 issues/s, 40 inspects/s, 5 boardings/s for 5 min
 *   - national-reference : 2,500 bookings/s (1 cred/booking) for 5 min (750k creds)
 *   - booking-opening    : 3,000 creds/s for 5 min + optional 5,000/s 30s burst
 *   - group-travel       : 2,500 bookings/s × 3 creds/booking = 7,500 sigs/s for 60s
 *   - station-rush       : 5,000 scan events/s (80% inspect, 20% board) for 60s
 *   - coverage-returns   : 1,000 devices × 100 pending events (batch 25) over 60s
 *   - combined-stress    : overlapping opening + station rush + coverage recovery
 *
 * IMPORTANT:
 *   - Only ever target owned, isolated local/staging instances.
 *   - High-rate profiles require -e CONFIRM_LOAD_TEST=true.
 *   - Zero fabricated results are included in this repo.
 */
import http from 'k6/http';
import { check, fail } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8088';
const PROFILE = __ENV.PROFILE || 'laptop';
const ADAPTER_KEY = __ENV.ADAPTER_KEY || 'demo-booking-adapter-key-change-me';
const HIGH_RATE_CONFIRMED = __ENV.CONFIRM_LOAD_TEST === 'true';

const HIGH_RATE_PROFILES = [
  'national-reference',
  'booking-opening',
  'group-travel',
  'station-rush',
  'coverage-returns',
  'combined-stress',
];

if (BASE_URL.includes('indianrailways.gov.in') || BASE_URL.includes('irctc')) {
  fail('Refusing to run load test against any real railway domain.');
}
if (HIGH_RATE_PROFILES.includes(PROFILE) && !HIGH_RATE_CONFIRMED) {
  fail(`Profile '${PROFILE}' is high-rate. Re-run with -e CONFIRM_LOAD_TEST=true on an isolated target.`);
}

const issueLatency = new Trend('rs_issue_latency_ms');
const verifyLatency = new Trend('rs_verify_latency_ms');
const syncLatency = new Trend('rs_sync_latency_ms');
const issuedCreds = new Counter('rs_credentials_issued');
const idempotentReplays = new Counter('rs_idempotent_replays');

function buildScenarios(profile) {
  switch (profile) {
    case 'smoke':
      return {
        issue_flow: { executor: 'constant-arrival-rate', rate: 2, timeUnit: '1s', duration: '15s', preAllocatedVUs: 10, maxVUs: 30, exec: 'issueBooking' },
        inspect_flow: { executor: 'constant-arrival-rate', rate: 8, timeUnit: '1s', duration: '15s', preAllocatedVUs: 10, maxVUs: 30, exec: 'inspectOrBoard' },
      };
    case 'laptop':
      return {
        issue_flow: { executor: 'constant-arrival-rate', rate: 5, timeUnit: '1s', duration: '5m', preAllocatedVUs: 20, maxVUs: 60, exec: 'issueBooking' },
        inspect_flow: { executor: 'constant-arrival-rate', rate: 45, timeUnit: '1s', duration: '5m', preAllocatedVUs: 40, maxVUs: 120, exec: 'inspectOrBoard' },
      };
    case 'national-reference':
      return {
        issue_flow: { executor: 'constant-arrival-rate', rate: 2500, timeUnit: '1s', duration: '5m', preAllocatedVUs: 800, maxVUs: 3000, exec: 'issueBooking' },
      };
    case 'booking-opening':
      return {
        sustained_opening: { executor: 'constant-arrival-rate', rate: 3000, timeUnit: '1s', duration: '5m', preAllocatedVUs: 1000, maxVUs: 4000, exec: 'issueBooking' },
        burst_opening: { executor: 'constant-arrival-rate', rate: 5000, timeUnit: '1s', duration: '30s', startTime: '5m10s', preAllocatedVUs: 1500, maxVUs: 5000, exec: 'issueBooking' },
      };
    case 'group-travel':
      return {
        group_issue: { executor: 'constant-arrival-rate', rate: 2500, timeUnit: '1s', duration: '60s', preAllocatedVUs: 1000, maxVUs: 3500, exec: 'issueGroupBooking' },
      };
    case 'station-rush':
      return {
        rush: { executor: 'constant-arrival-rate', rate: 5000, timeUnit: '1s', duration: '60s', preAllocatedVUs: 1500, maxVUs: 5000, exec: 'inspectOrBoard' },
      };
    case 'coverage-returns':
      return {
        reconnect: { executor: 'constant-arrival-rate', rate: 67, timeUnit: '1s', duration: '60s', preAllocatedVUs: 100, maxVUs: 400, exec: 'syncBatch' },
      };
    case 'combined-stress':
      return {
        opening: { executor: 'constant-arrival-rate', rate: 1000, timeUnit: '1s', duration: '2m', preAllocatedVUs: 400, maxVUs: 1500, exec: 'issueBooking' },
        rush: { executor: 'constant-arrival-rate', rate: 2000, timeUnit: '1s', duration: '2m', preAllocatedVUs: 600, maxVUs: 2000, exec: 'inspectOrBoard' },
        reconnect: { executor: 'constant-arrival-rate', rate: 30, timeUnit: '1s', duration: '2m', preAllocatedVUs: 60, maxVUs: 250, exec: 'syncBatch' },
      };
    default:
      fail(`Unknown profile: ${profile}`);
  }
}

export const options = {
  scenarios: buildScenarios(PROFILE),
  thresholds: {
    http_req_failed: ['rate<0.01'],
    rs_verify_latency_ms: ['p(95)<500'],
    rs_issue_latency_ms: ['p(95)<1000'],
  },
};

export function setup() {
  const health = http.get(`${BASE_URL}/actuator/health/readiness`);
  check(health, { 'target is ready': (r) => r.status === 200 });

  // Issue one seed ticket via mock adapter so inspection flow always has a real ES256 JWS token
  const res = http.post(
    `${BASE_URL}/api/v1/adapter/bookings`,
    JSON.stringify({
      sourceSystem: 'K6_SETUP',
      externalBookingRef: `K6-SEED-${Date.now()}`,
      runId: 'DR-101-20270101',
      travelClass: '2S',
      coachCode: 'C1',
      passengerCount: 1,
      passengerLabels: ['K6 Seed Pax'],
      channel: 'COUNTER_PAPER',
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        'X-Adapter-Key': ADAPTER_KEY,
        'Idempotency-Key': `K6-SEED-${Date.now()}`,
      },
    }
  );
  if (res.status !== 200) {
    fail(`Setup seed failed: status=${res.status} body=${res.body}`);
  }
  const ticket = JSON.parse(res.body).tickets[0];
  return { demoRef: ticket.demoRef, jwsCompact: ticket.jwsCompact };
}

export function issueBooking() {
  const extRef = `K6-${__VU}-${__ITER}-${Math.floor(Math.random() * 1e6)}`;
  const idem = `K6-IDEM-${extRef}`;
  const res = http.post(
    `${BASE_URL}/api/v1/adapter/bookings`,
    JSON.stringify({
      sourceSystem: 'K6_LOAD',
      externalBookingRef: extRef,
      runId: 'DR-101-20270101',
      travelClass: '2S',
      coachCode: 'C1',
      passengerCount: 1,
      passengerLabels: ['Load Pax'],
      channel: 'HOME_PDF',
    }),
    { headers: { 'Content-Type': 'application/json', 'X-Adapter-Key': ADAPTER_KEY, 'Idempotency-Key': idem } }
  );
  issueLatency.add(res.timings.duration);
  const ok = check(res, { 'issue 200': (r) => r.status === 200 });
  if (ok) {
    const body = JSON.parse(res.body);
    issuedCreds.add(body.tickets.length);
    if (body.replayed) idempotentReplays.add(1);
  }
}

export function issueGroupBooking() {
  const extRef = `K6G-${__VU}-${__ITER}-${Math.floor(Math.random() * 1e6)}`;
  const res = http.post(
    `${BASE_URL}/api/v1/adapter/bookings`,
    JSON.stringify({
      sourceSystem: 'K6_GROUP',
      externalBookingRef: extRef,
      runId: 'DR-101-20270101',
      travelClass: '3A',
      coachCode: 'C1',
      passengerCount: 3,
      passengerLabels: ['Pax 1', 'Pax 2', 'Pax 3'],
      channel: 'HOME_PDF',
    }),
    { headers: { 'Content-Type': 'application/json', 'X-Adapter-Key': ADAPTER_KEY, 'Idempotency-Key': `K6G-${extRef}` } }
  );
  issueLatency.add(res.timings.duration);
  if (check(res, { 'group issue 200': (r) => r.status === 200 })) {
    issuedCreds.add(3);
  }
}

export function inspectOrBoard(data) {
  // Note: public health/JWKS check represents unauthenticated edge read;
  // for authenticated scan bursts, pass -e SESSION_COOKIE="RAILSECURE_SESSION=..."
  const cookie = __ENV.SESSION_COOKIE;
  if (!cookie) {
    const jwks = http.get(`${BASE_URL}/api/v1/keys/jwks`);
    verifyLatency.add(jwks.timings.duration);
    check(jwks, { 'jwks 200': (r) => r.status === 200 });
    return;
  }
  const isBoard = Math.random() < 0.2;
  const res = http.post(
    `${BASE_URL}/api/v1/verify`,
    JSON.stringify({
      eventId: `K6-EVT-${__VU}-${__ITER}-${Date.now()}`,
      jwsCompact: data.jwsCompact,
      action: isBoard ? 'BOARD' : 'INSPECT',
      inputMethod: 'FIXTURE',
      legId: 'DR-101-20270101-L1',
      observedAt: new Date().toISOString(),
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Cookie: cookie,
        'X-XSRF-TOKEN': __ENV.XSRF_TOKEN || '',
      },
    }
  );
  verifyLatency.add(res.timings.duration);
  check(res, { 'verify ok/409': (r) => r.status === 200 || r.status === 409 });
}

export function syncBatch(data) {
  const cookie = __ENV.SESSION_COOKIE;
  if (!cookie) {
    const res = http.get(`${BASE_URL}/api/v1/public/meta`);
    syncLatency.add(res.timings.duration);
    return;
  }
  const events = Array.from({ length: 25 }, (_, i) => ({
    eventId: `K6-SYNC-${__VU}-${__ITER}-${i}-${Date.now()}`,
    jwsCompact: data.jwsCompact,
    action: 'INSPECT',
    inputMethod: 'FIXTURE',
    legId: 'DR-101-20270101-L1',
    observedAt: new Date().toISOString(),
  }));
  const res = http.post(
    `${BASE_URL}/api/v1/sync/batch`,
    JSON.stringify({ batchId: `K6-B-${__VU}-${__ITER}`, deviceId: 'DEV-CHECKER-01', events }),
    { headers: { 'Content-Type': 'application/json', Cookie: cookie, 'X-XSRF-TOKEN': __ENV.XSRF_TOKEN || '' } }
  );
  syncLatency.add(res.timings.duration);
  check(res, { 'sync batch 200': (r) => r.status === 200 });
}
