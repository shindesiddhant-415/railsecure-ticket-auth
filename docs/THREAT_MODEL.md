# Threat Model — RailSecure v2 (Prototype Scope)

| Threat | Mechanism | Control Implemented | Residual Risk / Limitation |
| --- | --- | --- | --- |
| Forged QR ticket | Attacker generates fake ticket JSON | ES256 signing on server only; private key never leaves key file/HSM; strict verification in Java & browser | Compromise of signing host or admin requires key rotation |
| Algorithm confusion (`none`, `HS256`) or `jku`/`x5u` SSRF | Crafted JWS header pointing to attacker key URL | Allowlist `alg=ES256`, `typ=railsecure-demo+jws`, `iss`, `aud`; reject any `jku`, `x5u`, `jwk` header | Devices must receive updated public keys on shift prep |
| Edited visible text beside genuine QR | Copy genuine QR, edit printed origin/class/date | Verifier displays signed fields, route-line motif, visual ref side-by-side + **Print mismatch** escalation | Depends on checker actually glancing at fields during rush |
| Exact photocopy of Home PDF | Two clean prints of identical PDF | Stable entitlement ID + one-time leg boarding + assigned offline primary + supervisor conflict review | Cannot prove which identical home sheet printed first |
| Double boarding across two offline devices | Partitioned checkers scan same copy | `ASSIGNED_MODE` restricts routine offline boarding to 1 primary device per coach; DB partial unique index `uq_boarding_accepted_entitlement_leg` catches all conflicts across reissues | Isolated devices cannot observe remote cancellations/handovers until reconnect |
| Reissue bypasses boarding history | Reissue old ticket to clear used status | Atomic reissue creates `version + 1` on SAME `entitlement_id`; unique index keys on `entitlement_id`, never `ticket_id` | Superseded version triggers review if used offline before bundle refresh |
| Lost-response duplicate issuance / claim | Client retries after timeout | Unique `idempotency_key` (issuance) & `event_id` (scans) + SHA-256 request fingerprint; payload mismatch returns `409 Conflict` | Client must persist event ID durably before sending |
| Revoked/compromised checker device | Stolen phone submits queued boardings | Admin revokes device; revoked IDs pushed in bundles & checked on online verify/sync; events preserved as review cases | Offline revoked device cannot be stopped remotely until reconnect |
| Session hijacking / CSRF | Malicious page calls APIs | `HttpOnly`, `SameSite=Lax` cookie sessions, PostgreSQL Spring Session, CSRF cookie + `X-XSRF-TOKEN`, CSP & security headers | Enable `RAILSECURE_COOKIE_SECURE=true` behind HTTPS in deployment |
| Audit log tampering | Insider edits or deletes decision records | PostgreSQL `BEFORE UPDATE OR DELETE` trigger blocks mutation on `audit_logs` and `case_decisions` | Database superuser could still disable trigger — external log sink needed in production |
| Sensitive data in logs / URLs | Logging raw QR JWS, keys, tokens | `AuditService` redacts secret keys; POST bodies for JWS (never URL params); exception handler omits stack/payload dumps | Reverse proxy access logs must stay restricted |
| Counter artwork leakage | Someone downloads controlled counter sheet | `GET /api/v1/tickets/{id}/pdf` explicitly rejects `COUNTER_PAPER` with HTTP `403` | Physical theft of blank counter stock needs warehouse controls |

## Trust Boundaries & Honest Assumptions

This prototype assumes **trusted administrators, managed checker devices, and a protected server signing key**. For production railway deployment, replace local key files with a managed HSM/KMS (e.g., AWS KMS ECC_NIST_P256), add MFA + device attestation, and ship audit logs to immutable WORM storage.
