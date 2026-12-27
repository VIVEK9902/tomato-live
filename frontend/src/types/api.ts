export type ActorRole = 'CUSTOMER' | 'RESTAURANT' | 'RIDER' | 'ADMIN'

export type OrderStatus =
  | 'PLACED'
  | 'ACCEPTED'
  | 'READY'
  | 'PICKED_UP'
  | 'DELIVERED'
  | 'CANCELLED'

export type PaymentStatus = 'PENDING' | 'PAID'

export type DelayReason =
  | 'PAYMENT_PENDING'
  | 'RESTAURANT_ACCEPTANCE_DELAY'
  | 'RESTAURANT_PREPARATION_DELAY'
  | 'NO_AVAILABLE_RIDER'
  | 'OFFER_TIMEOUT'
  | 'RIDER_OFFLINE'
  | 'PICKUP_DELAY'
  | 'IN_TRANSIT_DELAY'
  | 'ON_TIME'
  | 'UNKNOWN'
  | 'DELIVERED'
  | 'CANCELLED'

export interface ApiErrorEnvelope {
  error: {
    code: string
    message: string
    request_id: string
  }
}

export interface MeResponse {
  id: string
  role: ActorRole
  display_name: string
  capacity?: number
}

export interface EvalActorsRequest {
  riders: number
  restaurants: number
  customers: number
  near: {
    lat: number
    lng: number
  }
  rider_capacity: number
}

export interface EvalRiderActor {
  id: string
  token: string
  capacity: number
}

export interface EvalSimpleActor {
  id: string
  token: string
}

export interface EvalActorsResponse {
  riders: EvalRiderActor[]
  restaurants: EvalSimpleActor[]
  customers: EvalSimpleActor[]
}

export interface LocationDto {
  lat: number
  lng: number
}

export interface CreateOrderRequest {
  restaurant_id: string
  total: number
  delivery_location?: LocationDto
}

export interface UpdateOrderStatusRequest {
  status: Exclude<OrderStatus, 'PLACED'>
  reason?: string
}

export interface OrderResponse {
  id: string
  status: OrderStatus
  total: number
  payment_status: PaymentStatus
  customer_id: string
  restaurant_id: string
  assigned_rider_id: string | null
  pickup_location: LocationDto
  delivery_location: LocationDto
  created_at: string
  updated_at: string
  paid_at: string | null
  accepted_at: string | null
  ready_at: string | null
  picked_up_at: string | null
  delivered_at: string | null
  cancelled_at: string | null
  cancellation_reason: string | null
  version: number
  eta_seconds?: number | null
  eta_available?: boolean | null
  estimated_delivery_at?: string | null
  eta_unavailable_reason?: string | null
}

export interface OrderPageResponse {
  orders: OrderResponse[]
  page: number
  size: number
  total_elements: number
  total_pages: number
}

export interface RiderLocationRequest {
  lat: number
  lng: number
}

export interface RiderLocationResponse {
  rider_id: string
  lat: number
  lng: number
  online: boolean
  updated_at: string
}

export interface RiderOfferItem {
  offer_id: string
  order_id: string
}

export interface RiderOffersResponse {
  offers: RiderOfferItem[]
}

export interface AcceptOfferResponse {
  offer_id: string
  order_id: string
  rider_id: string
  status: string
  order_status: OrderStatus
}

export interface TrackedRiderLocation {
  lat: number
  lng: number
  updated_at: string
}

export interface TrackingSnapshot {
  order_id: string
  status: OrderStatus
  order_version: number
  rider_id: string | null
  rider_location: TrackedRiderLocation | null
  rider_online: boolean | null
  location_stale: boolean
  eta_seconds: number | null
  estimated_delivery_at: string | null
  eta_available: boolean
  eta_unavailable_reason: string | null
  event_time: string
}

export type TrackingEventName =
  | 'snapshot'
  | 'status'
  | 'rider_assigned'
  | 'location'
  | 'rider_offline'
  | 'rider_online'
  | 'delivered'
  | 'cancelled'

export interface SupportRequest {
  order_id: string
  question: string
}

export interface SupportResponse {
  order_id: string
  question: string
  answer: string
  status: OrderStatus
  eta_seconds: number | null
  eta_available: boolean
  eta_unavailable_reason: string | null
  delay_reason: DelayReason
  is_delayed: boolean
  mode: 'AI' | 'FALLBACK'
  tools_used: string[]
  answered_at: string
}

export interface AdminDelaySummary {
  total_active_orders: number
  delayed_orders: number
  on_time_orders: number
  unknown_orders: number
}

export interface AdminDelayOrderItem {
  order_id: string
  status: OrderStatus
  reason: DelayReason
  is_delayed: boolean
  elapsed_seconds: number | null
  threshold_seconds: number | null
  evidence_summary: string
}

export interface AdminDelaysResponse {
  summary: AdminDelaySummary
  by_reason: Record<string, number>
  orders: AdminDelayOrderItem[]
  page: number
  size: number
  total_matching: number
  summary_truncated: boolean
}

export interface VerifiedActorSession {
  id: string
  role: ActorRole
  display_name: string
  capacity?: number
  token: string
  source: 'demo' | 'token'
}

export type DemoRoleKey = 'customer' | 'restaurant' | 'rider'
export type ActiveActorKey = DemoRoleKey | 'standalone'
