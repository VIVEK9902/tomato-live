package com.tomato.live.dispatch.repository;

import com.tomato.live.dispatch.model.DispatchJob;
import com.tomato.live.dispatch.model.DispatchJobStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class DispatchJobRepository {

    private static final String BASE_SELECT = """
            SELECT order_id, status, next_attempt_at, claim_token, lease_until,
                   attempt_count, dispatch_round, last_error_code, created_at, updated_at
            FROM dispatch_jobs
            """;

    private static final RowMapper<DispatchJob> ROW_MAPPER = (rs, rowNum) -> new DispatchJob(
            rs.getObject("order_id", UUID.class),
            DispatchJobStatus.valueOf(rs.getString("status")),
            toInstant(rs, "next_attempt_at"),
            rs.getObject("claim_token", UUID.class),
            toInstant(rs, "lease_until"),
            rs.getInt("attempt_count"),
            rs.getInt("dispatch_round"),
            rs.getString("last_error_code"),
            toInstant(rs, "created_at"),
            toInstant(rs, "updated_at")
    );

    private final JdbcTemplate jdbcTemplate;

    public DispatchJobRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Idempotently enqueues a dispatch job inside the same transaction as the READY update.
     */
    public void enqueueForOrder(UUID orderId) {
        jdbcTemplate.update(
                """
                INSERT INTO dispatch_jobs (order_id, status, next_attempt_at)
                VALUES (?, 'PENDING', clock_timestamp())
                ON CONFLICT (order_id) DO NOTHING
                """,
                orderId
        );
    }

    /**
     * Standalone claim query using FOR UPDATE SKIP LOCKED.
     * Commits immediately so external Redis GEO lookups never hold DB locks.
     */
    public List<DispatchJob> claimDueJobs(int batchSize, int leaseSeconds) {
        UUID claimToken = UUID.randomUUID();
        return jdbcTemplate.query(
                """
                WITH due AS (
                    SELECT order_id
                    FROM dispatch_jobs
                    WHERE (status IN ('PENDING', 'WAITING_OFFER') AND next_attempt_at <= clock_timestamp())
                       OR (status = 'PROCESSING' AND lease_until <= clock_timestamp())
                    ORDER BY next_attempt_at ASC, order_id ASC
                    FOR UPDATE SKIP LOCKED
                    LIMIT ?
                )
                UPDATE dispatch_jobs dj
                SET status = 'PROCESSING',
                    claim_token = ?,
                    lease_until = clock_timestamp() + make_interval(secs => ?),
                    attempt_count = dj.attempt_count + 1,
                    updated_at = clock_timestamp()
                FROM due
                WHERE dj.order_id = due.order_id
                RETURNING dj.order_id, dj.status, dj.next_attempt_at, dj.claim_token, dj.lease_until,
                          dj.attempt_count, dj.dispatch_round, dj.last_error_code, dj.created_at, dj.updated_at
                """,
                ROW_MAPPER,
                batchSize,
                claimToken,
                leaseSeconds
        );
    }

    public Optional<DispatchJob> findByOrderIdForUpdate(UUID orderId) {
        List<DispatchJob> results = jdbcTemplate.query(
                BASE_SELECT + " WHERE order_id = ? FOR UPDATE",
                ROW_MAPPER,
                orderId
        );
        return results.stream().findFirst();
    }

    public Optional<DispatchJob> findByOrderId(UUID orderId) {
        List<DispatchJob> results = jdbcTemplate.query(
                BASE_SELECT + " WHERE order_id = ?",
                ROW_MAPPER,
                orderId
        );
        return results.stream().findFirst();
    }

    public int markWaitingOffer(UUID orderId, UUID claimToken, Instant offerExpiresAt) {
        return jdbcTemplate.update(
                """
                UPDATE dispatch_jobs
                SET status = 'WAITING_OFFER',
                    next_attempt_at = ?,
                    claim_token = NULL,
                    lease_until = NULL,
                    last_error_code = NULL,
                    updated_at = clock_timestamp()
                WHERE order_id = ?
                  AND status = 'PROCESSING'
                  AND claim_token = ?
                  AND lease_until > clock_timestamp()
                """,
                Timestamp.from(offerExpiresAt),
                orderId,
                claimToken
        );
    }

    public int scheduleRetry(
            UUID orderId,
            UUID claimToken,
            long delayMillis,
            int nextRound,
            String errorCode
    ) {
        return jdbcTemplate.update(
                """
                UPDATE dispatch_jobs
                SET status = 'PENDING',
                    next_attempt_at = clock_timestamp() + make_interval(secs => ?),
                    claim_token = NULL,
                    lease_until = NULL,
                    dispatch_round = ?,
                    last_error_code = ?,
                    updated_at = clock_timestamp()
                WHERE order_id = ?
                  AND status = 'PROCESSING'
                  AND claim_token = ?
                  AND lease_until > clock_timestamp()
                """,
                delayMillis / 1000.0,
                nextRound,
                errorCode,
                orderId,
                claimToken
        );
    }

    public int expediteAfterExpiredOffer(UUID orderId) {
        return jdbcTemplate.update(
                """
                UPDATE dispatch_jobs
                SET status = 'PENDING',
                    next_attempt_at = clock_timestamp(),
                    claim_token = NULL,
                    lease_until = NULL,
                    last_error_code = 'OFFER_EXPIRED',
                    updated_at = clock_timestamp()
                WHERE order_id = ?
                  AND status IN ('PENDING', 'WAITING_OFFER', 'PROCESSING')
                """,
                orderId
        );
    }

    public int completeJob(UUID orderId) {
        return jdbcTemplate.update(
                """
                UPDATE dispatch_jobs
                SET status = 'COMPLETED',
                    claim_token = NULL,
                    lease_until = NULL,
                    last_error_code = NULL,
                    updated_at = clock_timestamp()
                WHERE order_id = ?
                  AND status NOT IN ('COMPLETED', 'CANCELLED')
                """,
                orderId
        );
    }

    public int completeJobIfClaimed(UUID orderId, UUID claimToken) {
        return jdbcTemplate.update(
                """
                UPDATE dispatch_jobs
                SET status = 'COMPLETED',
                    claim_token = NULL,
                    lease_until = NULL,
                    last_error_code = NULL,
                    updated_at = clock_timestamp()
                WHERE order_id = ?
                  AND status = 'PROCESSING'
                  AND claim_token = ?
                """,
                orderId,
                claimToken
        );
    }

    public int cancelJob(UUID orderId) {
        return jdbcTemplate.update(
                """
                UPDATE dispatch_jobs
                SET status = 'CANCELLED',
                    claim_token = NULL,
                    lease_until = NULL,
                    last_error_code = 'ORDER_CANCELLED',
                    updated_at = clock_timestamp()
                WHERE order_id = ?
                  AND status <> 'CANCELLED'
                """,
                orderId
        );
    }

    private static Instant toInstant(ResultSet rs, String col) throws SQLException {
        Timestamp ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }
}
