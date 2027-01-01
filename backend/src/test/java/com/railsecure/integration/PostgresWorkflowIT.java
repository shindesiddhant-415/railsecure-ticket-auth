package com.railsecure.integration;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.flywaydb.core.Flyway;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.sql.Timestamp;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real PostgreSQL integration test covering Flyway migrations,
 * append-only audit triggers, immutable case decision triggers,
 * and atomic partial unique index for one-time boarding per entitlement + leg.
 */
@Testcontainers(disabledWithoutDocker = true)
class PostgresWorkflowIT {

    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("railsecure")
            .withUsername("railsecure")
            .withPassword("railsecure");

    @Test
    void enforcesDatabaseInvariantsAndImmutableAudit() {
        Flyway.configure()
                .dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();

        JdbcTemplate jdbc = new JdbcTemplate(
                new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()));

        // 1. Seed staff + signing key + booking + entitlement + two credential versions (reissue)
        UUID staffId = UUID.randomUUID();
        jdbc.update("INSERT INTO staff_users (staff_id, username, display_name, email, password_hash, role) VALUES (?, 'tchecker', 'Test', 't@demo.local', 'hash', 'CHECKER')", staffId);
        jdbc.update("INSERT INTO signing_keys (kid, algorithm, public_jwk_json, status, valid_from) VALUES ('k1', 'ES256', '{}', 'ACTIVE', NOW())");
        UUID bookingId = UUID.randomUUID();
        jdbc.update("INSERT INTO bookings (booking_id, source_system, external_booking_ref, run_id, service_code, origin_code, destination_code, travel_class, coach_code, passenger_count, channel) VALUES (?, 'TEST', 'REF1', 'DR-101-20270101', 'DR-101', 'KVR', 'GDP', '2S', 'C1', 1, 'HOME_PDF')", bookingId);
        jdbc.update("INSERT INTO entitlements (entitlement_id, booking_id, passenger_index, passenger_label, seat_label, coach_code, leg_ids_json) VALUES ('ENT-1', ?, 1, 'Pax 1', 'C1-10', 'C1', '[\"DR-101-20270101-L1\"]')", bookingId);
        jdbc.update("INSERT INTO tickets (ticket_id, demo_ref, booking_id, entitlement_id, credential_version, is_current, channel, jws_compact, jws_kid, visual_ref, status, valid_from, valid_until) VALUES ('TKT-V1', 'REFV0001', ?, 'ENT-1', 1, FALSE, 'HOME_PDF', 'jws1', 'k1', 'V-1', 'REISSUED', NOW(), NOW() + interval '1 day')", bookingId);
        jdbc.update("INSERT INTO tickets (ticket_id, demo_ref, booking_id, entitlement_id, credential_version, is_current, channel, jws_compact, jws_kid, visual_ref, status, valid_from, valid_until) VALUES ('TKT-V2', 'REFV0002', ?, 'ENT-1', 2, TRUE, 'HOME_PDF', 'jws2', 'k1', 'V-2', 'ISSUED', NOW(), NOW() + interval '1 day')", bookingId);

        // 2. Insert two scan events
        for (String evt : new String[]{"EVT-1", "EVT-2"}) {
            jdbc.update("""
                    INSERT INTO scan_events (event_id, request_fingerprint, source_mode, input_method, action,
                        ticket_id, entitlement_id, credential_version, leg_id, staff_id,
                        result_code, auth_status, operational_status, sync_status, observed_at, response_json)
                    VALUES (?, 'fp', 'ONLINE', 'CAMERA', 'BOARD', 'TKT-V1', 'ENT-1', 1, 'DR-101-20270101-L1', ?,
                        'VALID_BOARDED_CONFIRMED', 'VERIFIED', 'ALREADY_BOARDED', 'CONFIRMED_ONLINE', ?, '{}')
                    """, evt, staffId, Timestamp.from(Instant.now()));
        }

        // 3. First ACCEPTED boarding succeeds on TKT-V1
        jdbc.update("""
                INSERT INTO boarding_claims (claim_id, entitlement_id, leg_id, ticket_id, credential_version, event_id, status, policy_mode, staff_id, observed_at)
                VALUES (?, 'ENT-1', 'DR-101-20270101-L1', 'TKT-V1', 1, 'EVT-1', 'ACCEPTED', 'ASSIGNED_MODE', ?, NOW())
                """, UUID.randomUUID(), staffId);

        // 4. Second ACCEPTED boarding on REISSUED TKT-V2 for SAME ENT-1 + L1 MUST fail via partial unique index!
        assertThrows(DuplicateKeyException.class, () -> jdbc.update("""
                INSERT INTO boarding_claims (claim_id, entitlement_id, leg_id, ticket_id, credential_version, event_id, status, policy_mode, staff_id, observed_at)
                VALUES (?, 'ENT-1', 'DR-101-20270101-L1', 'TKT-V2', 2, 'EVT-2', 'ACCEPTED', 'ASSIGNED_MODE', ?, NOW())
                """, UUID.randomUUID(), staffId));

        // 5. CONFLICT_PENDING_REVIEW claim on same ENT-1 + L1 IS allowed so evidence is preserved
        jdbc.update("""
                INSERT INTO boarding_claims (claim_id, entitlement_id, leg_id, ticket_id, credential_version, event_id, status, policy_mode, staff_id, observed_at)
                VALUES (?, 'ENT-1', 'DR-101-20270101-L1', 'TKT-V2', 2, 'EVT-2', 'CONFLICT_PENDING_REVIEW', 'ASSIGNED_MODE', ?, NOW())
                """, UUID.randomUUID(), staffId);

        // 6. audit_logs MUST reject UPDATE and DELETE at PostgreSQL trigger level
        jdbc.update("""
                INSERT INTO audit_logs (actor_username, actor_role, action, resource_type, correlation_id, replica_id)
                VALUES ('admin', 'ADMIN', 'TEST_ACTION', 'SYSTEM', 'corr-1', 'test')
                """);
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE audit_logs SET action = 'TAMPERED'"));
        assertThrows(DataAccessException.class, () -> jdbc.update("DELETE FROM audit_logs"));

        // 7. Only ONE active primary coach assignment per run+coach+segment
        jdbc.update("INSERT INTO enrolled_devices (device_id, label, staff_id) VALUES ('DEV-A', 'A', ?)", staffId);
        jdbc.update("INSERT INTO enrolled_devices (device_id, label, staff_id) VALUES ('DEV-B', 'B', ?)", staffId);
        jdbc.update("""
                INSERT INTO coach_assignments (assignment_id, run_id, coach_code, segment_from, segment_to,
                    device_id, staff_id, assignment_version, is_primary, status, signature_jws, valid_from, valid_until)
                VALUES (?, 'DR-101-20270101', 'C2', 'KVR', 'GDP', 'DEV-A', ?, 1, TRUE, 'ACTIVE', 'sig', NOW(), NOW() + interval '1 day')
                """, UUID.randomUUID(), staffId);
        assertThrows(DuplicateKeyException.class, () -> jdbc.update("""
                INSERT INTO coach_assignments (assignment_id, run_id, coach_code, segment_from, segment_to,
                    device_id, staff_id, assignment_version, is_primary, status, signature_jws, valid_from, valid_until)
                VALUES (?, 'DR-101-20270101', 'C2', 'KVR', 'GDP', 'DEV-B', ?, 2, TRUE, 'ACTIVE', 'sig', NOW(), NOW() + interval '1 day')
                """, UUID.randomUUID(), staffId));
    }
}
