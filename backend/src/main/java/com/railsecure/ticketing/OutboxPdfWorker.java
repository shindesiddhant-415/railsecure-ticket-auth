package com.railsecure.ticketing;

import com.railsecure.common.RailSecureProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Transactional Outbox worker for asynchronous Home PDF generation.
 * Uses FOR UPDATE SKIP LOCKED so multiple API replicas never process the same job twice.
 * Keeps PDF rendering strictly off the hot issuance transaction!
 */
@Component
public class OutboxPdfWorker {
    private static final Logger log = LoggerFactory.getLogger(OutboxPdfWorker.class);

    private record JobRow(UUID jobId, String aggregateId, int attempts, int maxAttempts) {}

    private final JdbcTemplate jdbc;
    private final TicketingService ticketing;
    private final PdfRenderService pdfRenderer;
    private final TransactionTemplate tx;
    private final RailSecureProperties props;

    public OutboxPdfWorker(JdbcTemplate jdbc,
                           TicketingService ticketing,
                           PdfRenderService pdfRenderer,
                           TransactionTemplate tx,
                           RailSecureProperties props) {
        this.jdbc = jdbc;
        this.ticketing = ticketing;
        this.pdfRenderer = pdfRenderer;
        this.tx = tx;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${railsecure.outbox.poll-interval-ms:1500}")
    public void pollOutbox() {
        if (props.outbox() != null && !props.outbox().enabled()) return;
        for (int i = 0; i < 5; i++) {
            boolean didWork = processNextJob();
            if (!didWork) break;
        }
    }

    public boolean processNextJob() {
        JobRow claimed = tx.execute(status -> {
            List<JobRow> rows = jdbc.query("""
                    SELECT job_id, aggregate_id, attempts, max_attempts
                    FROM outbox_jobs
                    WHERE job_type = 'RENDER_HOME_PDF'
                      AND status = 'PENDING'
                      AND next_retry_at <= NOW()
                    ORDER BY created_at ASC
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                    """, (rs, i) -> new JobRow(
                    rs.getObject("job_id", UUID.class),
                    rs.getString("aggregate_id"),
                    rs.getInt("attempts"),
                    rs.getInt("max_attempts")
            ));
            if (rows.isEmpty()) return null;
            JobRow row = rows.getFirst();
            jdbc.update("UPDATE outbox_jobs SET status = 'PROCESSING', attempts = attempts + 1, updated_at = NOW() WHERE job_id = ?",
                    row.jobId());
            return row;
        });

        if (claimed == null) return false;

        try {
            var ticketOpt = ticketing.getTicketById(claimed.aggregateId());
            if (ticketOpt.isEmpty()) {
                markCompleted(claimed.jobId());
                return true;
            }
            var ticket = ticketOpt.get();
            Path pdfPath = pdfRenderer.renderHomePdf(ticket, ticket.legIds());
            jdbc.update("""
                    UPDATE tickets SET pdf_status = 'READY_TO_PRINT', pdf_path = ?, pdf_error = NULL
                    WHERE ticket_id = ?
                    """, pdfPath.toString(), ticket.ticketId());
            markCompleted(claimed.jobId());
        } catch (Exception e) {
            int nextAttempt = claimed.attempts() + 1;
            String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (err.length() > 230) err = err.substring(0, 230);
            if (nextAttempt >= claimed.maxAttempts()) {
                jdbc.update("UPDATE outbox_jobs SET status = 'FAILED', last_error = ?, updated_at = NOW() WHERE job_id = ?",
                        err, claimed.jobId());
                jdbc.update("UPDATE tickets SET pdf_status = 'PRINT_FAILED', pdf_error = ? WHERE ticket_id = ?",
                        err, claimed.aggregateId());
                log.error("PDF outbox job {} permanently failed after {} attempts: {}", claimed.jobId(), nextAttempt, err);
            } else {
                long delaySec = (long) Math.min(60, Math.pow(2, nextAttempt) * 2);
                jdbc.update("""
                        UPDATE outbox_jobs SET status = 'PENDING', last_error = ?, next_retry_at = ?, updated_at = NOW()
                        WHERE job_id = ?
                        """, err, Timestamp.from(Instant.now().plusSeconds(delaySec)), claimed.jobId());
                log.warn("PDF outbox job {} failed attempt {}, retrying in {}s: {}", claimed.jobId(), nextAttempt, delaySec, err);
            }
        }
        return true;
    }

    private void markCompleted(UUID jobId) {
        jdbc.update("UPDATE outbox_jobs SET status = 'COMPLETED', last_error = NULL, updated_at = NOW() WHERE job_id = ?", jobId);
    }
}
