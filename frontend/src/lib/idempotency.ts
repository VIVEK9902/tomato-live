import type { CreateOrderRequest, OrderResponse } from '../types/api.ts'

export interface PendingOrderDraft {
  idempotencyKey: string
  fingerprint: string
  payload: CreateOrderRequest
}

export function createUuid(): string {
  if (typeof globalThis.crypto?.randomUUID === 'function') {
    return globalThis.crypto.randomUUID()
  }
  const bytes = new Uint8Array(16)
  globalThis.crypto.getRandomValues(bytes)
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
}

export function fingerprintOrderDraft(payload: CreateOrderRequest): string {
  const delivery = payload.delivery_location
    ? `${payload.delivery_location.lat.toFixed(6)},${payload.delivery_location.lng.toFixed(6)}`
    : 'OMITTED'
  return `${payload.restaurant_id.trim().toLowerCase()}|${payload.total.toFixed(2)}|${delivery}`
}

/**
 * Keeps the exact UUID Idempotency-Key paired with an unchanged payload across
 * ambiguous retries. Generates a brand-new key whenever the payload changes or
 * when starting a new intended order.
 */
export function resolveOrderDraft(
  existing: PendingOrderDraft | null,
  payload: CreateOrderRequest,
  keyFactory: () => string = createUuid,
): PendingOrderDraft {
  const normalizedPayload: CreateOrderRequest = {
    restaurant_id: payload.restaurant_id.trim(),
    total: Number(payload.total.toFixed(2)),
    ...(payload.delivery_location
      ? {
          delivery_location: {
            lat: Number(payload.delivery_location.lat.toFixed(6)),
            lng: Number(payload.delivery_location.lng.toFixed(6)),
          },
        }
      : {}),
  }
  const fingerprint = fingerprintOrderDraft(normalizedPayload)
  if (existing && existing.fingerprint === fingerprint) {
    return existing
  }
  return {
    idempotencyKey: keyFactory(),
    fingerprint,
    payload: normalizedPayload,
  }
}

/**
 * Never lets an older snapshot (such as an idempotent 201 PLACED replay)
 * regress a newer authoritative order version.
 */
export function mergeOrderIfNewer(
  current: OrderResponse | undefined,
  incoming: OrderResponse,
): OrderResponse {
  if (!current || current.id !== incoming.id) return incoming
  if (incoming.version < current.version) return current
  if (incoming.version === current.version) {
    const incomingHasEta = incoming.eta_available !== undefined && incoming.eta_available !== null
    const currentHasEta = current.eta_available !== undefined && current.eta_available !== null
    if (!incomingHasEta && currentHasEta) {
      return {
        ...incoming,
        eta_seconds: current.eta_seconds,
        eta_available: current.eta_available,
        estimated_delivery_at: current.estimated_delivery_at,
        eta_unavailable_reason: current.eta_unavailable_reason,
      }
    }
  }
  return incoming
}
