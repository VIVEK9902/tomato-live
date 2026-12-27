import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import {
  Check,
  Copy,
  MessageSquareText,
  Radio,
  RefreshCw,
  Send,
  Terminal,
} from 'lucide-react'
import { ErrorBanner } from '../components/ErrorBanner.tsx'
import { OrderTimeline } from '../components/OrderTimeline.tsx'
import {
  DelayReasonBadge,
  OrderStatusBadge,
  PaymentStatusBadge,
  RiderPresenceBadge,
} from '../components/StatusBadge.tsx'
import { TrackingMap } from '../components/TrackingMap.tsx'
import { AppShell } from '../layouts/AppShell.tsx'
import { useOrderTracking } from '../hooks/useOrderTracking.ts'
import { ActionGuard } from '../lib/actionGuard.ts'
import { API_BASE_URL, DEFAULT_DEMO_DELIVERY } from '../lib/config.ts'
import { ApiClientError, isAmbiguousWriteError } from '../lib/errors.ts'
import {
  formatEta,
  formatMoney,
  formatTimestamp,
  isTerminalStatus,
  shortId,
} from '../lib/format.ts'
import {
  mergeOrderIfNewer,
  resolveOrderDraft,
  type PendingOrderDraft,
} from '../lib/idempotency.ts'
import { buildPaymentCommand, isValidUuid } from '../lib/paymentCommand.ts'
import { createActorApi } from '../services/api.ts'
import { createActorClient } from '../services/http.ts'
import { selectDemoRoleActor, useSessionStore } from '../stores/sessionStore.ts'
import type { OrderResponse, OrderStatus, SupportResponse } from '../types/api.ts'

const SUPPORT_SUGGESTIONS = [
  'Where is my order?',
  'Why is it late?',
  'When will it arrive?',
]

const STATUS_OPTIONS: (OrderStatus | '')[] = [
  '',
  'PLACED',
  'ACCEPTED',
  'READY',
  'PICKED_UP',
  'DELIVERED',
  'CANCELLED',
]

export function CustomerPage() {
  const actor = useSessionStore((s) => selectDemoRoleActor(s, 'customer'))
  const demoRestaurantId = useSessionStore((s) => s.demoRoster?.restaurant?.id ?? '')
  const selectedOrderId = useSessionStore((s) => s.selectedCustomerOrderId)
  const setSelectedOrderId = useSessionStore((s) => s.setSelectedCustomerOrderId)
  const expireActorById = useSessionStore((s) => s.expireActorById)

  const queryClient = useQueryClient()
  const guardRef = useRef(new ActionGuard())

  // Order creation state (idempotency key stays paired with identical payload across ambiguous retries)
  const [restaurantIdOverride, setRestaurantIdOverride] = useState<string | null>(null)
  const restaurantIdInput = restaurantIdOverride ?? demoRestaurantId
  const [totalInput, setTotalInput] = useState('250.00')
  const [deliveryLatInput, setDeliveryLatInput] = useState(String(DEFAULT_DEMO_DELIVERY.lat))
  const [deliveryLngInput, setDeliveryLngInput] = useState(String(DEFAULT_DEMO_DELIVERY.lng))
  const [pendingDraft, setPendingDraft] = useState<PendingOrderDraft | null>(null)
  const [creatingOrder, setCreatingOrder] = useState(false)
  const [createError, setCreateError] = useState<unknown>(null)
  const [createNotice, setCreateNotice] = useState<string | null>(null)

  // Order list filters
  const [statusFilter, setStatusFilter] = useState<OrderStatus | ''>('')
  const [page, setPage] = useState(0)

  // Detail & payment watch state (scoped cleanly when switching orders via handler)
  const [copiedCmd, setCopiedCmd] = useState(false)
  const [watchPayment, setWatchPayment] = useState(false)
  const [cancelling, setCancelling] = useState(false)
  const [detailError, setDetailError] = useState<unknown>(null)
  const [detailNotice, setDetailNotice] = useState<string | null>(null)

  // Support Q&A state (explicit submit only)
  const [question, setQuestion] = useState('')
  const [askingSupport, setAskingSupport] = useState(false)
  const [supportResult, setSupportResult] = useState<SupportResponse | null>(null)
  const [supportError, setSupportError] = useState<unknown>(null)

  const handleSelectOrder = (orderId: string) => {
    setSelectedOrderId(orderId)
    setCopiedCmd(false)
    setSupportResult(null)
    setSupportError(null)
    setDetailError(null)
    setDetailNotice(null)
    setWatchPayment(false)
  }

  const api = useMemo(() => {
    if (!actor) return null
    const client = createActorClient({
      token: actor.token,
      onUnauthorized: () => expireActorById(actor.id),
    })
    return createActorApi(client)
  }, [actor, expireActorById])

  const ordersQuery = useQuery({
    queryKey: [actor?.id ?? 'none', 'customer-orders', { page, size: 10, status: statusFilter }],
    enabled: Boolean(actor && api),
    queryFn: ({ signal }) => api!.listOrders({ page, size: 10, status: statusFilter }, signal),
    retry: 1,
  })

  // Auto-select most recent order if none selected yet and orders exist.
  useEffect(() => {
    if (!selectedOrderId && ordersQuery.data?.orders.length) {
      setSelectedOrderId(ordersQuery.data.orders[0].id)
    }
  }, [selectedOrderId, ordersQuery.data, setSelectedOrderId])

  const detailQuery = useQuery({
    queryKey: [actor?.id ?? 'none', 'order-detail', selectedOrderId],
    enabled: Boolean(actor && api && selectedOrderId),
    queryFn: async ({ signal }) => {
      const fresh = await api!.getOrder(selectedOrderId!, signal)
      const prev = queryClient.getQueryData<OrderResponse>([
        actor!.id,
        'order-detail',
        selectedOrderId,
      ])
      return mergeOrderIfNewer(prev, fresh)
    },
    retry: 1,
  })

  const tracking = useOrderTracking({
    orderId: selectedOrderId,
    customerActorId: actor?.id ?? null,
    customerToken: actor?.token ?? null,
  })

  // Refetch REST detail whenever SSE lifecycle version advances ahead of REST snapshot.
  const restOrder = detailQuery.data ?? null
  const refetchDetail = detailQuery.refetch
  const sseSnap = tracking.snapshot
  const sseOrderId = sseSnap?.order_id ?? null
  const sseVersion = sseSnap?.order_version ?? null
  const restOrderId = restOrder?.id ?? null
  const restVersion = restOrder?.version ?? null
  const restPaymentStatus = restOrder?.payment_status ?? null
  const restOrderStatus = restOrder?.status ?? null

  useEffect(() => {
    if (
      selectedOrderId &&
      sseOrderId &&
      restOrderId &&
      sseOrderId === restOrderId &&
      sseVersion !== null &&
      restVersion !== null &&
      sseVersion > restVersion
    ) {
      void refetchDetail()
    }
  }, [selectedOrderId, sseOrderId, restOrderId, sseVersion, restVersion, refetchDetail])

  // Bounded payment watcher (max 20 polls * 3s = 60s), stops automatically once PAID or terminal.
  useEffect(() => {
    if (!watchPayment || !selectedOrderId || !actor || !api) return
    let cancelled = false
    let polls = 0
    let timerId: number | null = null

    const tick = async () => {
      if (cancelled) return
      if (polls >= 20) {
        setWatchPayment(false)
        setDetailNotice('Stopped automatic payment watch after 60s. Click Refresh order after running the payment command.')
        return
      }
      polls += 1
      const result = await refetchDetail()
      if (cancelled) return
      const fresh = result.data
      if (fresh && (fresh.payment_status === 'PAID' || isTerminalStatus(fresh.status))) {
        setWatchPayment(false)
        return
      }
      timerId = window.setTimeout(() => {
        void tick()
      }, 3000)
    }

    if (restPaymentStatus === 'PAID' || (restOrderStatus && isTerminalStatus(restOrderStatus))) {
      timerId = window.setTimeout(() => {
        if (!cancelled) setWatchPayment(false)
      }, 0)
    } else {
      timerId = window.setTimeout(() => {
        void tick()
      }, 3000)
    }

    return () => {
      cancelled = true
      if (timerId !== null) window.clearTimeout(timerId)
    }
  }, [watchPayment, selectedOrderId, actor, api, restPaymentStatus, restOrderStatus, refetchDetail])

  const handleCreateOrder = async (e: FormEvent) => {
    e.preventDefault()
    if (!api || !actor) return
    setCreateError(null)
    setCreateNotice(null)

    const trimmedRestaurant = restaurantIdInput.trim()
    if (!isValidUuid(trimmedRestaurant)) {
      setCreateError(new Error('restaurant_id must be a valid UUID.'))
      return
    }
    const totalNum = Number(totalInput)
    if (!Number.isFinite(totalNum) || totalNum <= 0 || !/^\d+(\.\d{1,2})?$/.test(totalInput.trim())) {
      setCreateError(new Error('Order total must be a positive number with at most 2 decimal places.'))
      return
    }
    const latNum = Number(deliveryLatInput)
    const lngNum = Number(deliveryLngInput)
    if (!Number.isFinite(latNum) || latNum < -90 || latNum > 90 || !Number.isFinite(lngNum) || lngNum < -180 || lngNum > 180) {
      setCreateError(new Error('Delivery latitude (-90..90) and longitude (-180..180) must be valid numbers.'))
      return
    }

    const draft = resolveOrderDraft(pendingDraft, {
      restaurant_id: trimmedRestaurant,
      total: totalNum,
      delivery_location: { lat: latNum, lng: lngNum },
    })
    setPendingDraft(draft)

    await guardRef.current.run('create-order', async () => {
      setCreatingOrder(true)
      try {
        const created = await api.createOrder(draft.payload, draft.idempotencyKey)
        // Replays may return the original 201 PLACED snapshot; fetch authoritative detail immediately.
        let authoritative = created
        try {
          authoritative = mergeOrderIfNewer(created, await api.getOrder(created.id))
        } catch {
          // Keep created snapshot if follow-up read transiently failed.
        }
        const existing = queryClient.getQueryData<OrderResponse>([
          actor.id,
          'order-detail',
          authoritative.id,
        ])
        queryClient.setQueryData(
          [actor.id, 'order-detail', authoritative.id],
          mergeOrderIfNewer(existing, authoritative),
        )
        handleSelectOrder(authoritative.id)
        setPendingDraft(null)
        setCreateNotice(`Order #${shortId(authoritative.id)} ready (status: ${authoritative.status}). Complete the signed payment command below.`)
        await queryClient.invalidateQueries({ queryKey: [actor.id, 'customer-orders'] })
      } catch (err) {
        setCreateError(err)
        if (!isAmbiguousWriteError(err)) {
          // Clear draft only on definitive validation/4xx errors (except keep on 409 reuse? user can edit).
          if (err instanceof ApiClientError && err.status >= 400 && err.status < 500 && err.status !== 408) {
            setPendingDraft(null)
          }
        }
      } finally {
        setCreatingOrder(false)
      }
    })
  }

  const handleCancelOrder = async () => {
    if (!api || !actor || !restOrder) return
    setDetailError(null)
    setDetailNotice(null)

    await guardRef.current.run(`cancel-${restOrder.id}`, async () => {
      setCancelling(true)
      try {
        const updated = await api.updateOrderStatus(restOrder.id, {
          status: 'CANCELLED',
          reason: 'Customer requested cancellation',
        })
        queryClient.setQueryData(
          [actor.id, 'order-detail', updated.id],
          mergeOrderIfNewer(restOrder, updated),
        )
        setDetailNotice(`Order #${shortId(updated.id)} cancelled.`)
        await queryClient.invalidateQueries({ queryKey: [actor.id, 'customer-orders'] })
      } catch (err) {
        setDetailError(err)
        await detailQuery.refetch()
      } finally {
        setCancelling(false)
      }
    })
  }

  const handleAskSupport = async (e: FormEvent) => {
    e.preventDefault()
    if (!api || !selectedOrderId) return
    const q = question.trim()
    if (!q) {
      setSupportError(new Error('Enter a question before asking support.'))
      return
    }
    setSupportError(null)
    setSupportResult(null)

    await guardRef.current.run('ask-support', async () => {
      setAskingSupport(true)
      try {
        const res = await api.askSupport({ order_id: selectedOrderId, question: q })
        setSupportResult(res)
      } catch (err) {
        setSupportError(err)
      } finally {
        setAskingSupport(false)
      }
    })
  }

  const paymentCommand = restOrder
    ? buildPaymentCommand(restOrder.id, restOrder.total, API_BASE_URL)
    : null

  const handleCopyCommand = async () => {
    if (!paymentCommand) return
    try {
      await navigator.clipboard.writeText(paymentCommand)
      setCopiedCmd(true)
      window.setTimeout(() => setCopiedCmd(false), 2000)
    } catch {
      setDetailNotice('Clipboard unavailable; select and copy the payment command manually.')
    }
  }

  // Merge effective display values safely: never let REST regress newer SSE lifecycle status or clear terminal state.
  const effectiveStatus =
    sseSnap && restOrder && sseSnap.order_version >= restOrder.version
      ? sseSnap.status
      : restOrder?.status ?? sseSnap?.status ?? null

  const effectiveRiderId =
    sseSnap && restOrder && sseSnap.order_version >= restOrder.version
      ? sseSnap.rider_id
      : restOrder?.assigned_rider_id ?? sseSnap?.rider_id ?? null

  const effectiveTerminal = effectiveStatus ? isTerminalStatus(effectiveStatus) : false
  const effectiveEtaAvailable = sseSnap?.eta_available ?? restOrder?.eta_available ?? false
  const effectiveEtaSeconds = effectiveEtaAvailable ? (sseSnap?.eta_seconds ?? restOrder?.eta_seconds ?? null) : null
  const effectiveEtaReason = sseSnap?.eta_unavailable_reason ?? restOrder?.eta_unavailable_reason ?? null

  const canCustomerCancel =
    effectiveStatus === 'PLACED' || effectiveStatus === 'ACCEPTED'

  return (
    <AppShell currentActor={actor}>
      <div className="space-y-5">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <div>
            <h1 className="text-xl font-semibold text-ink">Customer tracking</h1>
            <p className="text-sm text-ink-muted">
              Place a real order, confirm payment from the terminal script, and watch live SSE
              status and ETA updates.
            </p>
          </div>
          <button
            type="button"
            onClick={() => {
              void ordersQuery.refetch()
              if (selectedOrderId) void detailQuery.refetch()
            }}
            className="inline-flex items-center gap-1.5 rounded-md border border-border-warm bg-surface px-3 py-1.5 text-sm font-medium text-ink hover:bg-surface-muted"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${ordersQuery.isFetching || detailQuery.isFetching ? 'animate-spin' : ''}`} aria-hidden="true" />
            Refresh
          </button>
        </div>

        {/* Create Order Form */}
        <section className="rounded-xl border border-border-warm bg-surface p-4 space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-base font-semibold text-ink">Create mock order</h2>
            {pendingDraft && (
              <span className="font-mono text-xs text-amber-900 bg-amber-50 border border-amber-200 rounded px-2 py-0.5">
                Paired retry key: {shortId(pendingDraft.idempotencyKey)}
              </span>
            )}
          </div>

          <form onSubmit={(e) => void handleCreateOrder(e)} className="grid gap-3 sm:grid-cols-2 lg:grid-cols-5">
            <div className="lg:col-span-2">
              <label htmlFor="cust-rest-id" className="block text-xs font-medium text-ink-muted">
                Restaurant UUID
              </label>
              <input
                id="cust-rest-id"
                type="text"
                value={restaurantIdInput}
                onChange={(e) => setRestaurantIdOverride(e.target.value)}
                placeholder="Verified restaurant UUID"
                className="mt-1 w-full rounded-md border border-border-warm bg-canvas px-2.5 py-2 font-mono text-xs text-ink"
              />
            </div>

            <div>
              <label htmlFor="cust-total" className="block text-xs font-medium text-ink-muted">
                Mock total
              </label>
              <input
                id="cust-total"
                type="number"
                step="0.01"
                min="0.01"
                value={totalInput}
                onChange={(e) => setTotalInput(e.target.value)}
                className="mt-1 w-full rounded-md border border-border-warm bg-canvas px-2.5 py-2 font-mono text-sm text-ink"
              />
            </div>

            <div className="grid grid-cols-2 gap-2">
              <div>
                <label htmlFor="cust-lat" className="block text-xs font-medium text-ink-muted">
                  Delivery lat
                </label>
                <input
                  id="cust-lat"
                  type="number"
                  step="0.0001"
                  value={deliveryLatInput}
                  onChange={(e) => setDeliveryLatInput(e.target.value)}
                  className="mt-1 w-full rounded-md border border-border-warm bg-canvas px-2 py-2 font-mono text-xs text-ink"
                />
              </div>
              <div>
                <label htmlFor="cust-lng" className="block text-xs font-medium text-ink-muted">
                  Delivery lng
                </label>
                <input
                  id="cust-lng"
                  type="number"
                  step="0.0001"
                  value={deliveryLngInput}
                  onChange={(e) => setDeliveryLngInput(e.target.value)}
                  className="mt-1 w-full rounded-md border border-border-warm bg-canvas px-2 py-2 font-mono text-xs text-ink"
                />
              </div>
            </div>

            <div className="flex items-end">
              <button
                type="submit"
                disabled={creatingOrder}
                className="w-full rounded-lg bg-tomato px-4 py-2 text-sm font-medium text-white hover:bg-tomato-hover disabled:opacity-60"
              >
                {creatingOrder
                  ? 'Placing…'
                  : pendingDraft
                    ? 'Retry same order'
                    : 'Place order'}
              </button>
            </div>
          </form>

          {createNotice && (
            <p role="status" className="rounded-md border border-emerald-200 bg-emerald-50 px-3 py-2 text-xs text-emerald-900">
              {createNotice}
            </p>
          )}
          {createError !== null && (
            <ErrorBanner error={createError} onDismiss={() => setCreateError(null)} />
          )}
          <p className="text-[11px] text-ink-muted">
            Mock ordering assessment: client total is accepted with 2-decimal validation (real
            commerce requires server-side catalog pricing). Each intended order gets a UUID{' '}
            <code className="font-mono">Idempotency-Key</code>.
          </p>
        </section>

        {/* Order Selector List */}
        <section className="rounded-xl border border-border-warm bg-surface p-4 space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-sm font-semibold text-ink">
              Your orders ({ordersQuery.data?.total_elements ?? 0} total)
            </h2>
            <select
              aria-label="Filter customer orders by status"
              value={statusFilter}
              onChange={(e) => {
                setStatusFilter(e.target.value as OrderStatus | '')
                setPage(0)
              }}
              className="rounded-md border border-border-warm bg-canvas px-2 py-1 text-xs text-ink"
            >
              {STATUS_OPTIONS.map((st) => (
                <option key={st || 'ALL'} value={st}>
                  {st || 'All statuses'}
                </option>
              ))}
            </select>
          </div>

          {ordersQuery.error && <ErrorBanner error={ordersQuery.error} />}

          {ordersQuery.data?.orders.length ? (
            <div className="flex flex-wrap gap-2">
              {ordersQuery.data.orders.map((order) => {
                const selected = order.id === selectedOrderId
                return (
                  <button
                    key={order.id}
                    type="button"
                    onClick={() => handleSelectOrder(order.id)}
                    className={`flex items-center gap-2 rounded-lg border px-3 py-2 text-left text-xs transition-colors ${
                      selected
                        ? 'border-tomato bg-tomato-soft text-ink'
                        : 'border-border-warm bg-canvas text-ink hover:bg-surface-muted'
                    }`}
                  >
                    <span className="font-mono font-semibold">#{shortId(order.id)}</span>
                    <span>{order.status}</span>
                    <span className="text-ink-muted">{order.payment_status}</span>
                    <span className="font-mono">{formatMoney(order.total)}</span>
                  </button>
                )
              })}
            </div>
          ) : (
            <p className="text-xs text-ink-muted">
              {ordersQuery.isLoading ? 'Loading orders…' : 'No orders yet. Place your first order above.'}
            </p>
          )}

          {ordersQuery.data && ordersQuery.data.total_pages > 1 && (
            <div className="flex items-center justify-between text-xs text-ink-muted">
              <span>
                Page {ordersQuery.data.page + 1} of {ordersQuery.data.total_pages}
              </span>
              <div className="flex gap-2">
                <button
                  type="button"
                  disabled={page <= 0}
                  onClick={() => setPage((p) => Math.max(0, p - 1))}
                  className="rounded border border-border-warm px-2 py-0.5 text-ink disabled:opacity-40"
                >
                  Previous
                </button>
                <button
                  type="button"
                  disabled={page + 1 >= ordersQuery.data.total_pages}
                  onClick={() => setPage((p) => p + 1)}
                  className="rounded border border-border-warm px-2 py-0.5 text-ink disabled:opacity-40"
                >
                  Next
                </button>
              </div>
            </div>
          )}
        </section>

        {/* Active Order Tracking Detail */}
        {selectedOrderId && restOrder && effectiveStatus && (
          <div className="space-y-4">
            {/* Summary Bar */}
            <section className="rounded-xl border border-border-warm bg-surface p-4 space-y-3">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <div className="flex flex-wrap items-center gap-2">
                  <h2 className="font-mono text-base font-semibold text-ink" title={restOrder.id}>
                    Order #{shortId(restOrder.id)}
                  </h2>
                  <OrderStatusBadge status={effectiveStatus} />
                  <PaymentStatusBadge status={restOrder.payment_status} />
                  {effectiveRiderId && (
                    <RiderPresenceBadge
                      online={sseSnap?.rider_online ?? null}
                      stale={sseSnap?.location_stale ?? false}
                    />
                  )}
                </div>

                <div className="flex flex-wrap items-center gap-2 text-xs">
                  <span
                    className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 font-medium ${
                      tracking.connectionStatus === 'live'
                        ? 'border-emerald-200 bg-emerald-50 text-emerald-900'
                        : tracking.connectionStatus === 'terminal'
                          ? 'border-stone-200 bg-stone-100 text-stone-700'
                          : 'border-amber-200 bg-amber-50 text-amber-900'
                    }`}
                  >
                    <Radio className="h-3.5 w-3.5" aria-hidden="true" />
                    SSE: {tracking.connectionStatus}
                    {tracking.lastEventName ? ` (${tracking.lastEventName})` : ''}
                  </span>
                  {tracking.connectionStatus !== 'terminal' && tracking.connectionStatus !== 'live' && (
                    <button
                      type="button"
                      onClick={tracking.reconnect}
                      className="rounded border border-border-warm bg-surface px-2.5 py-0.5 font-medium text-ink hover:bg-surface-muted"
                    >
                      Reconnect
                    </button>
                  )}
                </div>
              </div>

              <div className="grid gap-3 sm:grid-cols-4 border-t border-border-warm pt-3 text-sm">
                <div>
                  <p className="text-xs text-ink-muted">Order total</p>
                  <p className="font-mono font-semibold text-ink">{formatMoney(restOrder.total)}</p>
                </div>
                <div>
                  <p className="text-xs text-ink-muted">ETA</p>
                  <p className="font-semibold text-ink">
                    {formatEta(effectiveEtaSeconds, effectiveEtaAvailable, effectiveEtaReason)}
                  </p>
                </div>
                <div>
                  <p className="text-xs text-ink-muted">Assigned rider</p>
                  <p className="font-mono text-ink" title={effectiveRiderId ?? undefined}>
                    {effectiveRiderId ? shortId(effectiveRiderId) : 'Not assigned yet'}
                  </p>
                </div>
                <div>
                  <p className="text-xs text-ink-muted">Last heartbeat / event</p>
                  <p className="font-mono text-xs text-ink">
                    {sseSnap ? formatTimestamp(sseSnap.event_time) : '—'}
                    {tracking.lastHeartbeatAt
                      ? ` · ping ${new Date(tracking.lastHeartbeatAt).toLocaleTimeString()}`
                      : ''}
                  </p>
                </div>
              </div>

              {detailNotice && (
                <p role="status" className="rounded-md border border-emerald-200 bg-emerald-50 px-3 py-2 text-xs text-emerald-900">
                  {detailNotice}
                </p>
              )}
              {detailError !== null && (
                <ErrorBanner error={detailError} onDismiss={() => setDetailError(null)} />
              )}
              {tracking.error && (
                <ErrorBanner
                  tone={tracking.connectionStatus === 'reconnecting' ? 'warning' : 'error'}
                  title="Tracking stream notice"
                  error={tracking.error}
                />
              )}
            </section>

            {/* Desktop: timeline beside large map; Mobile: stacked in reading order */}
            <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
              <section className="rounded-xl border border-border-warm bg-surface p-4 space-y-4 lg:col-span-5">
                <div className="flex items-center justify-between">
                  <h3 className="text-sm font-semibold text-ink">Order timeline</h3>
                  <span className="font-mono text-xs text-ink-muted">
                    v{Math.max(restOrder.version, sseSnap?.order_version ?? 0)}
                  </span>
                </div>
                <OrderTimeline
                  order={{
                    ...restOrder,
                    status: effectiveStatus,
                    assigned_rider_id: effectiveRiderId,
                  }}
                />

                {/* Payment Command Block */}
                {restOrder.payment_status === 'PENDING' && !effectiveTerminal && paymentCommand && (
                  <div className="space-y-2 rounded-lg border border-amber-200 bg-amber-50 p-3.5 text-xs text-amber-950">
                    <p className="flex items-center gap-1.5 font-semibold">
                      <Terminal className="h-3.5 w-3.5" aria-hidden="true" />
                      Signed demo payment
                    </p>
                    <p>
                      Run at the <strong>repository root</strong> with{' '}
                      <code className="font-mono">PAYMENT_WEBHOOK_SECRET</code> set in your shell
                      environment (never signed in the browser):
                    </p>
                    <pre className="overflow-x-auto rounded bg-surface p-2 font-mono text-[11px] text-ink border border-amber-200">
                      {paymentCommand}
                    </pre>
                    <div className="flex flex-wrap gap-2">
                      <button
                        type="button"
                        onClick={() => void handleCopyCommand()}
                        className="inline-flex items-center gap-1 rounded bg-ink px-2.5 py-1.5 font-medium text-white hover:bg-ink/90"
                      >
                        {copiedCmd ? (
                          <>
                            <Check className="h-3.5 w-3.5" aria-hidden="true" />
                            Copied
                          </>
                        ) : (
                          <>
                            <Copy className="h-3.5 w-3.5" aria-hidden="true" />
                            Copy payment command
                          </>
                        )}
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          setWatchPayment((v) => !v)
                        }}
                        className="rounded border border-amber-300 bg-surface px-2.5 py-1.5 font-medium text-ink hover:bg-amber-100"
                      >
                        {watchPayment ? 'Stop watching payment' : 'Watch payment (60s)'}
                      </button>
                      <button
                        type="button"
                        onClick={() => void detailQuery.refetch()}
                        className="rounded border border-amber-300 bg-surface px-2.5 py-1.5 font-medium text-ink hover:bg-amber-100"
                      >
                        Refresh order
                      </button>
                    </div>
                  </div>
                )}

                {restOrder.payment_status === 'PAID' && effectiveStatus === 'PLACED' && (
                  <p className="rounded-lg border border-blue-200 bg-blue-50 px-3 py-2 text-xs text-blue-950">
                    Payment is <strong>PAID</strong>, but order status remains <strong>PLACED</strong>{' '}
                    until the restaurant explicitly accepts it. Switch to the{' '}
                    <strong>Restaurant</strong> view to accept and mark READY.
                  </p>
                )}

                {canCustomerCancel && (
                  <div className="border-t border-border-warm pt-3">
                    <button
                      type="button"
                      disabled={cancelling}
                      onClick={() => void handleCancelOrder()}
                      className="rounded-md border border-border-warm bg-surface px-3 py-1.5 text-xs font-medium text-ink hover:bg-surface-muted disabled:opacity-50"
                    >
                      {cancelling ? 'Cancelling…' : 'Cancel order'}
                    </button>
                  </div>
                )}
              </section>

              <section className="rounded-xl border border-border-warm bg-surface p-4 space-y-3 lg:col-span-7">
                <h3 className="text-sm font-semibold text-ink">Live tracking map</h3>
                <TrackingMap
                  pickup={restOrder.pickup_location}
                  delivery={restOrder.delivery_location}
                  riderLocation={sseSnap?.rider_location ?? null}
                  riderOnline={sseSnap?.rider_online ?? null}
                  locationStale={sseSnap?.location_stale ?? false}
                  terminal={effectiveTerminal}
                />
              </section>
            </div>

            {/* Grounded Support Q&A (explicit submit only) */}
            <section className="rounded-xl border border-border-warm bg-surface p-4 space-y-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h3 className="flex items-center gap-2 text-sm font-semibold text-ink">
                  <MessageSquareText className="h-4 w-4 text-tomato" aria-hidden="true" />
                  Order support (<code className="font-mono text-xs">POST /api/support/ask</code>)
                </h3>
                <span className="text-xs text-ink-muted">
                  Runs only when you click Ask support (never auto-calls AI)
                </span>
              </div>

              <div className="flex flex-wrap gap-2">
                {SUPPORT_SUGGESTIONS.map((s) => (
                  <button
                    key={s}
                    type="button"
                    onClick={() => setQuestion(s)}
                    className="rounded-full border border-border-warm bg-canvas px-3 py-1 text-xs font-medium text-ink hover:bg-surface-muted"
                  >
                    {s}
                  </button>
                ))}
              </div>

              <form onSubmit={(e) => void handleAskSupport(e)} className="flex flex-col gap-2 sm:flex-row">
                <input
                  type="text"
                  maxLength={500}
                  value={question}
                  onChange={(e) => setQuestion(e.target.value)}
                  placeholder="Ask about your order status, ETA, or delay…"
                  aria-label="Support question"
                  className="flex-1 rounded-md border border-border-warm bg-canvas px-3 py-2 text-sm text-ink placeholder:text-ink-muted"
                />
                <button
                  type="submit"
                  disabled={askingSupport}
                  className="inline-flex items-center justify-center gap-1.5 rounded-md bg-tomato px-4 py-2 text-sm font-medium text-white hover:bg-tomato-hover disabled:opacity-60"
                >
                  <Send className="h-4 w-4" aria-hidden="true" />
                  {askingSupport ? 'Asking…' : 'Ask support'}
                </button>
              </form>

              {supportError !== null && (
                <ErrorBanner error={supportError} onDismiss={() => setSupportError(null)} />
              )}

              {supportResult && (
                <div className="rounded-lg border border-border-warm bg-canvas p-3.5 space-y-2 text-sm">
                  <div className="flex flex-wrap items-center gap-2">
                    <span
                      className={`rounded-full border px-2 py-0.5 text-xs font-semibold ${
                        supportResult.mode === 'AI'
                          ? 'border-emerald-200 bg-emerald-50 text-emerald-900'
                          : 'border-amber-200 bg-amber-50 text-amber-900'
                      }`}
                    >
                      Mode: {supportResult.mode}
                    </span>
                    <OrderStatusBadge status={supportResult.status} />
                    <DelayReasonBadge
                      reason={supportResult.delay_reason}
                      isDelayed={supportResult.is_delayed}
                    />
                  </div>
                  <p className="text-ink whitespace-pre-wrap">{supportResult.answer}</p>
                  <p className="text-xs text-ink-muted">
                    ETA:{' '}
                    {formatEta(
                      supportResult.eta_seconds,
                      supportResult.eta_available,
                      supportResult.eta_unavailable_reason,
                    )}{' '}
                    · Tools: <span className="font-mono">{supportResult.tools_used.join(', ') || 'none'}</span>{' '}
                    · Answered: {formatTimestamp(supportResult.answered_at)}
                  </p>
                </div>
              )}
            </section>
          </div>
        )}

        {detailQuery.error && <ErrorBanner error={detailQuery.error} />}
      </div>
    </AppShell>
  )
}
