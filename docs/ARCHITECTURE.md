# Architecture, Data Model & Decision Records

Independent prototype: **DEMO • NOT VALID FOR TRAVEL**.

## 1. System Architecture (Modular Monolith + Single Origin)

```mermaid
flowchart LR
  subgraph Clients
    Phone["Mobile PWA Scanner<br/>(camera, offline bundle, IndexedDB)"]
    Desktop["Issuer / Supervisor / Admin<br/>(React + TypeScript)"]
    Handheld["USB / BT Handheld Scanner<br/>(keyboard wedge input)"]
    Adapter["Mock Booking Platform<br/>(X-Adapter-Key + Idempotency-Key)"]
  end

  Edge["Nginx Reverse Proxy<br/>(Single Origin, No-Cache /api/)"]
  API1["Spring Boot 3.4 / Java 21<br/>(Replica 1)"]
  API2["Spring Boot 3.4 / Java 21<br/>(Optional Replica 2)"]
  DB[("PostgreSQL 16<br/>Flyway + Spring Session<br/>+ Outbox + Append-Only Audit")]
  Keys[("Local ES256 Keys<br/>(Outside DB & Git)")]
  PDFs[("Rendered A4 Home PDFs<br/>(Outbox Worker)")]

  Phone --> Edge
  Desktop --> Edge
  Handheld --> Desktop
  Adapter --> Edge
  Edge --> API1
  Edge -. "--profile scale" .-> API2
  API1 --> DB
  API2 --> DB
  API1 --> Keys
  API2 --> Keys
  API1 --> PDFs
```

### Backend Module Boundaries (`com.railsecure.*`)

| Package | Responsibility |
| --- | --- |
| `identity` | Cookie sessions (JDBC), CSRF, BCrypt, roles, enrolled devices, revocation, demo seeder |
| `fleet` | Fictional stations, services (`RESERVED` / `UNRESERVED`), runs, coaches, journey legs |
| `ticketing` | ES256 signing & key rotation, bookings, stable entitlements, counter stock serials, idempotent issuance, atomic reissue, transactional outbox PDF worker, mock booking adapter |
| `verification` | Online & offline JWS verifier, result taxonomy, physical patch hook (`PHYSICAL_CHECK_UNAVAILABLE` default) |
| `sync` | Shifts, signed time-limited coach assignments, verification bundles, batch sync ingestion, atomic boarding claims |
| `cases` | Review cases, side-by-side timeline, immutable `case_decisions` history, resolve/reopen |
| `audit` | Append-only DB audit trail enforced by PostgreSQL `BEFORE UPDATE OR DELETE` trigger |
| `reporting` | Live PostgreSQL-computed metrics, outbox queue age, policy comparison |
| `common` | Correlation ID filter, security headers, rate limiting (`Retry-After`), structured RFC-style errors, IST time helpers |

## 2. Entity Relationship Diagram

```mermaid
erDiagram
  STAFF_USERS ||--o{ ENROLLED_DEVICES : owns
  STAFF_USERS ||--o{ SHIFTS : works
  SERVICE_RUNS ||--|{ JOURNEY_LEGS : contains
  SERVICE_RUNS ||--o{ COACH_ASSIGNMENTS : assigns
  ENROLLED_DEVICES ||--o{ COACH_ASSIGNMENTS : assigned_to
  BOOKINGS ||--|{ ENTITLEMENTS : creates
  ENTITLEMENTS ||--|{ TICKETS : versions
  COUNTER_STOCK ||--o| TICKETS : binds_once
  SIGNING_KEYS ||--o{ TICKETS : signs_with
  ENTITLEMENTS ||--o{ BOARDING_CLAIMS : records
  JOURNEY_LEGS ||--o{ BOARDING_CLAIMS : for_leg
  SCAN_EVENTS ||--o| BOARDING_CLAIMS : produces
  REVIEW_CASES ||--|{ CASE_DECISIONS : logs_immutable
  REVIEW_CASES ||--o{ SCAN_EVENTS : links
```

### Critical Database Invariants

1. **At most one accepted boarding per stable entitlement and leg across every credential reissue**:
   ```sql
   CREATE UNIQUE INDEX uq_boarding_accepted_entitlement_leg
     ON boarding_claims (entitlement_id, leg_id)
     WHERE status = 'ACCEPTED';
   ```
2. **At most one current credential version per entitlement**: `uq_current_ticket_per_entitlement`.
3. **At most one active primary device per run + coach + segment**: `uq_active_primary_coach`.
4. **Immutable audit & case decision history**: PostgreSQL trigger `prevent_audit_mutation()` rejects `UPDATE` and `DELETE`.
5. **Single-use controlled counter stock serial**: `UNIQUE` constraint on `tickets.stock_serial` + `FOR UPDATE SKIP LOCKED` allocation.

## 3. Offline Sync & Conflict Sequence Diagram

```mermaid
sequenceDiagram
  actor C1 as Checker 1 (Primary C1)
  actor C2 as Checker 2 (Secondary)
  participant DB as PostgreSQL
  participant API as Spring Boot API
  actor Sup as Supervisor

  Note over C1,C2: Online Shift Prep (before departure)
  C1->>API: POST /api/v1/bundles/prepare
  API-->>C1: Signed Bundle v1 + Public JWKS + Assignments
  C2->>API: POST /api/v1/bundles/prepare
  API-->>C2: Signed Bundle v1 + Public JWKS + Assignments

  Note over C1,C2: Network Disconnected
  C1->>C1: Verify ES256 via WebCrypto & save EVT-1 in IndexedDB (PROVISIONAL)
  C2->>C2: Assigned Mode → Referral (or Baseline → save EVT-2 in IndexedDB)

  Note over C1,C2: Reconnect in Either Order
  C2->>API: POST /api/v1/sync/batch [EVT-2]
  API->>DB: INSERT boarding_claims (ACCEPTED) via unique index
  API-->>C2: Ack EVT-2 (SYNCED)

  C1->>API: POST /api/v1/sync/batch [EVT-1]
  API->>DB: DuplicateKeyException on uq_boarding_accepted_entitlement_leg
  API->>DB: INSERT boarding_claims (CONFLICT_PENDING_REVIEW) + open Review Case
  API-->>C1: Ack EVT-1 (CONFLICT_FLAGGED, caseId)

  Note over C1,API: Lost Response Retry (Idempotent)
  C1->>API: POST /api/v1/sync/batch [EVT-1] (retry)
  API-->>C1: Exact same response (replayed=true, zero extra rows!)

  Sup->>API: GET /api/v1/cases/{caseId}
  API-->>Sup: Device observed_at vs server received_at + all evidence
  Sup->>API: POST /api/v1/cases/{caseId}/resolve
```

## 4. Short Architecture Decision Records (ADRs)

### ADR-001: Why a Modular Monolith?
A single deployable Spring Boot service with strict package boundaries gives ACID transactions across issuance, stock allocation, outbox job enqueueing, boarding claims, and case creation — without distributed transaction overhead, extra network hops, or microservices ops burden. It scales horizontally via stateless replicas backed by PostgreSQL Spring Session.

### ADR-002: Why a PWA Instead of Native Apps?
An installable React + TypeScript PWA runs on Android, iOS, and laptops from a single codebase, caches its shell and verification bundle via Service Worker + IndexedDB, verifies ES256 signatures natively via WebCrypto (`jose`), and supports camera, image import, and keyboard-wedge handheld scanners. The REST API remains reusable for future native clients.

### ADR-003: How a Copied Ticket Differs From an Altered Ticket
- **Altered signature / modified QR payload**: Mathematical verification fails immediately (`ALTERED_SIGNATURE`) in both Java and browser WebCrypto.
- **Altered visible text next to a real QR**: The QR signature still passes! RailSecure therefore renders the **verified signed fields + route-line motif + short visual reference** side-by-side and exposes a dedicated **Print mismatch** review action.
- **Exact photocopy / duplicate home PDF**: Carries identical signed bytes. No software can prove which identical printout came off the printer first. RailSecure detects reuse through one-time per-leg boarding claims, coach-assigned offline mode, controlled counter stock serials, and physical leg-marking cells.

### ADR-004: Reconnection & Retry Discipline
Devices sync in bounded batches (25) with single-active-sender locking, exponential jitter, and per-event acknowledgements. Pending events remain in IndexedDB until durably acknowledged. Re-sending an identical `eventId` returns the committed result (`replayed: true`); reusing an `eventId` with different payload contents fails with HTTP `409 Conflict`.
