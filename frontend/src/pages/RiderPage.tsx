import { useEffect, useMemo, useRef, useState } from 'react'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { Bike, Play, RefreshCw, Square } from 'lucide-react'
import { ErrorBanner } from '../components/ErrorBanner.tsx'
import { OrderStatusBadge, RiderPresenceBadge } from '../components/StatusBadge.tsx'
import { AppShell } from '../layouts/AppShell.tsx'
import { ActionGuard } from '../lib/actionGuard.ts'
import { RIDER_OFFLINE_MS } from '../lib/config.ts'
import { ApiClientError, isCanceledError } from '../lib/errors.ts'
import { formatAgeSince, formatCoords, formatTimestamp, shortId } from '../lib/format.ts'
import { createActorApi, fetchAllRiderActiveAssignments } from '../services/api.ts'
import { createActorClient } from '../services/http.ts'
import { selectDemoRoleActor, useSessionStore } from '../stores/sessionStore.ts'
import type { OrderResponse, RiderOfferItem } from '../types/api.ts'

export function RiderPage() {
  const actor = useSessionStore((s) => selectDemoRoleActor(s, 'rider'))
  const isDemoRider = useSessionStore((s) => Boolean(s.demoRoster?.rider && actor?.id === s.demoRoster.rider.id))
  const movement = useSessionStore((s) => s.movement)
  const setMovementEnabled = useSessionStore((s) => s.setMovementEnabled)
  const expireActorById = useSessionStore((s) => s.expireActorById)

  const queryClient = useQueryClient()
  const guardRef = useRef(new ActionGuard())

  const [offers, setOffers] = useState<RiderOfferItem[]>([])
  const [offersError, setOffersError] = useState<unknown>(null)
  const [offersLoading, setOffersLoading] = useState(false)
  const [busyKey, setBusyKey] = useState<string | null>(null)
  const [actionNotice, setActionNotice] = useState<string | null>(null)
  const [actionError, setActionError] = useState<unknown>(null)
  const [nowMs, setNowMs] = useState(() => Date.now())

  const api = useMemo(() => {
    if (!actor) return null
    const client = createActorClient({
      token: actor.token,
      onUnauthorized: () => expireActorById(actor.id),
    })
    return createActorApi(client)
  }, [actor, expireActorById])

  // Periodic UI clock solely to update stale/fresh age display accurately.
  useEffect(() => {
    const id = window.setInterval(() => setNowMs(Date.now()), 2000)
    return () => window.clearInterval(id)
  }, [])

  // Single-flight polling of GET /api/riders/{id}/offers while active.
  // Never fetches protected order details before acceptance and never invents a 30s countdown.
  const pollOffersRef = useRef<(() => Promise<void>) | null>(null)

  useEffect(() => {
    if (!actor || !api) return
    let cancelled = false
    let inFlight = false
    let timerId: number | null = null
    const abortController = new AbortController()

    const schedule = () => {
      if (cancelled) return
      timerId = window.setTimeout(() => {
        void pollOnce()
      }, 2500)
    }

    const pollOnce = async () => {
      if (cancelled || inFlight) return
      inFlight = true
      setOffersLoading(true)
      try {
        const res = await api.getRiderOffers(actor.id, abortController.signal)
        if (!cancelled) {
          setOffers(res.offers)
          setOffersError(null)
        }
      } catch (err) {
        if (!cancelled && !isCanceledError(err)) {
          setOffersError(err)
        }
      } finally {
        inFlight = false
        if (!cancelled) {
          setOffersLoading(false)
          schedule()
        }
      }
    }

    pollOffersRef.current = pollOnce
    void pollOnce()

    return () => {
      cancelled = true
      pollOffersRef.current = null
      abortController.abort()
      if (timerId !== null) window.clearTimeout(timerId)
    }
  }, [actor, api])

  const assignmentsQuery = useQuery({
    queryKey: [actor?.id ?? 'none', 'rider-assignments'],
    enabled: Boolean(actor && api),
    queryFn: ({ signal }) => fetchAllRiderActiveAssignments(api!, actor!.id, signal),
    refetchInterval: 4000,
    retry: 1,
  })

  const refreshAll = async () => {
    await Promise.all([
      pollOffersRef.current ? pollOffersRef.current() : Promise.resolve(),
      queryClient.invalidateQueries({ queryKey: [actor?.id ?? 'none', 'rider-assignments'] }),
    ])
  }

  const handleAcceptOffer = async (offer: RiderOfferItem) => {
    if (!api || !actor) return
    setActionError(null)
    setActionNotice(null)

    await guardRef.current.run(`accept-${offer.offer_id}`, async () => {
      setBusyKey(offer.offer_id)
      try {
        const res = await api.acceptRiderOffer(actor.id, offer.offer_id)
        setActionNotice(
          `Offer accepted for order #${shortId(res.order_id)}. Order status stays ${res.order_status} until you mark Picked up.`,
        )
      } catch (err) {
        // Expiry, cancellation, capacity, offline, or race conflicts are normal recoverable outcomes.
        setActionError(err)
      } finally {
        setBusyKey(null)
        await refreshAll()
      }
    })
  }

  const handleTransition = async (order: OrderResponse, nextStatus: 'PICKED_UP' | 'DELIVERED') => {
    if (!api || !actor) return
    setActionError(null)
    setActionNotice(null)

    await guardRef.current.run(`rider-order-${order.id}`, async () => {
      setBusyKey(order.id)
      try {
        const updated = await api.updateOrderStatus(order.id, { status: nextStatus })
        setActionNotice(
          nextStatus === 'DELIVERED'
            ? `Order #${shortId(updated.id)} delivered and rider capacity released.`
            : `Order #${shortId(updated.id)} marked PICKED_UP.`,
        )
      } catch (err) {
        setActionError(err)
        if (err instanceof ApiClientError && (err.status === 409 || err.status >= 500 || err.isNetworkError)) {
          await queryClient.invalidateQueries({ queryKey: [actor.id, 'rider-assignments'] })
        }
      } finally {
        setBusyKey(null)
        await refreshAll()
      }
    })
  }

  const activeAssignments = assignmentsQuery.data ?? []
  const lastPingMs = movement.lastConfirmedPingAt ? Date.parse(movement.lastConfirmedPingAt) : null
  const isLocallyStale = lastPingMs !== null && nowMs - lastPingMs >= RIDER_OFFLINE_MS
  const riderPresence: boolean | null =
    lastPingMs === null ? null : isLocallyStale ? false : true

  return (
    <AppShell currentActor={actor}>
      <div className="space-y-5">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <div>
            <h1 className="text-xl font-semibold text-ink">Rider console</h1>
            <p className="text-sm text-ink-muted">
              Accept available offers and complete pickup and delivery steps. Server deadline and
              capacity checks remain authoritative.
            </p>
          </div>
          <button
            type="button"
            onClick={() => void refreshAll()}
            className="inline-flex items-center gap-1.5 rounded-md border border-border-warm bg-surface px-3 py-1.5 text-sm font-medium text-ink hover:bg-surface-muted"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${offersLoading || assignmentsQuery.isFetching ? 'animate-spin' : ''}`} aria-hidden="true" />
            Refresh
          </button>
        </div>

        {/* Capacity summary (server active assignments vs pending reservations kept strictly separate) */}
        <div className="grid gap-3 sm:grid-cols-3">
          <div className="rounded-xl border border-border-warm bg-surface p-4">
            <p className="text-xs font-medium text-ink-muted">Active assignments</p>
            <p className="mt-1 text-2xl font-semibold text-ink">
              {activeAssignments.length}
              {actor?.capacity !== undefined ? (
                <span className="text-sm font-normal text-ink-muted"> / {actor.capacity} cap</span>
              ) : null}
            </p>
            <p className="mt-0.5 text-xs text-ink-muted">
              Assigned READY + PICKED_UP orders across pages
            </p>
          </div>
          <div className="rounded-xl border border-border-warm bg-surface p-4">
            <p className="text-xs font-medium text-ink-muted">Pending reservations</p>
            <p className="mt-1 text-2xl font-semibold text-ink">{offers.length}</p>
            <p className="mt-0.5 text-xs text-ink-muted">
              Counted separately from active assignments
            </p>
          </div>
          <div className="rounded-xl border border-border-warm bg-surface p-4 space-y-1.5">
            <div className="flex items-center justify-between gap-2">
              <p className="text-xs font-medium text-ink-muted">Demo location loop</p>
              {isDemoRider && (
                <RiderPresenceBadge online={riderPresence} stale={isLocallyStale} />
              )}
            </div>
            {isDemoRider ? (
              <>
                <button
                  type="button"
                  onClick={() => setMovementEnabled(!movement.enabled)}
                  className={`inline-flex w-full items-center justify-center gap-2 rounded-lg px-3 py-2 text-sm font-medium ${
                    movement.enabled
                      ? 'border border-amber-300 bg-amber-50 text-amber-950 hover:bg-amber-100'
                      : 'bg-tomato text-white hover:bg-tomato-hover'
                  }`}
                >
                  {movement.enabled ? (
                    <>
                      <Square className="h-3.5 w-3.5 fill-current" aria-hidden="true" />
                      Stop simulated pings
                    </>
                  ) : (
                    <>
                      <Play className="h-3.5 w-3.5 fill-current" aria-hidden="true" />
                      Start simulated pings (~5s)
                    </>
                  )}
                </button>
                <p className="text-[11px] text-ink-muted">
                  Last ping: {formatAgeSince(movement.lastConfirmedPingAt, nowMs)} (
                  {formatTimestamp(movement.lastConfirmedPingAt)}) ·{' '}
                  <span className="font-mono">{formatCoords(movement.lastConfirmedCoords ?? movement.currentPosition)}</span>
                </p>
                {movement.activeRouteLabel && (
                  <p className="text-[11px] text-ink-muted">{movement.activeRouteLabel}</p>
                )}
                {!movement.enabled && (
                  <p className="text-[11px] text-ink-muted">
                    Stopping pings does not immediately set the rider offline (60s TTL on server).
                  </p>
                )}
                {movement.lastError && (
                  <p className="text-[11px] text-red-800">{movement.lastError}</p>
                )}
              </>
            ) : (
              <p className="text-xs text-ink-muted">
                Manual token mode: send pings via{' '}
                <code className="font-mono">POST /api/riders/{shortId(actor?.id)}/location</code>.
              </p>
            )}
          </div>
        </div>

        {actionNotice && (
          <div role="status" className="rounded-lg border border-emerald-200 bg-emerald-50 px-3.5 py-2.5 text-sm text-emerald-900">
            {actionNotice}
          </div>
        )}
        {actionError !== null && (
          <ErrorBanner error={actionError} onDismiss={() => setActionError(null)} />
        )}

        {/* Active offers */}
        <section className="rounded-xl border border-border-warm bg-surface p-4 space-y-3">
          <div className="flex items-center justify-between gap-2">
            <h2 className="text-base font-semibold text-ink">Offers</h2>
            <span className="text-xs text-ink-muted">Polling single-flight every 2.5s</span>
          </div>
          {offersError !== null && <ErrorBanner error={offersError} />}
          {offers.length === 0 ? (
            <p className="py-5 text-center text-sm text-ink-muted">
              No active unexpired offers right now.
            </p>
          ) : (
            <div className="space-y-2.5">
              {offers.map((offer) => (
                <div
                  key={offer.offer_id}
                  className="flex flex-col gap-3 rounded-lg border border-tomato/30 bg-tomato-soft/60 p-4 sm:flex-row sm:items-center sm:justify-between"
                >
                  <div className="space-y-1">
                    <p className="flex items-center gap-2 text-sm font-semibold text-ink">
                      <Bike className="h-4 w-4 text-tomato" aria-hidden="true" />
                      Offer available
                    </p>
                    <p className="font-mono text-xs text-ink-muted break-all">
                      offer_id: {offer.offer_id} · order_id: {offer.order_id}
                    </p>
                    <p className="text-xs text-ink-muted">
                      Expiry deadline is enforced by the server upon acceptance (no client timer).
                    </p>
                  </div>
                  <button
                    type="button"
                    disabled={busyKey === offer.offer_id}
                    onClick={() => void handleAcceptOffer(offer)}
                    className="w-full rounded-lg bg-tomato px-4 py-3 text-sm font-semibold text-white hover:bg-tomato-hover disabled:opacity-60 sm:w-auto sm:py-2"
                  >
                    {busyKey === offer.offer_id ? 'Accepting…' : 'Accept offer'}
                  </button>
                </div>
              ))}
            </div>
          )}
        </section>

        {/* Assigned active orders — thumb-friendly single next action */}
        <section className="rounded-xl border border-border-warm bg-surface p-4 space-y-3">
          <h2 className="text-base font-semibold text-ink">Assigned orders</h2>
          {assignmentsQuery.error && <ErrorBanner error={assignmentsQuery.error} />}
          {activeAssignments.length === 0 ? (
            <p className="py-5 text-center text-sm text-ink-muted">
              No active assigned orders yet.
            </p>
          ) : (
            <div className="space-y-2.5">
              {activeAssignments.map((order) => {
                const isBusy = busyKey === order.id
                const nextStatus = order.status === 'READY' ? 'PICKED_UP' : 'DELIVERED'
                return (
                  <article
                    key={order.id}
                    className="flex flex-col gap-3 rounded-lg border border-border-warm p-4 sm:flex-row sm:items-center sm:justify-between"
                  >
                    <div className="min-w-0 space-y-1">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="font-mono text-sm font-semibold text-ink">
                          #{shortId(order.id)}
                        </span>
                        <OrderStatusBadge status={order.status} />
                      </div>
                      <p className="font-mono text-xs text-ink-muted">
                        Pickup: {formatCoords(order.pickup_location)}
                      </p>
                      <p className="font-mono text-xs text-ink-muted">
                        Delivery: {formatCoords(order.delivery_location)}
                      </p>
                    </div>
                    <button
                      type="button"
                      disabled={isBusy}
                      onClick={() => void handleTransition(order, nextStatus)}
                      className="w-full rounded-lg bg-tomato px-4 py-3 text-sm font-semibold text-white hover:bg-tomato-hover disabled:opacity-60 sm:w-auto sm:py-2"
                    >
                      {isBusy
                        ? 'Updating…'
                        : nextStatus === 'PICKED_UP'
                          ? 'Mark picked up'
                          : 'Mark delivered'}
                    </button>
                  </article>
                )
              })}
            </div>
          )}
        </section>
      </div>
    </AppShell>
  )
}
