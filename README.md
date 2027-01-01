# RailSecure v2

> **DEMO • NOT VALID FOR TRAVEL**  
> Independent student engineering prototype inspired by [RailTech challenge IC0000000192](https://railtech.indianrailways.gov.in/challenges). Uses a fictional railway operator (**Dakshin Rail Demo**), invented stations (`KVR`, `NRM`, `VDH`, `GDP`, `SYE`, `MLB`), and synthetic data only. No official logos, live integrations, or real passenger records.

RailSecure v2 combines **cryptographic ticket authenticity (ES256 JWS)**, **shared physical visual checks (route-line motif, protected fields, per-leg punch/stamp cells)**, **dual-channel printing (controlled 80 mm counter stock + A4 home PDF via transactional outbox)**, and **coach-assigned offline verification** with PostgreSQL-enforced duplicate detection and supervisor review.

## Quick Start (Docker Compose — Single Origin)

Prerequisites: Docker Desktop (or WSL2 Ubuntu with Docker Engine). Optional for native dev: Java 21, Node 22+, PostgreSQL 16.

```bash
# Single API replica + PostgreSQL 16 + Frontend + Nginx on http://localhost:8088
docker compose -f infra/docker-compose.yml up --build
``` 

Optional two-replica horizontal scaling demo (shared PostgreSQL sessions, shared keys, Nginx `least_conn` load balancing across `api` and `api-2`):
```bash
docker compose -f infra/docker-compose.yml -f infra/docker-compose.scale.yml --profile scale up --build
```

Optional monitoring (Prometheus on `:9090`, Grafana on `:3000`):
```bash
docker compose -f infra/docker-compose.yml --profile monitoring up -d
```

Explicit demo reset (wipes local volumes only):
```bash
bash infra/scripts/reset-demo.sh
```

## Local URLs

| Service | URL |
| --- | --- |
| Web App & PWA Scanner | http://localhost:8088 |
| OpenAPI / Swagger UI | http://localhost:8088/swagger-ui.html |
| Health Readiness Probe | http://localhost:8088/actuator/health/readiness |
| Public JWKS (ES256 public keys only) | http://localhost:8088/api/v1/keys/jwks |
| PostgreSQL 16 (host tool access) | `localhost:5433` (DB/user: `railsecure`, mapped from container `5432`) |

## Local Demo Accounts (`RAILSECURE_DEMO_ENABLED=true` only)

| Role | Username | Password | Primary Purpose |
| --- | --- | --- | --- |
| Issuer | `issuer` | `RailDemo!2027` | Issue counter paper & home PDF, manage stock, cancel/reissue |
| Checker (Primary C1) | `checker1` | `RailDemo!2027` | Assigned device `DEV-CHECKER-01` for `DR-101` coach `C1` |
| Checker (Secondary) | `checker2` | `RailDemo!2027` | Device `DEV-CHECKER-02` to test referrals & offline conflicts |
| Supervisor | `supervisor` | `RailDemo!2027` | Case queue, device vs server timelines, immutable decisions |
| Admin | `admin` | `RailDemo!2027` | Roles, coach assignments, device revocation, ES256 key rotation, audit |

> Demo accounts and the fixture generator are strictly disabled when `RAILSECURE_DEMO_ENABLED=false`.

## Three-Minute Guided Walkthrough

1. Open http://localhost:8088 → click **Try the demo** → sign in as `issuer` → issue a **Counter Paper (80 mm)** ticket and a 2-passenger **Home PDF (A4)** booking.
2. Sign in as `checker1` (in a second browser profile for parallel offline tests) → click **Prepare shift bundle** (verifies **Ready offline** badge) → scan the QR or paste the compact JWS twice in **Inspect** mode (zero false alarms), then switch to **Validate boarding** and confirm.
3. Open **Specimens & Tools** → click **Generate Test Fixtures** → test an **altered JWS** (rejected) and trigger **Print mismatch**. Toggle **Simulate Offline** on `checker1` and `checker2` (test both `ASSIGNED_MODE` and `UNRESTRICTED_BASELINE`), reconnect in either order, and click **Sync now**.
4. Sign in as `supervisor` → **Cases** → open the linked review case, compare device `observed_at` vs server `received_at`, and record an immutable resolution.

## Phone Camera Setup (Local LAN HTTPS)

Mobile browsers require HTTPS (or `localhost`) for `navigator.mediaDevices.getUserMedia`:
- Use `mkcert` (or a reverse proxy like Caddy/Cloudflare Tunnel for temporary local testing) to terminate trusted HTTPS in front of `http://localhost:8088`.
- On laptops without cameras, use **Import QR Image**, **Handheld Scanner / Paste JWS**, or **Online Short Demo Ref Lookup**.

## Running Tests

```bash
# Frontend (strict typecheck + Vitest + ES256 browser interop + build)
cd frontend && npm install && npm run typecheck && npm test && npm run build

# Backend (Java 21 unit + Nimbus interop + Testcontainers PostgreSQL IT)
cd backend && mvn test

# Mock booking adapter contract test (against running stack)
BASE_URL=http://localhost:8088 node tests/contract/mock-booking-adapter-test.mjs

# k6 load test (default: laptop profile)
k6 run -e BASE_URL=http://localhost:8088 -e PROFILE=laptop tests/load/railsecure-load.js
```

## Peak Signing Capacity Worked Formula

Formula (1 ES256 signature per issued credential):

$$\text{signing ops/s} = \text{bookings/s} \times \text{credentials/booking} + \text{counter issues/s}$$

Example — National reference & group travel:
- `2,500 bookings/s × 1 credential/booking = 2,500 signatures/s` (750,000 credentials in 5 minutes)
- `2,500 bookings/s × 3 credentials/booking = 7,500 signatures/s` (450,000 signatures in 1 minute)

See [docs/CAPACITY_REPORT.md](docs/CAPACITY_REPORT.md) for planned vs attempted vs passed vs untested profiles. **No fabricated benchmark numbers are reported.**

## Documentation Index

- [Architecture, ERD & Sequence Diagrams](docs/ARCHITECTURE.md)
- [Role Permissions Matrix](docs/ROLE_PERMISSIONS.md)
- [Threat Model](docs/THREAT_MODEL.md)
- [Challenge Coverage Table](docs/CHALLENGE_COVERAGE.md)
- [Innovation Brief](docs/INNOVATION_BRIEF.md)
- [Physical Test Plan](docs/PHYSICAL_TEST_PLAN.md) & [Results Template CSV](docs/PHYSICAL_TEST_RESULTS_TEMPLATE.csv)
- [Capacity Report & 10×/100× Growth Plan](docs/CAPACITY_REPORT.md)
- [Cost Worksheet](docs/COST_WORKSHEET.md)
- [Operational Runbook & Deployment Guide](docs/RUNBOOK.md)
- [API Examples](docs/API_EXAMPLES.md)
- [Development Status Log](docs/STATUS.md)
