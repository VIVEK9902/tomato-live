from dataclasses import dataclass
from urllib.parse import urlparse

DEFAULT_CENTER_LAT = 16.5062
DEFAULT_CENTER_LNG = 80.6480
LOOPBACK_HOSTS = {"127.0.0.1", "localhost", "::1"}


@dataclass(frozen=True)
class SimulationConfig:
    profile: str
    base_url: str
    riders: int
    restaurants: int
    customers: int
    orders: int
    duration_seconds: float
    capacity: int
    seed: int
    tracking_sample: int
    drain_timeout_seconds: float
    ping_interval_seconds: float
    offer_poll_interval_seconds: float
    pickup_delay_seconds: float
    delivery_delay_seconds: float
    output_dir: str
    run_id: str
    allow_remote: bool = False
    center_lat: float = DEFAULT_CENTER_LAT
    center_lng: float = DEFAULT_CENTER_LNG
    audit_pg_container: str = ""
    audit_pg_user: str = "tomato_perf"
    audit_pg_db: str = "tomato_live_perf"


PROFILE_DEFAULTS = {
    "smoke": dict(
        riders=5, restaurants=2, customers=10, orders=10,
        duration_seconds=5.0, capacity=2, tracking_sample=2,
        drain_timeout_seconds=60.0, ping_interval_seconds=5.0,
        offer_poll_interval_seconds=0.5, pickup_delay_seconds=0.4, delivery_delay_seconds=0.6,
    ),
    "standard": dict(
        riders=100, restaurants=10, customers=200, orders=200,
        duration_seconds=60.0, capacity=2, tracking_sample=20,
        drain_timeout_seconds=120.0, ping_interval_seconds=5.0,
        offer_poll_interval_seconds=0.75, pickup_delay_seconds=1.5, delivery_delay_seconds=2.5,
    ),
    "evaluation": dict(
        riders=100, restaurants=10, customers=300, orders=300,
        duration_seconds=120.0, capacity=2, tracking_sample=20,
        drain_timeout_seconds=120.0, ping_interval_seconds=5.0,
        offer_poll_interval_seconds=0.75, pickup_delay_seconds=1.5, delivery_delay_seconds=2.5,
    ),
    "saturation": dict(
        riders=5, restaurants=2, customers=12, orders=12,
        duration_seconds=3.0, capacity=2, tracking_sample=2,
        drain_timeout_seconds=90.0, ping_interval_seconds=5.0,
        offer_poll_interval_seconds=0.4, pickup_delay_seconds=0.3, delivery_delay_seconds=0.4,
    ),
}


def validate_base_url(base_url: str, allow_remote: bool) -> str:
    parsed = urlparse(base_url)
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        raise ValueError(f"Invalid --base-url: {base_url}")
    if parsed.hostname not in LOOPBACK_HOSTS and not allow_remote:
        raise ValueError(
            f"Refusing to run load against non-loopback host '{parsed.hostname}' without --allow-remote"
        )
    return base_url.rstrip("/")
