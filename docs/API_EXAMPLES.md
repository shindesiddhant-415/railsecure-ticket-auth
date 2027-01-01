# API Examples (v1)

Base URL: `http://localhost:8088` (via Nginx single origin). All endpoints use versioned `/api/v1` paths and return `X-Correlation-Id` and `X-RailSecure-Replica` headers.

## 1. Mock Booking Adapter — Issue Group Booking (Idempotent)

```bash
curl -X POST http://localhost:8088/api/v1/adapter/bookings \
  -H "Content-Type: application/json" \
  -H "X-Adapter-Key: demo-booking-adapter-key-change-me" \
  -H "Idempotency-Key: PORTAL-DRB-2027-001" \
  -d '{
    "sourceSystem": "MOCK_PORTAL",
    "externalBookingRef": "DRB-2027-001",
    "runId": "DR-101-20270101",
    "travelClass": "3A",
    "coachCode": "C1",
    "passengerCount": 2,
    "passengerLabels": ["Asha Demo", "Ravi Demo"],
    "channel": "HOME_PDF"
  }'
```

Status lookup after a network timeout:
```bash
curl -H "X-Adapter-Key: demo-booking-adapter-key-change-me" \
  http://localhost:8088/api/v1/adapter/bookings/MOCK_PORTAL/DRB-2027-001/status
```

## 2. Public JWKS (ES256 Public Keys Only)

```bash
curl http://localhost:8088/api/v1/keys/jwks
```

## 3. Authenticated Staff Session Flow (with CSRF)

```bash
# Login (stores HttpOnly RAILSECURE_SESSION cookie & XSRF-TOKEN cookie)
curl -c cookies.txt -X POST http://localhost:8088/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"checker1","password":"RailDemo!2027"}'

# Extract XSRF-TOKEN from cookies.txt and call verify or sync
curl -b cookies.txt -X GET http://localhost:8088/api/v1/reporting/summary
```

## 4. Structured Error Format

```json
{
  "code": "EVENT_ID_REUSE_CONFLICT",
  "message": "Event ID 'EVT-123' was already committed with different contents.",
  "status": 409,
  "correlationId": "4f8a2b1c-...",
  "timestamp": "2027-01-01T07:00:00Z"
}
```
