package com.railsecure.sync;

import com.railsecure.identity.StaffPrincipal;
import com.railsecure.verification.VerificationAndSyncService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class SyncAndShiftController {

    public record PrepareBundleRequest(
            @NotBlank String deviceId,
            @NotBlank String runId,
            String policyMode
    ) {}

    public record AssignCoachRequest(
            @NotBlank String runId,
            @NotBlank String coachCode,
            @NotBlank String segmentFrom,
            @NotBlank String segmentTo,
            @NotBlank String deviceId,
            @NotNull UUID staffId,
            String policyMode,
            boolean supervisorException,
            @NotBlank String reason
    ) {}

    private final ShiftAndAssignmentService shifts;
    private final VerificationAndSyncService verification;

    public SyncAndShiftController(ShiftAndAssignmentService shifts, VerificationAndSyncService verification) {
        this.shifts = shifts;
        this.verification = verification;
    }

    @GetMapping("/shifts")
    @PreAuthorize("hasAnyRole('CHECKER','SUPERVISOR','ADMIN')")
    public List<ShiftAndAssignmentService.ShiftView> listShifts() {
        return shifts.listShifts();
    }

    @GetMapping("/assignments")
    @PreAuthorize("hasAnyRole('CHECKER','SUPERVISOR','ADMIN')")
    public List<ShiftAndAssignmentService.CoachAssignmentView> listAssignments(@RequestParam(required = false) String runId) {
        return shifts.listAssignments(runId);
    }

    @PostMapping("/assignments")
    @PreAuthorize("hasAnyRole('SUPERVISOR','ADMIN')")
    public ShiftAndAssignmentService.CoachAssignmentView assignCoach(@Valid @RequestBody AssignCoachRequest req,
                                                                     @AuthenticationPrincipal StaffPrincipal actor) {
        return shifts.assignCoach(
                req.runId(), req.coachCode(), req.segmentFrom(), req.segmentTo(),
                req.deviceId(), req.staffId(), req.policyMode(),
                req.supervisorException(), req.reason(), actor
        );
    }

    @PostMapping("/bundles/prepare")
    @PreAuthorize("hasAnyRole('CHECKER','SUPERVISOR','ADMIN')")
    public ShiftAndAssignmentService.VerificationBundle prepareBundle(@Valid @RequestBody PrepareBundleRequest req,
                                                                      @AuthenticationPrincipal StaffPrincipal actor) {
        return shifts.buildBundle(req.deviceId(), req.runId(), req.policyMode(), actor);
    }

    @PostMapping("/sync/batch")
    @PreAuthorize("hasAnyRole('CHECKER','SUPERVISOR','ADMIN')")
    public VerificationAndSyncService.SyncBatchResponse syncBatch(
            @RequestBody VerificationAndSyncService.SyncBatchRequest batch,
            @AuthenticationPrincipal StaffPrincipal actor) {
        return verification.processSyncBatch(batch, actor);
    }
}
