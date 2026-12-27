"""Shared exact-byte HMAC-SHA256 webhook signing helper (reused by send-payment.py and simulator)."""

from decimal import Decimal, InvalidOperation
import hashlib
import hmac
import json
import time
import uuid


def normalize_amount(amount: str | Decimal | int | float) -> str:
    try:
        dec = Decimal(str(amount).strip())
    except InvalidOperation as exc:
        raise ValueError("amount must be a valid decimal number") from exc
    if dec <= 0:
        raise ValueError("amount must be positive")
    if dec.normalize().as_tuple().exponent < -2:
        raise ValueError("amount must have at most 2 decimal places")
    return str(dec.quantize(Decimal("0.01")))


def build_signed_payment_request(
    order_id: str,
    amount: str | Decimal | int | float,
    secret: str,
    event_id: str | None = None,
    timestamp: int | None = None,
) -> tuple[str, bytes, str]:
    """Serializes JSON once, signs exact UTF-8 bytes, and returns (event_id, raw_body, x_signature)."""
    if not secret:
        raise ValueError("PAYMENT_WEBHOOK_SECRET is required")
    quantized_amount = normalize_amount(amount)
    evt_id = event_id if event_id else f"evt_{uuid.uuid4().hex}"
    ts_str = str(timestamp if timestamp is not None else int(time.time()))

    body_text = (
        f'{{"id":{json.dumps(evt_id)},"type":"payment.succeeded",'
        f'"data":{{"order_id":{json.dumps(order_id)},"amount":{quantized_amount}}}}}'
    )
    raw_body = body_text.encode("utf-8")
    signed_payload = f"{ts_str}.".encode("ascii") + raw_body
    digest = hmac.new(secret.encode("utf-8"), signed_payload, hashlib.sha256).hexdigest()
    return evt_id, raw_body, f"t={ts_str},v1={digest}"
