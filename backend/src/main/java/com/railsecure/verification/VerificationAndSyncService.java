package com.railsecure.verification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.railsecure.cases.CasesService;
import com.railsecure.common.ApiException;
import com.railsecure.common.RailSecureProperties;
import com.railsecure.common.TimeUtil;
import com.railsecure.identity.StaffPrincipal;
import com.railsecure.identity.StaffUserDetailsService;
import com.railsecure.ticketing.SigningKeyService;
import com.railsecure.ticketing.TicketingService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Service
public class VerificationAndSyncService {

    public record ScanRequest(
            String eventId,
            String jwsCompact,
            String demoRef,
            String action,          // INSPECT | BOARD | PRINT_MISMATCH | CANNOT_READ
            String inputMethod,     // CAMERA | IMAGE_IMPORT | HANDHELD | MANUAL_REF | FIXTURE
            String legId,
            String deviceId,
            String shiftId,
            String bundleVersion,
            String policyMode,      // ASSIGNED_MODE | UNRESTRICTED_BASELINE
            Integer assignmentVersion,
            String physicalMarkStatus, // NOT_MARKED | MARKED_CONFIRMED | TORN_OR_DAMAGED | MISSING_MARK | MISMATCHED_MARK
            Instant observedAt,
            String notes,
            String sourceMode       // ONLINE | OFFLINE_SYNC
    ) {}

    public record ScanResult(
            String eventId,
            boolean replayed,
            String resultCode,
            String authStatus,          // VERIFIED | INVALID | UNKNOWN_KEY | MALFORMED | NOT_SCANNED
            String operationalStatus,   // ACTIVE | CANCELLED | EXPIRED | NOT_YET_VALID | REISSUED | ALREADY_BOARDED | CONFLICT | REVIEW_REQUIRED
            String syncStatus,          // CONFIRMED_ONLINE | PROVISIONAL_OFFLINE | SYNCED | CONFLICT_FLAGGED | REJECTED
            String patchStatus,         // PHYSICAL_CHECK_UNAVAILABLE (honest default when no calibration ref)
            Double patchScore,
            String message,
            String guidance,
            String expectedMarkCell,
            boolean shouldApplyPhysicalMark,
            boolean conflictDetected,
            UUID caseId,
            String ticketId,
            String entitlementId,
            Integer credentialVersion,
            String legId,
            TicketingService.TicketView ticket,
            Instant observedAt,
            Instant receivedAt,
            long clockSkewMs,
            String replicaId
    ) {}

    public record SyncBatchRequest(
            String batchId,
            String deviceId,
            List<ScanRequest> events
    ) {}

    public record SyncBatchResponse(
            String batchId,
            int totalEvents,
            int acceptedCount,
            int replayedCount,
            int conflictCount,
            int rejectedCount,
            String replicaId,
            Instant serverTime,
            List<ScanResult> results
    ) {}

    private final JdbcTemplate jdbc;
    private final SigningKeyService signing;
    private final TicketingService ticketing;
    private final CasesService cases;
    private final StaffUserDetailsService staffService;
    private final ObjectMapper mapper;
    private final RailSecureProperties props;

    public VerificationAndSyncService(JdbcTemplate jdbc,
                                      SigningKeyService signing,
                                      TicketingService ticketing,
                                      CasesService cases,
                                      StaffUserDetailsService staffService,
                                      ObjectMapper mapper,
                                      RailSecureProperties props) {
        this.jdbc = jdbc;
        this.signing = signing;
        this.ticketing = ticketing;
        this.cases = cases;
        this.staffService = staffService;
        this.mapper = mapper;
        this.props = props;
    }

    @Transactional
    public ScanResult processEvent(ScanRequest req, StaffPrincipal actor) {
        long startNs = System.nanoTime();
        String eventId = (req.eventId() == null || req.eventId().isBlank())
                ? "EVT-" + UUID.randomUUID() : req.eventId().trim();
        String action = normalizeAction(req.action());
        String inputMethod = normalizeInput(req.inputMethod());
        String sourceMode = "OFFLINE_SYNC".equals(req.sourceMode()) ? "OFFLINE_SYNC" : "ONLINE";
        Instant observedAt = req.observedAt() == null ? Instant.now() : req.observedAt();
        Instant receivedAt = Instant.now();
        long clockSkewMs = Math.abs(receivedAt.toEpochMilli() - observedAt.toEpochMilli());

        String fingerprint = TimeUtil.sha256Hex(eventId + "|" + action + "|" + Objects.toString(req.jwsCompact(), "")
                + "|" + Objects.toString(req.demoRef(), "") + "|" + Objects.toString(req.legId(), "")
                + "|" + Objects.toString(req.deviceId(), ""));

        // Idempotency check on unique eventId
        var existingRows = jdbc.query("""
                SELECT request_fingerprint, response_json FROM scan_events WHERE event_id = ?
                """, (rs, i) -> Map.of(
                "fp", rs.getString("request_fingerprint"),
                "json", rs.getString("response_json")
        ), eventId);

        if (!existingRows.isEmpty()) {
            var row = existingRows.getFirst();
            if (!fingerprint.equals(row.get("fp"))) {
                throw ApiException.conflict("EVENT_ID_REUSE_CONFLICT",
                        "Event ID '" + eventId + "' was already committed with different contents.");
            }
            try {
                ScanResult prev = mapper.readValue(row.get("json"), ScanResult.class);
                return new ScanResult(
                        prev.eventId(), true, prev.resultCode(), prev.authStatus(), prev.operationalStatus(),
                        prev.syncStatus(), prev.patchStatus(), prev.patchScore(), prev.message(), prev.guidance(),
                        prev.expectedMarkCell(), prev.shouldApplyPhysicalMark(), prev.conflictDetected(),
                        prev.caseId(), prev.ticketId(), prev.entitlementId(), prev.credentialVersion(),
                        prev.legId(), prev.ticket(), prev.observedAt(), prev.receivedAt(), prev.clockSkewMs(),
                        props.replicaId()
                );
            } catch (Exception ignored) {
                throw ApiException.conflict("IDEMPOTENT_REPLAY_ERROR", "Previously committed event could not be decoded.");
            }
        }

        // Check device revocation status
        boolean deviceRevoked = false;
        if (req.deviceId() != null && !req.deviceId().isBlank()) {
            var dev = staffService.findDevice(req.deviceId());
            if (dev.isPresent() && "REVOKED".equals(dev.get().status())) {
                deviceRevoked = true;
            } else if (dev.isPresent()) {
                staffService.touchDevice(req.deviceId());
            }
        }

        // Unreadable ticket manual escalation path (typed reference is NEVER proof of authenticity!)
        if ("CANNOT_READ".equals(action)) {
            UUID caseId = cases.openOrLinkCase("UNREADABLE_TICKET", "MEDIUM", null, null,
                    req.shiftId(), null, null, req.legId(),
                    "Ticket unreadable on " + inputMethod + ". Manual escalation requested.",
                    actor, req.notes());
            ScanResult res = new ScanResult(
                    eventId, false, "UNREADABLE_ESCALATED", "NOT_SCANNED", "REVIEW_REQUIRED",
                    "SYNCED", "PHYSICAL_CHECK_UNAVAILABLE", null,
                    "Ticket could not be read. Routed to supervisor review.",
                    "Do NOT treat a typed reference as proof of authenticity. Direct passenger to counter/supervisor.",
                    null, false, false, caseId, null, null, null, req.legId(), null,
                    observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs, null, null, null);
            return res;
        }

        // Resolve ticket via compact JWS (preferred) or online short demo ref
        TicketingService.TicketView ticket = null;
        String authStatus = "VERIFIED";
        String badCode = null;
        String badMsg = null;

        if (req.jwsCompact() != null && !req.jwsCompact().isBlank()) {
            try {
                SigningKeyService.VerifiedJws verified = signing.verifyCompact(req.jwsCompact());
                String jti = Objects.toString(verified.claims().get("jti"), null);
                ticket = jti == null ? null : ticketing.getTicketById(jti).orElse(null);
                if (ticket == null) {
                    authStatus = "INVALID";
                    badCode = "TICKET_NOT_REGISTERED";
                    badMsg = "Signature is valid for a demo key, but ticket record was not found in this database.";
                }
            } catch (SigningKeyService.KeyNotTrustedException ex) {
                authStatus = "UNKNOWN_KEY";
                badCode = ex.code;
                badMsg = ex.getMessage();
            } catch (SigningKeyService.SignatureInvalidException ex) {
                authStatus = "INVALID";
                badCode = ex.code;
                badMsg = ex.getMessage();
            } catch (ApiException ex) {
                authStatus = "MALFORMED";
                badCode = ex.getCode();
                badMsg = ex.getMessage();
            }
        } else if (req.demoRef() != null && !req.demoRef().isBlank()) {
            if ("OFFLINE_SYNC".equals(sourceMode)) {
                authStatus = "MALFORMED";
                badCode = "REF_ONLY_OFFLINE_UNSUPPORTED";
                badMsg = "Short demo reference lookup is online-only and cannot authorize offline boarding.";
            } else {
                ticket = ticketing.getTicketByDemoRef(req.demoRef()).orElse(null);
                if (ticket == null) {
                    authStatus = "INVALID";
                    badCode = "DEMO_REF_NOT_FOUND";
                    badMsg = "No demo ticket matches reference '" + req.demoRef() + "'.";
                } else {
                    authStatus = "VERIFIED";
                }
            }
        } else {
            authStatus = "MALFORMED";
            badCode = "EMPTY_INPUT";
            badMsg = "Provide a scanned JWS token or a short demo reference.";
        }

        // Invalid signature / malformed / unknown key handling
        if (!"VERIFIED".equals(authStatus) || ticket == null) {
            UUID caseId = null;
            if ("ALTERED_SIGNATURE".equals(badCode) || "UNKNOWN_KEY".equals(badCode)) {
                caseId = cases.openOrLinkCase("ALTERED_SIGNATURE", "HIGH", null, null,
                        req.shiftId(), null, null, req.legId(),
                        badCode + ": " + badMsg, actor, req.notes());
            }
            ScanResult res = new ScanResult(
                    eventId, false, badCode == null ? "INVALID_INPUT" : badCode,
                    authStatus, "REVIEW_REQUIRED",
                    "OFFLINE_SYNC".equals(sourceMode) ? "REJECTED" : "CONFIRMED_ONLINE",
                    "PHYSICAL_CHECK_UNAVAILABLE", null,
                    badMsg == null ? "Verification failed." : badMsg,
                    "Do not accept for boarding. Verify physical ticket or escalate to supervisor.",
                    null, false, false, caseId, null, null, null, req.legId(), null,
                    observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs, null, null, null);
            return res;
        }

        String legId = (req.legId() != null && !req.legId().isBlank())
                ? req.legId().trim()
                : (ticket.legIds().isEmpty() ? null : ticket.legIds().getFirst());
        String markCell = legId == null ? "LEG 1" : "LEG " + (ticket.legIds().indexOf(legId) + 1) + " • " + legId;

        // Check Print Mismatch report action (separate from digital auth!)
        if ("PRINT_MISMATCH".equals(action)) {
            UUID caseId = cases.openOrLinkCase("PRINT_MISMATCH", "HIGH",
                    ticket.serviceCode(), ticket.runId(), req.shiftId(),
                    ticket.ticketId(), ticket.entitlementId(), legId,
                    "Checker reported visible printed field mismatch against signed ES256 values (Visual Ref " + ticket.visualRef() + ").",
                    actor, req.notes());
            ScanResult res = new ScanResult(
                    eventId, false, "PRINT_MISMATCH_REPORTED", "VERIFIED", "REVIEW_REQUIRED",
                    "OFFLINE_SYNC".equals(sourceMode) ? "CONFLICT_FLAGGED" : "CONFIRMED_ONLINE",
                    "PHYSICAL_CHECK_UNAVAILABLE", null,
                    "Print mismatch logged for supervisor review. Digital signature was valid, which indicates possible altered visible text or copy.",
                    "Do not mark the ticket. Hold for calm supervisor review — never accuse automatically.",
                    markCell, false, false, caseId, ticket.ticketId(), ticket.entitlementId(),
                    ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs,
                    ticket.runId(), req.policyMode(), req.assignmentVersion());
            return res;
        }

        // Physical mark anomaly check
        if (req.physicalMarkStatus() != null && Set.of("TORN_OR_DAMAGED", "MISMATCHED_MARK", "MISSING_MARK")
                .contains(req.physicalMarkStatus())) {
            UUID caseId = cases.openOrLinkCase("PHYSICAL_MARK_ANOMALY", "MEDIUM",
                    ticket.serviceCode(), ticket.runId(), req.shiftId(),
                    ticket.ticketId(), ticket.entitlementId(), legId,
                    "Physical leg mark anomaly reported: " + req.physicalMarkStatus(),
                    actor, req.notes());
            ScanResult res = new ScanResult(
                    eventId, false, "PHYSICAL_MARK_ANOMALY", "VERIFIED", "REVIEW_REQUIRED",
                    "OFFLINE_SYNC".equals(sourceMode) ? "CONFLICT_FLAGGED" : "CONFIRMED_ONLINE",
                    "PHYSICAL_CHECK_UNAVAILABLE", null,
                    "Physical mark anomaly (" + req.physicalMarkStatus() + ") routed to review.",
                    "Record evidence calmly and route to supervisor.",
                    markCell, false, false, caseId, ticket.ticketId(), ticket.entitlementId(),
                    ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs,
                    ticket.runId(), req.policyMode(), req.assignmentVersion());
            return res;
        }

        // Check revoked device submitting offline/online claim
        if (deviceRevoked) {
            UUID caseId = cases.openOrLinkCase("REVOKED_OR_STALE_DEVICE", "HIGH",
                    ticket.serviceCode(), ticket.runId(), req.shiftId(),
                    ticket.ticketId(), ticket.entitlementId(), legId,
                    "Event submitted from revoked device " + req.deviceId(), actor, req.notes());
            ScanResult res = new ScanResult(
                    eventId, false, "DEVICE_REVOKED", "VERIFIED", "REVIEW_REQUIRED",
                    "REJECTED", "PHYSICAL_CHECK_UNAVAILABLE", null,
                    "This device has been revoked by an administrator. Event preserved for supervisor review.",
                    "Switch to an authorized device or contact supervisor.",
                    markCell, false, false, caseId, ticket.ticketId(), ticket.entitlementId(),
                    ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs,
                    ticket.runId(), req.policyMode(), req.assignmentVersion());
            return res;
        }

        // Check ticket status (cancelled / reissued / expired / not yet valid)
        if ("CANCELLED".equals(ticket.status())) {
            UUID caseId = "BOARD".equals(action)
                    ? cases.openOrLinkCase("CANCELLATION_RACE", "HIGH",
                        ticket.serviceCode(), ticket.runId(), req.shiftId(),
                        ticket.ticketId(), ticket.entitlementId(), legId,
                        "Boarding attempted on cancelled ticket (reason: " + ticket.cancelReason() + ").",
                        actor, req.notes())
                    : null;
            ScanResult res = new ScanResult(
                    eventId, false, "TICKET_CANCELLED", "VERIFIED", "CANCELLED",
                    "OFFLINE_SYNC".equals(sourceMode) ? "CONFLICT_FLAGGED" : "CONFIRMED_ONLINE",
                    "PHYSICAL_CHECK_UNAVAILABLE", null,
                    "Ticket is CANCELLED (" + Objects.toString(ticket.cancelReason(), "no reason recorded") + ").",
                    "Do not board. If this occurred offline after cancellation, supervisor will review timeline.",
                    markCell, false, false, caseId, ticket.ticketId(), ticket.entitlementId(),
                    ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs,
                    ticket.runId(), req.policyMode(), req.assignmentVersion());
            return res;
        }

        if (!ticket.isCurrent() || "REISSUED".equals(ticket.status())) {
            UUID caseId = "BOARD".equals(action)
                    ? cases.openOrLinkCase("REISSUED_CREDENTIAL_USED", "MEDIUM",
                        ticket.serviceCode(), ticket.runId(), req.shiftId(),
                        ticket.ticketId(), ticket.entitlementId(), legId,
                        "Superseded credential v" + ticket.credentialVersion() + " scanned after reissue.",
                        actor, req.notes())
                    : null;
            ScanResult res = new ScanResult(
                    eventId, false, "REISSUED_SUPERSEDED", "VERIFIED", "REISSUED",
                    "OFFLINE_SYNC".equals(sourceMode) ? "CONFLICT_FLAGGED" : "CONFIRMED_ONLINE",
                    "PHYSICAL_CHECK_UNAVAILABLE", null,
                    "Credential v" + ticket.credentialVersion() + " has been superseded by an authorized reissue.",
                    "Ask passenger for the latest issued credential version. Entitlement boarding history is preserved.",
                    markCell, false, false, caseId, ticket.ticketId(), ticket.entitlementId(),
                    ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs,
                    ticket.runId(), req.policyMode(), req.assignmentVersion());
            return res;
        }

        Instant checkTime = "OFFLINE_SYNC".equals(sourceMode) ? observedAt : receivedAt;
        if (checkTime.isBefore(ticket.validFrom())) {
            ScanResult res = new ScanResult(
                    eventId, false, "NOT_YET_VALID", "VERIFIED", "NOT_YET_VALID",
                    "OFFLINE_SYNC".equals(sourceMode) ? "REJECTED" : "CONFIRMED_ONLINE",
                    "PHYSICAL_CHECK_UNAVAILABLE", null,
                    "Ticket validity window has not opened yet.",
                    "Wait until the ticket valid-from time or confirm journey run.",
                    markCell, false, false, null, ticket.ticketId(), ticket.entitlementId(),
                    ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs,
                    ticket.runId(), req.policyMode(), req.assignmentVersion());
            return res;
        }
        if (checkTime.isAfter(ticket.validUntil())) {
            ScanResult res = new ScanResult(
                    eventId, false, "TICKET_EXPIRED", "VERIFIED", "EXPIRED",
                    "CONFIRMED_ONLINE", "PHYSICAL_CHECK_UNAVAILABLE", null,
                    "Ticket validity window has expired.",
                    "Do not board. Direct passenger to counter for assistance.",
                    markCell, false, false, null, ticket.ticketId(), ticket.entitlementId(),
                    ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs,
                    ticket.runId(), req.policyMode(), req.assignmentVersion());
            return res;
        }

        if (legId == null || !ticket.legIds().contains(legId)) {
            ScanResult res = new ScanResult(
                    eventId, false, "WRONG_JOURNEY_LEG", "VERIFIED", "REVIEW_REQUIRED",
                    "CONFIRMED_ONLINE", "PHYSICAL_CHECK_UNAVAILABLE", null,
                    "Selected leg '" + legId + "' is not covered by this ticket.",
                    "Select the matching journey leg and verify printed origin/destination.",
                    markCell, false, false, null, ticket.ticketId(), ticket.entitlementId(),
                    ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs,
                    ticket.runId(), req.policyMode(), req.assignmentVersion());
            return res;
        }

        // Check existing accepted boarding for this stable entitlement + leg
        Integer acceptedCount = jdbc.queryForObject("""
                SELECT COUNT(*) FROM boarding_claims
                WHERE entitlement_id = ? AND leg_id = ? AND status = 'ACCEPTED'
                """, Integer.class, ticket.entitlementId(), legId);
        boolean alreadyAccepted = acceptedCount != null && acceptedCount > 0;

        // REPEATABLE INSPECTION — never creates a false alarm!
        if ("INSPECT".equals(action)) {
            Integer priorInspections = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM scan_events
                    WHERE entitlement_id = ? AND leg_id = ? AND action = 'INSPECT'
                    """, Integer.class, ticket.entitlementId(), legId);
            boolean isRepeat = priorInspections != null && priorInspections > 0;
            String opStatus = alreadyAccepted ? "ALREADY_BOARDED" : "ACTIVE";
            String resultCode = alreadyAccepted ? "INSPECT_BOARDED_OK" : (isRepeat ? "VALID_REPEAT_INSPECTION" : "VALID_CONFIRMED");
            String msg = alreadyAccepted
                    ? "Valid ticket • Already confirmed boarded on this leg. Verify expected physical mark in " + markCell + "."
                    : (isRepeat ? "Valid ticket • Repeat inspection (#" + (priorInspections + 1) + "). No boarding consumed."
                                : "Valid ES256 signature • Compare printed fields & visual ref " + ticket.visualRef() + ".");

            ScanResult res = new ScanResult(
                    eventId, false, resultCode, "VERIFIED", opStatus,
                    "OFFLINE_SYNC".equals(sourceMode) ? "SYNCED" : "CONFIRMED_ONLINE",
                    "PHYSICAL_CHECK_UNAVAILABLE", null,
                    msg,
                    alreadyAccepted ? "Expected punch/stamp should be visible in " + markCell + "." : "Switch to Validate Boarding only when passenger boards this leg.",
                    markCell, false, false, null, ticket.ticketId(), ticket.entitlementId(),
                    ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
            persistScanEvent(res, fingerprint, sourceMode, inputMethod, action, req, actor, startNs,
                    ticket.runId(), req.policyMode(), req.assignmentVersion());
            return res;
        }

        // BOARDING CLAIM — one-time per stable entitlement + leg across ALL reissues!
        String policyMode = (req.policyMode() == null || req.policyMode().isBlank()) ? "ASSIGNED_MODE" : req.policyMode();
        boolean highSkew = clockSkewMs > (props.clockSkewSeconds() * 1000L);

        // Server-side revalidation of coach assignment for OFFLINE_SYNC claims in ASSIGNED_MODE
        boolean unauthorizedOfflineClaim = false;
        if ("OFFLINE_SYNC".equals(sourceMode) && "ASSIGNED_MODE".equals(policyMode)
                && req.deviceId() != null && !req.deviceId().isBlank()) {
            Integer activeAssign = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM coach_assignments
                    WHERE run_id = ? AND coach_code = ? AND device_id = ?
                      AND status IN ('ACTIVE','SUPERVISOR_EXCEPTION')
                    """, Integer.class, ticket.runId(), ticket.coachCode(), req.deviceId());
            Integer anyPrimary = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM coach_assignments
                    WHERE run_id = ? AND coach_code = ? AND status = 'ACTIVE' AND is_primary = TRUE
                    """, Integer.class, ticket.runId(), ticket.coachCode());
            if ((anyPrimary != null && anyPrimary > 0) && (activeAssign == null || activeAssign == 0)) {
                unauthorizedOfflineClaim = true;
            }
        }

        // Save scan_event row first (so FK from boarding_claims succeeds)
        ScanResult tentative = new ScanResult(
                eventId, false, "VALID_BOARDED_CONFIRMED", "VERIFIED", "ALREADY_BOARDED",
                "OFFLINE_SYNC".equals(sourceMode) ? "SYNCED" : "CONFIRMED_ONLINE",
                "PHYSICAL_CHECK_UNAVAILABLE", null,
                "Boarding confirmed for " + ticket.passengerLabel() + " on " + legId + ".",
                "Apply physical punch/stamp to " + markCell + " and confirm mark.",
                markCell, true, false, null, ticket.ticketId(), ticket.entitlementId(),
                ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
        );
        persistScanEvent(tentative, fingerprint, sourceMode, inputMethod, action, req, actor, startNs,
                ticket.runId(), policyMode, req.assignmentVersion());

        ScanResult finalRes = tentative;

        // PostgreSQL-safe atomic claim using partial unique index + ON CONFLICT DO NOTHING.
        // Never relies on catching DuplicateKeyException (which would abort the Postgres transaction!).
        int acceptedInserted = jdbc.update("""
                INSERT INTO boarding_claims (
                    claim_id, entitlement_id, leg_id, ticket_id, credential_version, event_id,
                    status, policy_mode, assignment_version, device_id, staff_id, shift_id,
                    observed_at, received_at, mark_confirmed, mark_status
                ) VALUES (?, ?, ?, ?, ?, ?, 'ACCEPTED', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (entitlement_id, leg_id) WHERE status = 'ACCEPTED' DO NOTHING
                """, UUID.randomUUID(), ticket.entitlementId(), legId, ticket.ticketId(),
                ticket.credentialVersion(), eventId, policyMode, req.assignmentVersion(),
                req.deviceId(), actor.staffId(), req.shiftId(),
                Timestamp.from(observedAt), Timestamp.from(receivedAt),
                "MARKED_CONFIRMED".equals(req.physicalMarkStatus()),
                req.physicalMarkStatus());

        if (acceptedInserted == 1) {
            if (unauthorizedOfflineClaim) {
                UUID assignCase = cases.openOrLinkCase("REVOKED_OR_STALE_DEVICE", "MEDIUM",
                        ticket.serviceCode(), ticket.runId(), req.shiftId(),
                        ticket.ticketId(), ticket.entitlementId(), legId,
                        "Offline boarding synced from non-primary device " + req.deviceId() + " for coach " + ticket.coachCode() + ".",
                        actor, req.notes());
                finalRes = new ScanResult(
                        eventId, false, "BOARDED_ASSIGNMENT_REVIEW", "VERIFIED", "ALREADY_BOARDED",
                        "CONFLICT_FLAGGED", "PHYSICAL_CHECK_UNAVAILABLE", null,
                        "Boarding recorded, but server flagged non-primary device assignment for coach " + ticket.coachCode() + ".",
                        "Supervisor review case opened to verify shift handover or exception.",
                        markCell, true, false, assignCase, ticket.ticketId(), ticket.entitlementId(),
                        ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
                );
            } else if (highSkew && "OFFLINE_SYNC".equals(sourceMode)) {
                UUID skewCase = cases.openOrLinkCase("CLOCK_ANOMALY", "LOW",
                        ticket.serviceCode(), ticket.runId(), req.shiftId(),
                        ticket.ticketId(), ticket.entitlementId(), legId,
                        "Device clock differed from server by " + (clockSkewMs / 1000) + "s during offline boarding.",
                        actor, req.notes());
                finalRes = new ScanResult(
                        eventId, false, "BOARDED_WITH_CLOCK_NOTICE", "VERIFIED", "ALREADY_BOARDED",
                        "SYNCED", "PHYSICAL_CHECK_UNAVAILABLE", null,
                        "Boarding accepted, but device clock differed from server time by " + (clockSkewMs / 1000) + "s.",
                        "Supervisor review case created to verify timeline.",
                        markCell, true, false, skewCase, ticket.ticketId(), ticket.entitlementId(),
                        ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
                );
            }
        } else {
            // Independent distinct boarding claim for the same entitlement + leg (across ANY reissue!)
            jdbc.update("""
                    INSERT INTO boarding_claims (
                        claim_id, entitlement_id, leg_id, ticket_id, credential_version, event_id,
                        status, policy_mode, assignment_version, device_id, staff_id, shift_id,
                        observed_at, received_at, mark_confirmed, mark_status
                    ) VALUES (?, ?, ?, ?, ?, ?, 'CONFLICT_PENDING_REVIEW', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID(), ticket.entitlementId(), legId, ticket.ticketId(),
                    ticket.credentialVersion(), eventId, policyMode, req.assignmentVersion(),
                    req.deviceId(), actor.staffId(), req.shiftId(),
                    Timestamp.from(observedAt), Timestamp.from(receivedAt),
                    false, req.physicalMarkStatus());

            UUID caseId = cases.openOrLinkCase("DUPLICATE_BOARDING_CONFLICT", "HIGH",
                    ticket.serviceCode(), ticket.runId(), req.shiftId(),
                    ticket.ticketId(), ticket.entitlementId(), legId,
                    "Two independent boarding claims recorded for " + ticket.entitlementId() + " on " + legId
                            + " (policy=" + policyMode + ", source=" + sourceMode + ").",
                    actor, "Device=" + req.deviceId() + ", observedAt=" + observedAt + ", receivedAt=" + receivedAt);

            finalRes = new ScanResult(
                    eventId, false, "ALREADY_BOARDED_CONFLICT", "VERIFIED", "CONFLICT",
                    "CONFLICT_FLAGGED", "PHYSICAL_CHECK_UNAVAILABLE", null,
                    "Duplicate boarding claim detected for this passenger & leg. Sent to supervisor review.",
                    "A conflict is evidence to review, never an automatic accusation. Do not argue — ask supervisor to inspect timeline.",
                    markCell, false, true, caseId, ticket.ticketId(), ticket.entitlementId(),
                    ticket.credentialVersion(), legId, ticket, observedAt, receivedAt, clockSkewMs, props.replicaId()
            );
        }

        // Update stored response_json + case_id so idempotent retries return the exact final result
        updateScanEventResult(finalRes, startNs);
        return finalRes;
    }

    @Transactional
    public Map<String, Object> confirmPhysicalMark(String eventId, String markStatus, String notes, StaffPrincipal actor) {
        String safeStatus = (markStatus == null || markStatus.isBlank()) ? "MARKED_CONFIRMED" : markStatus.trim().toUpperCase();
        if (!Set.of("MARKED_CONFIRMED", "MARK_FAILED", "TORN_OR_DAMAGED", "MISSING_MARK", "MISMATCHED_MARK").contains(safeStatus)) {
            throw ApiException.badRequest("INVALID_MARK_STATUS", "Invalid physical mark status.");
        }
        int updatedScan = jdbc.update("""
                UPDATE scan_events SET physical_mark_status = ?, notes = COALESCE(?, notes)
                WHERE event_id = ?
                """, safeStatus, notes, eventId);
        if (updatedScan == 0) {
            throw ApiException.notFound("EVENT_NOT_FOUND", "Scan event not found: " + eventId);
        }
        int updatedClaim = jdbc.update("""
                UPDATE boarding_claims SET mark_confirmed = ?, mark_status = ?
                WHERE event_id = ?
                """, "MARKED_CONFIRMED".equals(safeStatus), safeStatus, eventId);
        return Map.of(
                "eventId", eventId,
                "markStatus", safeStatus,
                "markConfirmed", "MARKED_CONFIRMED".equals(safeStatus),
                "claimUpdated", updatedClaim > 0,
                "recordedBy", actor.username()
        );
    }

    @Transactional
    public SyncBatchResponse processSyncBatch(SyncBatchRequest batch, StaffPrincipal actor) {
        int maxBatch = props.sync() == null ? 50 : props.sync().maxBatchSize();
        if (batch.events() == null || batch.events().isEmpty()) {
            throw ApiException.badRequest("EMPTY_BATCH", "Sync batch contains no events.");
        }
        if (batch.events().size() > maxBatch) {
            throw ApiException.badRequest("BATCH_TOO_LARGE", "Maximum batch size is " + maxBatch + " events.");
        }

        int accepted = 0, replayed = 0, conflicts = 0, rejected = 0;
        List<ScanResult> results = new ArrayList<>(batch.events().size());
        for (ScanRequest ev : batch.events()) {
            ScanRequest enriched = new ScanRequest(
                    ev.eventId(), ev.jwsCompact(), ev.demoRef(), ev.action(), ev.inputMethod(),
                    ev.legId(), batch.deviceId(), ev.shiftId(), ev.bundleVersion(), ev.policyMode(),
                    ev.assignmentVersion(), ev.physicalMarkStatus(), ev.observedAt(), ev.notes(), "OFFLINE_SYNC"
            );
            try {
                ScanResult r = processEvent(enriched, actor);
                results.add(r);
                if (r.replayed()) replayed++;
                else if (r.conflictDetected()) conflicts++;
                else if ("REJECTED".equals(r.syncStatus())) rejected++;
                else accepted++;
            } catch (ApiException ex) {
                rejected++;
                results.add(new ScanResult(
                        ev.eventId(), false, ex.getCode(), "INVALID", "REVIEW_REQUIRED",
                        "REJECTED", "PHYSICAL_CHECK_UNAVAILABLE", null, ex.getMessage(),
                        "Event retained on device for review.", null, false, false, null,
                        null, null, null, ev.legId(), null, ev.observedAt(), Instant.now(), 0, props.replicaId()
                ));
            }
        }

        String batchId = (batch.batchId() == null || batch.batchId().isBlank())
                ? "BATCH-" + UUID.randomUUID() : batch.batchId().trim();
        jdbc.update("""
                INSERT INTO sync_batches (batch_id, device_id, staff_id, event_count, accepted_count, rejected_count, conflict_count, replica_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (batch_id) DO NOTHING
                """, batchId, batch.deviceId(), actor.staffId(), batch.events().size(),
                accepted + replayed, rejected, conflicts, props.replicaId());

        return new SyncBatchResponse(
                batchId, batch.events().size(), accepted, replayed, conflicts, rejected,
                props.replicaId(), Instant.now(), results
        );
    }

    private void persistScanEvent(ScanResult res, String fingerprint, String sourceMode, String inputMethod,
                                  String action, ScanRequest req, StaffPrincipal actor, long startNs,
                                  String runId, String policyMode, Integer assignmentVersion) {
        int latencyMs = (int) Math.max(0, (System.nanoTime() - startNs) / 1_000_000L);
        jdbc.update("""
                INSERT INTO scan_events (
                    event_id, request_fingerprint, source_mode, input_method, action,
                    ticket_id, entitlement_id, credential_version, leg_id, run_id,
                    shift_id, device_id, staff_id, bundle_version, assignment_version, policy_mode,
                    result_code, auth_status, operational_status, sync_status,
                    physical_mark_status, patch_status, patch_score, notes,
                    observed_at, received_at, clock_skew_ms, latency_ms, response_json, case_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                res.eventId(), fingerprint, sourceMode, inputMethod, action,
                res.ticketId(), res.entitlementId(), res.credentialVersion(), res.legId(), runId,
                req.shiftId(), req.deviceId(), actor.staffId(), req.bundleVersion(), assignmentVersion, policyMode,
                res.resultCode(), res.authStatus(), res.operationalStatus(), res.syncStatus(),
                req.physicalMarkStatus(), res.patchStatus(), res.patchScore(), req.notes(),
                Timestamp.from(res.observedAt()), Timestamp.from(res.receivedAt()),
                res.clockSkewMs(), latencyMs, toJson(res), res.caseId()
        );
    }

    private void updateScanEventResult(ScanResult res, long startNs) {
        int latencyMs = (int) Math.max(0, (System.nanoTime() - startNs) / 1_000_000L);
        jdbc.update("""
                UPDATE scan_events
                SET result_code = ?, auth_status = ?, operational_status = ?, sync_status = ?,
                    case_id = ?, latency_ms = ?, response_json = ?
                WHERE event_id = ?
                """, res.resultCode(), res.authStatus(), res.operationalStatus(), res.syncStatus(),
                res.caseId(), latencyMs, toJson(res), res.eventId());
    }

    private String normalizeAction(String a) {
        if (a == null || a.isBlank()) return "INSPECT";
        String u = a.trim().toUpperCase();
        if (!Set.of("INSPECT", "BOARD", "PRINT_MISMATCH", "CANNOT_READ").contains(u)) {
            throw ApiException.badRequest("INVALID_ACTION", "Action must be INSPECT, BOARD, PRINT_MISMATCH, or CANNOT_READ.");
        }
        return u;
    }

    private String normalizeInput(String m) {
        if (m == null || m.isBlank()) return "CAMERA";
        String u = m.trim().toUpperCase();
        if (Set.of("CAMERA", "IMAGE_IMPORT", "HANDHELD", "MANUAL_REF", "FIXTURE").contains(u)) return u;
        return "CAMERA";
    }

    private String toJson(Object obj) {
        try {
            return mapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }
}
