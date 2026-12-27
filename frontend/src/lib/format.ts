import type { OrderStatus } from '../types/api.ts'

export function shortId(id: string | null | undefined, length = 8): string {
  if (!id) return '—'
  return id.length > length ? id.slice(0, length) : id
}

export function formatMoney(amount: number | string | null | undefined): string {
  if (amount === null || amount === undefined || amount === '') return '—'
  const num = typeof amount === 'number' ? amount : Number(amount)
  if (!Number.isFinite(num)) return String(amount)
  return num.toFixed(2)
}

export function formatTimestamp(iso: string | null | undefined): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  return d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })
}

export function formatFullTimestamp(iso: string | null | undefined): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  return d.toLocaleString()
}

export function formatCoords(coords: { lat: number; lng: number } | null | undefined): string {
  if (!coords || !Number.isFinite(coords.lat) || !Number.isFinite(coords.lng)) return 'Unavailable'
  return `${coords.lat.toFixed(5)}, ${coords.lng.toFixed(5)}`
}

export function formatEta(
  etaSeconds: number | null | undefined,
  etaAvailable: boolean | null | undefined,
  unavailableReason?: string | null,
): string {
  if (!etaAvailable || etaSeconds === null || etaSeconds === undefined || !Number.isFinite(etaSeconds)) {
    if (unavailableReason) {
      return `Unavailable (${humanizeCode(unavailableReason)})`
    }
    return 'Unavailable'
  }
  if (etaSeconds <= 0) return 'Arrived'
  if (etaSeconds < 60) return `${Math.round(etaSeconds)} sec`
  const mins = Math.ceil(etaSeconds / 60)
  return `${mins} min (${Math.round(etaSeconds)}s)`
}

export function formatDurationSeconds(seconds: number | null | undefined): string {
  if (seconds === null || seconds === undefined || !Number.isFinite(seconds)) return '—'
  if (seconds < 60) return `${Math.round(seconds)}s`
  const mins = Math.floor(seconds / 60)
  const rem = Math.round(seconds % 60)
  return rem === 0 ? `${mins}m` : `${mins}m ${rem}s`
}

export function humanizeCode(code: string | null | undefined): string {
  if (!code) return 'Unknown'
  return code
    .toLowerCase()
    .split('_')
    .map((part) => (part.length > 0 ? part[0].toUpperCase() + part.slice(1) : part))
    .join(' ')
}

export function isTerminalStatus(status: OrderStatus): boolean {
  return status === 'DELIVERED' || status === 'CANCELLED'
}

export function formatAgeSince(iso: string | null | undefined, nowMs: number = Date.now()): string {
  if (!iso) return 'Never'
  const ms = Date.parse(iso)
  if (Number.isNaN(ms)) return iso
  const ageSec = Math.max(0, Math.floor((nowMs - ms) / 1000))
  if (ageSec < 5) return 'Just now'
  if (ageSec < 60) return `${ageSec}s ago`
  return `${Math.floor(ageSec / 60)}m ${ageSec % 60}s ago`
}
