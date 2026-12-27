import json
from pathlib import Path
from typing import Any


def write_reports(report: dict[str, Any], output_dir: str, profile: str, run_id: str) -> tuple[Path, Path]:
    out_dir = Path(output_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    json_path = out_dir / f"{profile}-{run_id}.json"
    md_path = out_dir / f"{profile}-{run_id}.md"

    json_path.write_text(json.dumps(report, indent=2), encoding="utf-8")

    lat = report.get("latencies_ms", {})
    lines = [
        f"# Tomato Live Simulator Report — {profile} ({run_id})",
        "",
        f"- **Overall Result:** **{report['overall_status']}**",
        f"- **Timestamp (UTC):** `{report['timestamp_utc']}`",
        f"- **Git Commit:** `{report['git_commit']}`",
        f"- **Seed:** `{report['seed']}`",
        f"- **Total Duration:** `{report['total_duration_s']}s`",
        f"- **Injection Duration:** `{report['injection_duration_s']}s`",
        f"- **HTTP Requests:** `{report['http']['total']}` (`{report['http']['rps']}` req/s), unexpected errors: `{report['http']['unexpected_http_errors']}`, network errors: `{report['http']['network_errors']}`, timeouts: `{report['http']['timeouts']}`, retries: `{report['http']['retries']}`",
        "",
        "## Cutoff vs Final Results",
        "",
        "| Metric | At Cutoff | Final (Post-Drain) |",
        "|---|---:|---:|",
    ]
    cutoff = report.get("cutoff", {})
    final = report.get("final", {})
    for key in ("orders_scheduled", "create_requests_started", "orders_created", "orders_paid", "orders_ready", "orders_assigned", "orders_delivered", "orders_remaining_undelivered"):
        lines.append(f"| `{key}` | {cutoff.get(key, 0)} | {final.get(key, 0)} |")

    lines.extend(["", "## Latencies (ms)", "", "| Operation | Count | Min | Avg | p50 | p95 | p99 | Max |", "|---|---:|---:|---:|---:|---:|---:|---:|"])
    for name, s in lat.items():
        lines.append(f"| `{name}` | {s['count']} | {s['min']} | {s['avg']} | {s['p50']} | {s['p95']} | {s['p99']} | {s['max']} |")

    lines.extend(["", "## Client Invariants", ""])
    for k, v in report.get("client_invariants", {}).items():
        lines.append(f"- `{k}`: **{v}**")

    audit = report.get("db_audit", {})
    lines.extend(["", f"## DB Invariant Audit: **{audit.get('status', 'UNVERIFIED')}**", ""])
    if audit.get("status") in ("PASS", "FAIL"):
        for k in ("orders_delivered", "offers_total", "offers_expired", "reassigned_orders", "multiple_accepted_offers", "duplicate_assignments", "db_reconstructed_peak_occupancy", "riders_reaching_capacity", "historical_capacity_violations", "current_capacity_violations", "unreleased_terminal_assignments", "stuck_ready_jobs"):
            lines.append(f"- `{k}`: `{audit.get(k)}`")
    else:
        lines.append(f"- Reason: `{audit.get('reason', 'not configured')}`")

    lines.extend(["", "## SSE Tracking", "", f"```json\n{json.dumps(report.get('sse', {}), indent=2)}\n```", ""])
    if report.get("saturation"):
        lines.extend(["## Saturation Checks", "", f"```json\n{json.dumps(report['saturation'], indent=2)}\n```", ""])
    if report.get("limitations"):
        lines.extend(["## Limitations", ""])
        for item in report["limitations"]:
            lines.append(f"- {item}")

    md_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return json_path, md_path
