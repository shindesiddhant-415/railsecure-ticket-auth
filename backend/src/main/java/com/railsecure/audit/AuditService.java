package com.railsecure.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.railsecure.common.CorrelationIdFilter;
import com.railsecure.common.RailSecureProperties;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Service
public class AuditService {
    private static final Set<String> REDACTED_KEYS = Set.of(
            "password", "passwordHash", "secret", "token", "jws", "jwsCompact",
            "privateKey", "apiKey", "cookie", "authorization", "qr"
    );

    public record AuditEntry(
            long auditId,
            UUID actorStaffId,
            String actorUsername,
            String actorRole,
            String action,
            String resourceType,
            String resourceId,
            String reason,
            String metadataJson,
            String correlationId,
            String replicaId,
            Instant createdAt
    ) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final RailSecureProperties props;

    public AuditService(JdbcTemplate jdbc, ObjectMapper mapper, RailSecureProperties props) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.props = props;
    }

    public void record(UUID actorStaffId,
                       String actorUsername,
                       String actorRole,
                       String action,
                       String resourceType,
                       String resourceId,
                       String reason,
                       Map<String, Object> metadata) {
        String safeJson = toRedactedJson(metadata);
        String cid = MDC.get(CorrelationIdFilter.MDC_KEY);
        if (cid == null || cid.isBlank()) cid = UUID.randomUUID().toString();
        String replica = props.replicaId() == null ? "api-local-1" : props.replicaId();

        jdbc.update("""
                INSERT INTO audit_logs (
                    actor_staff_id, actor_username, actor_role, action,
                    resource_type, resource_id, reason, metadata_json,
                    correlation_id, replica_id, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                actorStaffId,
                actorUsername == null ? "system" : actorUsername,
                actorRole == null ? "SYSTEM" : actorRole,
                action,
                resourceType,
                resourceId,
                reason,
                safeJson,
                cid,
                replica,
                Timestamp.from(Instant.now())
        );
    }

    public List<AuditEntry> list(int limit, String actionFilter, String resourceType) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        StringBuilder sql = new StringBuilder("""
                SELECT audit_id, actor_staff_id, actor_username, actor_role, action,
                       resource_type, resource_id, reason, metadata_json,
                       correlation_id, replica_id, created_at
                FROM audit_logs WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        if (actionFilter != null && !actionFilter.isBlank()) {
            sql.append(" AND action = ?");
            params.add(actionFilter.trim());
        }
        if (resourceType != null && !resourceType.isBlank()) {
            sql.append(" AND resource_type = ?");
            params.add(resourceType.trim());
        }
        sql.append(" ORDER BY audit_id DESC LIMIT ?");
        params.add(safeLimit);

        return jdbc.query(sql.toString(), (rs, i) -> new AuditEntry(
                rs.getLong("audit_id"),
                rs.getObject("actor_staff_id", UUID.class),
                rs.getString("actor_username"),
                rs.getString("actor_role"),
                rs.getString("action"),
                rs.getString("resource_type"),
                rs.getString("resource_id"),
                rs.getString("reason"),
                rs.getString("metadata_json"),
                rs.getString("correlation_id"),
                rs.getString("replica_id"),
                rs.getTimestamp("created_at").toInstant()
        ), params.toArray());
    }

    private String toRedactedJson(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) return "{}";
        Map<String, Object> safe = new LinkedHashMap<>();
        metadata.forEach((k, v) -> {
            String lower = k.toLowerCase(Locale.ROOT);
            if (REDACTED_KEYS.stream().anyMatch(lower::contains)) {
                safe.put(k, "[REDACTED]");
            } else {
                safe.put(k, v);
            }
        });
        try {
            return mapper.writeValueAsString(safe);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }
}
