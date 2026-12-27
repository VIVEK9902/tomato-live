#!/usr/bin/env python3
"""Private-use helper to send an HMAC-SHA256 signed payment webhook.

Reads PAYMENT_WEBHOOK_SECRET from the environment (never from CLI arguments and never printed).
Serializes the JSON payload exactly once and signs the exact UTF-8 bytes sent over HTTP.
Defaults to http://127.0.0.1:9090; pass --base-url or set BASE_URL explicitly for remote targets.
"""

import argparse
from decimal import Decimal, InvalidOperation
import hashlib
import hmac
import json
import os
import sys
import time
import urllib.error
import urllib.request
import uuid


def main() -> int:
    parser = argparse.ArgumentParser(description="Send a signed Tomato Live payment.succeeded webhook")
    parser.add_argument("--order-id", required=True, help="Order UUID string")
    parser.add_argument("--amount", required=True, help="Exact order amount (e.g. 250 or 250.00)")
    parser.add_argument("--event-id", default=None, help="Optional provider event ID (reuse to test replay)")
    parser.add_argument("--timestamp", type=int, default=None, help="Optional Unix timestamp in seconds")
    parser.add_argument(
        "--base-url",
        default=os.environ.get("BASE_URL", "http://127.0.0.1:9090"),
        help="Target API base URL (default: BASE_URL env or http://127.0.0.1:9090)",
    )
    args = parser.parse_args()

    secret = os.environ.get("PAYMENT_WEBHOOK_SECRET", "")
    if not secret:
        print("ERROR: PAYMENT_WEBHOOK_SECRET environment variable is required.", file=sys.stderr)
        return 2

    amount_str = args.amount.strip()
    try:
        dec = Decimal(amount_str)
    except InvalidOperation:
        print("ERROR: --amount must be a valid decimal number.", file=sys.stderr)
        return 2
    if dec <= 0:
        print("ERROR: --amount must be positive.", file=sys.stderr)
        return 2
    if dec.normalize().as_tuple().exponent < -2:
        print("ERROR: --amount must have at most 2 decimal places.", file=sys.stderr)
        return 2
    quantized_amount = str(dec.quantize(Decimal("0.01")))

    event_id = args.event_id if args.event_id else f"evt_{uuid.uuid4().hex}"
    timestamp = str(args.timestamp if args.timestamp is not None else int(time.time()))

    # Emit exact numeric literal without float rounding
    body_text = (
        f'{{"id":{json.dumps(event_id)},"type":"payment.succeeded",'
        f'"data":{{"order_id":{json.dumps(args.order_id)},"amount":{quantized_amount}}}}}'
    )
    raw_body = body_text.encode("utf-8")
    signed_payload = f"{timestamp}.".encode("ascii") + raw_body
    digest = hmac.new(secret.encode("utf-8"), signed_payload, hashlib.sha256).hexdigest()

    url = args.base_url.rstrip("/") + "/api/payments/webhook"
    req = urllib.request.Request(
        url,
        data=raw_body,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "X-Signature": f"t={timestamp},v1={digest}",
        },
    )

    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            response_body = resp.read().decode("utf-8", errors="replace")
            print(f"event_id={event_id}")
            print(f"HTTP {resp.status}")
            print(response_body)
            return 0
    except urllib.error.HTTPError as err:
        response_body = err.read().decode("utf-8", errors="replace")
        print(f"event_id={event_id}")
        print(f"HTTP {err.code}")
        print(response_body)
        return 1
    except urllib.error.URLError as err:
        print(f"ERROR: Request failed: {err.reason}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
