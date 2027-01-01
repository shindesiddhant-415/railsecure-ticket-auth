package com.railsecure.reporting;

import com.railsecure.common.RailSecureProperties;
import com.railsecure.ticketing.SigningKeyService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/reporting")
public class ReportingController {

    public record PolicySummaryRow(
            String policyMode,
            long acceptedCount,
            long conflictCount,
            long totalClaims
    ) {}

    public record MetricsSummary(
            Instant computedAt,
            String timeWindow,
            String replicaId,
            String activeSigningKid,
            long totalTicketsIssued,
            long activeTickets,
            long cancelledTickets,
            long reissuedTickets,
            long totalScanEvents,
            long inspectionsCount,
            long acceptedBoardings,
            long conflictBoardings,
            long openCases,
            long resolvedCases,
            long syncBatchesReceived,
            long outboxPendingCount,
            long outboxFailedCount,
            long oldestPendingOutboxSeconds,
            double p50ScanLatencyMs,
            double p95ScanLatencyMs,
            long counterStockAvailable,
            long counterStockIssued,
            long activeDevices,
            long revokedDevices,
            List<PolicySummaryRow> policyComparison
    ) {}

    private final JdbcTemplate jdbc;
    private final RailSecureProperties props;
    private final SigningKeyService signing;

    public ReportingController(JdbcTemplate jdbc, RailSecureProperties props, SigningKeyService signing) {
        this.jdbc = jdbc;
        this.props = props;
        this.signing = signing;
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAnyRole('ISSUER','CHECKER','SUPERVISOR','ADMIN')")
    public MetricsSummary summary() {
        long totalTickets = count("SELECT COUNT(*) FROM tickets");
        long activeTickets = count("SELECT COUNT(*) FROM tickets WHERE status = 'ISSUED' AND is_current = TRUE");
        long cancelled = count("SELECT COUNT(*) FROM tickets WHERE status = 'CANCELLED'");
        long reissued = count("SELECT COUNT(*) FROM tickets WHERE status = 'REISSUED'");
        long totalScans = count("SELECT COUNT(*) FROM scan_events");
        long inspections = count("SELECT COUNT(*) FROM scan_events WHERE action = 'INSPECT'");
        long accepted = count("SELECT COUNT(*) FROM boarding_claims WHERE status = 'ACCEPTED'");
        long conflicts = count("SELECT COUNT(*) FROM boarding_claims WHERE status = 'CONFLICT_PENDING_REVIEW'");
        long openCases = count("SELECT COUNT(*) FROM review_cases WHERE status IN ('OPEN','IN_REVIEW','REOPENED')");
        long resolvedCases = count("SELECT COUNT(*) FROM review_cases WHERE status = 'RESOLVED'");
        long syncBatches = count("SELECT COUNT(*) FROM sync_batches");
        long outboxPending = count("SELECT COUNT(*) FROM outbox_jobs WHERE status IN ('PENDING','PROCESSING')");
        long outboxFailed = count("SELECT COUNT(*) FROM outbox_jobs WHERE status = 'FAILED'");
        long oldestPendingSec = count("""
                SELECT COALESCE(EXTRACT(EPOCH FROM (NOW() - MIN(created_at)))::BIGINT, 0)
                FROM outbox_jobs WHERE status IN ('PENDING','PROCESSING')
                """);
        long stockAvail = count("SELECT COUNT(*) FROM counter_stock WHERE status = 'AVAILABLE'");
        long stockIssued = count("SELECT COUNT(*) FROM counter_stock WHERE status = 'ISSUED'");
        long devActive = count("SELECT COUNT(*) FROM enrolled_devices WHERE status = 'ACTIVE'");
        long devRevoked = count("SELECT COUNT(*) FROM enrolled_devices WHERE status = 'REVOKED'");

        Double p50 = jdbc.queryForObject("""
                SELECT COALESCE(percentile_cont(0.50) WITHIN GROUP (ORDER BY latency_ms), 0)
                FROM scan_events WHERE latency_ms IS NOT NULL AND received_at > NOW() - INTERVAL '24 hours'
                """, Double.class);
        Double p95 = jdbc.queryForObject("""
                SELECT COALESCE(percentile_cont(0.95) WITHIN GROUP (ORDER BY latency_ms), 0)
                FROM scan_events WHERE latency_ms IS NOT NULL AND received_at > NOW() - INTERVAL '24 hours'
                """, Double.class);

        List<PolicySummaryRow> policyRows = jdbc.query("""
                SELECT policy_mode,
                       COUNT(*) FILTER (WHERE status = 'ACCEPTED') AS accepted_count,
                       COUNT(*) FILTER (WHERE status = 'CONFLICT_PENDING_REVIEW') AS conflict_count,
                       COUNT(*) AS total_claims
                FROM boarding_claims
                GROUP BY policy_mode
                ORDER BY policy_mode
                """, (rs, i) -> new PolicySummaryRow(
                rs.getString("policy_mode"),
                rs.getLong("accepted_count"),
                rs.getLong("conflict_count"),
                rs.getLong("total_claims")
        ));

        return new MetricsSummary(
                Instant.now(),
                "All stored events (latency window: last 24h)",
                props.replicaId(),
                signing.getActiveKid(),
                totalTickets, activeTickets, cancelled, reissued,
                totalScans, inspections, accepted, conflicts,
                openCases, resolvedCases, syncBatches,
                outboxPending, outboxFailed, oldestPendingSec,
                p50 == null ? 0 : Math.round(p50 * 10.0) / 10.0,
                p95 == null ? 0 : Math.round(p95 * 10.0) / 10.0,
                stockAvail, stockIssued, devActive, devRevoked,
                policyRows
        );
    }

    @GetMapping("/outbox")
    @PreAuthorize("hasAnyRole('ISSUER','ADMIN')")
    public List<Map<String, Object>> outboxJobs() {
        return jdbc.queryForList("""
                SELECT job_id, job_type, aggregate_id, status, attempts, max_attempts, last_error, created_at, updated_at
                FROM outbox_jobs ORDER BY created_at DESC LIMIT 50
                """);
    }

    private long count(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0L : n;
    }
}
