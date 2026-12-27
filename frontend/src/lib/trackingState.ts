import type { TrackingEventName, TrackingSnapshot } from '../types/api.ts'
import { isTerminalStatus } from './format.ts'

export interface TrackingState {
  orderId: string
  snapshot: TrackingSnapshot | null
  lastEventName: TrackingEventName | null
  lastLocationUpdatedAtMs: number | null
  lastOfflineEventTimeMs: number | null
  terminated: boolean
}

export function createInitialTrackingState(orderId: string): TrackingState {
  return {
    orderId,
    snapshot: null,
    lastEventName: null,
    lastLocationUpdatedAtMs: null,
    lastOfflineEventTimeMs: null,
    terminated: false,
  }
}

function parseMs(iso: string | null | undefined): number | null {
  if (!iso) return null
  const ms = Date.parse(iso)
  return Number.isNaN(ms) ? null : ms
}

function isKnownEventName(name: string): name is TrackingEventName {
  return (
    name === 'snapshot' ||
    name === 'status' ||
    name === 'rider_assigned' ||
    name === 'location' ||
    name === 'rider_offline' ||
    name === 'rider_online' ||
    name === 'delivered' ||
    name === 'cancelled'
  )
}

/**
 * Applies an SSE tracking event strictly enforcing:
 * - Order ID isolation.
 * - Monotonic lifecycle order_version (never regresses).
 * - Equal-version movement updates allowed when rider_location.updated_at advances.
 * - Stale location events never restore a marker after rider_offline or terminal events.
 * - Terminal snapshots and terminal events clear live rider_location and stop tracking.
 */
export function applyTrackingEvent(
  state: TrackingState,
  eventName: string,
  rawSnapshot: unknown,
): TrackingState {
  if (!isKnownEventName(eventName)) return state
  if (!rawSnapshot || typeof rawSnapshot !== 'object') return state
  const incoming = rawSnapshot as TrackingSnapshot
  if (typeof incoming.order_id !== 'string' || incoming.order_id !== state.orderId) {
    return state
  }
  if (typeof incoming.status !== 'string' || typeof incoming.order_version !== 'number') {
    return state
  }

  // Once terminal, ignore every non-terminal or late event forever.
  if (state.terminated) {
    return state
  }

  const incomingTerminal =
    eventName === 'delivered' ||
    eventName === 'cancelled' ||
    isTerminalStatus(incoming.status)

  const normalizedIncoming: TrackingSnapshot = incomingTerminal
    ? {
        ...incoming,
        rider_location: null,
        rider_online: null,
        location_stale: false,
      }
    : incoming

  const current = state.snapshot

  if (!current) {
    const locMs = parseMs(normalizedIncoming.rider_location?.updated_at)
    const offlineMs =
      eventName === 'rider_offline' || normalizedIncoming.rider_online === false
        ? parseMs(normalizedIncoming.event_time)
        : null
    return {
      orderId: state.orderId,
      snapshot: normalizedIncoming,
      lastEventName: eventName,
      lastLocationUpdatedAtMs: locMs,
      lastOfflineEventTimeMs: offlineMs,
      terminated: incomingTerminal,
    }
  }

  // Reject strictly older lifecycle versions.
  if (normalizedIncoming.order_version < current.order_version) {
    return state
  }

  // Incoming terminal event at >= version always wins and cleans up coordinates.
  if (incomingTerminal) {
    return {
      orderId: state.orderId,
      snapshot: normalizedIncoming,
      lastEventName: eventName,
      lastLocationUpdatedAtMs: null,
      lastOfflineEventTimeMs: state.lastOfflineEventTimeMs,
      terminated: true,
    }
  }

  // Strictly newer lifecycle version advances state cleanly.
  if (normalizedIncoming.order_version > current.order_version) {
    const locMs = parseMs(normalizedIncoming.rider_location?.updated_at)
    const nextOfflineMs =
      eventName === 'rider_offline' || normalizedIncoming.rider_online === false
        ? parseMs(normalizedIncoming.event_time)
        : normalizedIncoming.rider_online === true
          ? null
          : state.lastOfflineEventTimeMs
    return {
      orderId: state.orderId,
      snapshot: normalizedIncoming,
      lastEventName: eventName,
      lastLocationUpdatedAtMs: locMs ?? state.lastLocationUpdatedAtMs,
      lastOfflineEventTimeMs: nextOfflineMs,
      terminated: false,
    }
  }

  // Equal lifecycle version: handle movement, online/offline recovery, and fresh snapshot safely.
  const incomingLocMs = parseMs(normalizedIncoming.rider_location?.updated_at)
  const incomingEventMs = parseMs(normalizedIncoming.event_time)

  if (eventName === 'rider_offline') {
    const offlineTime = incomingEventMs ?? Date.now()
    return {
      orderId: state.orderId,
      snapshot: {
        ...normalizedIncoming,
        rider_location: null,
        rider_online: false,
        location_stale: true,
      },
      lastEventName: eventName,
      lastLocationUpdatedAtMs: state.lastLocationUpdatedAtMs,
      lastOfflineEventTimeMs:
        state.lastOfflineEventTimeMs === null
          ? offlineTime
          : Math.max(state.lastOfflineEventTimeMs, offlineTime),
      terminated: false,
    }
  }

  if (eventName === 'location' || eventName === 'rider_online') {
    // Reject stale location pings older than last applied location.
    if (
      incomingLocMs !== null &&
      state.lastLocationUpdatedAtMs !== null &&
      incomingLocMs < state.lastLocationUpdatedAtMs
    ) {
      return state
    }
    // Reject stale location pings recorded before the latest offline transition.
    if (
      state.lastOfflineEventTimeMs !== null &&
      incomingLocMs !== null &&
      incomingLocMs <= state.lastOfflineEventTimeMs
    ) {
      return state
    }
    // If offline and incoming ping lacks a newer timestamp, never restore marker.
    if (current.rider_online === false && incomingLocMs === null) {
      return state
    }
    return {
      orderId: state.orderId,
      snapshot: normalizedIncoming,
      lastEventName: eventName,
      lastLocationUpdatedAtMs: incomingLocMs ?? state.lastLocationUpdatedAtMs,
      lastOfflineEventTimeMs:
        normalizedIncoming.rider_online === true ? null : state.lastOfflineEventTimeMs,
      terminated: false,
    }
  }

  if (eventName === 'snapshot') {
    // Fresh authoritative reconnect snapshot at equal version: only avoid resurrecting older coordinates.
    if (
      state.lastOfflineEventTimeMs !== null &&
      normalizedIncoming.rider_location !== null &&
      incomingLocMs !== null &&
      incomingLocMs <= state.lastOfflineEventTimeMs
    ) {
      return state
    }
    if (
      incomingLocMs !== null &&
      state.lastLocationUpdatedAtMs !== null &&
      incomingLocMs < state.lastLocationUpdatedAtMs
    ) {
      return state
    }
    return {
      orderId: state.orderId,
      snapshot: normalizedIncoming,
      lastEventName: eventName,
      lastLocationUpdatedAtMs: incomingLocMs ?? state.lastLocationUpdatedAtMs,
      lastOfflineEventTimeMs:
        normalizedIncoming.rider_online === true
          ? null
          : normalizedIncoming.rider_online === false
            ? incomingEventMs ?? state.lastOfflineEventTimeMs
            : state.lastOfflineEventTimeMs,
      terminated: false,
    }
  }

  // Other equal-version events (status, rider_assigned) shouldn't overwrite newer location timestamps.
  if (
    state.lastLocationUpdatedAtMs !== null &&
    incomingLocMs !== null &&
    incomingLocMs < state.lastLocationUpdatedAtMs
  ) {
    return state
  }
  return {
    orderId: state.orderId,
    snapshot: normalizedIncoming,
    lastEventName: eventName,
    lastLocationUpdatedAtMs: incomingLocMs ?? state.lastLocationUpdatedAtMs,
    lastOfflineEventTimeMs: state.lastOfflineEventTimeMs,
    terminated: false,
  }
}

export function isLocationFresh(
  updatedAtIso: string | null | undefined,
  offlineThresholdMs: number = 60_000,
  nowMs: number = Date.now(),
): boolean {
  const ms = parseMs(updatedAtIso)
  if (ms === null) return false
  return nowMs - ms < offlineThresholdMs
}
