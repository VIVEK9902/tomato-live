from dataclasses import dataclass, field
import asyncio


@dataclass
class OrderRecord:
    order_id: str
    customer_id: str
    customer_token: str
    restaurant_id: str
    restaurant_token: str
    total: str
    pickup_lat: float
    pickup_lng: float
    dest_lat: float
    dest_lng: float
    idempotency_key: str
    status: str = "PLACED"
    paid: bool = False
    ready_at_mono: float | None = None
    assigned_rider_id: str | None = None
    assigned_at_mono: float | None = None
    picked_up_at_mono: float | None = None
    delivered_at_mono: float | None = None
    first_offer_seen_mono: float | None = None
    accepted_offer_ids: list[str] = field(default_factory=list)


@dataclass
class RiderRecord:
    rider_id: str
    token: str
    capacity: int
    lat: float
    lng: float
    active_orders: set[str] = field(default_factory=set)
    peak_occupancy: int = 0
    in_flight_accept: bool = False


class SimulationState:
    def __init__(self) -> None:
        self.lock = asyncio.Lock()
        self.orders_scheduled = 0
        self.create_started = 0
        self.scheduling_lags_ms: list[float] = []
        self.orders: dict[str, OrderRecord] = {}
        self.riders: dict[str, RiderRecord] = {}
        self.observed_offer_ids: set[str] = set()
        self.accepted_offers_count = 0
        self.offer_accept_conflicts = 0
        self.double_assignments = 0
        self.capacity_violations = 0
        self.released_count = 0
        self.hold_assignments = False
        self.rider_ids_all: list[str] = []

    def cutoff_snapshot(self) -> dict[str, int]:
        created = len(self.orders)
        paid = sum(1 for o in self.orders.values() if o.paid)
        ready = sum(1 for o in self.orders.values() if o.status in ("READY", "PICKED_UP", "DELIVERED"))
        assigned = sum(1 for o in self.orders.values() if o.assigned_rider_id is not None)
        delivered = sum(1 for o in self.orders.values() if o.status == "DELIVERED")
        return {
            "orders_scheduled": self.orders_scheduled,
            "create_requests_started": self.create_started,
            "orders_created": created,
            "orders_paid": paid,
            "orders_ready": ready,
            "orders_assigned": assigned,
            "orders_delivered": delivered,
            "orders_remaining_undelivered": created - delivered,
        }
