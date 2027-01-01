package com.railsecure.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.railsecure.audit.AuditService;
import com.railsecure.common.ApiException;
import com.railsecure.common.RailSecureProperties;
import com.railsecure.common.TimeUtil;
import com.railsecure.identity.StaffPrincipal;
import com.railsecure.identity.StaffUserDetailsService;
import com.railsecure.ticketing.SigningKeyService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class ShiftAndAssignmentService {

    public record ShiftView(
            String shiftId,
            UUID staffId,
            String staffUsername,
            String deviceId,
            String serviceCode,
            String runId,
            String policyMode,
            Instant startsAt,
            Instant endsAt,
            String status
    ) {}

    public record CoachAssignmentView(
            UUID assignmentId,
            String runId,
            String coachCode,
            String segmentFrom,
            String segmentTo,
            String deviceId,
            UUID staffId,
            String staffUsername,
            int assignmentVersion,
            String policyMode,
            boolean isPrimary,
            String status,
            String signatureJws,
            Instant validFrom,
            Instant validUntil,
            String reason
    ) {}

    public record BundleTicketState(
            String ticketId,
            String entitlementId,
            int credentialVersion,
            boolean isCurrent,
            String status,
            String cancelReason
    ) {}

    public record BundleBoardingState(
            String entitlementId,
            String legId,
            String status,
            Instant observedAt,
            String deviceId
    ) {}

    public record VerificationBundle(
            String bundleVersion,
            String issuer,
            String audience,
            String operatorName,
            String disclaimer,
            Instant issuedAt,
            Instant expiresAt,
            int clockSkewToleranceSeconds,
            ShiftView shift,
            List<CoachAssignmentView> assignments,
            List<SigningKeyService.SigningKeyMeta> publicKeys,
            List<String> revokedDeviceIds,
            List<BundleTicketState> knownCancellations,
            List<BundleBoardingState> knownBoardings,
            List<String> runLegIds,
            String serviceType,
            String bundleSha256
    ) {}

    private final JdbcTemplate jdbc;
    private final SigningKeyService signing;
    private final StaffUserDetailsService staffService;
    private final AuditService audit;
    private final ObjectMapper mapper;
    private final RailSecureProperties props;

    public ShiftAndAssignmentService(JdbcTemplate jdbc,
                                     SigningKeyService signing,
                                     StaffUserDetailsService staffService,
                                     AuditService audit,
                                     ObjectMapper mapper,
                                     RailSecureProperties props) {
        this.jdbc = jdbc;
        this.signing = signing;
        this.staffService = staffService;
        this.audit = audit;
        this.mapper = mapper;
        this.props = props;
    }

    @Transactional
    public ShiftView startOrUpdateShift(String deviceId, String runId, String policyMode, StaffPrincipal actor) {
        var dev = staffService.findDevice(deviceId)
                .orElseThrow(() -> ApiException.badRequest("DEVICE_NOT_ENROLLED", "Enroll this device before preparing a shift."));
        if ("REVOKED".equals(dev.status())) {
            throw ApiException.forbidden("DEVICE_REVOKED", "This device has been revoked and cannot prepare an offline shift.");
        }
        String mode = "UNRESTRICTED_BASELINE".equals(policyMode) ? "UNRESTRICTED_BASELINE" : "ASSIGNED_MODE";

        List<String> svcCodes = jdbc.queryForList("SELECT service_code FROM service_runs WHERE run_id = ?", String.class, runId);
        if (svcCodes.isEmpty()) {
            throw ApiException.notFound("RUN_NOT_FOUND", "Service run not found.");
        }
        String serviceCode = svcCodes.getFirst();

        String shiftId = "SHF-" + serviceCode + "-" + deviceId.substring(0, Math.min(6, deviceId.length())).toUpperCase()
                + "-" + (System.currentTimeMillis() % 100000);
        Instant now = Instant.now();
        Instant ends = now.plus(props.bundleTtlMinutes(), ChronoUnit.MINUTES);

        jdbc.update("UPDATE shifts SET status = 'ENDED' WHERE staff_id = ? AND device_id = ? AND status = 'ACTIVE'",
                actor.staffId(), deviceId);

        jdbc.update("""
                INSERT INTO shifts (shift_id, staff_id, device_id, service_code, run_id, policy_mode, starts_at, ends_at, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE')
                """, shiftId, actor.staffId(), deviceId, serviceCode, runId, mode,
                Timestamp.from(now), Timestamp.from(ends));

        audit.record(actor.staffId(), actor.username(), actor.role(),
                "SHIFT_PREPARED", "SHIFT", shiftId, "Prepared shift for " + runId + " (" + mode + ")",
                Map.of("deviceId", deviceId, "policyMode", mode));

        return new ShiftView(shiftId, actor.staffId(), actor.username(), deviceId, serviceCode, runId, mode, now, ends, "ACTIVE");
    }

    @Transactional
    public CoachAssignmentView assignCoach(String runId,
                                           String coachCode,
                                           String segmentFrom,
                                           String segmentTo,
                                           String deviceId,
                                           UUID staffId,
                                           String policyMode,
                                           boolean supervisorException,
                                           String reason,
                                           StaffPrincipal actor) {
        var dev = staffService.findDevice(deviceId)
                .orElseThrow(() -> ApiException.notFound("DEVICE_NOT_FOUND", "Device not enrolled."));
        if ("REVOKED".equals(dev.status())) {
            throw ApiException.conflict("DEVICE_REVOKED", "Cannot assign a revoked device.");
        }

        Integer maxVer = jdbc.queryForObject("""
                SELECT COALESCE(MAX(assignment_version), 0)
                FROM coach_assignments
                WHERE run_id = ? AND coach_code = ? AND segment_from = ? AND segment_to = ?
                """, Integer.class, runId, coachCode, segmentFrom, segmentTo);
        int nextVer = (maxVer == null ? 0 : maxVer) + 1;

        String status = supervisorException ? "SUPERVISOR_EXCEPTION" : "ACTIVE";
        if (!supervisorException) {
            jdbc.update("""
                    UPDATE coach_assignments
                    SET status = 'HANDED_OVER', reason = ?
                    WHERE run_id = ? AND coach_code = ? AND segment_from = ? AND segment_to = ?
                      AND status = 'ACTIVE' AND is_primary = TRUE
                    """, "Handed over to v" + nextVer + ": " + reason, runId, coachCode, segmentFrom, segmentTo);
        }

        UUID assignmentId = UUID.randomUUID();
        Instant now = Instant.now();
        Instant until = now.plus(props.bundleTtlMinutes(), ChronoUnit.MINUTES);
        String mode = "UNRESTRICTED_BASELINE".equals(policyMode) ? "UNRESTRICTED_BASELINE" : "ASSIGNED_MODE";

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", props.issuer());
        claims.put("aud", props.audience());
        claims.put("kind", "coach-assignment-v2");
        claims.put("aid", assignmentId.toString());
        claims.put("run", runId);
        claims.put("cch", coachCode);
        claims.put("from", segmentFrom);
        claims.put("to", segmentTo);
        claims.put("dev", deviceId);
        claims.put("stf", staffId.toString());
        claims.put("aver", nextVer);
        claims.put("mode", mode);
        claims.put("exc", supervisorException);
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", until.getEpochSecond());

        String jws;
        try {
            jws = signing.signClaimsJson(mapper.writeValueAsString(claims));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to sign coach assignment", e);
        }

        jdbc.update("""
                INSERT INTO coach_assignments (
                    assignment_id, run_id, coach_code, segment_from, segment_to,
                    device_id, staff_id, assignment_version, policy_mode, is_primary,
                    status, signature_jws, valid_from, valid_until, reason
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, assignmentId, runId, coachCode, segmentFrom, segmentTo,
                deviceId, staffId, nextVer, mode, !supervisorException,
                status, jws, Timestamp.from(now), Timestamp.from(until), reason);

        audit.record(actor.staffId(), actor.username(), actor.role(),
                supervisorException ? "COACH_SUPERVISOR_EXCEPTION" : "COACH_ASSIGNED",
                "COACH_ASSIGNMENT", assignmentId.toString(), reason,
                Map.of("runId", runId, "coach", coachCode, "deviceId", deviceId, "version", nextVer));

        return listAssignments(runId).stream().filter(a -> a.assignmentId().equals(assignmentId)).findFirst().orElseThrow();
    }

    public List<CoachAssignmentView> listAssignments(String runId) {
        String base = """
                SELECT a.assignment_id, a.run_id, a.coach_code, a.segment_from, a.segment_to,
                       a.device_id, a.staff_id, s.username AS staff_username,
                       a.assignment_version, a.policy_mode, a.is_primary, a.status,
                       a.signature_jws, a.valid_from, a.valid_until, a.reason
                FROM coach_assignments a
                JOIN staff_users s ON s.staff_id = a.staff_id
                """;
        if (runId != null && !runId.isBlank()) {
            return jdbc.query(base + " WHERE a.run_id = ? ORDER BY a.created_at DESC", (rs, i) -> mapAssignment(rs), runId);
        }
        return jdbc.query(base + " ORDER BY a.created_at DESC LIMIT 100", (rs, i) -> mapAssignment(rs));
    }

    public List<ShiftView> listShifts() {
        return jdbc.query("""
                SELECT sh.shift_id, sh.staff_id, s.username AS staff_username, sh.device_id,
                       sh.service_code, sh.run_id, sh.policy_mode, sh.starts_at, sh.ends_at, sh.status
                FROM shifts sh
                JOIN staff_users s ON s.staff_id = sh.staff_id
                ORDER BY sh.created_at DESC LIMIT 80
                """, (rs, i) -> new ShiftView(
                rs.getString("shift_id"),
                rs.getObject("staff_id", UUID.class),
                rs.getString("staff_username"),
                rs.getString("device_id"),
                rs.getString("service_code"),
                rs.getString("run_id"),
                rs.getString("policy_mode"),
                rs.getTimestamp("starts_at").toInstant(),
                rs.getTimestamp("ends_at").toInstant(),
                rs.getString("status")
        ));
    }

    @Transactional
    public VerificationBundle buildBundle(String deviceId, String runId, String policyMode, StaffPrincipal actor) {
        ShiftView shift = startOrUpdateShift(deviceId, runId, policyMode, actor);
        List<CoachAssignmentView> assignments = listAssignments(runId).stream()
                .filter(a -> "ACTIVE".equals(a.status()) || "SUPERVISOR_EXCEPTION".equals(a.status()))
                .toList();
        List<SigningKeyService.SigningKeyMeta> keys = signing.listKeys().stream()
                .filter(k -> !"REVOKED".equals(k.status()))
                .toList();
        List<String> revokedDevices = jdbc.queryForList(
                "SELECT device_id FROM enrolled_devices WHERE status = 'REVOKED'", String.class);

        // Include only cancellations and boardings for the assigned run (data minimization!)
        List<BundleTicketState> cancellations = jdbc.query("""
                SELECT t.ticket_id, t.entitlement_id, t.credential_version, t.is_current, t.status, t.cancel_reason
                FROM tickets t
                JOIN bookings b ON b.booking_id = t.booking_id
                WHERE b.run_id = ? AND (t.status IN ('CANCELLED','REISSUED') OR t.is_current = FALSE)
                """, (rs, i) -> new BundleTicketState(
                rs.getString("ticket_id"),
                rs.getString("entitlement_id"),
                rs.getInt("credential_version"),
                rs.getBoolean("is_current"),
                rs.getString("status"),
                rs.getString("cancel_reason")
        ), runId);

        List<BundleBoardingState> boardings = jdbc.query("""
                SELECT bc.entitlement_id, bc.leg_id, bc.status, bc.observed_at, bc.device_id
                FROM boarding_claims bc
                JOIN journey_legs jl ON jl.leg_id = bc.leg_id
                WHERE jl.run_id = ? AND bc.status IN ('ACCEPTED','PROVISIONAL')
                """, (rs, i) -> new BundleBoardingState(
                rs.getString("entitlement_id"),
                rs.getString("leg_id"),
                rs.getString("status"),
                rs.getTimestamp("observed_at").toInstant(),
                rs.getString("device_id")
        ), runId);

        List<String> runLegIds = jdbc.queryForList(
                "SELECT leg_id FROM journey_legs WHERE run_id = ? ORDER BY leg_seq", String.class, runId);
        String serviceType = jdbc.queryForObject(
                "SELECT s.service_type FROM services s JOIN service_runs r ON r.service_code = s.service_code WHERE r.run_id = ?",
                String.class, runId);

        Instant now = Instant.now();
        Instant expires = now.plus(props.bundleTtlMinutes(), ChronoUnit.MINUTES);
        String bundleVersion = "BND-" + runId + "-" + now.getEpochSecond();
        String sha = TimeUtil.sha256Hex(bundleVersion + "|" + cancellations.size() + "|" + boardings.size() + "|" + keys.size());

        jdbc.update("""
                INSERT INTO verification_bundles (bundle_version, shift_id, device_id, staff_id, run_id, issued_at, expires_at, bundle_sha256)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, bundleVersion, shift.shiftId(), deviceId, actor.staffId(), runId,
                Timestamp.from(now), Timestamp.from(expires), sha);

        return new VerificationBundle(
                bundleVersion, props.issuer(), props.audience(), props.operatorName(), props.disclaimer(),
                now, expires, props.clockSkewSeconds(), shift, assignments, keys, revokedDevices,
                cancellations, boardings, runLegIds, serviceType, sha
        );
    }

    private CoachAssignmentView mapAssignment(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new CoachAssignmentView(
                rs.getObject("assignment_id", UUID.class),
                rs.getString("run_id"),
                rs.getString("coach_code"),
                rs.getString("segment_from"),
                rs.getString("segment_to"),
                rs.getString("device_id"),
                rs.getObject("staff_id", UUID.class),
                rs.getString("staff_username"),
                rs.getInt("assignment_version"),
                rs.getString("policy_mode"),
                rs.getBoolean("is_primary"),
                rs.getString("status"),
                rs.getString("signature_jws"),
                rs.getTimestamp("valid_from").toInstant(),
                rs.getTimestamp("valid_until").toInstant(),
                rs.getString("reason")
        );
    }
}
