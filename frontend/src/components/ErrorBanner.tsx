import { AlertCircle, X } from 'lucide-react'
import { ApiClientError, formatErrorSummary } from '../lib/errors.ts'

export function ErrorBanner({
  error,
  title,
  onDismiss,
  tone = 'error',
}: {
  error: unknown
  title?: string
  onDismiss?: () => void
  tone?: 'error' | 'warning'
}) {
  if (!error) return null
  const apiErr = error instanceof ApiClientError ? error : null
  const message = formatErrorSummary(error)

  const toneCls =
    tone === 'warning'
      ? 'border-amber-300 bg-amber-50 text-amber-950'
      : 'border-red-200 bg-tomato-soft text-red-950'

  return (
    <div role="alert" className={`flex items-start gap-2.5 rounded-lg border px-3.5 py-2.5 text-sm ${toneCls}`}>
      <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
      <div className="min-w-0 flex-1 space-y-0.5">
        {title && <p className="font-semibold">{title}</p>}
        <p className="break-words">{message}</p>
        {apiErr && (apiErr.code || apiErr.requestId) && (
          <p className="font-mono text-xs opacity-80 break-all">
            {apiErr.status > 0 ? `HTTP ${apiErr.status}` : 'Network'} · {apiErr.code}
            {apiErr.requestId ? ` · request_id: ${apiErr.requestId}` : ''}
          </p>
        )}
      </div>
      {onDismiss && (
        <button
          type="button"
          onClick={onDismiss}
          aria-label="Dismiss notice"
          className="rounded p-1 hover:bg-black/5"
        >
          <X className="h-4 w-4" aria-hidden="true" />
        </button>
      )}
    </div>
  )
}
