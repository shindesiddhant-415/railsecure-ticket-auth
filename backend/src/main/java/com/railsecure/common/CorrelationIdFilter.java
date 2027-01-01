package com.railsecure.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {
    public static final String HEADER = "X-Correlation-Id";
    public static final String REPLICA_HEADER = "X-RailSecure-Replica";
    public static final String MDC_KEY = "correlationId";
    public static final String REPLICA_MDC_KEY = "replicaId";

    private final RailSecureProperties props;

    public CorrelationIdFilter(RailSecureProperties props) {
        this.props = props;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String cid = req.getHeader(HEADER);
        if (cid == null || cid.isBlank() || cid.length() > 64 || !cid.matches("[A-Za-z0-9._-]+")) {
            cid = UUID.randomUUID().toString();
        }
        String replica = props.replicaId() == null ? "api-local-1" : props.replicaId();
        MDC.put(MDC_KEY, cid);
        MDC.put(REPLICA_MDC_KEY, replica);
        res.setHeader(HEADER, cid);
        res.setHeader(REPLICA_HEADER, replica);
        // Restrictive browser security headers
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader("Permissions-Policy", "camera=(self), microphone=(), geolocation=()");
        if (req.getRequestURI().startsWith("/api/")) {
            res.setHeader("Cache-Control", "no-store, no-cache, must-revalidate, private");
            res.setHeader("Pragma", "no-cache");
        }
        try {
            chain.doFilter(req, res);
        } finally {
            MDC.remove(MDC_KEY);
            MDC.remove(REPLICA_MDC_KEY);
        }
    }
}
