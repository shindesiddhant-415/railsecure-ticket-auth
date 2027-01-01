# RailSecure v2 — Development Status

Independent student engineering prototype inspired by [RailTech challenge IC0000000192](https://railtech.indianrailways.gov.in/challenges).
All data is fictional (`Dakshin Rail Demo` / `DEMO • NOT VALID FOR TRAVEL`).

## Milestones

| Milestone | Scope | Status |
| --- | --- | --- |
| 1 | Repository, Flyway PostgreSQL schema (`V1`–`V3`), Spring Security cookie auth + CSRF, ES256 signing & key rotation, online issue/cancel/reissue/reprint/outbox PDF | **Implemented** (Maven/Docker runtime verification pending — see below) |
| 2 | Mobile PWA shell & Service Worker, versioned offline verification bundle, IndexedDB queue isolated per staff+device, `ASSIGNED_MODE` vs `UNRESTRICTED_BASELINE`, idempotent batch sync & atomic conflict review | **Implemented & Frontend Tests Passed** |
| 3 | Dual-channel A4 Home & 80 mm Counter thermal layouts, controlled stock serial lifecycle, route-line motif, print mismatch & cannot-read escalation, leg-marking cells, handheld scanner input, mock booking adapter + contract test, supervisor cases & immutable decisions, admin & append-only audit | **Implemented** |
| 4 | Shared ES256 interop fixture, Vitest tests, JUnit/Testcontainers test sources, Playwright E2E spec, 7 k6 load profiles (unrun), 1- and 2-replica Docker Compose + Nginx + Prometheus/Grafana profiles, backup/restore rehearsal script, GitHub Actions CI, full docs suite | **Implemented (Frontend Verified; Backend/Docker/Load Pending)** |

## Environment Inspection

- Workspace: `d:\railway` (initially empty)
- OS: Windows 11, PowerShell 5.1
- Java: `21.0.12.1` (`C:\Program Files\Java\jdk-21.0.12.1`)
- Node: `v24.13.0`, npm: `11.6.2`, Git: `2.55.0.windows.3`, Python: `3.14.3`
- Docker CLI: `29.10.2` (daemon NOT running during this session: `dockerDesktopLinuxEngine` pipe not found)
- Not installed locally: `mvn`, `k6`

## Commands Actually Run & Outcomes

| Command | Result |
| --- | --- |
| `node` script generating `tests/interop/es256-ticket-fixture.json` | **PASS** — real P-256 ES256 compact JWS fixture (middle byte 10 flipped for `tamperedCompactJws`) |
| `cd frontend && npm install --no-audit --no-fund` | **PASS** — 195 packages installed, `package-lock.json` created |
| `cd frontend && npm run typecheck` | **PASS** (after adding `src/vite-env.d.ts`) — 0 TypeScript errors |
| `cd frontend && npm test` | **PASS** — 2/2 files, 7/7 tests passed (including ES256 WebCrypto interop, tampered sig rejection, assigned referral, baseline provisional, stale bundle block, `RouteLine`) |
| `cd frontend && npm run build` | **PASS** — Vite production bundle built (`dist/assets/index-BJ-oSHfJ.css` 11.47 kB, `dist/assets/index-DyVNQcKM.js` 519.70 kB) |
| `docker info` | **NOT AVAILABLE** — Docker Desktop engine not started |

## Real Bug Found & Fixed During Testing

- **Tampered base64url padding bits**: Initial test fixture flipped the last character (`A` ↔ `B`) of an 86-char base64url-encoded 64-byte P-256 signature, which only modified unused trailing padding bits — so WebCrypto rightly accepted the identical decoded signature! Fixed across `tests/interop/es256-ticket-fixture.json`, `DemoFixtureController.java`, and `SigningKeyServiceTest.java` to flip an actual middle byte.
- **Nullable `booking_id` in `Map.of`**: Replaced `Map.of` with a Java `record ExistingReq` in `TicketingService.java` to prevent `NullPointerException` on pending/failed issuance idempotency lookups.
- **Missing Vite client types**: Added `frontend/src/vite-env.d.ts` so `import.meta.env.PROD` typechecks cleanly in strict mode.

## Not Yet Verified in This Environment (Honest List)

- `backend/` Maven compilation, JUnit 5 tests, `InteropFixtureTest`, and `PostgresWorkflowIT` (requires starting Docker Desktop or installing `mvn`)
- Live `docker compose -f infra/docker-compose.yml up --build` (1-replica and 2-replica `--profile scale`)
- `tests/contract/mock-booking-adapter-test.mjs` and `tests/e2e/railsecure.spec.mjs` (require live running stack)
- `tests/load/railsecure-load.js` (requires `k6` and live isolated stack — zero fabricated performance numbers recorded)
- Physical printing trials (A4 / 80 mm thermal / photocopy / wear / adhesive — tracked in `docs/PHYSICAL_TEST_RESULTS_TEMPLATE.csv`)

## Next Concrete Actions

1. Start Docker Desktop (or open WSL2 Ubuntu with Docker) and run: `docker compose -f infra/docker-compose.yml up --build`
2. Run backend tests & Postgres Testcontainers IT via `docker run` Maven image or installed `mvn`: `cd backend && mvn test`
3. Run the contract test (`node tests/contract/mock-booking-adapter-test.mjs`) and laptop k6 smoke/load profile against `http://localhost:8088`, then record actual measured numbers in `docs/CAPACITY_REPORT.md`.
