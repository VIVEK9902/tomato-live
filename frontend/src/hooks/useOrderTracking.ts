import { useCallback, useEffect, useRef, useState } from 'react'
import { ApiClientError, isCanceledError } from '../lib/errors.ts'
import {
  applyTrackingEvent,
  createInitialTrackingState,
  type TrackingState,
} from '../lib/trackingState.ts'
import { isNonRetryableSseError, streamOrderTracking } from '../services/sse.ts'
import { useSessionStore } from '../stores/sessionStore.ts'
import type { TrackingSnapshot } from '../types/api.ts'

export type TrackingConnectionStatus =
  | 'idle'
  | 'connecting'
  | 'live'
  | 'reconnecting'
  | 'terminal'
  | 'error'

const BACKOFF_MS = [1000, 2000, 4000, 8000, 15000]

export interface UseOrderTrackingResult {
  snapshot: TrackingSnapshot | null
  lastEventName: string | null
  connectionStatus: TrackingConnectionStatus
  error: ApiClientError | null
  lastHeartbeatAt: number | null
  reconnectAttempt: number
  reconnect: () => void
}

interface ScopedStreamState {
  sessionKey: string
  tracking: TrackingState
  connectionStatus: TrackingConnectionStatus
  error: ApiClientError | null
  lastHeartbeatAt: number | null
  reconnectAttempt: number
}

/**
 * Opens an authenticated customer-only SSE stream for one order.
 * Cancels cleanly on unmount, order change, or customer identity change.
 * Bounded exponential backoff on transient failures; never loops on 401/403/404.
 */
export function useOrderTracking(params: {
  orderId: string | null
  customerActorId: string | null
  customerToken: string | null
}): UseOrderTrackingResult {
  const { orderId, customerActorId, customerToken } = params
  const [nonce, setNonce] = useState(0)
  const [scoped, setScoped] = useState<ScopedStreamState | null>(null)
  const stateRef = useRef<TrackingState | null>(null)

  const sessionKey =
    orderId && customerActorId && customerToken
      ? `${customerActorId}:${orderId}:${nonce}`
      : null

  const reconnect = useCallback(() => {
    setNonce((n) => n + 1)
  }, [])

  useEffect(() => {
    if (!sessionKey || !orderId || !customerActorId || !customerToken) {
      stateRef.current = null
      return
    }

    let cancelled = false
    let retryTimer: number | null = null
    let activeAbort = new AbortController()
    let attempt = 0

    const initial = createInitialTrackingState(orderId)
    stateRef.current = initial

    const updateScoped = (patch: Partial<Omit<ScopedStreamState, 'sessionKey'>>) => {
      if (cancelled) return
      setScoped((prev) => {
        const base: ScopedStreamState =
          prev && prev.sessionKey === sessionKey
            ? prev
            : {
                sessionKey,
                tracking: stateRef.current ?? initial,
                connectionStatus: 'connecting',
                error: null,
                lastHeartbeatAt: null,
                reconnectAttempt: 0,
              }
        return { ...base, ...patch, sessionKey }
      })
    }

    const connect = async () => {
      if (cancelled) return
      activeAbort = new AbortController()
      updateScoped({ connectionStatus: attempt === 0 ? 'connecting' : 'reconnecting' })

      try {
        await streamOrderTracking({
          orderId,
          token: customerToken,
          signal: activeAbort.signal,
          onOpen: () => {
            if (cancelled) return
            attempt = 0
            updateScoped({
              reconnectAttempt: 0,
              error: null,
              connectionStatus: stateRef.current?.terminated ? 'terminal' : 'live',
            })
          },
          onHeartbeat: () => {
            updateScoped({ lastHeartbeatAt: Date.now() })
          },
          onEvent: (parsed) => {
            if (cancelled) return
            const activeState = useSessionStore.getState()
            const currentCust = activeState.demoRoster?.customer ?? activeState.standaloneActor
            if (!currentCust || currentCust.id !== customerActorId) {
              activeAbort.abort()
              return
            }

            let data: unknown
            try {
              data = JSON.parse(parsed.data)
            } catch {
              return
            }
            const prev = stateRef.current ?? createInitialTrackingState(orderId)
            const next = applyTrackingEvent(prev, parsed.event, data)
            stateRef.current = next
            updateScoped({
              tracking: next,
              ...(next.terminated ? { connectionStatus: 'terminal' } : {}),
            })
            if (next.terminated) {
              activeAbort.abort()
            }
          },
        })

        if (cancelled) return
        if (stateRef.current?.terminated) {
          updateScoped({ connectionStatus: 'terminal' })
          return
        }
        scheduleRetry(
          new ApiClientError({
            status: 0,
            code: 'STREAM_CLOSED',
            message: 'Tracking stream ended before the order reached a terminal state.',
            isNetworkError: true,
          }),
        )
      } catch (err) {
        if (cancelled || isCanceledError(err) || stateRef.current?.terminated) {
          if (stateRef.current?.terminated && !cancelled) {
            updateScoped({ connectionStatus: 'terminal' })
          }
          return
        }

        const apiErr =
          err instanceof ApiClientError
            ? err
            : new ApiClientError({
                status: 0,
                code: 'STREAM_ERROR',
                message: err instanceof Error ? err.message : 'Tracking stream failed.',
                isNetworkError: true,
              })

        if (apiErr.status === 401) {
          updateScoped({ error: apiErr, connectionStatus: 'error' })
          useSessionStore
            .getState()
            .expireActorById(customerActorId, 'Customer token expired or was rejected (401).')
          return
        }

        if (isNonRetryableSseError(apiErr)) {
          updateScoped({ error: apiErr, connectionStatus: 'error' })
          return
        }

        scheduleRetry(apiErr)
      }
    }

    const scheduleRetry = (lastErr: ApiClientError) => {
      if (attempt >= BACKOFF_MS.length) {
        updateScoped({ error: lastErr, connectionStatus: 'error' })
        return
      }
      const delay = BACKOFF_MS[attempt]
      attempt += 1
      updateScoped({
        error: lastErr,
        reconnectAttempt: attempt,
        connectionStatus: 'reconnecting',
      })
      retryTimer = window.setTimeout(() => {
        void connect()
      }, delay)
    }

    void connect()

    return () => {
      cancelled = true
      activeAbort.abort()
      if (retryTimer !== null) {
        window.clearTimeout(retryTimer)
      }
    }
  }, [sessionKey, orderId, customerActorId, customerToken])

  if (!sessionKey) {
    return {
      snapshot: null,
      lastEventName: null,
      connectionStatus: 'idle',
      error: null,
      lastHeartbeatAt: null,
      reconnectAttempt: 0,
      reconnect,
    }
  }

  const active = scoped && scoped.sessionKey === sessionKey ? scoped : null
  return {
    snapshot: active?.tracking.snapshot ?? null,
    lastEventName: active?.tracking.lastEventName ?? null,
    connectionStatus: active?.connectionStatus ?? 'connecting',
    error: active?.error ?? null,
    lastHeartbeatAt: active?.lastHeartbeatAt ?? null,
    reconnectAttempt: active?.reconnectAttempt ?? 0,
    reconnect,
  }
}
