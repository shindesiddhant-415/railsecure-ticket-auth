# RailSecure v2 — Development Status

Independent student engineering prototype inspired by [RailTech challenge IC0000000192](https://railtech.indianrailways.gov.in/challenges).
All data is fictional (`Dakshin Rail Demo` / `DEMO • NOT VALID FOR TRAVEL`).

## Milestones

| Milestone | Scope | Status |
| --- | --- | --- |
| 1 | Repository, Flyway PostgreSQL schema (`V1`–`V3`), Spring Security cookie auth + CSRF, ES256 signing & key rotation, online issue/cancel/reissue/reprint/outbox PDF | **Implemented & Live-Verified on Docker PostgreSQL** |
| 2 | Mobile PWA shell & Service Worker, versioned offline verification bundle, IndexedDB queue isolated per staff+device, `ASSIGNED_MODE` vs `UNRESTRICTED_BASELINE`, server-side `ASSIGNED_MODE` revalidation, idempotent batch sync & atomic conflict review | **Implemented & Live-Verified (PostgreSQL + Vitest)** |
| 3 | Dual-channel A4 Home & 80 mm Counter thermal layouts, controlled stock serial lifecycle, route-line motif, print mismatch & cannot-read escalation, persisted physical leg mark confirmation, handheld scanner input, mock booking adapter + contract test, supervisor cases & immutable decisions, admin & append-only audit | **Implemented & Live-Verified (API + Contract Test)** |
| 4 | Shared ES256 interop fixture, Vitest tests, JUnit/Testcontainers test sources, Playwright E2E spec, 7 k6 load profiles (unrun), 1- and 2-replica Docker Compose (`docker-compose.scale.yml`) + Nginx + Prometheus/Grafana profiles, backup/restore rehearsal script, GitHub Actions CI, full docs suite | **Implemented (Load/Physical/2-Replica Runs Pending)** |

## Environment Inspection

- OS: Windows 11, PowerShell 5.1
- Java: `21.0.12.1`, Node: `v24.13.0`, npm: `11.6.2`, Git: `2.55.0.windows.3`, Docker Desktop: `29.10.2`
- Not installed locally on Windows host: `mvn` (runs cleanly in Docker multi-stage build), `k6`

## Commands Actually Run & Verified Outcomes

| Command | Result |
| --- | --- |
| `node` script generating `tests/interop/es256-ticket-fixture.json` | **PASS** — real P-256 ES256 compact JWS fixture (byte 10 flipped for `tamperedCompactJws`) |
| `cd frontend && npm ci / npm install --no-audit --no-fund` | **PASS** — 195 packages installed, lockfile committed |
| `cd frontend && npm run typecheck` | **PASS** — 0 TypeScript strict errors |
| `cd frontend && npm test` | **PASS** — 2/2 files, 7/7 tests passed (ES256 WebCrypto interop, tampered sig rejection, assigned referral, baseline provisional, stale bundle block, `RouteLine`) |
| `cd frontend && npm run build` | **PASS** — Vite production bundle built (`dist/assets/index-BJ-oSHfJ.css`, `dist/assets/index-DyVNQcKM.js`) |
| `docker compose -f infra/docker-compose.yml up -d --build` | **PASS** — `postgres` (host `5433`), `api` (32 Java files compiled), `frontend`, `nginx` all healthy on `http://localhost:8088` |
| `node tests/contract/mock-booking-adapter-test.mjs` | **PASS** — ALL assertions passed (401 on missing key, group issue, idempotent replay, 409 mismatch, status lookup, reissue preserving entitlement, cancel) |
| Live PostgreSQL workflow verification script | **PASS** — repeat `INSPECT`, `BOARD` + idempotent retry + persisted `markConfirmed=true`, conflict across reissue (`v1`→`v2` same entitlement), group sibling, multi-leg, non-primary offline sync review (`BOARDED_ASSIGNMENT_REVIEW`), Counter PDF 403 block, Home PDF 200 `application/pdf` outbox render |
| PostgreSQL `audit_logs` immutability trigger check | **PASS** — both `UPDATE` and `DELETE` rejected by `prevent_audit_mutation()` |

## Real Bugs Found & Fixed During Live Testing

1. **PostgreSQL `25P02` transaction abort on duplicate boarding**: Replaced `try { INSERT } catch (DuplicateKeyException)` with atomic `INSERT ... ON CONFLICT (entitlement_id, leg_id) WHERE status = 'ACCEPTED' DO NOTHING` in `VerificationAndSyncService.java`.
2. **Adapter API returned `400` instead of `401` on missing `X-Adapter-Key`**: Added `AdapterKeyAuthFilter.java` running before Spring MVC JSON parsing and `@Valid`.
3. **Tampered base64url padding bits in interop fixture**: Flipped a real middle signature byte instead of unused trailing base64url padding bits across `es256-ticket-fixture.json`, `DemoFixtureController.java`, and `SigningKeyServiceTest.java`.
4. **Physical leg mark confirmation not persisted**: Added `POST /api/v1/verify/events/{eventId}/mark` and wired `CheckerView.tsx` to persist `mark_confirmed = TRUE` in PostgreSQL.
5. **Missing server-side `ASSIGNED_MODE` revalidation & `validFrom` (`nbf`) check**: Added both to `VerificationAndSyncService.java`.
6. **Windows port `5432` bind error**: Mapped Postgres host port to `${POSTGRES_HOST_PORT:-5433}:5432` in `infra/docker-compose.yml` and `.env.example`.
7. **Nginx proxy headers & `/api/v1/demo/**` auth**: Enabled `server.forward-headers-strategy: native` in `application.yml` and changed `/api/v1/demo/**` to `.authenticated()` in `SecurityConfig.java`.
8. **Scale override config**: Added `infra/docker-compose.scale.yml` so `--profile scale` mounts `infra/nginx/scale.conf` and actually load-balances across `api` + `api-2`.

## Not Yet Executed (Honest List)

- `mvn test` (JUnit 5 + `PostgresWorkflowIT` Testcontainers) — compiles inside Docker build (`mvn -DskipTests package`); unit/IT run deferred to CI or local Maven/Docker
- Live 2-replica `--profile scale` failover run & `infra/scripts/backup-restore-rehearsal.sh`
- `tests/e2e/railsecure.spec.mjs` (Playwright)
- `tests/load/railsecure-load.js` (`k6` — zero fabricated benchmark results recorded in `docs/CAPACITY_REPORT.md`)
- Physical print durability trials (blank template in `docs/PHYSICAL_TEST_RESULTS_TEMPLATE.csv`)
