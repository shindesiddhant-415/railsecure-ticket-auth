# Capacity Report & 10× / 100× Growth Plan

> **Honesty notice**: Zero fabricated performance numbers appear in this document. The national figures below are **reference design scenarios** inspired by the [Ministry of Railways briefing of 6 August 2026](https://www.pib.gov.in/PressNoteDetails.aspx?ModuleId=3&NoteId=159450&lang=1&reg=22) (~150,000 bookings/min = 2,500 bookings/s average), **not** measured RailSecure throughput.

## 1. Workload Profile Status

| Profile | Offered Load | Expected Completions | Trial Goal | Status in This Build |
| --- | --- | --- | --- | --- |
| `smoke` | 2 issues/s + 8 inspects/s (15s) | 30 issues, 120 inspects | p95 verify <500ms, issue <1s, <1% err | **Script ready — NOT YET RUN** |
| `laptop` (default) | 5 issues/s + 45 scans/s (5m) | 1,500 issues, 13,500 scans | Reproducible counts, zero dupes | **Script ready — NOT YET RUN** |
| `national-reference` | 2,500 bookings/s × 1 cred (5m) | 750,000 unique creds | p95 issue <1s | **Script ready — UNTESTED (requires cluster)** |
| `booking-opening` | 3,000 creds/s (5m) + 5,000/s (30s) | 900,000 + 150,000 creds | Backlog & drain time | **Script ready — UNTESTED** |
| `group-travel` | 2,500 bookings/s × 3 creds (60s) | 450,000 signatures | 7,500 sigs/s | **Script ready — UNTESTED** |
| `station-rush` | 5,000 scans/s (80% inspect, 20% board, 60s) | 300,000 scan events | p95 verify <500ms, 0 double-accept | **Script ready — UNTESTED** |
| `coverage-returns` | 1,000 devices × 100 events (batch 25, 60s) | 100,000 distinct events | Oldest pending age & drain | **Script ready — UNTESTED** |
| `combined-stress` | Overlapping opening + rush + reconnect | Mixed | Preserve state, isolate queues | **Script ready — UNTESTED** |

### Worked Formula

$$\text{signing ops/s} = \text{bookings/s} \times \text{credentials/booking} + \text{counter issues/s}$$

- Single-passenger peak: `2,500 × 1 = 2,500 ES256 signs/s`.
- 3-passenger group peak: `2,500 × 3 = 7,500 ES256 signs/s` (+ counter stream).

## 2. Single-Node vs Two-Replica Comparison Table (Template)

Fill in after running `tests/load/railsecure-load.js` on isolated hardware:

| Metric | 1 API Replica (`default`) | 2 API Replicas (`--profile scale`) |
| --- | --- | --- |
| Hardware (CPU / RAM / Disk) | *(blank — unrun)* | *(blank — unrun)* |
| Achieved issues/s | *(blank)* | *(blank)* |
| Achieved verifies/s | *(blank)* | *(blank)* |
| p50 / p95 / p99 verify latency (ms) | *(blank)* | *(blank)* |
| p50 / p95 / p99 issue latency (ms) | *(blank)* | *(blank)* |
| DB pool max / peak active | 20 / *(blank)* | 24 total (12×2) / *(blank)* |
| Duplicate accepted boardings | Must be **0** | Must be **0** |
| First saturated resource | *(blank)* | *(blank)* |

## 3. 10× and 100× Growth Triggers (Avoid Premature Complexity)

| Growth Stage | Approx. Daily Volume (Assumption) | Architecture Upgrade | Trigger Metric | Cost / Complexity Trade-off |
| --- | --- | --- | --- | --- |
| **1× Prototype** | 10k tickets, 50k scans/day | 1–2 Spring Boot replicas + 1 PostgreSQL 16 + DB outbox | Baseline | Lowest cost; ACID simplicity |
| **10× Pilot** | 100k tickets, 500k scans/day (~20–100 MB/day rows) | Add PgBouncer connection pooling, PostgreSQL read replica for reports/Supervisor UI, pre-scaled booking-opening ASG (10 min lead in `Asia/Kolkata`), S3 object storage for PDFs | DB CPU >65% or p95 >400ms during peak | Moderate ops; correctness still solely on primary DB |
| **100× National Zone** | 1M+ tickets, 10M+ scans/day (~2–10 GB/day) | Partition `scan_events` & `audit_logs` by month, dedicated SQS/Kafka broker for PDF & notification fan-out, HSM/KMS signing pool with quota reservation, Redis rate limiter, separate reporting OLAP store | Outbox poll lag >30s, single table >100M rows, HSM quota >70% | Higher infra cost; strictly justified by measured bottlenecks |

> Correctness (`uq_boarding_accepted_entitlement_leg`, idempotency, audit immutability) NEVER depends on caches.
