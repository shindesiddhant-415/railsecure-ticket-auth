package com.railsecure.identity;

import com.railsecure.audit.AuditService;
import com.railsecure.common.ApiException;
import com.railsecure.common.RailSecureProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class AuthController {

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {}
    public record PublicMetaResponse(
            String operatorName,
            String disclaimer,
            boolean demoEnabled,
            String replicaId,
            List<DemoAccountHint> demoAccounts
    ) {}
    public record DemoAccountHint(String username, String role, String label, String demoPassword) {}

    private final AuthenticationManager authManager;
    private final AuditService audit;
    private final RailSecureProperties props;

    public AuthController(AuthenticationManager authManager, AuditService audit, RailSecureProperties props) {
        this.authManager = authManager;
        this.audit = audit;
        this.props = props;
    }

    @GetMapping("/public/meta")
    public PublicMetaResponse publicMeta() {
        boolean demo = props.demo() != null && props.demo().enabled();
        List<DemoAccountHint> hints = demo ? List.of(
                new DemoAccountHint("issuer", "ISSUER", "Counter & Home Issuer (Ananya Rao)", "RailDemo!2027"),
                new DemoAccountHint("checker1", "CHECKER", "Primary Checker C1 (Rohan Kulkarni)", "RailDemo!2027"),
                new DemoAccountHint("checker2", "CHECKER", "Secondary Checker C1/C2 (Meera Nair)", "RailDemo!2027"),
                new DemoAccountHint("supervisor", "SUPERVISOR", "Shift Supervisor (Vikram Iyer)", "RailDemo!2027"),
                new DemoAccountHint("admin", "ADMIN", "System Admin (Priya Deshmukh)", "RailDemo!2027")
        ) : List.of();
        return new PublicMetaResponse(
                props.operatorName(),
                props.disclaimer(),
                demo,
                props.replicaId(),
                hints
        );
    }

    @GetMapping("/auth/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }

    @PostMapping("/auth/login")
    public StaffPrincipal.StaffView login(@Valid @RequestBody LoginRequest req,
                                          HttpServletRequest httpReq,
                                          HttpServletResponse httpRes) {
        Authentication auth;
        try {
            auth = authManager.authenticate(
                    new UsernamePasswordAuthenticationToken(req.username().trim(), req.password()));
        } catch (AuthenticationException ex) {
            audit.record(null, req.username().trim(), "UNKNOWN", "AUTH_LOGIN_FAILED",
                    "SESSION", null, "Invalid credentials", Map.of());
            throw ApiException.unauthorized("INVALID_CREDENTIALS", "Invalid username or password.");
        }

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);

        HttpSession session = httpReq.getSession(true);
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);

        StaffPrincipal principal = (StaffPrincipal) auth.getPrincipal();
        audit.record(principal.staffId(), principal.username(), principal.role(),
                "AUTH_LOGIN_SUCCESS", "SESSION", session.getId().substring(0, 8),
                "Staff login", Map.of());
        return principal.toView();
    }

    @PostMapping("/auth/logout")
    public Map<String, String> logout(HttpServletRequest req, @AuthenticationPrincipal StaffPrincipal principal) {
        if (principal != null) {
            audit.record(principal.staffId(), principal.username(), principal.role(),
                    "AUTH_LOGOUT", "SESSION", null, "Staff logout", Map.of());
        }
        HttpSession session = req.getSession(false);
        if (session != null) session.invalidate();
        SecurityContextHolder.clearContext();
        return Map.of("status", "logged_out");
    }

    @GetMapping("/auth/me")
    public StaffPrincipal.StaffView me(@AuthenticationPrincipal StaffPrincipal principal) {
        if (principal == null) throw ApiException.unauthorized("UNAUTHORIZED", "Not authenticated.");
        return principal.toView();
    }
}
