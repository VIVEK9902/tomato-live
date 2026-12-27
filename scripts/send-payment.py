#!/usr/bin/env python3
"""Private-use helper to send an HMAC-SHA256 signed payment webhook.

Reads PAYMENT_WEBHOOK_SECRET from the environment (never from CLI arguments and never printed).
Serializes the JSON payload exactly once and signs the exact UTF-8 bytes sent over HTTP.
Defaults to http://127.0.0.1:9090; pass --base-url or set BASE_URL explicitly for remote targets.
"""

import argparse
import os
import sys
import urllib.error
import urllib.request

from simulator.payments import build_signed_payment_request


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

    try:
        event_id, raw_body, x_signature = build_signed_payment_request(
            order_id=args.order_id,
            amount=args.amount,
            secret=secret,
            event_id=args.event_id,
            timestamp=args.timestamp,
        )
    except ValueError as err:
        print(f"ERROR: {err}.", file=sys.stderr)
        return 2

    url = args.base_url.rstrip("/") + "/api/payments/webhook"
    req = urllib.request.Request(
        url,
        data=raw_body,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "X-Signature": x_signature,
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
