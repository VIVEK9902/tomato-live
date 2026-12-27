-- Read-only dispatch, capacity, lifecycle, and latency invariant audit.
-- Scoped strictly to orders and riders created by a single simulator run.
-- Pass psql variables:
--   -v run_order_ids="'uuid1','uuid2',..."
--   -v run_rider_ids="'uuid1','uuid2',..."
-- Outputs a single JSON object containing exact counts and DB-side dispatch latency percentiles.
--
-- Limitations documented honestly:
--   Historical occupancy is reconstructed from persisted half-open intervals:
--     assignments:  [assigned_at, COALESCE(released_at, 'infinity'))
--     reservations: [offered_at, LEAST(expires_at, COALESCE(accepted_at, expired_at, cancelled_at, expires_at)))
--   Equal timestamps are ordered as releases (-1) before acquisitions (+1) so a reservation
--   converting into an assignment at accepted_at never falsely double-counts the same order.
--   Sub-millisecond lock waits inside PostgreSQL transactions are proven by DispatchConcurrencyIT.

WITH run_orders AS (
    SELECT * FROM orders WHERE id IN (:run_order_ids)
),
run_riders AS (
    SELECT * FROM rider_profiles WHERE actor_id IN (:run_rider_ids)
),
run_offers AS (
    SELECT ro.* FROM rider_offers ro WHERE ro.order_id IN (:run_order_ids)
),
run_assignments AS (
    SELECT ra.* FROM rider_assignments ra WHERE ra.order_id IN (:run_order_ids)
),
run_jobs AS (
    SELECT dj.* FROM dispatch_jobs dj WHERE dj.order_id IN (:run_order_ids)
),
multiple_accepted AS (
    SELECT COUNT(*) AS cnt FROM (
        SELECT order_id FROM run_offers WHERE status = 'ACCEPTED'
        GROUP BY order_id HAVING COUNT(*) > 1
    ) t
),
multiple_pending AS (
    SELECT COUNT(*) AS cnt FROM (
        SELECT order_id FROM run_offers WHERE status = 'PENDING'
        GROUP BY order_id HAVING COUNT(*) > 1
    ) t
),
duplicate_assignments AS (
    SELECT COUNT(*) AS cnt FROM (
        SELECT order_id FROM run_assignments
        GROUP BY order_id HAVING COUNT(*) > 1
    ) t
),
order_assignment_mismatch AS (
    SELECT COUNT(*) AS cnt
    FROM run_orders o
    LEFT JOIN run_assignments ra ON ra.order_id = o.id
    WHERE (o.assigned_rider_id IS DISTINCT FROM ra.rider_id)
),
assignment_offer_mismatch AS (
    SELECT COUNT(*) AS cnt
    FROM run_assignments ra
    JOIN run_offers ro ON ro.id = ra.offer_id
    WHERE ro.order_id <> ra.order_id
       OR ro.rider_id <> ra.rider_id
       OR ro.status <> 'ACCEPTED'
),
unreleased_terminal_assignments AS (
    SELECT COUNT(*) AS cnt
    FROM run_assignments ra
    JOIN run_orders o ON o.id = ra.order_id
    WHERE o.status IN ('DELIVERED', 'CANCELLED')
      AND ra.released_at IS NULL
),
accepted_at_or_after_expiry AS (
    SELECT COUNT(*) AS cnt
    FROM run_offers
    WHERE status = 'ACCEPTED'
      AND accepted_at >= expires_at
),
unpaid_accepted_or_later AS (
    SELECT COUNT(*) AS cnt
    FROM run_orders
    WHERE status IN ('ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED')
      AND paid_at IS NULL
),
stuck_jobs AS (
    SELECT COUNT(*) AS cnt
    FROM run_jobs dj
    JOIN run_orders o ON o.id = dj.order_id
    WHERE o.status = 'READY'
      AND o.assigned_rider_id IS NULL
      AND dj.status IN ('PENDING', 'PROCESSING', 'WAITING_OFFER')
),
invalid_history_gaps AS (
    SELECT COUNT(*) AS cnt
    FROM (
        SELECT order_id, COUNT(*) AS hist_cnt, MAX(order_version) AS max_ver
        FROM order_status_history
        WHERE order_id IN (:run_order_ids)
        GROUP BY order_id
    ) h
    JOIN run_orders o ON o.id = h.order_id
    WHERE h.hist_cnt < 1
       OR o.status = 'DELIVERED' AND NOT EXISTS (
           SELECT 1 FROM order_status_history osh
           WHERE osh.order_id = o.id AND osh.new_status = 'DELIVERED'
       )
),
load_events AS (
    -- Assignment intervals: [assigned_at, released_at)
    SELECT ra.rider_id, ra.assigned_at AS ts, 1 AS delta
    FROM run_assignments ra
    WHERE ra.rider_id IN (:run_rider_ids)
    UNION ALL
    SELECT ra.rider_id, ra.released_at AS ts, -1 AS delta
    FROM run_assignments ra
    WHERE ra.rider_id IN (:run_rider_ids) AND ra.released_at IS NOT NULL
    UNION ALL
    -- Offer reservation intervals: [offered_at, end_ts) where end_ts is earliest boundary
    SELECT ro.rider_id, ro.offered_at AS ts, 1 AS delta
    FROM run_offers ro
    WHERE ro.rider_id IN (:run_rider_ids)
    UNION ALL
    SELECT ro.rider_id,
           LEAST(ro.expires_at, COALESCE(ro.accepted_at, ro.expired_at, ro.cancelled_at, ro.expires_at)) AS ts,
           -1 AS delta
    FROM run_offers ro
    WHERE ro.rider_id IN (:run_rider_ids)
),
ordered_load AS (
    SELECT rider_id,
           ts,
           delta,
           SUM(delta) OVER (
               PARTITION BY rider_id
               ORDER BY ts ASC, delta ASC
               ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW
           ) AS running_load
    FROM load_events
),
rider_peaks AS (
    SELECT rp.actor_id AS rider_id,
           rp.capacity,
           COALESCE(MAX(ol.running_load), 0) AS peak_load
    FROM run_riders rp
    LEFT JOIN ordered_load ol ON ol.rider_id = rp.actor_id
    GROUP BY rp.actor_id, rp.capacity
),
active_now AS (
    SELECT rp.actor_id,
           rp.capacity,
           (SELECT COUNT(*) FROM run_assignments ra WHERE ra.rider_id = rp.actor_id AND ra.released_at IS NULL) AS active_assignments,
           (SELECT COUNT(*) FROM run_offers ro WHERE ro.rider_id = rp.actor_id AND ro.status = 'PENDING' AND ro.expires_at > clock_timestamp()) AS active_reservations
    FROM run_riders rp
),
dispatch_latencies AS (
    SELECT
        o.id,
        EXTRACT(EPOCH FROM (MIN(ro.offered_at) - o.ready_at)) * 1000.0 AS ready_to_first_offer_ms,
        EXTRACT(EPOCH FROM (ra.assigned_at - o.ready_at)) * 1000.0 AS ready_to_assign_ms
    FROM run_orders o
    LEFT JOIN run_offers ro ON ro.order_id = o.id
    LEFT JOIN run_assignments ra ON ra.order_id = o.id
    WHERE o.ready_at IS NOT NULL
    GROUP BY o.id, o.ready_at, ra.assigned_at
)
SELECT json_build_object(
    'orders_found', (SELECT COUNT(*) FROM run_orders),
    'orders_delivered', (SELECT COUNT(*) FROM run_orders WHERE status = 'DELIVERED'),
    'orders_cancelled', (SELECT COUNT(*) FROM run_orders WHERE status = 'CANCELLED'),
    'orders_ready_unassigned', (SELECT COUNT(*) FROM run_orders WHERE status = 'READY' AND assigned_rider_id IS NULL),
    'offers_total', (SELECT COUNT(*) FROM run_offers),
    'offers_expired', (SELECT COUNT(*) FROM run_offers WHERE status = 'EXPIRED'),
    'offers_accepted', (SELECT COUNT(*) FROM run_offers WHERE status = 'ACCEPTED'),
    'reassigned_orders', (
        SELECT COUNT(*) FROM (
            SELECT order_id FROM run_offers GROUP BY order_id HAVING COUNT(*) > 1
        ) t
    ),
    'multiple_accepted_offers', (SELECT cnt FROM multiple_accepted),
    'multiple_pending_offers', (SELECT cnt FROM multiple_pending),
    'duplicate_assignments', (SELECT cnt FROM duplicate_assignments),
    'order_assignment_mismatch', (SELECT cnt FROM order_assignment_mismatch),
    'assignment_offer_mismatch', (SELECT cnt FROM assignment_offer_mismatch),
    'unreleased_terminal_assignments', (SELECT cnt FROM unreleased_terminal_assignments),
    'accepted_at_or_after_expiry', (SELECT cnt FROM accepted_at_or_after_expiry),
    'unpaid_accepted_or_later', (SELECT cnt FROM unpaid_accepted_or_later),
    'stuck_ready_jobs', (SELECT cnt FROM stuck_jobs),
    'invalid_history_records', (SELECT cnt FROM invalid_history_gaps),
    'db_reconstructed_peak_occupancy', (SELECT COALESCE(MAX(peak_load), 0) FROM rider_peaks),
    'riders_reaching_capacity', (SELECT COUNT(*) FROM rider_peaks WHERE peak_load = capacity),
    'historical_capacity_violations', (SELECT COUNT(*) FROM rider_peaks WHERE peak_load > capacity),
    'active_assignments_now', (SELECT COALESCE(SUM(active_assignments), 0) FROM active_now),
    'active_reservations_now', (SELECT COALESCE(SUM(active_reservations), 0) FROM active_now),
    'current_capacity_violations', (SELECT COUNT(*) FROM active_now WHERE (active_assignments + active_reservations) > capacity),
    'ready_to_first_offer_ms', (
        SELECT json_build_object(
            'min', ROUND(COALESCE(MIN(ready_to_first_offer_ms), 0)::numeric, 1),
            'avg', ROUND(COALESCE(AVG(ready_to_first_offer_ms), 0)::numeric, 1),
            'p50', ROUND(COALESCE(percentile_cont(0.50) WITHIN GROUP (ORDER BY ready_to_first_offer_ms), 0)::numeric, 1),
            'p95', ROUND(COALESCE(percentile_cont(0.95) WITHIN GROUP (ORDER BY ready_to_first_offer_ms), 0)::numeric, 1),
            'p99', ROUND(COALESCE(percentile_cont(0.99) WITHIN GROUP (ORDER BY ready_to_first_offer_ms), 0)::numeric, 1),
            'max', ROUND(COALESCE(MAX(ready_to_first_offer_ms), 0)::numeric, 1)
        )
        FROM dispatch_latencies WHERE ready_to_first_offer_ms IS NOT NULL
    ),
    'ready_to_assign_ms', (
        SELECT json_build_object(
            'min', ROUND(COALESCE(MIN(ready_to_assign_ms), 0)::numeric, 1),
            'avg', ROUND(COALESCE(AVG(ready_to_assign_ms), 0)::numeric, 1),
            'p50', ROUND(COALESCE(percentile_cont(0.50) WITHIN GROUP (ORDER BY ready_to_assign_ms), 0)::numeric, 1),
            'p95', ROUND(COALESCE(percentile_cont(0.95) WITHIN GROUP (ORDER BY ready_to_assign_ms), 0)::numeric, 1),
            'p99', ROUND(COALESCE(percentile_cont(0.99) WITHIN GROUP (ORDER BY ready_to_assign_ms), 0)::numeric, 1),
            'max', ROUND(COALESCE(MAX(ready_to_assign_ms), 0)::numeric, 1)
        )
        FROM dispatch_latencies WHERE ready_to_assign_ms IS NOT NULL
    )
) AS audit_json;
