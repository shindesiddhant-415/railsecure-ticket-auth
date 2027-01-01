package com.railsecure.ticketing;

import com.railsecure.common.RailSecureProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Authenticates X-Adapter-Key BEFORE Spring MVC JSON parsing and Bean Validation
 * so unauthenticated callers always receive HTTP 401 (never validation 400).
 */
@Component
@Order(5)
public class AdapterKeyAuthFilter extends OncePerRequestFilter {
    private final RailSecureProperties props;

    public AdapterKeyAuthFilter(RailSecureProperties props) {
        this.props = props;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!req.getRequestURI().startsWith("/api/v1/adapter/")) {
            chain.doFilter(req, res);
            return;
        }
        if ("OPTIONS".equalsIgnoreCase(req.getMethod())) {
            chain.doFilter(req, res);
            return;
        }

        String expected = props.adapterApiKey();
        if (expected == null || expected.isBlank()) {
            writeError(res, HttpStatus.SERVICE_UNAVAILABLE, "ADAPTER_DISABLED",
                    "Mock booking adapter key is not configured.");
            return;
        }
        String provided = req.getHeader("X-Adapter-Key");
        if (provided == null || provided.isBlank()) {
            writeError(res, HttpStatus.UNAUTHORIZED, "ADAPTER_KEY_MISSING",
                    "X-Adapter-Key header is required.");
            return;
        }
        boolean match = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8)
        );
        if (!match) {
            writeError(res, HttpStatus.UNAUTHORIZED, "ADAPTER_KEY_INVALID",
                    "Invalid booking adapter API key.");
            return;
        }
        chain.doFilter(req, res);
    }

    private void writeError(HttpServletResponse res, HttpStatus status, String code, String msg) throws IOException {
        res.setStatus(status.value());
        res.setContentType("application/json");
        res.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + msg + "\",\"status\":" + status.value() + "}");
    }
}
