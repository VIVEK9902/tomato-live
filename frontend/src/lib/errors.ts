import type { ApiErrorEnvelope } from '../types/api.ts'

export class ApiClientError extends Error {
  readonly status: number
  readonly code: string
  readonly requestId: string | null
  readonly retryAfterSeconds: number | null
  readonly isNetworkError: boolean

  constructor(params: {
    status: number
    code: string
    message: string
    requestId?: string | null
    retryAfterSeconds?: number | null
    isNetworkError?: boolean
  }) {
    super(params.message)
    this.name = 'ApiClientError'
    this.status = params.status
    this.code = params.code
    this.requestId = params.requestId ?? null
    this.retryAfterSeconds = params.retryAfterSeconds ?? null
    this.isNetworkError = params.isNetworkError ?? false
  }
}

export function parseRetryAfter(value: string | null | undefined): number | null {
  if (!value) return null
  const trimmed = value.trim()
  if (/^\d+$/.test(trimmed)) {
    const secs = Number.parseInt(trimmed, 10)
    return Number.isFinite(secs) && secs >= 0 ? secs : null
  }
  const dateMs = Date.parse(trimmed)
  if (Number.isFinite(dateMs)) {
    return Math.max(0, Math.ceil((dateMs - Date.now()) / 1000))
  }
  return null
}

function isErrorEnvelope(data: unknown): data is ApiErrorEnvelope {
  if (!data || typeof data !== 'object') return false
  const err = (data as { error?: unknown }).error
  if (!err || typeof err !== 'object') return false
  const detail = err as Record<string, unknown>
  return typeof detail.code === 'string' && typeof detail.message === 'string'
}

export function toApiClientErrorFromResponse(
  status: number,
  body: unknown,
  headers?: Pick<Headers, 'get'> | Record<string, unknown>,
): ApiClientError {
  const getHeader = (name: string): string | null => {
    if (!headers) return null
    if (typeof (headers as Pick<Headers, 'get'>).get === 'function') {
      const h = headers as Pick<Headers, 'get'>
      return h.get(name) ?? h.get(name.toLowerCase()) ?? null
    }
    const lower = name.toLowerCase()
    for (const [k, v] of Object.entries(headers as Record<string, unknown>)) {
      if (k.toLowerCase() === lower && typeof v === 'string') return v
    }
    return null
  }

  const headerRequestId = getHeader('x-request-id')
  const retryAfterSeconds = parseRetryAfter(getHeader('retry-after'))

  if (isErrorEnvelope(body)) {
    return new ApiClientError({
      status,
      code: body.error.code,
      message: body.error.message,
      requestId: body.error.request_id || headerRequestId,
      retryAfterSeconds,
    })
  }

  return new ApiClientError({
    status,
    code: `HTTP_${status}`,
    message:
      status === 401
        ? 'Your session token is invalid or expired.'
        : status === 403
          ? 'You do not have permission for this action.'
          : status === 404
            ? 'Requested resource was not found.'
            : status === 429
              ? 'Too many requests. Please wait before retrying.'
              : `Request failed with HTTP ${status}.`,
    requestId: headerRequestId,
    retryAfterSeconds,
  })
}

export function isCanceledError(err: unknown): boolean {
  if (!err || typeof err !== 'object') return false
  const e = err as { name?: string; code?: string }
  return e.name === 'CanceledError' || e.name === 'AbortError' || e.code === 'ERR_CANCELED'
}

export function isAmbiguousWriteError(err: unknown): boolean {
  if (isCanceledError(err)) return false
  if (err instanceof ApiClientError) {
    return err.isNetworkError || err.status === 0 || err.status >= 500
  }
  return true
}

export function formatErrorSummary(err: unknown): string {
  if (err instanceof ApiClientError) {
    const parts = [err.message]
    if (err.retryAfterSeconds !== null) {
      parts.push(`Retry after ${err.retryAfterSeconds}s.`)
    }
    return parts.join(' ')
  }
  if (err instanceof Error) return err.message
  return 'Unexpected request failure.'
}
