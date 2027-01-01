package com.railsecure.identity;

import com.railsecure.audit.AuditService;
import com.railsecure.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    public record CreateStaffRequest(
            @NotBlank @Pattern(regexp = "[a-z0-9._-]{3,40}") String username,
            @NotBlank String displayName,
            @NotBlank @Email String email,
            @NotBlank String password,
            @NotBlank @Pattern(regexp = "ISSUER|CHECKER|SUPERVISOR|ADMIN") String role
    ) {}

    public record UpdateStaffRequest(
            @Pattern(regexp = "ISSUER|CHECKER|SUPERVISOR|ADMIN") String role,
            Boolean active,
            @NotBlank String reason
    ) {}

    public record EnrollDeviceRequest(
            @NotBlank String deviceId,
            @NotBlank String label,
            @NotBlank String platform
    ) {}

    public record RevokeDeviceRequest(@NotBlank String reason) {}

    private final JdbcTemplate jdbc;
    private final StaffUserDetailsService staffService;
    private final PasswordEncoder passwordEncoder;
    private final AuditService audit;

    public AdminController(JdbcTemplate jdbc,
                           StaffUserDetailsService staffService,
                           PasswordEncoder passwordEncoder,
                           AuditService audit) {
        this.jdbc = jdbc;
        this.staffService = staffService;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
    }

    @GetMapping("/staff")
    @PreAuthorize("hasAnyRole('ADMIN','SUPERVISOR')")
    public List<StaffPrincipal.StaffView> listStaff() {
        return staffService.listAllStaff();
    }

    @PostMapping("/staff")
    @PreAuthorize("hasRole('ADMIN')")
    public StaffPrincipal.StaffView createStaff(@Valid @RequestBody CreateStaffRequest req,
                                                @AuthenticationPrincipal StaffPrincipal actor) {
        if (req.password().length() < 8) {
            throw ApiException.badRequest("WEAK_PASSWORD", "Password must be at least 8 characters.");
        }
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO staff_users (staff_id, username, display_name, email, password_hash, role, active)
                VALUES (?, ?, ?, ?, ?, ?, TRUE)
                """,
                id, req.username(), req.displayName().trim(), req.email().trim().toLowerCase(),
                passwordEncoder.encode(req.password()), req.role());
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "STAFF_CREATED", "STAFF", id.toString(), "Admin created staff account",
                Map.of("username", req.username(), "role", req.role()));
        return new StaffPrincipal.StaffView(id, req.username(), req.displayName().trim(),
                req.email().trim().toLowerCase(), req.role(), true);
    }

    @PatchMapping("/staff/{staffId}")
    @PreAuthorize("hasRole('ADMIN')")
    public StaffPrincipal.StaffView updateStaff(@PathVariable UUID staffId,
                                                @Valid @RequestBody UpdateStaffRequest req,
                                                @AuthenticationPrincipal StaffPrincipal actor) {
        StaffPrincipal.StaffView existing = staffService.findViewById(staffId)
                .orElseThrow(() -> ApiException.notFound("STAFF_NOT_FOUND", "Staff member not found."));
        String newRole = req.role() == null ? existing.role() : req.role();
        boolean newActive = req.active() == null ? existing.active() : req.active();
        jdbc.update("UPDATE staff_users SET role = ?, active = ?, updated_at = NOW() WHERE staff_id = ?",
                newRole, newActive, staffId);
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "STAFF_UPDATED", "STAFF", staffId.toString(), req.reason(),
                Map.of("role", newRole, "active", newActive));
        return new StaffPrincipal.StaffView(staffId, existing.username(), existing.displayName(),
                existing.email(), newRole, newActive);
    }

    @GetMapping("/devices")
    @PreAuthorize("hasAnyRole('ADMIN','SUPERVISOR')")
    public List<StaffUserDetailsService.EnrolledDevice> listDevices() {
        return staffService.listDevices();
    }

    @PostMapping("/devices/enroll")
    @PreAuthorize("hasAnyRole('CHECKER','SUPERVISOR','ADMIN')")
    public StaffUserDetailsService.EnrolledDevice enrollDevice(@Valid @RequestBody EnrollDeviceRequest req,
                                                               @AuthenticationPrincipal StaffPrincipal actor) {
        if (!req.deviceId().matches("[A-Za-z0-9._-]{6,64}")) {
            throw ApiException.badRequest("INVALID_DEVICE_ID", "Device ID must be 6-64 alphanumeric/hyphen chars.");
        }
        var existing = staffService.findDevice(req.deviceId());
        if (existing.isPresent()) {
            var dev = existing.get();
            if ("REVOKED".equals(dev.status())) {
                throw ApiException.forbidden("DEVICE_REVOKED",
                        "This device has been revoked by an administrator. Reason: " + dev.revokedReason());
            }
            if (!dev.staffId().equals(actor.staffId()) && !"ADMIN".equals(actor.role())) {
                throw ApiException.forbidden("DEVICE_OWNER_MISMATCH",
                        "This device ID is enrolled to another staff member.");
            }
            staffService.touchDevice(dev.deviceId());
            return staffService.findDevice(dev.deviceId()).orElse(dev);
        }
        jdbc.update("""
                INSERT INTO enrolled_devices (device_id, label, staff_id, platform, status, enrolled_at, last_seen_at)
                VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)
                """,
                req.deviceId(), req.label().trim(), actor.staffId(), req.platform().trim(),
                Timestamp.from(Instant.now()), Timestamp.from(Instant.now()));
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "DEVICE_ENROLLED", "DEVICE", req.deviceId(), "Shift device enrollment",
                Map.of("label", req.label(), "platform", req.platform()));
        return staffService.findDevice(req.deviceId()).orElseThrow();
    }

    @PostMapping("/devices/{deviceId}/revoke")
    @PreAuthorize("hasRole('ADMIN')")
    public StaffUserDetailsService.EnrolledDevice revokeDevice(@PathVariable String deviceId,
                                                               @Valid @RequestBody RevokeDeviceRequest req,
                                                               @AuthenticationPrincipal StaffPrincipal actor) {
        int updated = jdbc.update("""
                UPDATE enrolled_devices
                SET status = 'REVOKED', revoked_reason = ?, revoked_at = NOW()
                WHERE device_id = ?
                """, req.reason().trim(), deviceId);
        if (updated == 0) {
            throw ApiException.notFound("DEVICE_NOT_FOUND", "Device not found.");
        }
        jdbc.update("UPDATE coach_assignments SET status = 'REVOKED', reason = ? WHERE device_id = ? AND status = 'ACTIVE'",
                "Device revoked: " + req.reason().trim(), deviceId);
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "DEVICE_REVOKED", "DEVICE", deviceId, req.reason().trim(), Map.of());
        return staffService.findDevice(deviceId).orElseThrow();
    }
}
