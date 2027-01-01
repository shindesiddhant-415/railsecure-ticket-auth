package com.railsecure.cases;

import com.railsecure.audit.AuditService;
import com.railsecure.common.ApiException;
import com.railsecure.common.CorrelationIdFilter;
import com.railsecure.identity.StaffPrincipal;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
public class CasesService {

    public record CaseView(
            UUID caseId,
            String caseNumber,
            String reason,
            String severity,
            String status,
            String serviceCode,
            String runId,
            String shiftId,
            String ticketId,
            String entitlementId,
            String legId,
            String summary,
            UUID assignedToStaffId,
            String assignedToUsername,
            String resolutionOutcome,
            Instant createdAt,
            Instant updatedAt,
            Instant resolvedAt
    ) {}

    public record DecisionView(
            UUID decisionId,
            UUID caseId,
            UUID actorStaffId,
            String actorUsername,
            String action,
            String previousStatus,
            String newStatus,
            String outcome,
            String reason,
            String notes,
            String correlationId,
            Instant createdAt
    ) {}

    public record ClaimTimelineItem(
            UUID claimId,
            String ticketId,
            int credentialVersion,
            String eventId,
            String status,
            String policyMode,
            Integer assignmentVersion,
            String deviceId,
            String staffUsername,
            Instant observedAt,
            Instant receivedAt,
            boolean markConfirmed,
            String markStatus
    ) {}

    public record ScanTimelineItem(
            String eventId,
            String sourceMode,
            String inputMethod,
            String action,
            String ticketId,
            Integer credentialVersion,
            String legId,
            String deviceId,
            String staffUsername,
            String resultCode,
            String authStatus,
            String operationalStatus,
            String syncStatus,
            String physicalMarkStatus,
            String patchStatus,
            Double patchScore,
            String notes,
            Instant observedAt,
            Instant receivedAt,
            long clockSkewMs
    ) {}

    public record CaseDetailResponse(
            CaseView caseInfo,
            List<DecisionView> decisions,
            List<ClaimTimelineItem> claims,
            List<ScanTimelineItem> scans
    ) {}

    private final JdbcTemplate jdbc;
    private final AuditService audit;

    public CasesService(JdbcTemplate jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional
    public UUID openOrLinkCase(String reason,
                               String severity,
                               String serviceCode,
                               String runId,
                               String shiftId,
                               String ticketId,
                               String entitlementId,
                               String legId,
                               String summary,
                               StaffPrincipal actor,
                               String linkNotes) {
        // For duplicate boarding conflicts on the same entitlement+leg, link to ONE open/in-review case
        if ("DUPLICATE_BOARDING_CONFLICT".equals(reason) && entitlementId != null && legId != null) {
            List<UUID> existing = jdbc.queryForList("""
                    SELECT case_id FROM review_cases
                    WHERE reason = 'DUPLICATE_BOARDING_CONFLICT'
                      AND entitlement_id = ? AND leg_id = ?
                      AND status IN ('OPEN','IN_REVIEW','REOPENED')
                    ORDER BY created_at DESC LIMIT 1
                    """, UUID.class, entitlementId, legId);
            if (!existing.isEmpty()) {
                UUID cid = existing.getFirst();
                jdbc.update("UPDATE review_cases SET updated_at = NOW(), severity = 'HIGH' WHERE case_id = ?", cid);
                insertDecision(cid, actor.staffId(), "EVENT_LINKED", null, "OPEN",
                        null, "Linked additional conflicting boarding evidence", linkNotes);
                return cid;
            }
        }

        UUID caseId = UUID.randomUUID();
        String caseNumber = "RS-C-" + (10000 + Math.abs(caseId.hashCode() % 90000));
        jdbc.update("""
                INSERT INTO review_cases (
                    case_id, case_number, reason, severity, status,
                    service_code, run_id, shift_id, ticket_id, entitlement_id, leg_id, summary
                ) VALUES (?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?, ?)
                """, caseId, caseNumber, reason, severity, serviceCode, runId, shiftId,
                ticketId, entitlementId, legId, truncate(summary, 390));

        insertDecision(caseId, actor.staffId(), "CREATED", null, "OPEN",
                null, "Case opened automatically: " + reason, linkNotes);

        audit.record(actor.staffId(), actor.username(), actor.role(),
                "CASE_CREATED", "CASE", caseId.toString(), reason,
                Map.of("caseNumber", caseNumber, "entitlementId", Objects.toString(entitlementId, "")));
        return caseId;
    }

    public List<CaseView> listCases(String status, String reason, String serviceCode, String shiftId, int limit) {
        int safe = Math.min(Math.max(limit, 1), 100);
        StringBuilder sql = new StringBuilder("""
                SELECT c.case_id, c.case_number, c.reason, c.severity, c.status,
                       c.service_code, c.run_id, c.shift_id, c.ticket_id, c.entitlement_id, c.leg_id,
                       c.summary, c.assigned_to_staff_id, s.username AS assigned_to_username,
                       c.resolution_outcome, c.created_at, c.updated_at, c.resolved_at
                FROM review_cases c
                LEFT JOIN staff_users s ON s.staff_id = c.assigned_to_staff_id
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        if (status != null && !status.isBlank()) { sql.append(" AND c.status = ?"); params.add(status.trim()); }
        if (reason != null && !reason.isBlank()) { sql.append(" AND c.reason = ?"); params.add(reason.trim()); }
        if (serviceCode != null && !serviceCode.isBlank()) { sql.append(" AND c.service_code = ?"); params.add(serviceCode.trim()); }
        if (shiftId != null && !shiftId.isBlank()) { sql.append(" AND c.shift_id = ?"); params.add(shiftId.trim()); }
        sql.append(" ORDER BY c.updated_at DESC LIMIT ?");
        params.add(safe);

        return jdbc.query(sql.toString(), (rs, i) -> new CaseView(
                rs.getObject("case_id", UUID.class),
                rs.getString("case_number"),
                rs.getString("reason"),
                rs.getString("severity"),
                rs.getString("status"),
                rs.getString("service_code"),
                rs.getString("run_id"),
                rs.getString("shift_id"),
                rs.getString("ticket_id"),
                rs.getString("entitlement_id"),
                rs.getString("leg_id"),
                rs.getString("summary"),
                rs.getObject("assigned_to_staff_id", UUID.class),
                rs.getString("assigned_to_username"),
                rs.getString("resolution_outcome"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getTimestamp("resolved_at") == null ? null : rs.getTimestamp("resolved_at").toInstant()
        ), params.toArray());
    }

    public CaseDetailResponse getDetail(UUID caseId) {
        CaseView info = findOne(caseId);

        List<DecisionView> decisions = jdbc.query("""
                SELECT d.decision_id, d.case_id, d.actor_staff_id, s.username AS actor_username,
                       d.action, d.previous_status, d.new_status, d.outcome, d.reason, d.notes,
                       d.correlation_id, d.created_at
                FROM case_decisions d
                JOIN staff_users s ON s.staff_id = d.actor_staff_id
                WHERE d.case_id = ?
                ORDER BY d.created_at ASC
                """, (rs, i) -> new DecisionView(
                rs.getObject("decision_id", UUID.class),
                rs.getObject("case_id", UUID.class),
                rs.getObject("actor_staff_id", UUID.class),
                rs.getString("actor_username"),
                rs.getString("action"),
                rs.getString("previous_status"),
                rs.getString("new_status"),
                rs.getString("outcome"),
                rs.getString("reason"),
                rs.getString("notes"),
                rs.getString("correlation_id"),
                rs.getTimestamp("created_at").toInstant()
        ), caseId);

        List<ClaimTimelineItem> claims = info.entitlementId() == null ? List.of() : jdbc.query("""
                SELECT bc.claim_id, bc.ticket_id, bc.credential_version, bc.event_id, bc.status,
                       bc.policy_mode, bc.assignment_version, bc.device_id, s.username AS staff_username,
                       bc.observed_at, bc.received_at, bc.mark_confirmed, bc.mark_status
                FROM boarding_claims bc
                JOIN staff_users s ON s.staff_id = bc.staff_id
                WHERE bc.entitlement_id = ?
                ORDER BY bc.received_at ASC
                """, (rs, i) -> new ClaimTimelineItem(
                rs.getObject("claim_id", UUID.class),
                rs.getString("ticket_id"),
                rs.getInt("credential_version"),
                rs.getString("event_id"),
                rs.getString("status"),
                rs.getString("policy_mode"),
                (Integer) rs.getObject("assignment_version"),
                rs.getString("device_id"),
                rs.getString("staff_username"),
                rs.getTimestamp("observed_at").toInstant(),
                rs.getTimestamp("received_at").toInstant(),
                rs.getBoolean("mark_confirmed"),
                rs.getString("mark_status")
        ), info.entitlementId());

        List<ScanTimelineItem> scans = jdbc.query("""
                SELECT se.event_id, se.source_mode, se.input_method, se.action, se.ticket_id,
                       se.credential_version, se.leg_id, se.device_id, s.username AS staff_username,
                       se.result_code, se.auth_status, se.operational_status, se.sync_status,
                       se.physical_mark_status, se.patch_status, se.patch_score, se.notes,
                       se.observed_at, se.received_at, se.clock_skew_ms
                FROM scan_events se
                JOIN staff_users s ON s.staff_id = se.staff_id
                WHERE se.case_id = ?
                   OR (? IS NOT NULL AND se.entitlement_id = ?)
                ORDER BY se.received_at ASC
                LIMIT 100
                """, (rs, i) -> new ScanTimelineItem(
                rs.getString("event_id"),
                rs.getString("source_mode"),
                rs.getString("input_method"),
                rs.getString("action"),
                rs.getString("ticket_id"),
                (Integer) rs.getObject("credential_version"),
                rs.getString("leg_id"),
                rs.getString("device_id"),
                rs.getString("staff_username"),
                rs.getString("result_code"),
                rs.getString("auth_status"),
                rs.getString("operational_status"),
                rs.getString("sync_status"),
                rs.getString("physical_mark_status"),
                rs.getString("patch_status"),
                (Double) rs.getObject("patch_score"),
                rs.getString("notes"),
                rs.getTimestamp("observed_at").toInstant(),
                rs.getTimestamp("received_at").toInstant(),
                rs.getLong("clock_skew_ms")
        ), caseId, info.entitlementId(), info.entitlementId());

        return new CaseDetailResponse(info, decisions, claims, scans);
    }

    @Transactional
    public CaseView assign(UUID caseId, UUID assigneeStaffId, String reason, StaffPrincipal actor) {
        CaseView existing = findOne(caseId);
        String nextStatus = "OPEN".equals(existing.status()) ? "IN_REVIEW" : existing.status();
        jdbc.update("UPDATE review_cases SET assigned_to_staff_id = ?, status = ?, updated_at = NOW() WHERE case_id = ?",
                assigneeStaffId, nextStatus, caseId);
        insertDecision(caseId, actor.staffId(), "ASSIGNED", existing.status(), nextStatus,
                null, reason, "Assigned to staff " + assigneeStaffId);
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "CASE_ASSIGNED", "CASE", caseId.toString(), reason,
                Map.of("assignee", assigneeStaffId.toString()));
        return findOne(caseId);
    }

    @Transactional
    public CaseView annotate(UUID caseId, String reason, String notes, StaffPrincipal actor) {
        CaseView existing = findOne(caseId);
        jdbc.update("UPDATE review_cases SET updated_at = NOW() WHERE case_id = ?", caseId);
        insertDecision(caseId, actor.staffId(), "ANNOTATED", existing.status(), existing.status(),
                null, reason, notes);
        return findOne(caseId);
    }

    @Transactional
    public CaseView resolve(UUID caseId, String outcome, String reason, String notes, StaffPrincipal actor) {
        CaseView existing = findOne(caseId);
        if ("RESOLVED".equals(existing.status())) {
            throw ApiException.conflict("ALREADY_RESOLVED", "Case is already resolved. Reopen it with a reason first.");
        }
        jdbc.update("""
                UPDATE review_cases
                SET status = 'RESOLVED', resolution_outcome = ?, resolved_at = NOW(), updated_at = NOW()
                WHERE case_id = ?
                """, outcome, caseId);
        insertDecision(caseId, actor.staffId(), "RESOLVED", existing.status(), "RESOLVED",
                outcome, reason, notes);
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "CASE_RESOLVED", "CASE", caseId.toString(), reason,
                Map.of("outcome", outcome, "caseNumber", existing.caseNumber()));
        return findOne(caseId);
    }

    @Transactional
    public CaseView reopen(UUID caseId, String reason, String notes, StaffPrincipal actor) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.badRequest("REASON_REQUIRED", "Reopening a case requires a reason.");
        }
        CaseView existing = findOne(caseId);
        if (!"RESOLVED".equals(existing.status())) {
            throw ApiException.conflict("NOT_RESOLVED", "Only resolved cases can be reopened.");
        }
        jdbc.update("UPDATE review_cases SET status = 'REOPENED', resolved_at = NULL, updated_at = NOW() WHERE case_id = ?",
                caseId);
        insertDecision(caseId, actor.staffId(), "REOPENED", existing.status(), "REOPENED",
                null, reason, notes);
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "CASE_REOPENED", "CASE", caseId.toString(), reason,
                Map.of("caseNumber", existing.caseNumber()));
        return findOne(caseId);
    }

    private CaseView findOne(UUID caseId) {
        List<CaseView> rows = jdbc.query("""
                SELECT c.case_id, c.case_number, c.reason, c.severity, c.status,
                       c.service_code, c.run_id, c.shift_id, c.ticket_id, c.entitlement_id, c.leg_id,
                       c.summary, c.assigned_to_staff_id, s.username AS assigned_to_username,
                       c.resolution_outcome, c.created_at, c.updated_at, c.resolved_at
                FROM review_cases c
                LEFT JOIN staff_users s ON s.staff_id = c.assigned_to_staff_id
                WHERE c.case_id = ?
                """, (rs, i) -> new CaseView(
                rs.getObject("case_id", UUID.class),
                rs.getString("case_number"),
                rs.getString("reason"),
                rs.getString("severity"),
                rs.getString("status"),
                rs.getString("service_code"),
                rs.getString("run_id"),
                rs.getString("shift_id"),
                rs.getString("ticket_id"),
                rs.getString("entitlement_id"),
                rs.getString("leg_id"),
                rs.getString("summary"),
                rs.getObject("assigned_to_staff_id", UUID.class),
                rs.getString("assigned_to_username"),
                rs.getString("resolution_outcome"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getTimestamp("resolved_at") == null ? null : rs.getTimestamp("resolved_at").toInstant()
        ), caseId);
        if (rows.isEmpty()) throw ApiException.notFound("CASE_NOT_FOUND", "Review case not found.");
        return rows.getFirst();
    }

    private void insertDecision(UUID caseId, UUID actorId, String action, String prevStatus,
                                String newStatus, String outcome, String reason, String notes) {
        jdbc.update("""
                INSERT INTO case_decisions (
                    decision_id, case_id, actor_staff_id, action, previous_status, new_status,
                    outcome, reason, notes, correlation_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), caseId, actorId, action, prevStatus, newStatus, outcome,
                truncate(reason, 235), notes == null ? null : truncate(notes, 990),
                MDC.get(CorrelationIdFilter.MDC_KEY));
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
