import {
  AlertTriangle,
  Bike,
  CheckCircle2,
  ChefHat,
  Clock,
  CreditCard,
  HelpCircle,
  PackageCheck,
  Wifi,
  WifiOff,
  XCircle,
} from 'lucide-react'
import type { DelayReason, OrderStatus, PaymentStatus } from '../types/api.ts'
import { humanizeCode } from '../lib/format.ts'

export function OrderStatusBadge({ status }: { status: OrderStatus }) {
  const styles: Record<OrderStatus, { cls: string; label: string; Icon: typeof Clock }> = {
    PLACED: { cls: 'bg-amber-50 text-amber-900 border-amber-200', label: 'Placed', Icon: Clock },
    ACCEPTED: { cls: 'bg-blue-50 text-blue-900 border-blue-200', label: 'Accepted', Icon: ChefHat },
    READY: { cls: 'bg-indigo-50 text-indigo-900 border-indigo-200', label: 'Ready', Icon: PackageCheck },
    PICKED_UP: { cls: 'bg-orange-50 text-orange-900 border-orange-200', label: 'Picked up', Icon: Bike },
    DELIVERED: { cls: 'bg-emerald-50 text-emerald-900 border-emerald-200', label: 'Delivered', Icon: CheckCircle2 },
    CANCELLED: { cls: 'bg-stone-100 text-stone-700 border-stone-300', label: 'Cancelled', Icon: XCircle },
  }
  const { cls, label, Icon } = styles[status]
  return (
    <span className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium ${cls}`}>
      <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
      {label}
    </span>
  )
}

export function PaymentStatusBadge({ status }: { status: PaymentStatus }) {
  const isPaid = status === 'PAID'
  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium ${
        isPaid
          ? 'bg-emerald-50 text-emerald-900 border-emerald-200'
          : 'bg-amber-50 text-amber-900 border-amber-200'
      }`}
    >
      <CreditCard className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
      {isPaid ? 'Paid' : 'Payment pending'}
    </span>
  )
}

export function RiderPresenceBadge({
  online,
  stale,
}: {
  online: boolean | null | undefined
  stale?: boolean
}) {
  if (online === true && !stale) {
    return (
      <span className="inline-flex items-center gap-1.5 rounded-full border border-emerald-200 bg-emerald-50 px-2.5 py-0.5 text-xs font-medium text-emerald-900">
        <Wifi className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
        Online
      </span>
    )
  }
  if (online === false || stale) {
    return (
      <span className="inline-flex items-center gap-1.5 rounded-full border border-amber-200 bg-amber-50 px-2.5 py-0.5 text-xs font-medium text-amber-900">
        <WifiOff className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
        {stale ? 'Stale / Offline' : 'Offline'}
      </span>
    )
  }
  return (
    <span className="inline-flex items-center gap-1.5 rounded-full border border-stone-200 bg-stone-100 px-2.5 py-0.5 text-xs font-medium text-stone-700">
      <HelpCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
      Presence unknown
    </span>
  )
}

export function DelayReasonBadge({ reason, isDelayed }: { reason: DelayReason; isDelayed: boolean }) {
  const cls = isDelayed
    ? 'border-red-200 bg-red-50 text-red-900'
    : reason === 'UNKNOWN'
      ? 'border-stone-200 bg-stone-100 text-stone-700'
      : 'border-emerald-200 bg-emerald-50 text-emerald-900'
  const Icon = isDelayed ? AlertTriangle : reason === 'UNKNOWN' ? HelpCircle : CheckCircle2
  return (
    <span className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium ${cls}`}>
      <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
      {humanizeCode(reason)}
    </span>
  )
}
