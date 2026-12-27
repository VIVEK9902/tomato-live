import { useMemo, useRef, useState } from 'react'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { RefreshCw } from 'lucide-react'
import { ErrorBanner } from '../components/ErrorBanner.tsx'
import { OrderStatusBadge, PaymentStatusBadge } from '../components/StatusBadge.tsx'
import { AppShell } from '../layouts/AppShell.tsx'
import { ActionGuard } from '../lib/actionGuard.ts'
import { ApiClientError } from '../lib/errors.ts'
import { formatMoney, formatTimestamp, shortId } from '../lib/format.ts'
import { createActorApi } from '../services/api.ts'
import { createActorClient } from '../services/http.ts'
import { selectDemoRoleActor, useSessionStore } from '../stores/sessionStore.ts'
import type { OrderResponse, OrderStatus } from '../types/api.ts'

const STATUS_OPTIONS: (OrderStatus | '')[] = [
  '',
  'PLACED',
  'ACCEPTED',
  'READY',
  'PICKED_UP',
  'DELIVERED',
  'CANCELLED',
]

export function RestaurantPage() {
  const actor = useSessionStore((s) => selectDemoRoleActor(s, 'restaurant'))
  const expireActorById = useSessionStore((s) => s.expireActorById)
  const queryClient = useQueryClient()
  const guardRef = useRef(new ActionGuard())

  const [statusFilter, setStatusFilter] = useState<OrderStatus | ''>('')
  const [page, setPage] = useState(0)
  const [pendingOrderId, setPendingOrderId] = useState<string | null>(null)
  const [actionError, setActionError] = useState<unknown>(null)
  const [actionNotice, setActionNotice] = useState<string | null>(null)
  const [cancelReason, setCancelReason] = useState('')
  const size = 20

  const api = useMemo(() => {
    if (!actor) return null
    const client = createActorClient({
      token: actor.token,
      onUnauthorized: () => expireActorById(actor.id),
    })
    return createActorApi(client)
  }, [actor, expireActorById])

  const queryKey = [actor?.id ?? 'none', 'restaurant-orders', { page, size, status: statusFilter }]

  const ordersQuery = useQuery({
    queryKey,
    enabled: Boolean(actor && api),
    queryFn: ({ signal }) => api!.listOrders({ page, size, status: statusFilter }, signal),
    refetchInterval: 4000,
    retry: 1,
  })

  const runTransition = async (order: OrderResponse, nextStatus: Exclude<OrderStatus, 'PLACED'>) => {
    if (!api || !actor) return
    setActionError(null)
    setActionNotice(null)

    await guardRef.current.run(`order-${order.id}`, async () => {
      setPendingOrderId(order.id)
      try {
        const updated = await api.updateOrderStatus(order.id, {
          status: nextStatus,
          ...(nextStatus === 'CANCELLED' && cancelReason.trim()
            ? { reason: cancelReason.trim() }
            : {}),
        })
        setCancelReason('')
        setActionNotice(
          nextStatus === 'READY'
            ? `Order ${shortId(updated.id)} marked READY. Asynchronous dispatch job enqueued; rider assignment is separate.`
            : `Order ${shortId(updated.id)} transitioned to ${updated.status}.`,
        )
        await queryClient.invalidateQueries({ queryKey: [actor.id, 'restaurant-orders'] })
      } catch (err) {
        setActionError(err)
        if (err instanceof ApiClientError && (err.status === 409 || err.status >= 500 || err.isNetworkError)) {
          try {
            await api.getOrder(order.id)
          } catch {
            // Best-effort reconcile; list invalidation below updates authoritative state.
          }
          await queryClient.invalidateQueries({ queryKey: [actor.id, 'restaurant-orders'] })
        }
      } finally {
        setPendingOrderId(null)
      }
    })
  }

  const pageData = ordersQuery.data

  return (
    <AppShell currentActor={actor}>
      <div className="space-y-5">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <div>
            <h1 className="text-xl font-semibold text-ink">Restaurant queue</h1>
            <p className="text-sm text-ink-muted">
              Accept only after payment is <strong>PAID</strong>. Marking <strong>READY</strong>{' '}
              enqueues the durable dispatch job without immediately assigning a rider.
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <label htmlFor="rest-status-filter" className="text-xs font-medium text-ink-muted">
              Status
            </label>
            <select
              id="rest-status-filter"
              value={statusFilter}
              onChange={(e) => {
                setStatusFilter(e.target.value as OrderStatus | '')
                setPage(0)
              }}
              className="rounded-md border border-border-warm bg-surface px-2.5 py-1.5 text-sm text-ink"
            >
              {STATUS_OPTIONS.map((st) => (
                <option key={st || 'ALL'} value={st}>
                  {st || 'All statuses'}
                </option>
              ))}
            </select>
            <button
              type="button"
              onClick={() => void ordersQuery.refetch()}
              className="inline-flex items-center gap-1.5 rounded-md border border-border-warm bg-surface px-3 py-1.5 text-sm font-medium text-ink hover:bg-surface-muted"
            >
              <RefreshCw className={`h-3.5 w-3.5 ${ordersQuery.isFetching ? 'animate-spin' : ''}`} aria-hidden="true" />
              Refresh
            </button>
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
        {ordersQuery.error && <ErrorBanner error={ordersQuery.error} />}

        <div className="rounded-xl border border-border-warm bg-surface p-4 space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-ink-muted">
            <span>
              Server total matching filter:{' '}
              <strong className="text-ink">{pageData?.total_elements ?? '—'}</strong> (polling every
              4s)
            </span>
            <div className="flex items-center gap-2">
              <label htmlFor="rest-cancel-reason" className="text-xs text-ink-muted">
                Cancel reason (optional)
              </label>
              <input
                id="rest-cancel-reason"
                type="text"
                maxLength={255}
                value={cancelReason}
                onChange={(e) => setCancelReason(e.target.value)}
                placeholder="Out of stock"
                className="w-40 rounded border border-border-warm bg-canvas px-2 py-1 text-xs text-ink"
              />
            </div>
          </div>

          {!pageData || pageData.orders.length === 0 ? (
            <p className="py-8 text-center text-sm text-ink-muted">
              {ordersQuery.isLoading ? 'Loading restaurant orders…' : 'No orders match this filter.'}
            </p>
          ) : (
            <div className="space-y-2.5">
              {pageData.orders.map((order) => {
                const isBusy = pendingOrderId === order.id
                const canAccept = order.status === 'PLACED' && order.payment_status === 'PAID'
                const canReady = order.status === 'ACCEPTED'
                const canCancel =
                  order.status === 'PLACED' ||
                  order.status === 'ACCEPTED' ||
                  order.status === 'READY'

                return (
                  <article
                    key={order.id}
                    className="flex flex-col gap-3 rounded-lg border border-border-warm p-3.5 md:flex-row md:items-center md:justify-between"
                  >
                    <div className="min-w-0 space-y-1.5">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="font-mono text-sm font-semibold text-ink" title={order.id}>
                          #{shortId(order.id)}
                        </span>
                        <OrderStatusBadge status={order.status} />
                        <PaymentStatusBadge status={order.payment_status} />
                        <span className="font-mono text-sm text-ink">
                          {formatMoney(order.total)}
                        </span>
                      </div>
                      <p className="text-xs text-ink-muted flex flex-wrap gap-x-3 gap-y-0.5">
                        <span>Placed: {formatTimestamp(order.created_at)}</span>
                        <span>Paid: {formatTimestamp(order.paid_at)}</span>
                        <span>Ready: {formatTimestamp(order.ready_at)}</span>
                        <span>
                          Rider:{' '}
                          <span className="font-mono">
                            {order.assigned_rider_id ? shortId(order.assigned_rider_id) : 'Unassigned'}
                          </span>
                        </span>
                      </p>
                    </div>

                    <div className="flex flex-wrap items-center gap-2">
                      {order.status === 'PLACED' && (
                        <button
                          type="button"
                          disabled={!canAccept || isBusy}
                          onClick={() => void runTransition(order, 'ACCEPTED')}
                          title={canAccept ? 'Accept paid order' : 'Waiting for signed payment confirmation'}
                          className="rounded-md bg-tomato px-3 py-1.5 text-sm font-medium text-white hover:bg-tomato-hover disabled:cursor-not-allowed disabled:opacity-50"
                        >
                          {isBusy ? 'Saving…' : canAccept ? 'Accept' : 'Awaiting payment'}
                        </button>
                      )}

                      {canReady && (
                        <button
                          type="button"
                          disabled={isBusy}
                          onClick={() => void runTransition(order, 'READY')}
                          className="rounded-md bg-tomato px-3 py-1.5 text-sm font-medium text-white hover:bg-tomato-hover disabled:opacity-50"
                        >
                          {isBusy ? 'Saving…' : 'Mark ready'}
                        </button>
                      )}

                      {canCancel && (
                        <button
                          type="button"
                          disabled={isBusy}
                          onClick={() => void runTransition(order, 'CANCELLED')}
                          className="rounded-md border border-border-warm bg-surface px-3 py-1.5 text-sm font-medium text-ink hover:bg-surface-muted disabled:opacity-50"
                        >
                          Cancel
                        </button>
                      )}
                    </div>
                  </article>
                )
              })}
            </div>
          )}

          {pageData && pageData.total_pages > 1 && (
            <div className="flex items-center justify-between border-t border-border-warm pt-3 text-xs text-ink-muted">
              <span>
                Page {pageData.page + 1} of {pageData.total_pages}
              </span>
              <div className="flex gap-2">
                <button
                  type="button"
                  disabled={page <= 0}
                  onClick={() => setPage((p) => Math.max(0, p - 1))}
                  className="rounded border border-border-warm px-2.5 py-1 text-ink disabled:opacity-40"
                >
                  Previous
                </button>
                <button
                  type="button"
                  disabled={page + 1 >= pageData.total_pages}
                  onClick={() => setPage((p) => p + 1)}
                  className="rounded border border-border-warm px-2.5 py-1 text-ink disabled:opacity-40"
                >
                  Next
                </button>
              </div>
            </div>
          )}
        </div>
      </div>
    </AppShell>
  )
}
