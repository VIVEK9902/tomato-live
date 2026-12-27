import { CheckCircle2, Circle, XCircle } from 'lucide-react'
import { formatTimestamp } from '../lib/format.ts'
import type { OrderResponse } from '../types/api.ts'

interface TimelineStep {
  key: string
  label: string
  detail: string
  timestamp: string | null
  state: 'done' | 'current' | 'pending' | 'cancelled'
}

export function OrderTimeline({ order }: { order: OrderResponse }) {
  const isCancelled = order.status === 'CANCELLED'

  const steps: TimelineStep[] = [
    {
      key: 'placed',
      label: 'Order placed',
      detail: 'Created idempotently in PostgreSQL',
      timestamp: order.created_at,
      state: 'done',
    },
    {
      key: 'paid',
      label: 'Payment confirmed',
      detail: order.paid_at ? 'Signed webhook verified (status stays PLACED until accepted)' : 'Waiting for signed mock payment webhook',
      timestamp: order.paid_at,
      state: order.paid_at ? 'done' : isCancelled ? 'pending' : 'current',
    },
    {
      key: 'accepted',
      label: 'Restaurant accepted',
      detail: order.accepted_at ? 'Restaurant preparing order' : 'Separate restaurant action gated on payment',
      timestamp: order.accepted_at,
      state: order.accepted_at
        ? 'done'
        : isCancelled
          ? 'pending'
          : order.paid_at && order.status === 'PLACED'
            ? 'current'
            : 'pending',
    },
    {
      key: 'ready',
      label: 'Ready for dispatch',
      detail: order.assigned_rider_id
        ? `Rider assigned (${order.assigned_rider_id.slice(0, 8)})`
        : order.ready_at
          ? 'Async dispatch queue searching for an online rider'
          : 'Enqueues durable dispatch job',
      timestamp: order.ready_at,
      state: order.ready_at
        ? order.status === 'READY'
          ? 'current'
          : 'done'
        : isCancelled
          ? 'pending'
          : order.status === 'ACCEPTED'
            ? 'current'
            : 'pending',
    },
    {
      key: 'picked_up',
      label: 'Picked up',
      detail: order.picked_up_at ? 'Rider heading to destination' : 'Marked by assigned rider',
      timestamp: order.picked_up_at,
      state: order.picked_up_at ? (order.status === 'PICKED_UP' ? 'current' : 'done') : 'pending',
    },
    {
      key: 'delivered',
      label: 'Delivered',
      detail: order.delivered_at ? 'Order completed and capacity released' : 'Final rider confirmation',
      timestamp: order.delivered_at,
      state: order.delivered_at ? 'done' : 'pending',
    },
  ]

  if (isCancelled) {
    steps.push({
      key: 'cancelled',
      label: 'Cancelled',
      detail: order.cancellation_reason || 'Order cancelled',
      timestamp: order.cancelled_at,
      state: 'cancelled',
    })
  }

  return (
    <ol className="space-y-3" aria-label="Order timeline">
      {steps.map((step, idx) => {
        const isLast = idx === steps.length - 1
        return (
          <li key={step.key} className="relative flex gap-3">
            {!isLast && (
              <span
                aria-hidden="true"
                className="absolute left-[9px] top-5 h-[calc(100%-4px)] w-px bg-border-warm"
              />
            )}
            <span className="mt-0.5 shrink-0 bg-surface">
              {step.state === 'done' && (
                <CheckCircle2 className="h-5 w-5 text-emerald-700" aria-hidden="true" />
              )}
              {step.state === 'current' && (
                <span className="flex h-5 w-5 items-center justify-center rounded-full border-2 border-tomato bg-tomato-soft">
                  <span className="h-2 w-2 rounded-full bg-tomato" />
                </span>
              )}
              {step.state === 'pending' && (
                <Circle className="h-5 w-5 text-stone-300" aria-hidden="true" />
              )}
              {step.state === 'cancelled' && (
                <XCircle className="h-5 w-5 text-stone-600" aria-hidden="true" />
              )}
            </span>
            <div className="min-w-0 flex-1 pb-1">
              <div className="flex flex-wrap items-baseline justify-between gap-x-2">
                <p
                  className={`text-sm font-medium ${
                    step.state === 'pending' ? 'text-ink-muted' : 'text-ink'
                  }`}
                >
                  {step.label}
                </p>
                <span className="font-mono text-xs text-ink-muted">
                  {formatTimestamp(step.timestamp)}
                </span>
              </div>
              <p className="text-xs text-ink-muted">{step.detail}</p>
            </div>
          </li>
        )
      })}
    </ol>
  )
}
