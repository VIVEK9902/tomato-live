import { useMemo, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { RefreshCw } from 'lucide-react'
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { ErrorBanner } from '../components/ErrorBanner.tsx'
import { DelayReasonBadge, OrderStatusBadge } from '../components/StatusBadge.tsx'
import { AppShell } from '../layouts/AppShell.tsx'
import { formatDurationSeconds, humanizeCode, shortId } from '../lib/format.ts'
import { createActorApi } from '../services/api.ts'
import { createActorClient } from '../services/http.ts'
import { selectAdminActor, useSessionStore } from '../stores/sessionStore.ts'
import type { DelayReason, OrderStatus } from '../types/api.ts'

const DELAY_REASONS: (DelayReason | '')[] = [
  '',
  'PAYMENT_PENDING',
  'RESTAURANT_ACCEPTANCE_DELAY',
  'RESTAURANT_PREPARATION_DELAY',
  'NO_AVAILABLE_RIDER',
  'OFFER_TIMEOUT',
  'RIDER_OFFLINE',
  'PICKUP_DELAY',
  'IN_TRANSIT_DELAY',
  'ON_TIME',
  'UNKNOWN',
]

const ACTIVE_STATUSES: (OrderStatus | '')[] = ['', 'PLACED', 'ACCEPTED', 'READY', 'PICKED_UP']

export function AdminPage() {
  const actor = useSessionStore((s) => selectAdminActor(s))
  const expireActorById = useSessionStore((s) => s.expireActorById)

  const [reason, setReason] = useState<DelayReason | ''>('')
  const [status, setStatus] = useState<OrderStatus | ''>('')
  const [isDelayed, setIsDelayed] = useState<'' | 'true' | 'false'>('')
  const [page, setPage] = useState(0)
  const [size, setSize] = useState(20)

  const api = useMemo(() => {
    if (!actor) return null
    const client = createActorClient({
      token: actor.token,
      onUnauthorized: () => expireActorById(actor.id),
    })
    return createActorApi(client)
  }, [actor, expireActorById])

  const delaysQuery = useQuery({
    queryKey: [actor?.id ?? 'none', 'admin-delays', { reason, status, isDelayed, page, size }],
    enabled: Boolean(actor && api),
    queryFn: ({ signal }) =>
      api!.getAdminDelays(
        {
          reason: reason || undefined,
          status: status || undefined,
          is_delayed: isDelayed === '' ? '' : isDelayed === 'true',
          page,
          size,
        },
        signal,
      ),
    retry: 1,
  })

  const data = delaysQuery.data
  const chartData = data
    ? Object.entries(data.by_reason)
        .map(([k, v]) => ({ reason: humanizeCode(k), count: v }))
        .sort((a, b) => b.count - a.count)
    : []

  return (
    <AppShell currentActor={actor}>
      <div className="space-y-5">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <div>
            <h1 className="text-xl font-semibold text-ink">Admin delay evidence</h1>
            <p className="text-sm text-ink-muted">
              Deterministic operational view from <code className="font-mono text-xs">GET /api/admin/delays</code>{' '}
              (zero AI calls). Summary covers the full bounded scan window, separate from page rows.
            </p>
          </div>
          <button
            type="button"
            onClick={() => void delaysQuery.refetch()}
            className="inline-flex items-center gap-1.5 rounded-md border border-border-warm bg-surface px-3 py-1.5 text-sm font-medium text-ink hover:bg-surface-muted"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${delaysQuery.isFetching ? 'animate-spin' : ''}`} aria-hidden="true" />
            Refresh
          </button>
        </div>

        {delaysQuery.error && <ErrorBanner error={delaysQuery.error} />}

        {data?.summary_truncated && (
          <ErrorBanner
            tone="warning"
            title="Bounded scan limit reached"
            error={
              new Error(
                'summary_truncated=true: Active order count exceeded the server scan ceiling. Summary and by_reason reflect only the scanned window.',
              )
            }
          />
        )}

        {data && (
          <div className="grid gap-3 sm:grid-cols-4">
            <div className="rounded-xl border border-border-warm bg-surface p-4">
              <p className="text-xs font-medium text-ink-muted">Active orders (scan)</p>
              <p className="mt-1 text-2xl font-semibold text-ink">{data.summary.total_active_orders}</p>
            </div>
            <div className="rounded-xl border border-border-warm bg-surface p-4">
              <p className="text-xs font-medium text-ink-muted">Delayed</p>
              <p className="mt-1 text-2xl font-semibold text-tomato">{data.summary.delayed_orders}</p>
            </div>
            <div className="rounded-xl border border-border-warm bg-surface p-4">
              <p className="text-xs font-medium text-ink-muted">On time</p>
              <p className="mt-1 text-2xl font-semibold text-emerald-800">{data.summary.on_time_orders}</p>
            </div>
            <div className="rounded-xl border border-border-warm bg-surface p-4">
              <p className="text-xs font-medium text-ink-muted">Unknown</p>
              <p className="mt-1 text-2xl font-semibold text-stone-700">{data.summary.unknown_orders}</p>
            </div>
          </div>
        )}

        {data && chartData.length > 0 && (
          <section className="rounded-xl border border-border-warm bg-surface p-4 space-y-2">
            <h2 className="text-sm font-semibold text-ink">Active orders by delay reason (scan scope)</h2>
            <div className="h-56 w-full">
              <ResponsiveContainer width="100%" height="100%">
                <BarChart data={chartData} layout="vertical" margin={{ left: 16, right: 16, top: 4, bottom: 4 }}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#e4ddd3" />
                  <XAxis type="number" allowDecimals={false} tick={{ fontSize: 12, fill: '#5c5650' }} />
                  <YAxis
                    type="category"
                    dataKey="reason"
                    width={170}
                    tick={{ fontSize: 11, fill: '#1f1d1b' }}
                  />
                  <Tooltip />
                  <Bar dataKey="count" fill="#b42318" radius={[0, 4, 4, 0]} />
                </BarChart>
              </ResponsiveContainer>
            </div>
          </section>
        )}

        <section className="rounded-xl border border-border-warm bg-surface p-4 space-y-3">
          <div className="flex flex-wrap items-end gap-3">
            <div>
              <label htmlFor="adm-reason" className="block text-xs font-medium text-ink-muted">
                Reason
              </label>
              <select
                id="adm-reason"
                value={reason}
                onChange={(e) => {
                  setReason(e.target.value as DelayReason | '')
                  setPage(0)
                }}
                className="mt-1 rounded-md border border-border-warm bg-canvas px-2.5 py-1.5 text-sm text-ink"
              >
                {DELAY_REASONS.map((r) => (
                  <option key={r || 'ALL'} value={r}>
                    {r ? humanizeCode(r) : 'All reasons'}
                  </option>
                ))}
              </select>
            </div>

            <div>
              <label htmlFor="adm-status" className="block text-xs font-medium text-ink-muted">
                Status
              </label>
              <select
                id="adm-status"
                value={status}
                onChange={(e) => {
                  setStatus(e.target.value as OrderStatus | '')
                  setPage(0)
                }}
                className="mt-1 rounded-md border border-border-warm bg-canvas px-2.5 py-1.5 text-sm text-ink"
              >
                {ACTIVE_STATUSES.map((s) => (
                  <option key={s || 'ALL'} value={s}>
                    {s || 'All active statuses'}
                  </option>
                ))}
              </select>
            </div>

            <div>
              <label htmlFor="adm-delayed" className="block text-xs font-medium text-ink-muted">
                Delayed flag
              </label>
              <select
                id="adm-delayed"
                value={isDelayed}
                onChange={(e) => {
                  setIsDelayed(e.target.value as '' | 'true' | 'false')
                  setPage(0)
                }}
                className="mt-1 rounded-md border border-border-warm bg-canvas px-2.5 py-1.5 text-sm text-ink"
              >
                <option value="">All</option>
                <option value="true">Delayed only</option>
                <option value="false">Not delayed</option>
              </select>
            </div>

            <div>
              <label htmlFor="adm-size" className="block text-xs font-medium text-ink-muted">
                Page size
              </label>
              <select
                id="adm-size"
                value={size}
                onChange={(e) => {
                  setSize(Number(e.target.value))
                  setPage(0)
                }}
                className="mt-1 rounded-md border border-border-warm bg-canvas px-2.5 py-1.5 text-sm text-ink"
              >
                {[10, 20, 50, 100].map((n) => (
                  <option key={n} value={n}>
                    {n}
                  </option>
                ))}
              </select>
            </div>

            <p className="ml-auto text-xs text-ink-muted">
              Showing {data?.orders.length ?? 0} on this page ·{' '}
              <strong className="text-ink">{data?.total_matching ?? 0}</strong> matching filters
            </p>
          </div>

          {!data || data.orders.length === 0 ? (
            <p className="py-8 text-center text-sm text-ink-muted">
              {delaysQuery.isLoading ? 'Loading delay evidence…' : 'No active orders match these filters.'}
            </p>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full min-w-[680px] border-collapse text-left text-sm">
                <thead>
                  <tr className="border-b border-border-warm text-xs text-ink-muted">
                    <th className="py-2 pr-3 font-medium">Order</th>
                    <th className="py-2 pr-3 font-medium">Status</th>
                    <th className="py-2 pr-3 font-medium">Classification</th>
                    <th className="py-2 pr-3 font-medium">Elapsed / Threshold</th>
                    <th className="py-2 font-medium">Evidence summary</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-border-warm">
                  {data.orders.map((item) => (
                    <tr key={item.order_id} className="align-top">
                      <td className="py-2.5 pr-3 font-mono text-xs text-ink" title={item.order_id}>
                        #{shortId(item.order_id)}
                      </td>
                      <td className="py-2.5 pr-3">
                        <OrderStatusBadge status={item.status} />
                      </td>
                      <td className="py-2.5 pr-3">
                        <DelayReasonBadge reason={item.reason} isDelayed={item.is_delayed} />
                      </td>
                      <td className="py-2.5 pr-3 font-mono text-xs text-ink-muted">
                        {formatDurationSeconds(item.elapsed_seconds)} /{' '}
                        {formatDurationSeconds(item.threshold_seconds)}
                      </td>
                      <td className="py-2.5 text-xs text-ink break-words">{item.evidence_summary}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}

          {data && data.total_matching > data.size && (
            <div className="flex items-center justify-between border-t border-border-warm pt-3 text-xs text-ink-muted">
              <span>
                Page {data.page + 1} of {Math.ceil(data.total_matching / data.size)}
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
                  disabled={(page + 1) * data.size >= data.total_matching}
                  onClick={() => setPage((p) => p + 1)}
                  className="rounded border border-border-warm px-2.5 py-1 text-ink disabled:opacity-40"
                >
                  Next
                </button>
              </div>
            </div>
          )}
        </section>
      </div>
    </AppShell>
  )
}
