/**
 * Mock Booking Adapter API Contract Test (Node 20+ native fetch)
 * Usage: BASE_URL=http://localhost:8088 ADAPTER_KEY=demo-booking-adapter-key-change-me node tests/contract/mock-booking-adapter-test.mjs
 */
import assert from 'node:assert/strict';

const BASE_URL = process.env.BASE_URL || 'http://localhost:8088';
const ADAPTER_KEY = process.env.ADAPTER_KEY || 'demo-booking-adapter-key-change-me';

async function run() {
  // 1. Missing API key -> 401
  const unauth = await fetch(`${BASE_URL}/api/v1/adapter/bookings`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({}),
  });
  assert.equal(unauth.status, 401, 'Missing adapter key must return 401');

  // 2. Issue group booking (2 passengers) with explicit Idempotency-Key
  const extRef = `CTEST-${Date.now()}`;
  const idemKey = `IDEM-${extRef}`;
  const payload = {
    sourceSystem: 'MOCK_PORTAL',
    externalBookingRef: extRef,
    runId: 'DR-101-20270101',
    travelClass: '3A',
    coachCode: 'C1',
    passengerCount: 2,
    passengerLabels: ['Contract Pax A', 'Contract Pax B'],
    channel: 'HOME_PDF',
  };

  const r1 = await fetch(`${BASE_URL}/api/v1/adapter/bookings`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Adapter-Key': ADAPTER_KEY, 'Idempotency-Key': idemKey },
    body: JSON.stringify(payload),
  });
  assert.equal(r1.status, 200, 'First booking issue must return 200');
  const b1 = await r1.json();
  assert.equal(b1.replayed, false);
  assert.equal(b1.tickets.length, 2);
  assert.notEqual(b1.tickets[0].entitlementId, b1.tickets[1].entitlementId, 'Each passenger gets a unique entitlement ID');

  // 3. Exact retry (simulates lost response!) -> ZERO extra tickets
  const r2 = await fetch(`${BASE_URL}/api/v1/adapter/bookings`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Adapter-Key': ADAPTER_KEY, 'Idempotency-Key': idemKey },
    body: JSON.stringify(payload),
  });
  assert.equal(r2.status, 200);
  const b2 = await r2.json();
  assert.equal(b2.replayed, true, 'Retry with same idempotency key must replay');
  assert.equal(b2.bookingId, b1.bookingId);

  // 4. Same idempotency key with DIFFERENT body -> 409 Conflict
  const rConflict = await fetch(`${BASE_URL}/api/v1/adapter/bookings`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Adapter-Key': ADAPTER_KEY, 'Idempotency-Key': idemKey },
    body: JSON.stringify({ ...payload, passengerCount: 1 }),
  });
  assert.equal(rConflict.status, 409, 'Reusing idempotency key with different body must return 409');

  // 5. Status lookup after timeout
  const rLookup = await fetch(`${BASE_URL}/api/v1/adapter/bookings/MOCK_PORTAL/${extRef}/status`, {
    headers: { 'X-Adapter-Key': ADAPTER_KEY },
  });
  assert.equal(rLookup.status, 200);
  const lookup = await rLookup.json();
  assert.equal(lookup.ticketCount, 2);

  // 6. Reissue preserves entitlementId and increments credentialVersion
  const orig = b1.tickets[0];
  const rReissue = await fetch(`${BASE_URL}/api/v1/adapter/tickets/${orig.ticketId}/reissue`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Adapter-Key': ADAPTER_KEY },
    body: JSON.stringify({ reason: 'Contract test reissue' }),
  });
  assert.equal(rReissue.status, 200);
  const reissued = await rReissue.json();
  assert.equal(reissued.entitlementId, orig.entitlementId, 'Entitlement ID must stay stable on reissue');
  assert.equal(reissued.credentialVersion, 2);

  // 7. Cancel reissued credential
  const rCancel = await fetch(`${BASE_URL}/api/v1/adapter/tickets/${reissued.ticketId}/cancel`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Adapter-Key': ADAPTER_KEY },
    body: JSON.stringify({ reason: 'Contract test cancel' }),
  });
  assert.equal(rCancel.status, 200);
  const cancelled = await rCancel.json();
  assert.equal(cancelled.status, 'CANCELLED');

  console.log('ALL Mock Booking Adapter contract assertions PASSED.');
}

run().catch((err) => {
  console.error(err);
  process.exit(1);
});
