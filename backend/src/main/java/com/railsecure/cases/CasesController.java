package com.railsecure.cases;

import com.railsecure.identity.StaffPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/cases")
public class CasesController {
    public record AssignRequest(@NotNull UUID assigneeStaffId, @NotBlank String reason) {}
    public record AnnotateRequest(@NotBlank String reason, @NotBlank String notes) {}
    public record ResolveRequest(@NotBlank String outcome, @NotBlank String reason, String notes) {}
    public record ReopenRequest(@NotBlank String reason, String notes) {}

    private final CasesService cases;

    public CasesController(CasesService cases) {
        this.cases = cases;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('SUPERVISOR','ADMIN','CHECKER')")
    public List<CasesService.CaseView> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String reason,
            @RequestParam(required = false) String serviceCode,
            @RequestParam(required = false) String shiftId,
            @RequestParam(defaultValue = "50") int limit) {
        return cases.listCases(status, reason, serviceCode, shiftId, limit);
    }

    @GetMapping("/{caseId}")
    @PreAuthorize("hasAnyRole('SUPERVISOR','ADMIN','CHECKER')")
    public CasesService.CaseDetailResponse detail(@PathVariable UUID caseId) {
        return cases.getDetail(caseId);
    }

    @PostMapping("/{caseId}/assign")
    @PreAuthorize("hasAnyRole('SUPERVISOR','ADMIN')")
    public CasesService.CaseView assign(@PathVariable UUID caseId,
                                        @Valid @RequestBody AssignRequest req,
                                        @AuthenticationPrincipal StaffPrincipal actor) {
        return cases.assign(caseId, req.assigneeStaffId(), req.reason(), actor);
    }

    @PostMapping("/{caseId}/annotate")
    @PreAuthorize("hasAnyRole('SUPERVISOR','ADMIN')")
    public CasesService.CaseView annotate(@PathVariable UUID caseId,
                                          @Valid @RequestBody AnnotateRequest req,
                                          @AuthenticationPrincipal StaffPrincipal actor) {
        return cases.annotate(caseId, req.reason(), req.notes(), actor);
    }

    @PostMapping("/{caseId}/resolve")
    @PreAuthorize("hasAnyRole('SUPERVISOR','ADMIN')")
    public CasesService.CaseView resolve(@PathVariable UUID caseId,
                                         @Valid @RequestBody ResolveRequest req,
                                         @AuthenticationPrincipal StaffPrincipal actor) {
        return cases.resolve(caseId, req.outcome(), req.reason(), req.notes(), actor);
    }

    @PostMapping("/{caseId}/reopen")
    @PreAuthorize("hasAnyRole('SUPERVISOR','ADMIN')")
    public CasesService.CaseView reopen(@PathVariable UUID caseId,
                                        @Valid @RequestBody ReopenRequest req,
                                        @AuthenticationPrincipal StaffPrincipal actor) {
        return cases.reopen(caseId, req.reason(), req.notes(), actor);
    }
}
