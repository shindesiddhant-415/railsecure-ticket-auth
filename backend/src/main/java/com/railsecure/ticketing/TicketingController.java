package com.railsecure.ticketing;

import com.railsecure.common.ApiException;
import com.railsecure.identity.StaffPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class TicketingController {

    public record IssueRequest(
            String externalBookingRef,
            @NotBlank String runId,
            String travelClass,
            String coachCode,
            @Min(1) @Max(6) int passengerCount,
            List<String> passengerLabels,
            String channel,
            String idempotencyKey
    ) {}

    public record CancelRequest(@NotBlank String reason) {}
    public record ReissueRequest(@NotBlank String reason, String channel) {}
    public record StockUpdateRequest(@NotBlank String status, @NotBlank String reason) {}

    private final TicketingService ticketing;

    public TicketingController(TicketingService ticketing) {
        this.ticketing = ticketing;
    }

    @PostMapping("/tickets/issue")
    @PreAuthorize("hasAnyRole('ISSUER','ADMIN')")
    public TicketingService.BookingIssueResponse issue(@Valid @RequestBody IssueRequest req,
                                                       @RequestHeader(value = "Idempotency-Key", required = false) String idemHeader,
                                                       @AuthenticationPrincipal StaffPrincipal actor) {
        String idem = (idemHeader != null && !idemHeader.isBlank()) ? idemHeader : req.idempotencyKey();
        return ticketing.issueBooking(new TicketingService.IssueBookingCommand(
                "COUNTER_UI", req.externalBookingRef(), req.runId(), req.travelClass(),
                req.coachCode(), req.passengerCount(), req.passengerLabels(), req.channel(), idem
        ), actor);
    }

    @GetMapping("/tickets")
    @PreAuthorize("hasAnyRole('ISSUER','CHECKER','SUPERVISOR','ADMIN')")
    public List<TicketingService.TicketView> search(@RequestParam(required = false) String q,
                                                    @RequestParam(required = false) String status,
                                                    @RequestParam(defaultValue = "40") int limit) {
        return ticketing.searchTickets(q, status, limit);
    }

    @GetMapping("/tickets/{ticketId}")
    @PreAuthorize("hasAnyRole('ISSUER','CHECKER','SUPERVISOR','ADMIN')")
    public TicketingService.TicketView getById(@PathVariable String ticketId) {
        return ticketing.getTicketById(ticketId)
                .orElseThrow(() -> ApiException.notFound("TICKET_NOT_FOUND", "Ticket not found."));
    }

    @GetMapping("/tickets/by-ref/{demoRef}")
    @PreAuthorize("hasAnyRole('ISSUER','CHECKER','SUPERVISOR','ADMIN')")
    public TicketingService.TicketView getByDemoRef(@PathVariable String demoRef) {
        return ticketing.getTicketByDemoRef(demoRef)
                .orElseThrow(() -> ApiException.notFound("TICKET_NOT_FOUND", "No demo ticket matches reference: " + demoRef));
    }

    @PostMapping("/tickets/{ticketId}/cancel")
    @PreAuthorize("hasAnyRole('ISSUER','SUPERVISOR','ADMIN')")
    public TicketingService.TicketView cancel(@PathVariable String ticketId,
                                              @Valid @RequestBody CancelRequest req,
                                              @AuthenticationPrincipal StaffPrincipal actor) {
        return ticketing.cancelTicket(ticketId, req.reason(), actor);
    }

    @PostMapping("/tickets/{ticketId}/reissue")
    @PreAuthorize("hasAnyRole('ISSUER','SUPERVISOR','ADMIN')")
    public TicketingService.TicketView reissue(@PathVariable String ticketId,
                                               @Valid @RequestBody ReissueRequest req,
                                               @AuthenticationPrincipal StaffPrincipal actor) {
        return ticketing.reissueTicket(ticketId, req.reason(), req.channel(), actor);
    }

    @PostMapping("/tickets/{ticketId}/reprint")
    @PreAuthorize("hasAnyRole('ISSUER','ADMIN')")
    public TicketingService.TicketView reprint(@PathVariable String ticketId,
                                               @AuthenticationPrincipal StaffPrincipal actor) {
        return ticketing.recordReprint(ticketId, actor);
    }

    @PostMapping("/tickets/{ticketId}/pdf/replay")
    @PreAuthorize("hasAnyRole('ISSUER','ADMIN')")
    public Map<String, String> replayPdf(@PathVariable String ticketId,
                                         @AuthenticationPrincipal StaffPrincipal actor) {
        ticketing.replayFailedPdf(ticketId, actor);
        return Map.of("status", "PDF_PENDING", "ticketId", ticketId);
    }

    @GetMapping("/tickets/{ticketId}/pdf")
    @PreAuthorize("hasAnyRole('ISSUER','SUPERVISOR','ADMIN')")
    public ResponseEntity<Resource> downloadHomePdf(@PathVariable String ticketId) {
        TicketingService.TicketView t = ticketing.getTicketById(ticketId)
                .orElseThrow(() -> ApiException.notFound("TICKET_NOT_FOUND", "Ticket not found."));
        if (!"HOME_PDF".equals(t.channel())) {
            throw ApiException.forbidden("CONTROLLED_STOCK_NOT_PDF",
                    "Counter-issued paper tickets are NEVER served as freely reprintable passenger PDFs.");
        }
        Path path = ticketing.getPdfPath(ticketId)
                .orElseThrow(() -> ApiException.serviceUnavailable("PDF_NOT_READY",
                        "Home PDF status is " + t.pdfStatus() + ". Please wait or replay rendering."));
        if (!Files.exists(path)) {
            throw ApiException.notFound("PDF_MISSING", "Rendered PDF file not found on storage.");
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"railsecure-demo-" + t.demoRef() + "-v" + t.credentialVersion() + ".pdf\"")
                .body(new FileSystemResource(path));
    }

    @GetMapping("/stock")
    @PreAuthorize("hasAnyRole('ISSUER','SUPERVISOR','ADMIN')")
    public List<TicketingService.StockSheetDto> listStock(@RequestParam(required = false) String status,
                                                          @RequestParam(defaultValue = "80") int limit) {
        return ticketing.listStock(limit, status);
    }

    @PatchMapping("/stock/{stockSerial}")
    @PreAuthorize("hasAnyRole('ISSUER','ADMIN')")
    public TicketingService.StockSheetDto updateStock(@PathVariable String stockSerial,
                                                      @Valid @RequestBody StockUpdateRequest req,
                                                      @AuthenticationPrincipal StaffPrincipal actor) {
        return ticketing.updateStockStatus(stockSerial, req.status().trim().toUpperCase(), req.reason(), actor);
    }
}
