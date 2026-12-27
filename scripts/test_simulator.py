import hashlib
import hmac
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from simulator.config import validate_base_url
from simulator.invariants import evaluate_client_invariants
from simulator.metrics import summarize
from simulator.payments import build_signed_payment_request, normalize_amount
from simulator.reporting import write_reports
from simulator.state import OrderRecord, RiderRecord, SimulationState


class SimulatorUnitTest(unittest.TestCase):
    def test_validate_base_url_blocks_remote_without_opt_in(self):
        self.assertEqual(validate_base_url("http://127.0.0.1:19090/", False), "http://127.0.0.1:19090")
        self.assertEqual(validate_base_url("http://localhost:9090", False), "http://localhost:9090")
        with self.assertRaises(ValueError):
            validate_base_url("https://example.com", False)
        self.assertEqual(validate_base_url("https://example.com/", True), "https://example.com")
        with self.assertRaises(ValueError):
            validate_base_url("ftp://127.0.0.1:9090", False)

    def test_payment_signing_matches_hmac_sha256_exact_bytes(self):
        secret = "unit-test-ephemeral-secret"
        evt_id, raw, sig_hdr = build_signed_payment_request("ord-123", "250", secret, event_id="evt_1", timestamp=1700000000)
        self.assertEqual(evt_id, "evt_1")
        self.assertIn(b'"amount":250.00', raw)
        expected = hmac.new(secret.encode("utf-8"), b"1700000000." + raw, hashlib.sha256).hexdigest()
        self.assertEqual(sig_hdr, f"t=1700000000,v1={expected}")
        self.assertEqual(normalize_amount(250), "250.00")
        with self.assertRaises(ValueError):
            normalize_amount("0")
        with self.assertRaises(ValueError):
            normalize_amount("1.234")

    def test_metrics_summarize_percentiles(self):
        empty = summarize([])
        self.assertEqual(empty["count"], 0)
        s = summarize([10, 20, 30, 40, 50, 60, 70, 80, 90, 100])
        self.assertEqual(s["min"], 10.0)
        self.assertEqual(s["max"], 100.0)
        self.assertEqual(s["p50"], 50.0)
        self.assertEqual(s["p95"], 100.0)
        self.assertEqual(s["avg"], 55.0)

    def test_invariants_detect_double_assignment_and_capacity_violation(self):
        state = SimulationState()
        r = RiderRecord("r1", "tok", 2, 16.5, 80.6, active_orders={"o1"}, peak_occupancy=3)
        o = OrderRecord("o1", "c1", "ct", "rest1", "rt", "100.00", 16.5, 80.6, 16.51, 80.61, "k1", status="READY", assigned_rider_id="r1")
        state.riders["r1"] = r
        state.orders["o1"] = o
        state.double_assignments = 1
        state.capacity_violations = 1
        inv = evaluate_client_invariants(state, 1)
        self.assertEqual(inv["no_double_assignments"], "FAIL")
        self.assertEqual(inv["no_capacity_violations"], "FAIL")
        self.assertEqual(inv["all_orders_delivered"], "FAIL")
        self.assertEqual(inv["all_assignments_released"], "FAIL")

    def test_write_reports_outputs_json_and_md_without_secrets(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = {
                "run_id": "test-run",
                "overall_status": "PASS",
                "timestamp_utc": "2026-12-27T00:00:00Z",
                "git_commit": "abc1234",
                "seed": 42,
                "total_duration_s": 1.2,
                "injection_duration_s": 1.0,
                "http": {"total": 10, "rps": 8.3, "unexpected_http_errors": 0, "network_errors": 0, "timeouts": 0, "retries": 0},
                "cutoff": {"orders_scheduled": 1, "orders_created": 1},
                "final": {"orders_scheduled": 1, "orders_created": 1, "orders_delivered": 1},
                "latencies_ms": {"order_create": summarize([12.0])},
                "client_invariants": {"no_double_assignments": "PASS"},
                "db_audit": {"status": "UNVERIFIED", "reason": "test"},
                "sse": {"connected": 1},
            }
            jp, mp = write_reports(report, tmp, "smoke", "test-run")
            self.assertTrue(jp.exists())
            self.assertTrue(mp.exists())
            parsed = json.loads(jp.read_text(encoding="utf-8"))
            self.assertEqual(parsed["overall_status"], "PASS")
            self.assertIn("UNVERIFIED", mp.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
