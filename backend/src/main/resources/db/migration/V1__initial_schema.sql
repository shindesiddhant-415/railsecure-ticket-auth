-- RailSecure v2 — Core Schema (PostgreSQL)
-- All timestamps stored as TIMESTAMPTZ (UTC). Displayed in Asia/Kolkata (IST) in UI.
-- Independent prototype: DEMO • NOT VALID FOR TRAVEL

-- 1. Identity & Roles
CREATE TABLE staff_users (
    staff_id        UUID PRIMARY KEY,
    username        VARCHAR(64)  NOT NULL UNIQUE,
    display_name    VARCHAR(120) NOT NULL,
    email           VARCHAR(160) NOT NULL UNIQUE,
    password_hash   VARCHAR(120) NOT NULL,
    role            VARCHAR(32)  NOT NULL CHECK (role IN ('ISSUER','CHECKER','SUPERVISOR','ADMIN')),
    active          BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE enrolled_devices (
    device_id       VARCHAR(64)  PRIMARY KEY,
    label           VARCHAR(120) NOT NULL,
    staff_id        UUID         NOT NULL REFERENCES staff_users(staff_id),
    platform        VARCHAR(64)  NOT NULL DEFAULT 'PWA',
    status          VARCHAR(24)  NOT NULL CHECK (status IN ('ACTIVE','REVOKED')) DEFAULT 'ACTIVE',
    revoked_reason  VARCHAR(240),
    revoked_at      TIMESTAMPTZ,
    enrolled_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_seen_at    TIMESTAMPTZ
);
CREATE INDEX idx_devices_staff ON enrolled_devices (staff_id, status);

-- 2. Fleet, Stations, Services, Runs, Legs
CREATE TABLE stations (
    code            VARCHAR(8)   PRIMARY KEY,
    name            VARCHAR(80)  NOT NULL,
    region          VARCHAR(48)  NOT NULL
);

CREATE TABLE services (
    service_code    VARCHAR(16)  PRIMARY KEY,
    service_name    VARCHAR(100) NOT NULL,
    service_type    VARCHAR(24)  NOT NULL CHECK (service_type IN ('RESERVED','UNRESERVED')),
    origin_code     VARCHAR(8)   NOT NULL REFERENCES stations(code),
    destination_code VARCHAR(8)  NOT NULL REFERENCES stations(code),
    coaches_json    TEXT         NOT NULL DEFAULT '["D1","D2","D3"]'
);

CREATE TABLE service_runs (
    run_id          VARCHAR(48)  PRIMARY KEY,
    service_code    VARCHAR(16)  NOT NULL REFERENCES services(service_code),
    journey_date    DATE         NOT NULL,
    departure_at    TIMESTAMPTZ  NOT NULL,
    arrival_at      TIMESTAMPTZ  NOT NULL,
    status          VARCHAR(24)  NOT NULL CHECK (status IN ('SCHEDULED','BOARDING','DEPARTED','COMPLETED','CANCELLED')) DEFAULT 'SCHEDULED'
);
CREATE INDEX idx_runs_service_date ON service_runs (service_code, journey_date);

CREATE TABLE journey_legs (
    leg_id          VARCHAR(64)  PRIMARY KEY,
    run_id          VARCHAR(48)  NOT NULL REFERENCES service_runs(run_id),
    leg_seq         INTEGER      NOT NULL,
    from_code       VARCHAR(8)   NOT NULL REFERENCES stations(code),
    to_code         VARCHAR(8)   NOT NULL REFERENCES stations(code),
    departs_at      TIMESTAMPTZ  NOT NULL,
    arrives_at      TIMESTAMPTZ  NOT NULL,
    UNIQUE (run_id, leg_seq)
);

-- 3. Shifts & Coach Assignments
CREATE TABLE shifts (
    shift_id        VARCHAR(64)  PRIMARY KEY,
    staff_id        UUID         NOT NULL REFERENCES staff_users(staff_id),
    device_id       VARCHAR(64)  REFERENCES enrolled_devices(device_id),
    service_code    VARCHAR(16)  NOT NULL REFERENCES services(service_code),
    run_id          VARCHAR(48)  NOT NULL REFERENCES service_runs(run_id),
    policy_mode     VARCHAR(32)  NOT NULL CHECK (policy_mode IN ('ASSIGNED_MODE','UNRESTRICTED_BASELINE')) DEFAULT 'ASSIGNED_MODE',
    starts_at       TIMESTAMPTZ  NOT NULL,
    ends_at         TIMESTAMPTZ  NOT NULL,
    status          VARCHAR(24)  NOT NULL CHECK (status IN ('ACTIVE','ENDED','REVOKED')) DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_shifts_staff_status ON shifts (staff_id, status);

CREATE TABLE coach_assignments (
    assignment_id       UUID PRIMARY KEY,
    run_id              VARCHAR(48)  NOT NULL REFERENCES service_runs(run_id),
    coach_code          VARCHAR(16)  NOT NULL,
    segment_from        VARCHAR(8)   NOT NULL REFERENCES stations(code),
    segment_to          VARCHAR(8)   NOT NULL REFERENCES stations(code),
    device_id           VARCHAR(64)  NOT NULL REFERENCES enrolled_devices(device_id),
    staff_id            UUID         NOT NULL REFERENCES staff_users(staff_id),
    assignment_version  INTEGER      NOT NULL,
    policy_mode         VARCHAR(32)  NOT NULL CHECK (policy_mode IN ('ASSIGNED_MODE','UNRESTRICTED_BASELINE')) DEFAULT 'ASSIGNED_MODE',
    is_primary          BOOLEAN      NOT NULL DEFAULT TRUE,
    status              VARCHAR(24)  NOT NULL CHECK (status IN ('ACTIVE','HANDED_OVER','REVOKED','SUPERVISOR_EXCEPTION')) DEFAULT 'ACTIVE',
    signature_jws       TEXT         NOT NULL,
    valid_from          TIMESTAMPTZ  NOT NULL,
    valid_until         TIMESTAMPTZ  NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    reason              VARCHAR(240)
);
-- Only one ACTIVE primary assignment per run + coach + segment
CREATE UNIQUE INDEX uq_active_primary_coach
    ON coach_assignments (run_id, coach_code, segment_from, segment_to)
    WHERE status = 'ACTIVE' AND is_primary = TRUE;
CREATE INDEX idx_coach_assignments_device ON coach_assignments (device_id, status);

-- 4. Signing Key Metadata (public keys ONLY — private keys never stored in DB)
CREATE TABLE signing_keys (
    kid             VARCHAR(64)  PRIMARY KEY,
    algorithm       VARCHAR(16)  NOT NULL CHECK (algorithm = 'ES256'),
    public_jwk_json TEXT         NOT NULL,
    status          VARCHAR(24)  NOT NULL CHECK (status IN ('ACTIVE','VERIFY_ONLY','REVOKED')) DEFAULT 'ACTIVE',
    valid_from      TIMESTAMPTZ  NOT NULL,
    valid_until     TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    notes           VARCHAR(240)
);

-- 5. Bookings, Entitlements, Stock, Tickets, Issuance Idempotency & Outbox
CREATE TABLE bookings (
    booking_id              UUID PRIMARY KEY,
    source_system           VARCHAR(48)  NOT NULL,
    external_booking_ref    VARCHAR(64)  NOT NULL,
    run_id                  VARCHAR(48)  NOT NULL REFERENCES service_runs(run_id),
    service_code            VARCHAR(16)  NOT NULL REFERENCES services(service_code),
    origin_code             VARCHAR(8)   NOT NULL REFERENCES stations(code),
    destination_code        VARCHAR(8)   NOT NULL REFERENCES stations(code),
    travel_class            VARCHAR(16)  NOT NULL,
    coach_code              VARCHAR(16)  NOT NULL,
    passenger_count         INTEGER      NOT NULL CHECK (passenger_count >= 1 AND passenger_count <= 6),
    channel                 VARCHAR(24)  NOT NULL CHECK (channel IN ('COUNTER_PAPER','HOME_PDF')),
    created_by_staff_id     UUID         REFERENCES staff_users(staff_id),
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (source_system, external_booking_ref)
);

CREATE TABLE entitlements (
    entitlement_id      VARCHAR(48)  PRIMARY KEY,
    booking_id          UUID         NOT NULL REFERENCES bookings(booking_id),
    passenger_index     INTEGER      NOT NULL,
    passenger_label     VARCHAR(64)  NOT NULL,
    seat_label          VARCHAR(24)  NOT NULL,
    coach_code          VARCHAR(16)  NOT NULL,
    leg_ids_json        TEXT         NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (booking_id, passenger_index)
);
CREATE INDEX idx_entitlements_booking ON entitlements (booking_id);

CREATE TABLE counter_stock (
    stock_serial        VARCHAR(32)  PRIMARY KEY,
    batch_code          VARCHAR(32)  NOT NULL,
    status              VARCHAR(24)  NOT NULL CHECK (status IN ('AVAILABLE','ISSUED','DAMAGED','VOIDED')) DEFAULT 'AVAILABLE',
    ticket_id           VARCHAR(48),
    updated_by_staff_id UUID         REFERENCES staff_users(staff_id),
    reason              VARCHAR(240),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_stock_status ON counter_stock (status);

CREATE TABLE tickets (
    ticket_id               VARCHAR(48)  PRIMARY KEY,
    demo_ref                VARCHAR(16)  NOT NULL UNIQUE,
    booking_id              UUID         NOT NULL REFERENCES bookings(booking_id),
    entitlement_id          VARCHAR(48)  NOT NULL REFERENCES entitlements(entitlement_id),
    credential_version      INTEGER      NOT NULL CHECK (credential_version >= 1),
    is_current              BOOLEAN      NOT NULL DEFAULT TRUE,
    channel                 VARCHAR(24)  NOT NULL CHECK (channel IN ('COUNTER_PAPER','HOME_PDF')),
    stock_serial            VARCHAR(32)  UNIQUE REFERENCES counter_stock(stock_serial),
    jws_compact             TEXT         NOT NULL,
    jws_kid                 VARCHAR(64)  NOT NULL REFERENCES signing_keys(kid),
    visual_ref              VARCHAR(16)  NOT NULL,
    status                  VARCHAR(24)  NOT NULL CHECK (status IN ('ISSUED','CANCELLED','REISSUED')) DEFAULT 'ISSUED',
    pdf_status              VARCHAR(24)  NOT NULL CHECK (pdf_status IN ('NOT_APPLICABLE','PDF_PENDING','READY_TO_PRINT','PRINT_FAILED')) DEFAULT 'NOT_APPLICABLE',
    pdf_path                VARCHAR(260),
    pdf_error               VARCHAR(240),
    print_count             INTEGER      NOT NULL DEFAULT 0,
    valid_from              TIMESTAMPTZ  NOT NULL,
    valid_until             TIMESTAMPTZ  NOT NULL,
    cancel_reason           VARCHAR(240),
    cancelled_at            TIMESTAMPTZ,
    cancelled_by_staff_id   UUID         REFERENCES staff_users(staff_id),
    reissued_from_ticket_id VARCHAR(48)  REFERENCES tickets(ticket_id),
    reissue_reason          VARCHAR(240),
    issued_by_staff_id      UUID         REFERENCES staff_users(staff_id),
    issued_at               TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    patch_enrolled          BOOLEAN      NOT NULL DEFAULT FALSE,
    patch_reference_hash    VARCHAR(128),
    UNIQUE (entitlement_id, credential_version)
);
CREATE UNIQUE INDEX uq_current_ticket_per_entitlement
    ON tickets (entitlement_id) WHERE is_current = TRUE;
CREATE INDEX idx_tickets_booking ON tickets (booking_id);
CREATE INDEX idx_tickets_status ON tickets (status, issued_at DESC);
CREATE INDEX idx_tickets_issued_at ON tickets (issued_at DESC);

ALTER TABLE counter_stock
    ADD CONSTRAINT fk_stock_ticket FOREIGN KEY (ticket_id) REFERENCES tickets(ticket_id);

CREATE TABLE issuance_requests (
    idempotency_key     VARCHAR(128) PRIMARY KEY,
    source_system       VARCHAR(48)  NOT NULL,
    external_booking_ref VARCHAR(64) NOT NULL,
    operation           VARCHAR(24)  NOT NULL CHECK (operation IN ('ISSUE','REISSUE','CANCEL')),
    request_fingerprint VARCHAR(64)  NOT NULL,
    status              VARCHAR(24)  NOT NULL CHECK (status IN ('PENDING','COMPLETED','FAILED')) DEFAULT 'PENDING',
    booking_id          UUID         REFERENCES bookings(booking_id),
    response_json       TEXT,
    error_message       VARCHAR(300),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE outbox_jobs (
    job_id          UUID PRIMARY KEY,
    job_type        VARCHAR(32)  NOT NULL CHECK (job_type IN ('RENDER_HOME_PDF')),
    aggregate_id    VARCHAR(64)  NOT NULL,
    payload_json    TEXT         NOT NULL,
    status          VARCHAR(24)  NOT NULL CHECK (status IN ('PENDING','PROCESSING','COMPLETED','FAILED')) DEFAULT 'PENDING',
    attempts        INTEGER      NOT NULL DEFAULT 0,
    max_attempts    INTEGER      NOT NULL DEFAULT 5,
    next_retry_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_error      VARCHAR(400),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (job_type, aggregate_id)
);
CREATE INDEX idx_outbox_pending ON outbox_jobs (status, next_retry_at) WHERE status IN ('PENDING','FAILED');

-- 6. Verification Bundles, Scan Events, Sync Receipts & Boarding Claims
CREATE TABLE verification_bundles (
    bundle_version  VARCHAR(64)  PRIMARY KEY,
    shift_id        VARCHAR(64)  REFERENCES shifts(shift_id),
    device_id       VARCHAR(64)  NOT NULL REFERENCES enrolled_devices(device_id),
    staff_id        UUID         NOT NULL REFERENCES staff_users(staff_id),
    run_id          VARCHAR(48)  NOT NULL REFERENCES service_runs(run_id),
    issued_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at      TIMESTAMPTZ  NOT NULL,
    bundle_sha256   VARCHAR(64)  NOT NULL
);

CREATE TABLE sync_batches (
    batch_id        VARCHAR(64)  PRIMARY KEY,
    device_id       VARCHAR(64)  NOT NULL REFERENCES enrolled_devices(device_id),
    staff_id        UUID         NOT NULL REFERENCES staff_users(staff_id),
    event_count     INTEGER      NOT NULL,
    accepted_count  INTEGER      NOT NULL DEFAULT 0,
    rejected_count  INTEGER      NOT NULL DEFAULT 0,
    conflict_count  INTEGER      NOT NULL DEFAULT 0,
    replica_id      VARCHAR(48)  NOT NULL,
    received_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE scan_events (
    event_id            VARCHAR(64)  PRIMARY KEY,
    request_fingerprint VARCHAR(64)  NOT NULL,
    source_mode         VARCHAR(16)  NOT NULL CHECK (source_mode IN ('ONLINE','OFFLINE_SYNC')),
    input_method        VARCHAR(24)  NOT NULL CHECK (input_method IN ('CAMERA','IMAGE_IMPORT','HANDHELD','MANUAL_REF','FIXTURE')),
    action              VARCHAR(24)  NOT NULL CHECK (action IN ('INSPECT','BOARD','PRINT_MISMATCH','CANNOT_READ')),
    ticket_id           VARCHAR(48),
    entitlement_id      VARCHAR(48),
    credential_version  INTEGER,
    leg_id              VARCHAR(64),
    run_id              VARCHAR(48),
    shift_id            VARCHAR(64),
    device_id           VARCHAR(64),
    staff_id            UUID         NOT NULL REFERENCES staff_users(staff_id),
    bundle_version      VARCHAR(64),
    assignment_version  INTEGER,
    policy_mode         VARCHAR(32),
    result_code         VARCHAR(48)  NOT NULL,
    auth_status         VARCHAR(32)  NOT NULL,
    operational_status  VARCHAR(32)  NOT NULL,
    sync_status         VARCHAR(24)  NOT NULL,
    physical_mark_status VARCHAR(32),
    patch_status        VARCHAR(32)  NOT NULL DEFAULT 'PHYSICAL_CHECK_UNAVAILABLE',
    patch_score         DOUBLE PRECISION,
    notes               VARCHAR(400),
    observed_at         TIMESTAMPTZ  NOT NULL,
    received_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    clock_skew_ms       BIGINT       NOT NULL DEFAULT 0,
    latency_ms          INTEGER,
    response_json       TEXT         NOT NULL,
    case_id             UUID
);
CREATE INDEX idx_scan_events_entitlement_leg ON scan_events (entitlement_id, leg_id, received_at DESC);
CREATE INDEX idx_scan_events_ticket ON scan_events (ticket_id, received_at DESC);
CREATE INDEX idx_scan_events_received ON scan_events (received_at DESC);
CREATE INDEX idx_scan_events_device ON scan_events (device_id, received_at DESC);

CREATE TABLE boarding_claims (
    claim_id            UUID PRIMARY KEY,
    entitlement_id      VARCHAR(48)  NOT NULL REFERENCES entitlements(entitlement_id),
    leg_id              VARCHAR(64)  NOT NULL REFERENCES journey_legs(leg_id),
    ticket_id           VARCHAR(48)  NOT NULL REFERENCES tickets(ticket_id),
    credential_version  INTEGER      NOT NULL,
    event_id            VARCHAR(64)  NOT NULL UNIQUE REFERENCES scan_events(event_id),
    status              VARCHAR(32)  NOT NULL CHECK (status IN ('ACCEPTED','PROVISIONAL','CONFLICT_PENDING_REVIEW','REJECTED','SUPERSEDED')),
    policy_mode         VARCHAR(32)  NOT NULL,
    assignment_version  INTEGER,
    device_id           VARCHAR(64),
    staff_id            UUID         NOT NULL REFERENCES staff_users(staff_id),
    shift_id            VARCHAR(64),
    observed_at         TIMESTAMPTZ  NOT NULL,
    received_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    mark_confirmed      BOOLEAN      NOT NULL DEFAULT FALSE,
    mark_status         VARCHAR(32),
    resolution_notes    VARCHAR(400)
);
-- CRITICAL INVARIANT: At most ONE accepted boarding per stable entitlement + journey leg across EVERY credential reissue!
CREATE UNIQUE INDEX uq_boarding_accepted_entitlement_leg
    ON boarding_claims (entitlement_id, leg_id)
    WHERE status = 'ACCEPTED';
CREATE INDEX idx_boarding_claims_lookup ON boarding_claims (entitlement_id, leg_id, status);

-- 7. Cases & Immutable Decision History
CREATE TABLE review_cases (
    case_id                 UUID PRIMARY KEY,
    case_number             VARCHAR(24)  NOT NULL UNIQUE,
    reason                  VARCHAR(48)  NOT NULL CHECK (reason IN (
                                'DUPLICATE_BOARDING_CONFLICT',
                                'PRINT_MISMATCH',
                                'UNREADABLE_TICKET',
                                'PHYSICAL_MARK_ANOMALY',
                                'CANCELLATION_RACE',
                                'REVOKED_OR_STALE_DEVICE',
                                'CLOCK_ANOMALY',
                                'ALTERED_SIGNATURE',
                                'MANUAL_ESCALATION',
                                'REISSUED_CREDENTIAL_USED'
                            )),
    severity                VARCHAR(16)  NOT NULL CHECK (severity IN ('LOW','MEDIUM','HIGH')) DEFAULT 'MEDIUM',
    status                  VARCHAR(24)  NOT NULL CHECK (status IN ('OPEN','IN_REVIEW','RESOLVED','REOPENED')) DEFAULT 'OPEN',
    service_code            VARCHAR(16),
    run_id                  VARCHAR(48),
    shift_id                VARCHAR(64),
    ticket_id               VARCHAR(48),
    entitlement_id          VARCHAR(48),
    leg_id                  VARCHAR(64),
    summary                 VARCHAR(400) NOT NULL,
    assigned_to_staff_id    UUID         REFERENCES staff_users(staff_id),
    resolution_outcome      VARCHAR(48),
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    resolved_at             TIMESTAMPTZ
);
CREATE INDEX idx_cases_status_reason ON review_cases (status, reason, updated_at DESC);
CREATE INDEX idx_cases_entitlement_leg ON review_cases (entitlement_id, leg_id);
CREATE INDEX idx_cases_service_shift ON review_cases (service_code, shift_id);

CREATE TABLE case_decisions (
    decision_id     UUID PRIMARY KEY,
    case_id         UUID         NOT NULL REFERENCES review_cases(case_id),
    actor_staff_id  UUID         NOT NULL REFERENCES staff_users(staff_id),
    action          VARCHAR(32)  NOT NULL CHECK (action IN ('CREATED','EVENT_LINKED','ASSIGNED','ANNOTATED','RESOLVED','REOPENED')),
    previous_status VARCHAR(24),
    new_status      VARCHAR(24)  NOT NULL,
    outcome         VARCHAR(48),
    reason          VARCHAR(240) NOT NULL,
    notes           VARCHAR(1000),
    correlation_id  VARCHAR(64),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_case_decisions_case ON case_decisions (case_id, created_at ASC);

-- 8. Append-only Audit Log
CREATE TABLE audit_logs (
    audit_id        BIGSERIAL PRIMARY KEY,
    actor_staff_id  UUID,
    actor_username  VARCHAR(64)  NOT NULL,
    actor_role      VARCHAR(32)  NOT NULL,
    action          VARCHAR(64)  NOT NULL,
    resource_type   VARCHAR(48)  NOT NULL,
    resource_id     VARCHAR(80),
    reason          VARCHAR(240),
    metadata_json   TEXT         NOT NULL DEFAULT '{}',
    correlation_id  VARCHAR(64)  NOT NULL,
    replica_id      VARCHAR(48)  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_audit_logs_created ON audit_logs (created_at DESC);
CREATE INDEX idx_audit_logs_resource ON audit_logs (resource_type, resource_id);
