package com.railsecure.ticketing;

import com.railsecure.common.ApiException;
import com.railsecure.common.RailSecureProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Mock online/counter booking platform adapter.
 * Demonstrates API versioning, constant-time API key auth, idempotency,
 * status lookup after timeout, cancel, and reissue against the SAME ticketing core.
 */
@RestController
@RequestMapping("/api/v1/adapter")
public class MockBookingAdapterController {

    public record AdapterIssueRequest(
            @NotBlank String sourceSystem,
            @NotBlank String externalBookingRef,
            @NotBlank String runId,
            String travelClass,
            String coachCode,
            @Min(1) @Max(6) int passengerCount,
            List<String> passengerLabels,
            String channel
    ) {}

    public record AdapterCancelRequest(@NotBlank String reason) {}
    public record AdapterReissueRequest(@NotBlank String reason, String channel) {}

    private final TicketingService ticketing;
    private final JdbcTemplate jdbc;
    private final RailSecureProperties props;

    public MockBookingAdapterController(TicketingService ticketing, JdbcTemplate jdbc, RailSecureProperties props) {
        this.ticketing = ticketing;
        this.jdbc = jdbc;
        this.props = props;
    }

    @PostMapping("/bookings")
    public TicketingService.BookingIssueResponse issueBooking(
            @RequestHeader(value = "X-Adapter-Key", required = false) String apiKey,
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
            @Valid @RequestBody AdapterIssueRequest req) {
        verifyAdapterKey(apiKey);
        return ticketing.issueBooking(new TicketingService.IssueBookingCommand(
                req.sourceSystem(), req.externalBookingRef(), req.runId(),
                req.travelClass(), req.coachCode(), req.passengerCount(),
                req.passengerLabels(), req.channel(), idemKey
        ), null);
    }

    @GetMapping("/bookings/{sourceSystem}/{externalBookingRef}/status")
    public Map<String, Object> lookupStatus(
            @RequestHeader(value = "X-Adapter-Key", required = false) String apiKey,
            @PathVariable String sourceSystem,
            @PathVariable String externalBookingRef) {
        verifyAdapterKey(apiKey);
        List<UUID> ids = jdbc.queryForList("""
                SELECT booking_id FROM bookings WHERE source_system = ? AND external_booking_ref = ?
                """, UUID.class, sourceSystem, externalBookingRef.toUpperCase());
        if (ids.isEmpty()) {
            throw ApiException.notFound("BOOKING_NOT_FOUND", "No booking found for external reference.");
        }
        UUID bookingId = ids.getFirst();
        List<TicketingService.TicketView> tickets = ticketing.findTicketsByBookingId(bookingId);
        return Map.of(
                "bookingId", bookingId,
                "sourceSystem", sourceSystem,
                "externalBookingRef", externalBookingRef.toUpperCase(),
                "ticketCount", tickets.size(),
                "tickets", tickets
        );
    }

    @PostMapping("/tickets/{ticketId}/cancel")
    public TicketingService.TicketView cancel(
            @RequestHeader(value = "X-Adapter-Key", required = false) String apiKey,
            @PathVariable String ticketId,
            @Valid @RequestBody AdapterCancelRequest req) {
        verifyAdapterKey(apiKey);
        return ticketing.cancelTicket(ticketId, req.reason(), null);
    }

    @PostMapping("/tickets/{ticketId}/reissue")
    public TicketingService.TicketView reissue(
            @RequestHeader(value = "X-Adapter-Key", required = false) String apiKey,
            @PathVariable String ticketId,
            @Valid @RequestBody AdapterReissueRequest req) {
        verifyAdapterKey(apiKey);
        return ticketing.reissueTicket(ticketId, req.reason(), req.channel(), null);
    }

    private void verifyAdapterKey(String provided) {
        String expected = props.adapterApiKey();
        if (expected == null || expected.isBlank()) {
            throw ApiException.serviceUnavailable("ADAPTER_DISABLED", "Mock booking adapter key is not configured.");
        }
        if (provided == null || provided.isBlank()) {
            throw ApiException.unauthorized("ADAPTER_KEY_MISSING", "X-Adapter-Key header is required.");
        }
        boolean ok = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8)
        );
        if (!ok) {
            throw ApiException.unauthorized("ADAPTER_KEY_INVALID", "Invalid booking adapter API key.");
        }
    }
}
