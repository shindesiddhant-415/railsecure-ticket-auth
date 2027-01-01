package com.railsecure.ticketing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.railsecure.audit.AuditService;
import com.railsecure.common.ApiException;
import com.railsecure.common.RailSecureProperties;
import com.railsecure.common.TimeUtil;
import com.railsecure.identity.StaffPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class TicketingService {
    private static final String REF_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private final SecureRandom random = new SecureRandom();

    public record IssueBookingCommand(
            String sourceSystem,
            String externalBookingRef,
            String runId,
            String travelClass,
            String coachCode,
            int passengerCount,
            List<String> passengerLabels,
            String channel,
            String idempotencyKey
    ) {}

    public record TicketView(
            String ticketId,
            String demoRef,
            UUID bookingId,
            String externalBookingRef,
            String sourceSystem,
            String entitlementId,
            String passengerLabel,
            String seatLabel,
            String coachCode,
            String travelClass,
            String serviceCode,
            String serviceName,
            String runId,
            String originCode,
            String destinationCode,
            List<String> legIds,
            int credentialVersion,
            boolean isCurrent,
            String channel,
            String stockSerial,
            String jwsCompact,
            String jwsKid,
            String visualRef,
            String status,
            String pdfStatus,
            String pdfError,
            int printCount,
            Instant validFrom,
            Instant validUntil,
            String cancelReason,
            Instant cancelledAt,
            String reissuedFromTicketId,
            String reissueReason,
            Instant issuedAt,
            boolean patchEnrolled,
            String disclaimer
    ) {}

    public record BookingIssueResponse(
            UUID bookingId,
            String externalBookingRef,
            String sourceSystem,
            String idempotencyKey,
            boolean replayed,
            List<TicketView> tickets
    ) {}

    public record StockSheetDto(
            String stockSerial,
            String batchCode,
            String status,
            String ticketId,
            String reason,
            Instant updatedAt
    ) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final SigningKeyService signing;
    private final AuditService audit;
    private final RailSecureProperties props;

    public TicketingService(JdbcTemplate jdbc, ObjectMapper mapper, SigningKeyService signing,
                            AuditService audit, RailSecureProperties props) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.signing = signing;
        this.audit = audit;
        this.props = props;
    }

    @Transactional
    public BookingIssueResponse issueBooking(IssueBookingCommand cmd, StaffPrincipal actor) {
        if (cmd.passengerCount() < 1 || cmd.passengerCount() > 6) {
            throw ApiException.badRequest("INVALID_PASSENGER_COUNT", "Demo bookings support 1 to 6 passengers.");
        }
        String channel = normalizeChannel(cmd.channel());
        String source = (cmd.sourceSystem() == null || cmd.sourceSystem().isBlank()) ? "COUNTER_UI" : cmd.sourceSystem().trim();
        String extRef = (cmd.externalBookingRef() == null || cmd.externalBookingRef().isBlank())
                ? "DRB-" + randomCode(8) : cmd.externalBookingRef().trim().toUpperCase();
        String idemKey = (cmd.idempotencyKey() == null || cmd.idempotencyKey().isBlank())
                ? source + ":" + extRef + ":ISSUE:v1" : cmd.idempotencyKey().trim();

        String fingerprint = TimeUtil.sha256Hex(source + "|" + extRef + "|" + cmd.runId() + "|"
                + cmd.travelClass() + "|" + cmd.coachCode() + "|" + cmd.passengerCount() + "|" + channel);

        // Idempotency check
        record ExistingReq(String fp, String status, UUID bookingId, String resp) {}
        var existingReq = jdbc.query("""
                SELECT request_fingerprint, status, booking_id, response_json
                FROM issuance_requests WHERE idempotency_key = ?
                """, (rs, i) -> new ExistingReq(
                rs.getString("request_fingerprint"),
                rs.getString("status"),
                rs.getObject("booking_id", UUID.class),
                Objects.toString(rs.getString("response_json"), "")
        ), idemKey);

        if (!existingReq.isEmpty()) {
            var row = existingReq.getFirst();
            if (!fingerprint.equals(row.fp())) {
                throw ApiException.conflict("IDEMPOTENCY_CONFLICT",
                        "Idempotency key was already used with different request contents.");
            }
            if (row.bookingId() == null) {
                throw ApiException.conflict("ISSUANCE_IN_PROGRESS",
                        "A previous request with this idempotency key is still pending or failed.");
            }
            List<TicketView> tickets = findTicketsByBookingId(row.bookingId());
            return new BookingIssueResponse(row.bookingId(), extRef, source, idemKey, true, tickets);
        }

        // Lookup run & legs
        var runs = jdbc.query("""
                SELECT r.run_id, r.service_code, s.service_name, s.origin_code, s.destination_code,
                       r.departure_at, r.arrival_at
                FROM service_runs r JOIN services s ON s.service_code = r.service_code
                WHERE r.run_id = ?
                """, (rs, i) -> new Object[]{
                rs.getString("run_id"), rs.getString("service_code"), rs.getString("service_name"),
                rs.getString("origin_code"), rs.getString("destination_code"),
                rs.getTimestamp("departure_at").toInstant(), rs.getTimestamp("arrival_at").toInstant()
        }, cmd.runId());
        if (runs.isEmpty()) {
            throw ApiException.notFound("RUN_NOT_FOUND", "Demo service run not found: " + cmd.runId());
        }
        Object[] run = runs.getFirst();
        String serviceCode = (String) run[1];
        String serviceName = (String) run[2];
        String origin = (String) run[3];
        String dest = (String) run[4];
        Instant depAt = (Instant) run[5];
        Instant arrAt = (Instant) run[6];

        List<String> legIds = jdbc.queryForList(
                "SELECT leg_id FROM journey_legs WHERE run_id = ? ORDER BY leg_seq", String.class, cmd.runId());
        if (legIds.isEmpty()) {
            throw ApiException.badRequest("NO_LEGS", "Service run has no journey legs configured.");
        }

        UUID bookingId = UUID.randomUUID();
        String travelClass = (cmd.travelClass() == null || cmd.travelClass().isBlank()) ? "2S" : cmd.travelClass().trim();
        String coachCode = (cmd.coachCode() == null || cmd.coachCode().isBlank()) ? "C1" : cmd.coachCode().trim();
        UUID actorId = actor == null ? null : actor.staffId();

        // Record issuance request receipt first
        jdbc.update("""
                INSERT INTO issuance_requests (idempotency_key, source_system, external_booking_ref,
                    operation, request_fingerprint, status, created_at, updated_at)
                VALUES (?, ?, ?, 'ISSUE', ?, 'PENDING', NOW(), NOW())
                """, idemKey, source, extRef, fingerprint);

        jdbc.update("""
                INSERT INTO bookings (booking_id, source_system, external_booking_ref, run_id, service_code,
                    origin_code, destination_code, travel_class, coach_code, passenger_count, channel, created_by_staff_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, bookingId, source, extRef, cmd.runId(), serviceCode, origin, dest,
                travelClass, coachCode, cmd.passengerCount(), channel, actorId);

        List<TicketView> created = new ArrayList<>();
        Instant validFrom = depAt.minus(2, ChronoUnit.HOURS);
        Instant validUntil = arrAt.plus(4, ChronoUnit.HOURS);
        String legIdsJson = toJson(legIds);

        for (int p = 1; p <= cmd.passengerCount(); p++) {
            String entId = "ENT-" + randomCode(10);
            String paxLabel = (cmd.passengerLabels() != null && cmd.passengerLabels().size() >= p
                    && cmd.passengerLabels().get(p - 1) != null && !cmd.passengerLabels().get(p - 1).isBlank())
                    ? cmd.passengerLabels().get(p - 1).trim()
                    : "Demo Passenger " + p;
            String seatLabel = coachCode + "-" + (10 + p + random.nextInt(40));

            jdbc.update("""
                    INSERT INTO entitlements (entitlement_id, booking_id, passenger_index, passenger_label, seat_label, coach_code, leg_ids_json)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, entId, bookingId, p, paxLabel, seatLabel, coachCode, legIdsJson);

            String stockSerial = null;
            if ("COUNTER_PAPER".equals(channel)) {
                stockSerial = allocateNextStockSerial();
            }

            String ticketId = "TKT-" + randomCode(10);
            String demoRef = randomCode(8);
            String visualRef = "V-" + randomCode(4);
            Instant issuedAt = Instant.now();

            String jws = signTicketClaims(ticketId, demoRef, entId, 1, channel, stockSerial,
                    serviceCode, cmd.runId(), origin, dest, travelClass, coachCode, seatLabel,
                    paxLabel, legIds, visualRef, validFrom, validUntil, issuedAt);

            String pdfStatus = "HOME_PDF".equals(channel) ? "PDF_PENDING" : "NOT_APPLICABLE";

            jdbc.update("""
                    INSERT INTO tickets (ticket_id, demo_ref, booking_id, entitlement_id, credential_version,
                        is_current, channel, stock_serial, jws_compact, jws_kid, visual_ref, status, pdf_status,
                        valid_from, valid_until, issued_by_staff_id, issued_at, patch_enrolled)
                    VALUES (?, ?, ?, ?, 1, TRUE, ?, ?, ?, ?, ?, 'ISSUED', ?, ?, ?, ?, ?, FALSE)
                    """, ticketId, demoRef, bookingId, entId, channel, stockSerial, jws,
                    signing.getActiveKid(), visualRef, pdfStatus,
                    Timestamp.from(validFrom), Timestamp.from(validUntil), actorId, Timestamp.from(issuedAt));

            if (stockSerial != null) {
                jdbc.update("UPDATE counter_stock SET status = 'ISSUED', ticket_id = ?, updated_by_staff_id = ?, updated_at = NOW(), reason = 'Issued to ticket' WHERE stock_serial = ?",
                        ticketId, actorId, stockSerial);
            }

            if ("HOME_PDF".equals(channel)) {
                jdbc.update("""
                        INSERT INTO outbox_jobs (job_id, job_type, aggregate_id, payload_json, status, max_attempts)
                        VALUES (?, 'RENDER_HOME_PDF', ?, ?, 'PENDING', ?)
                        """, UUID.randomUUID(), ticketId, toJson(Map.of("ticketId", ticketId, "version", 1)),
                        props.outbox() == null ? 5 : props.outbox().maxAttempts());
            }

            created.add(new TicketView(
                    ticketId, demoRef, bookingId, extRef, source, entId, paxLabel, seatLabel,
                    coachCode, travelClass, serviceCode, serviceName, cmd.runId(), origin, dest,
                    legIds, 1, true, channel, stockSerial, jws, signing.getActiveKid(), visualRef,
                    "ISSUED", pdfStatus, null, 0, validFrom, validUntil, null, null, null, null,
                    issuedAt, false, props.disclaimer()
            ));
        }

        jdbc.update("""
                UPDATE issuance_requests
                SET status = 'COMPLETED', booking_id = ?, updated_at = NOW()
                WHERE idempotency_key = ?
                """, bookingId, idemKey);

        audit.record(actorId,
                actor == null ? source : actor.username(),
                actor == null ? "BOOKING_ADAPTER" : actor.role(),
                "BOOKING_ISSUED", "BOOKING", bookingId.toString(),
                "Issued " + created.size() + " credential(s) via " + channel,
                Map.of("externalBookingRef", extRef, "runId", cmd.runId(), "channel", channel, "count", created.size()));

        return new BookingIssueResponse(bookingId, extRef, source, idemKey, false, created);
    }

    @Transactional
    public TicketView cancelTicket(String ticketId, String reason, StaffPrincipal actor) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.badRequest("REASON_REQUIRED", "Cancellation requires a reason.");
        }
        TicketView existing = getTicketById(ticketId)
                .orElseThrow(() -> ApiException.notFound("TICKET_NOT_FOUND", "Ticket not found."));
        if ("CANCELLED".equals(existing.status())) {
            return existing;
        }
        if ("REISSUED".equals(existing.status())) {
            throw ApiException.conflict("ALREADY_REISSUED", "This version was superseded by a reissue. Cancel the current version instead.");
        }
        jdbc.update("""
                UPDATE tickets SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW(), cancelled_by_staff_id = ?
                WHERE ticket_id = ?
                """, reason.trim(), actor == null ? null : actor.staffId(), ticketId);

        audit.record(actor == null ? null : actor.staffId(),
                actor == null ? "BOOKING_ADAPTER" : actor.username(),
                actor == null ? "BOOKING_ADAPTER" : actor.role(),
                "TICKET_CANCELLED", "TICKET", ticketId, reason.trim(),
                Map.of("entitlementId", existing.entitlementId(), "version", existing.credentialVersion()));
        return getTicketById(ticketId).orElseThrow();
    }

    /**
     * Authorized atomic reissue:
     * - Marks old credential REISSUED & is_current=FALSE
     * - Mints credential_version + 1 on the SAME stable entitlement_id
     * - NEVER clears boarding history!
     */
    @Transactional
    public TicketView reissueTicket(String ticketId, String reason, String newChannel, StaffPrincipal actor) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.badRequest("REASON_REQUIRED", "Reissue requires a reason.");
        }
        TicketView old = getTicketById(ticketId)
                .orElseThrow(() -> ApiException.notFound("TICKET_NOT_FOUND", "Ticket not found."));
        if (!old.isCurrent()) {
            throw ApiException.conflict("NOT_CURRENT_VERSION", "Only the current active credential version can be reissued.");
        }
        if ("CANCELLED".equals(old.status())) {
            throw ApiException.conflict("TICKET_CANCELLED", "Cannot reissue a cancelled ticket.");
        }

        String channel = (newChannel == null || newChannel.isBlank()) ? old.channel() : normalizeChannel(newChannel);
        int nextVersion = old.credentialVersion() + 1;

        jdbc.update("""
                UPDATE tickets SET status = 'REISSUED', is_current = FALSE, reissue_reason = ?
                WHERE ticket_id = ? AND is_current = TRUE
                """, reason.trim(), ticketId);

        String stockSerial = "COUNTER_PAPER".equals(channel) ? allocateNextStockSerial() : null;
        String newTicketId = "TKT-" + randomCode(10);
        String newDemoRef = randomCode(8);
        String newVisualRef = "V-" + randomCode(4);
        Instant issuedAt = Instant.now();

        String jws = signTicketClaims(newTicketId, newDemoRef, old.entitlementId(), nextVersion, channel, stockSerial,
                old.serviceCode(), old.runId(), old.originCode(), old.destinationCode(), old.travelClass(),
                old.coachCode(), old.seatLabel(), old.passengerLabel(), old.legIds(), newVisualRef,
                old.validFrom(), old.validUntil(), issuedAt);

        String pdfStatus = "HOME_PDF".equals(channel) ? "PDF_PENDING" : "NOT_APPLICABLE";
        UUID actorId = actor == null ? null : actor.staffId();

        jdbc.update("""
                INSERT INTO tickets (ticket_id, demo_ref, booking_id, entitlement_id, credential_version,
                    is_current, channel, stock_serial, jws_compact, jws_kid, visual_ref, status, pdf_status,
                    valid_from, valid_until, reissued_from_ticket_id, reissue_reason, issued_by_staff_id, issued_at)
                VALUES (?, ?, ?, ?, ?, TRUE, ?, ?, ?, ?, ?, 'ISSUED', ?, ?, ?, ?, ?, ?, ?)
                """, newTicketId, newDemoRef, old.bookingId(), old.entitlementId(), nextVersion,
                channel, stockSerial, jws, signing.getActiveKid(), newVisualRef, pdfStatus,
                Timestamp.from(old.validFrom()), Timestamp.from(old.validUntil()),
                old.ticketId(), reason.trim(), actorId, Timestamp.from(issuedAt));

        if (stockSerial != null) {
            jdbc.update("UPDATE counter_stock SET status = 'ISSUED', ticket_id = ?, updated_by_staff_id = ?, updated_at = NOW(), reason = 'Issued on reissue' WHERE stock_serial = ?",
                    newTicketId, actorId, stockSerial);
        }

        if ("HOME_PDF".equals(channel)) {
            jdbc.update("""
                    INSERT INTO outbox_jobs (job_id, job_type, aggregate_id, payload_json, status, max_attempts)
                    VALUES (?, 'RENDER_HOME_PDF', ?, ?, 'PENDING', ?)
                    """, UUID.randomUUID(), newTicketId, toJson(Map.of("ticketId", newTicketId, "version", nextVersion)),
                    props.outbox() == null ? 5 : props.outbox().maxAttempts());
        }

        audit.record(actorId,
                actor == null ? "BOOKING_ADAPTER" : actor.username(),
                actor == null ? "BOOKING_ADAPTER" : actor.role(),
                "TICKET_REISSUED", "TICKET", newTicketId, reason.trim(),
                Map.of("previousTicketId", old.ticketId(), "entitlementId", old.entitlementId(), "newVersion", nextVersion));

        return getTicketById(newTicketId).orElseThrow();
    }

    @Transactional
    public TicketView recordReprint(String ticketId, StaffPrincipal actor) {
        int n = jdbc.update("UPDATE tickets SET print_count = print_count + 1 WHERE ticket_id = ?", ticketId);
        if (n == 0) throw ApiException.notFound("TICKET_NOT_FOUND", "Ticket not found.");
        TicketView t = getTicketById(ticketId).orElseThrow();
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "TICKET_REPRINTED", "TICKET", ticketId, "Reprint preserving original entitlement",
                Map.of("printCount", t.printCount(), "channel", t.channel(), "version", t.credentialVersion()));
        return t;
    }

    @Transactional
    public StockSheetDto updateStockStatus(String stockSerial, String newStatus, String reason, StaffPrincipal actor) {
        if (!Set.of("DAMAGED", "VOIDED", "AVAILABLE").contains(newStatus)) {
            throw ApiException.badRequest("INVALID_STOCK_STATUS", "Allowed statuses: DAMAGED, VOIDED, AVAILABLE.");
        }
        int n = jdbc.update("""
                UPDATE counter_stock SET status = ?, reason = ?, updated_by_staff_id = ?, updated_at = NOW()
                WHERE stock_serial = ? AND status <> 'ISSUED'
                """, newStatus, reason, actor.staffId(), stockSerial);
        if (n == 0) {
            throw ApiException.conflict("STOCK_IMMUTABLE_OR_MISSING", "Stock sheet not found or already ISSUED.");
        }
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "STOCK_STATUS_CHANGED", "COUNTER_STOCK", stockSerial, reason, Map.of("newStatus", newStatus));
        return jdbc.queryForObject("""
                SELECT stock_serial, batch_code, status, ticket_id, reason, updated_at
                FROM counter_stock WHERE stock_serial = ?
                """, (rs, i) -> new StockSheetDto(
                rs.getString("stock_serial"), rs.getString("batch_code"), rs.getString("status"),
                rs.getString("ticket_id"), rs.getString("reason"), rs.getTimestamp("updated_at").toInstant()
        ), stockSerial);
    }

    public List<StockSheetDto> listStock(int limit, String status) {
        int safe = Math.min(Math.max(limit, 1), 200);
        if (status != null && !status.isBlank()) {
            return jdbc.query("""
                    SELECT stock_serial, batch_code, status, ticket_id, reason, updated_at
                    FROM counter_stock WHERE status = ? ORDER BY stock_serial LIMIT ?
                    """, (rs, i) -> new StockSheetDto(
                    rs.getString("stock_serial"), rs.getString("batch_code"), rs.getString("status"),
                    rs.getString("ticket_id"), rs.getString("reason"), rs.getTimestamp("updated_at").toInstant()
            ), status, safe);
        }
        return jdbc.query("""
                SELECT stock_serial, batch_code, status, ticket_id, reason, updated_at
                FROM counter_stock ORDER BY stock_serial LIMIT ?
                """, (rs, i) -> new StockSheetDto(
                rs.getString("stock_serial"), rs.getString("batch_code"), rs.getString("status"),
                rs.getString("ticket_id"), rs.getString("reason"), rs.getTimestamp("updated_at").toInstant()
        ), safe);
    }

    public Optional<TicketView> getTicketById(String ticketId) {
        List<TicketView> rows = queryTickets("WHERE t.ticket_id = ?", ticketId);
        return rows.stream().findFirst();
    }

    public Optional<TicketView> getTicketByDemoRef(String demoRef) {
        List<TicketView> rows = queryTickets("WHERE UPPER(t.demo_ref) = UPPER(?)", demoRef.trim());
        return rows.stream().findFirst();
    }

    public List<TicketView> findTicketsByBookingId(UUID bookingId) {
        return queryTickets("WHERE t.booking_id = ? ORDER BY e.passenger_index, t.credential_version DESC", bookingId);
    }

    public List<TicketView> searchTickets(String q, String status, int limit) {
        int safe = Math.min(Math.max(limit, 1), 100);
        StringBuilder where = new StringBuilder("WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toUpperCase() + "%";
            where.append(" AND (UPPER(t.ticket_id) LIKE ? OR UPPER(t.demo_ref) LIKE ? OR UPPER(t.entitlement_id) LIKE ? OR UPPER(b.external_booking_ref) LIKE ? OR UPPER(e.passenger_label) LIKE ?)");
            params.addAll(List.of(like, like, like, like, like));
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND t.status = ?");
            params.add(status.trim());
        }
        where.append(" ORDER BY t.issued_at DESC LIMIT ?");
        params.add(safe);
        return queryTickets(where.toString(), params.toArray());
    }

    public Optional<Path> getPdfPath(String ticketId) {
        List<String> rows = jdbc.queryForList(
                "SELECT pdf_path FROM tickets WHERE ticket_id = ? AND pdf_status = 'READY_TO_PRINT'",
                String.class, ticketId);
        if (rows.isEmpty() || rows.getFirst() == null) return Optional.empty();
        return Optional.of(Path.of(rows.getFirst()));
    }

    @Transactional
    public void replayFailedPdf(String ticketId, StaffPrincipal actor) {
        jdbc.update("UPDATE tickets SET pdf_status = 'PDF_PENDING', pdf_error = NULL WHERE ticket_id = ? AND channel = 'HOME_PDF'", ticketId);
        int updated = jdbc.update("""
                UPDATE outbox_jobs SET status = 'PENDING', attempts = 0, next_retry_at = NOW(), last_error = NULL, updated_at = NOW()
                WHERE job_type = 'RENDER_HOME_PDF' AND aggregate_id = ?
                """, ticketId);
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO outbox_jobs (job_id, job_type, aggregate_id, payload_json, status, max_attempts)
                    VALUES (?, 'RENDER_HOME_PDF', ?, ?, 'PENDING', 5)
                    """, UUID.randomUUID(), ticketId, toJson(Map.of("ticketId", ticketId)));
        }
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "PDF_JOB_REPLAYED", "OUTBOX", ticketId, "Manual replay of failed/pending PDF render", Map.of());
    }

    private List<TicketView> queryTickets(String whereSql, Object... args) {
        String sql = """
                SELECT t.ticket_id, t.demo_ref, t.booking_id, b.external_booking_ref, b.source_system,
                       t.entitlement_id, e.passenger_label, e.seat_label, e.coach_code,
                       b.travel_class, b.service_code, s.service_name, b.run_id,
                       b.origin_code, b.destination_code, e.leg_ids_json,
                       t.credential_version, t.is_current, t.channel, t.stock_serial,
                       t.jws_compact, t.jws_kid, t.visual_ref, t.status, t.pdf_status, t.pdf_error,
                       t.print_count, t.valid_from, t.valid_until, t.cancel_reason, t.cancelled_at,
                       t.reissued_from_ticket_id, t.reissue_reason, t.issued_at, t.patch_enrolled
                FROM tickets t
                JOIN bookings b ON b.booking_id = t.booking_id
                JOIN entitlements e ON e.entitlement_id = t.entitlement_id
                JOIN services s ON s.service_code = b.service_code
                """ + whereSql;

        return jdbc.query(sql, (rs, i) -> new TicketView(
                rs.getString("ticket_id"),
                rs.getString("demo_ref"),
                rs.getObject("booking_id", UUID.class),
                rs.getString("external_booking_ref"),
                rs.getString("source_system"),
                rs.getString("entitlement_id"),
                rs.getString("passenger_label"),
                rs.getString("seat_label"),
                rs.getString("coach_code"),
                rs.getString("travel_class"),
                rs.getString("service_code"),
                rs.getString("service_name"),
                rs.getString("run_id"),
                rs.getString("origin_code"),
                rs.getString("destination_code"),
                parseLegIds(rs.getString("leg_ids_json")),
                rs.getInt("credential_version"),
                rs.getBoolean("is_current"),
                rs.getString("channel"),
                rs.getString("stock_serial"),
                rs.getString("jws_compact"),
                rs.getString("jws_kid"),
                rs.getString("visual_ref"),
                rs.getString("status"),
                rs.getString("pdf_status"),
                rs.getString("pdf_error"),
                rs.getInt("print_count"),
                rs.getTimestamp("valid_from").toInstant(),
                rs.getTimestamp("valid_until").toInstant(),
                rs.getString("cancel_reason"),
                rs.getTimestamp("cancelled_at") == null ? null : rs.getTimestamp("cancelled_at").toInstant(),
                rs.getString("reissued_from_ticket_id"),
                rs.getString("reissue_reason"),
                rs.getTimestamp("issued_at").toInstant(),
                rs.getBoolean("patch_enrolled"),
                props.disclaimer()
        ), args);
    }

    private String allocateNextStockSerial() {
        List<String> serials = jdbc.queryForList("""
                SELECT stock_serial FROM counter_stock
                WHERE status = 'AVAILABLE'
                ORDER BY stock_serial ASC
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, String.class);
        if (serials.isEmpty()) {
            throw ApiException.conflict("OUT_OF_STOCK", "No available controlled counter stock sheets remaining.");
        }
        return serials.getFirst();
    }

    private String signTicketClaims(String ticketId, String demoRef, String entId, int version,
                                    String channel, String stockSerial, String serviceCode, String runId,
                                    String origin, String dest, String travelClass, String coachCode,
                                    String seatLabel, String paxLabel, List<String> legIds, String visualRef,
                                    Instant validFrom, Instant validUntil, Instant issuedAt) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", props.issuer());
        claims.put("aud", props.audience());
        claims.put("ver", SigningKeyService.SCHEMA_VERSION);
        claims.put("jti", ticketId);
        claims.put("ref", demoRef);
        claims.put("ent", entId);
        claims.put("cver", version);
        claims.put("ch", channel);
        if (stockSerial != null) claims.put("stk", stockSerial);
        claims.put("svc", serviceCode);
        claims.put("run", runId);
        claims.put("org", origin);
        claims.put("dst", dest);
        claims.put("cls", travelClass);
        claims.put("cch", coachCode);
        claims.put("seat", seatLabel);
        claims.put("pax", paxLabel);
        claims.put("legs", legIds);
        claims.put("vref", visualRef);
        claims.put("iat", issuedAt.getEpochSecond());
        claims.put("nbf", validFrom.getEpochSecond());
        claims.put("exp", validUntil.getEpochSecond());
        claims.put("demo", "NOT_VALID_FOR_TRAVEL");
        return signing.signClaimsJson(toJson(claims));
    }

    private String normalizeChannel(String ch) {
        if (ch == null || ch.isBlank()) return "COUNTER_PAPER";
        String upper = ch.trim().toUpperCase();
        if (!Set.of("COUNTER_PAPER", "HOME_PDF").contains(upper)) {
            throw ApiException.badRequest("INVALID_CHANNEL", "Channel must be COUNTER_PAPER or HOME_PDF.");
        }
        return upper;
    }

    private String randomCode(int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(REF_CHARS.charAt(random.nextInt(REF_CHARS.length())));
        }
        return sb.toString();
    }

    private List<String> parseLegIds(String json) {
        try {
            return mapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private String toJson(Object obj) {
        try {
            return mapper.writeValueAsString(obj);
        } catch (Exception e) {
            throw new IllegalStateException("JSON serialization failed", e);
        }
    }
}
