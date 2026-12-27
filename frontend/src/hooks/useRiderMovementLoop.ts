import { useEffect } from 'react'
import { RIDER_PING_INTERVAL_MS } from '../lib/config.ts'
import { ApiClientError, isCanceledError } from '../lib/errors.ts'
import { computeNextSimulatedPosition } from '../lib/riderRoute.ts'
import { createActorApi, fetchAllRiderActiveAssignments } from '../services/api.ts'
import { createActorClient } from '../services/http.ts'
import { useSessionStore } from '../stores/sessionStore.ts'

/**
 * Owns exactly ONE simulated location loop per demo rider at the session level,
 * independent of whichever dashboard route (Customer, Restaurant, Rider) is mounted.
 * - Immediate ping on enable, then ~5s after the previous completes (no overlapping writes).
 * - Moves along one consistent simulated straight-line route toward pickup then delivery.
 * - Stops immediately on explicit disable, logout, 401/403 invalid rider token, or unmount.
 */
export function useRiderMovementLoop(): void {
  const riderActor = useSessionStore((s) => s.demoRoster?.rider ?? null)
  const enabled = useSessionStore((s) => s.movement.enabled)

  useEffect(() => {
    if (!riderActor || !enabled) {
      return
    }

    let cancelled = false
    let timerId: number | null = null
    let inFlight = false
    const abortController = new AbortController()
    const riderId = riderActor.id

    const client = createActorClient({
      token: riderActor.token,
      onUnauthorized: () => {
        if (!cancelled) {
          useSessionStore
            .getState()
            .expireActorById(riderId, 'Rider token expired or was rejected (401). Movement pings stopped.')
        }
      },
    })
    const api = createActorApi(client)

    const scheduleNext = () => {
      if (cancelled) return
      timerId = window.setTimeout(() => {
        void runTick()
      }, RIDER_PING_INTERVAL_MS)
    }

    const runTick = async () => {
      if (cancelled || inFlight) return
      inFlight = true
      useSessionStore.getState().recordMovementSending(true)

      try {
        const stateBefore = useSessionStore.getState()
        if (!stateBefore.movement.enabled || stateBefore.demoRoster?.rider?.id !== riderId) {
          return
        }

        let targetPos = stateBefore.movement.currentPosition
        let routeLabel: string | null = null
        let routeOrderId: string | null = null

        try {
          const assignments = await fetchAllRiderActiveAssignments(api, riderId, abortController.signal)
          const step = computeNextSimulatedPosition(stateBefore.movement.currentPosition, assignments)
          targetPos = step.position
          routeLabel = step.targetLabel
          routeOrderId = step.orderId
        } catch (assignErr) {
          if (cancelled || isCanceledError(assignErr)) return
          if (assignErr instanceof ApiClientError && (assignErr.status === 401 || assignErr.status === 403)) {
            useSessionStore
              .getState()
              .recordMovementError(`Stopped: ${assignErr.message}`, true)
            return
          }
          // Still send heartbeat ping at last known position if order list temporarily failed.
        }

        const confirmed = await api.updateRiderLocation(riderId, targetPos, abortController.signal)
        if (cancelled) return

        useSessionStore.getState().recordMovementSuccess({
          position: { lat: confirmed.lat, lng: confirmed.lng },
          confirmedAt: confirmed.updated_at,
          routeLabel,
          routeOrderId,
        })
      } catch (err) {
        if (cancelled || isCanceledError(err)) return
        if (err instanceof ApiClientError && (err.status === 401 || err.status === 403)) {
          useSessionStore
            .getState()
            .recordMovementError(`Stopped: ${err.message}`, true)
          return
        }
        const msg =
          err instanceof ApiClientError ? `${err.message} (${err.code})` : 'Location ping failed.'
        useSessionStore.getState().recordMovementError(msg, false)
      } finally {
        inFlight = false
        if (!cancelled) {
          scheduleNext()
        }
      }
    }

    void runTick()

    return () => {
      cancelled = true
      abortController.abort()
      if (timerId !== null) {
        window.clearTimeout(timerId)
      }
      useSessionStore.getState().recordMovementSending(false)
    }
  }, [riderActor, enabled])
}
