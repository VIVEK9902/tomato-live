import json
from pathlib import Path
import subprocess
from typing import Any

from .state import SimulationState


def evaluate_client_invariants(state: SimulationState, expected_orders: int) -> dict[str, str]:
    delivered = sum(1 for o in state.orders.values() if o.status == "DELIVERED")
    peak_rider = max((r.peak_occupancy for r in state.riders.values()), default=0)
    max_cap = max((r.capacity for r in state.riders.values()), default=0)
    return {
        "no_double_assignments": "PASS" if state.double_assignments == 0 else "FAIL",
        "no_capacity_violations": "PASS" if state.capacity_violations == 0 and peak_rider <= max_cap else "FAIL",
        "all_orders_created": "PASS" if len(state.orders) == expected_orders else "FAIL",
        "all_orders_delivered": "PASS" if delivered == expected_orders else "FAIL",
        "all_assignments_released": "PASS" if all(len(r.active_orders) == 0 for r in state.riders.values()) else "FAIL",
    }


def run_sql_audit(
    container: str,
    pg_user: str,
    pg_db: str,
    order_ids: list[str],
    rider_ids: list[str],
) -> dict[str, Any]:
    if not container or not order_ids or not rider_ids:
        return {"status": "UNVERIFIED", "reason": "No audit container or empty run IDs"}

    sql_path = Path(__file__).resolve().parent.parent / "sql" / "verify-dispatch-invariants.sql"
    template = sql_path.read_text(encoding="utf-8")
    order_sql = ",".join(f"'{oid}'" for oid in order_ids)
    rider_sql = ",".join(f"'{rid}'" for rid in rider_ids)
    rendered = template.replace(":run_order_ids", order_sql).replace(":run_rider_ids", rider_sql)

    try:
        proc = subprocess.run(
            ["docker", "exec", "-i", container, "psql", "-U", pg_user, "-d", pg_db, "-t", "-A", "-v", "ON_ERROR_STOP=1"],
            input=rendered,
            text=True,
            capture_output=True,
            timeout=30,
        )
    except Exception as exc:
        return {"status": "UNVERIFIED", "reason": f"psql execution error: {type(exc).__name__}"}

    if proc.returncode != 0:
        return {"status": "UNVERIFIED", "reason": proc.stderr.strip()[:240]}

    raw = proc.stdout.strip()
    try:
        audit = json.loads(raw)
    except Exception:
        return {"status": "UNVERIFIED", "reason": "Could not parse audit JSON"}

    zero_checks = [
        "multiple_accepted_offers",
        "multiple_pending_offers",
        "duplicate_assignments",
        "order_assignment_mismatch",
        "assignment_offer_mismatch",
        "unreleased_terminal_assignments",
        "accepted_at_or_after_expiry",
        "unpaid_accepted_or_later",
        "stuck_ready_jobs",
        "invalid_history_records",
        "historical_capacity_violations",
        "current_capacity_violations",
    ]
    failed = [k for k in zero_checks if int(audit.get(k, 0)) != 0]
    audit["status"] = "PASS" if not failed else "FAIL"
    audit["failed_checks"] = failed
    return audit
