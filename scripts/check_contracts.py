#!/usr/bin/env python3
"""API contract regression verifier for Tomato Live (Phase 11).

Covers all 15 endpoints, snake_case shapes, error envelopes, idempotency,
HMAC webhook signature + replay rejection, role/ownership checks, SSE content type,
support fallback (zero Groq calls), /docs, /v3/api-docs, and /actuator/health.
"""

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request
import uuid

from simulator.payments import build_signed_payment_request


def req(base: str, method: str, path: str, body=None, raw_body=None, token=None, headers=None, accept="application/json"):
    data = raw_body if raw_body is not None else (None if body is None else json.dumps(body).encode("utf-8"))
    hdrs = {"Accept": accept}
    if data is not None:
        hdrs["Content-Type"] = "application/json"
    if token:
        hdrs["Authorization"] = f"Bearer {token}"
    if headers:
        hdrs.update(headers)
    r = urllib.request.Request(base + path, data=data, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(r, timeout=10) as resp:
            raw = resp.read()
            ctype = resp.headers.get("Content-Type", "")
            return resp.status, (json.loads(raw.decode("utf-8")) if "application/json" in ctype and raw else raw.decode("utf-8", "replace")), ctype
    except urllib.error.HTTPError as e:
        raw = e.read()
        ctype = e.headers.get("Content-Type", "")
        parsed = json.loads(raw.decode("utf-8")) if "application/json" in ctype and raw else raw.decode("utf-8", "replace")
        return e.code, parsed, ctype


def assert_error_envelope(body, expected_code=None):
    assert isinstance(body, dict) and "error" in body, f"Missing error envelope: {body}"
    err = body["error"]
    assert "code" in err and "message" in err and "request_id" in err, f"Incomplete error envelope: {err}"
    if expected_code:
        assert err["code"] == expected_code, f"Expected {expected_code}, got {err['code']}"


def main() -> int:
    p = argparse.ArgumentParser()
    p.add_argument("--base-url", default="http://127.0.0.1:19090")
    args = p.parse_args()
    base = args.base_url.rstrip("/")
    secret = os.environ.get("PAYMENT_WEBHOOK_SECRET", "")
    if not secret:
        print("ERROR: PAYMENT_WEBHOOK_SECRET required", file=sys.stderr)
        return 2

    # 1. Public health, OpenAPI, Swagger redirect
    st, health, _ = req(base, "GET", "/actuator/health")
    assert st == 200 and health.get("status") == "UP" and "components" not in health
    st, docs_json, _ = req(base, "GET", "/v3/api-docs")
    assert st == 200 and "paths" in docs_json
    for required_path in [
        "/api/eval/actors", "/api/orders", "/api/orders/{id}/status", "/api/orders/{id}",
        "/api/payments/webhook", "/api/riders/{id}/location", "/api/riders/{id}/offers",
        "/api/riders/{id}/offers/{offerId}/accept", "/api/orders/{id}/track",
        "/api/support/ask", "/api/admin/delays", "/api/auth/me",
    ]:
        assert required_path in docs_json["paths"], f"Missing OpenAPI path: {required_path}"

    # 2. Eval actors exact contract (no wrapper, exact fields, rider_capacity)
    st, actors, _ = req(base, "POST", "/api/eval/actors", {
        "riders": 1, "restaurants": 1, "customers": 2,
        "near": {"lat": 16.5062, "lng": 80.6480}, "rider_capacity": 2,
    })
    assert st == 200 and set(actors.keys()) == {"riders", "restaurants", "customers"}
    rider = actors["riders"][0]
    rest = actors["restaurants"][0]
    cust1, cust2 = actors["customers"][0], actors["customers"][1]
    assert set(rider.keys()) == {"id", "token", "capacity"} and rider["capacity"] == 2
    assert set(rest.keys()) == {"id", "token"} and set(cust1.keys()) == {"id", "token"}

    # 3. /api/auth/me
    st, me, _ = req(base, "GET", "/api/auth/me", token=rider["token"])
    assert st == 200 and me["role"] == "RIDER" and me["capacity"] == 2
    st, err, _ = req(base, "GET", "/api/auth/me")
    assert st == 401
    assert_error_envelope(err, "UNAUTHORIZED")

    # 4. POST /api/orders + idempotency replay & conflict
    idem = f"contract-{uuid.uuid4().hex}"
    ord_payload = {"restaurant_id": rest["id"], "total": 250.00, "delivery_location": {"lat": 16.52, "lng": 80.65}}
    st, o1, _ = req(base, "POST", "/api/orders", ord_payload, token=cust1["token"], headers={"Idempotency-Key": idem})
    assert st == 201 and "id" in o1 and o1["status"] == "PLACED" and float(o1["total"]) == 250.0
    oid = o1["id"]

    st, o_replay, _ = req(base, "POST", "/api/orders", ord_payload, token=cust1["token"], headers={"Idempotency-Key": idem})
    assert st == 201 and o_replay["id"] == oid
    st, o_conf, _ = req(base, "POST", "/api/orders", {**ord_payload, "total": 300.00}, token=cust1["token"], headers={"Idempotency-Key": idem})
    assert st == 409
    assert_error_envelope(o_conf, "IDEMPOTENCY_KEY_REUSED")

    # 5. GET /api/orders/{id} ownership
    st, _, _ = req(base, "GET", f"/api/orders/{oid}", token=cust2["token"])
    assert st == 404

    # 6. Payment gate + HMAC invalid sig + valid sig + replay rejection
    st, gate, _ = req(base, "POST", f"/api/orders/{oid}/status", {"status": "ACCEPTED"}, token=rest["token"])
    assert st == 409
    assert_error_envelope(gate, "PAYMENT_REQUIRED")

    evt_id, raw_pay, sig_hdr = build_signed_payment_request(oid, "250.00", secret)
    st, bad_sig, _ = req(base, "POST", "/api/payments/webhook", raw_body=raw_pay, headers={"X-Signature": "t=1,v1=00"})
    assert st == 401
    assert_error_envelope(bad_sig)
    st, pay_ok, _ = req(base, "POST", "/api/payments/webhook", raw_body=raw_pay, headers={"X-Signature": sig_hdr})
    assert st == 200 and pay_ok.get("payment_status") == "PAID"
    st, pay_rep, _ = req(base, "POST", "/api/payments/webhook", raw_body=raw_pay, headers={"X-Signature": sig_hdr})
    assert st == 409
    assert_error_envelope(pay_rep, "PAYMENT_REPLAY")

    # 7. Accept -> READY -> location ping -> offers -> accept -> pickup -> SSE -> deliver
    st, _, _ = req(base, "POST", f"/api/orders/{oid}/status", {"status": "ACCEPTED"}, token=rest["token"])
    assert st == 200
    st, _, _ = req(base, "POST", f"/api/orders/{oid}/status", {"status": "READY"}, token=rest["token"])
    assert st == 200
    st, loc, _ = req(base, "POST", f"/api/riders/{rider['id']}/location", {"lat": 16.5062, "lng": 80.6480}, token=rider["token"])
    assert st == 200 and loc["online"] is True

    offer = None
    for _ in range(40):
        st, ob, _ = req(base, "GET", f"/api/riders/{rider['id']}/offers", token=rider["token"])
        assert st == 200 and "offers" in ob
        offer = next((o for o in ob["offers"] if o["order_id"] == oid), None)
        if offer:
            assert "offer_id" in offer and "order_id" in offer
            break
        time.sleep(0.25)
    assert offer is not None
    st, acc, _ = req(base, "POST", f"/api/riders/{rider['id']}/offers/{offer['offer_id']}/accept", {}, token=rider["token"])
    assert st == 200
    st, _, _ = req(base, "POST", f"/api/orders/{oid}/status", {"status": "PICKED_UP"}, token=rider["token"])
    assert st == 200

    # SSE stream content-type check
    sse_req = urllib.request.Request(
        f"{base}/api/orders/{oid}/track",
        headers={"Authorization": f"Bearer {cust1['token']}", "Accept": "text/event-stream"},
    )
    with urllib.request.urlopen(sse_req, timeout=5) as resp:
        assert resp.status == 200 and "text/event-stream" in resp.headers.get("Content-Type", "")
        chunk = resp.readline().decode("utf-8") + resp.readline().decode("utf-8")
        assert "event:" in chunk or "data:" in chunk

    # Support fallback (AI_ENABLED=false on perf stack -> zero Groq calls)
    st, sup, _ = req(base, "POST", "/api/support/ask", {"order_id": oid, "question": "Where is my order?"}, token=cust1["token"])
    assert st == 200 and sup["mode"] == "FALLBACK" and sup["status"] == "PICKED_UP"

    # Admin delays denies customer
    st, adm_err, _ = req(base, "GET", "/api/admin/delays", token=cust1["token"])
    assert st == 403
    assert_error_envelope(adm_err, "FORBIDDEN")

    # Deliver order to leave rider clean
    st, deliv, _ = req(base, "POST", f"/api/orders/{oid}/status", {"status": "DELIVERED"}, token=rider["token"])
    assert st == 200 and deliv["status"] == "DELIVERED"

    # /docs redirect check
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, newurl):
            return None
    opener = urllib.request.build_opener(NoRedirect)
    try:
        opener.open(f"{base}/docs", timeout=5)
        raise AssertionError("Expected 302 redirect from /docs")
    except urllib.error.HTTPError as e:
        assert e.code in (302, 307), f"Unexpected /docs code: {e.code}"

    print("API_CONTRACT_REGRESSION=PASS (15/15 endpoints verified)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
