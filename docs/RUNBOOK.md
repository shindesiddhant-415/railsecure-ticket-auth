# Operational Runbook & Deployment Guide

## 1. Local Startup & Troubleshooting (Windows 11 / WSL2 / Docker Desktop)

1. Copy `.env.example` to `.env` if changing defaults.
2. Start single-origin stack:
   ```bash
   docker compose -f infra/docker-compose.yml up --build
   ```
3. Verify readiness: `curl http://localhost:8088/actuator/health/readiness` → `{"status":"UP"}`.
4. **Two-replica scale test**:
   ```bash
   docker compose -f infra/docker-compose.yml --profile scale up --build
   ```
   Verify `X-RailSecure-Replica` header alternates between `api-replica-1` and `api-replica-2` while preserving the same login session cookie!

### Backup & Restore Rehearsal (Disposable DB)
```bash
bash infra/scripts/backup-restore-rehearsal.sh
```

### Rollout & Rollback Safety
- Keep Flyway migrations **backward-compatible** (expand → migrate → contract): add nullable columns first, deploy new API, backfill, then enforce constraints.
- To roll back an API image safely, revert the container tag in compose/ECS; **never** drop Flyway columns during rollback.
- Rotate ES256 keys via **Admin → Signing Keys → Rotate Active Key** (old key stays `VERIFY_ONLY` so offline tickets issued earlier continue verifying cleanly).

## 2. Low-Cost Public Deployment Path (Opt-in — Cloudflare HTTPS Edge + Containerized Origin)

1. Deploy `backend` (Spring Boot) + `postgres:16` + `nginx` on a single containerized VPS (e.g., Hetzner/DigitalOcean/Lightsail) with persistent volumes and automated daily `pg_dump` backups.
2. Put **Cloudflare** in front (TLS Full Strict):
   - **Cache rule 1**: Cache `/assets/*` and `/icon.svg` (public immutable static assets).
   - **Cache rule 2 (CRITICAL)**: **Bypass cache** for `/api/*`, `/actuator/*`, `/sw.js`, and HTML responses carrying session cookies.
3. Set `RAILSECURE_DEMO_ENABLED=false`, `RAILSECURE_COOKIE_SECURE=true`, and strong random `POSTGRES_PASSWORD` & `RAILSECURE_ADAPTER_API_KEY`.

## 3. AWS Growth Path (Opt-in)

- **Edge / LB**: CloudFront (static assets only, bypass `/api/*`) → Application Load Balancer (health check `/actuator/health/readiness`).
- **Compute**: ECS Fargate service (min 2 replicas across 2 AZs; scheduled scaling +10 min before `Asia/Kolkata` booking opening windows based on measured cold-start time + buffer).
- **Database**: Amazon RDS PostgreSQL 16 Multi-AZ + RDS Proxy (prevents multiplying DB connections across replicas).
- **Secrets & Signing**: AWS Secrets Manager for DB/adapter creds; replace local `es256-active-key.json` with **AWS KMS ECC_NIST_P256** (`Sign` / `GetPublicKey`) so private keys never leave HSM.
- **Storage**: S3 bucket for rendered Home PDFs (instead of local volume).
- **Observability**: Prometheus/CloudWatch alarms on p95 verification latency >500ms, outbox oldest pending age >60s, HikariCP pending connections >5, and HTTP 5xx >1%.
