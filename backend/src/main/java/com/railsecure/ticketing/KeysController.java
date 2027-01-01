package com.railsecure.ticketing;

import com.railsecure.audit.AuditService;
import com.railsecure.identity.StaffPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/keys")
public class KeysController {
    public record KeyActionRequest(@NotBlank String notes) {}

    private final SigningKeyService signing;
    private final AuditService audit;

    public KeysController(SigningKeyService signing, AuditService audit) {
        this.signing = signing;
        this.audit = audit;
    }

    @GetMapping("/jwks")
    public Map<String, Object> publicJwks() {
        return signing.getPublicJwks();
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','SUPERVISOR','CHECKER')")
    public List<SigningKeyService.SigningKeyMeta> listKeys() {
        return signing.listKeys();
    }

    @PostMapping("/rotate")
    @PreAuthorize("hasRole('ADMIN')")
    public SigningKeyService.SigningKeyMeta rotate(@Valid @RequestBody KeyActionRequest req,
                                                     @AuthenticationPrincipal StaffPrincipal actor) {
        SigningKeyService.SigningKeyMeta next = signing.rotateKey(req.notes());
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "SIGNING_KEY_ROTATED", "SIGNING_KEY", next.kid(), req.notes(),
                Map.of("algorithm", next.algorithm()));
        return next;
    }

    @PostMapping("/{kid}/revoke")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, String> revoke(@PathVariable String kid,
                                      @Valid @RequestBody KeyActionRequest req,
                                      @AuthenticationPrincipal StaffPrincipal actor) {
        signing.revokeKey(kid, req.notes());
        audit.record(actor.staffId(), actor.username(), actor.role(),
                "SIGNING_KEY_REVOKED", "SIGNING_KEY", kid, req.notes(), Map.of());
        return Map.of("kid", kid, "status", "REVOKED");
    }
}
