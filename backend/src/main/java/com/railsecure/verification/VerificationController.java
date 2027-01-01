package com.railsecure.verification;

import com.railsecure.identity.StaffPrincipal;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/verify")
public class VerificationController {
    public record MarkConfirmRequest(String markStatus, String notes) {}

    private final VerificationAndSyncService service;

    public VerificationController(VerificationAndSyncService service) {
        this.service = service;
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('CHECKER','SUPERVISOR','ADMIN')")
    public VerificationAndSyncService.ScanResult verify(@RequestBody VerificationAndSyncService.ScanRequest req,
                                                        @AuthenticationPrincipal StaffPrincipal actor) {
        return service.processEvent(req, actor);
    }

    @PostMapping("/events/{eventId}/mark")
    @PreAuthorize("hasAnyRole('CHECKER','SUPERVISOR','ADMIN')")
    public Map<String, Object> confirmMark(@PathVariable String eventId,
                                           @RequestBody MarkConfirmRequest req,
                                           @AuthenticationPrincipal StaffPrincipal actor) {
        return service.confirmPhysicalMark(eventId, req.markStatus(), req.notes(), actor);
    }
}
