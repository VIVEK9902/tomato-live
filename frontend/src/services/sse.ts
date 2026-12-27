import { API_BASE_URL, API_CONFIG_ERROR, assertSameBackendOrigin } from '../lib/config.ts'
import { ApiClientError, toApiClientErrorFromResponse } from '../lib/errors.ts'
import { SseStreamParser, type ParsedSseEvent } from '../lib/sseParser.ts'

export interface StreamOrderTrackingOptions {
  orderId: string
  token: string
  signal: AbortSignal
  baseUrl?: string
  fetchImpl?: typeof fetch
  onEvent: (event: ParsedSseEvent) => void
  onOpen?: () => void
  onHeartbeat?: () => void
}

export function isNonRetryableSseError(err: unknown): boolean {
  return (
    err instanceof ApiClientError &&
    (err.status === 401 || err.status === 403 || err.status === 404 || err.code === 'CONFIG_ERROR')
  )
}

/**
 * Opens an authenticated GET /api/orders/{id}/track SSE stream via fetch + Authorization header.
 * Never places bearer tokens in query parameters. Verifies text/event-stream content type
 * before parsing and converts non-2xx / JSON errors into structured ApiClientError instances.
 */
export async function streamOrderTracking(options: StreamOrderTrackingOptions): Promise<void> {
  const baseUrl = (options.baseUrl ?? API_BASE_URL).replace(/\/+$/, '')
  if (!baseUrl) {
    throw new ApiClientError({
      status: 0,
      code: 'CONFIG_ERROR',
      message: API_CONFIG_ERROR ?? 'Backend API origin is not configured.',
    })
  }
  const url = assertSameBackendOrigin(
    `/api/orders/${encodeURIComponent(options.orderId)}/track`,
    baseUrl,
  )
  const fetchFn = options.fetchImpl ?? globalThis.fetch

  let response: Response
  try {
    response = await fetchFn(url, {
      method: 'GET',
      headers: {
        Authorization: `Bearer ${options.token}`,
        Accept: 'text/event-stream',
      },
      signal: options.signal,
    })
  } catch (err) {
    if (options.signal.aborted) {
      throw err
    }
    throw new ApiClientError({
      status: 0,
      code: 'NETWORK_ERROR',
      message: 'Live tracking stream could not connect to the backend.',
      isNetworkError: true,
    })
  }

  if (!response.ok) {
    let body: unknown = null
    const text = await response.text().catch(() => '')
    if (text) {
      try {
        body = JSON.parse(text)
      } catch {
        body = null
      }
    }
    throw toApiClientErrorFromResponse(response.status, body, response.headers)
  }

  const contentType = response.headers.get('content-type') ?? ''
  if (!contentType.toLowerCase().includes('text/event-stream')) {
    throw new ApiClientError({
      status: response.status,
      code: 'UNEXPECTED_CONTENT_TYPE',
      message: `Expected text/event-stream but received "${contentType || 'unknown'}".`,
    })
  }

  if (!response.body) {
    throw new ApiClientError({
      status: response.status,
      code: 'EMPTY_STREAM',
      message: 'Streaming response body is unavailable in this browser.',
    })
  }

  options.onOpen?.()

  const parser = new SseStreamParser({
    onEvent: options.onEvent,
    onComment: () => {
      options.onHeartbeat?.()
    },
  })
  const decoder = new TextDecoder('utf-8')
  const reader = response.body.getReader()

  try {
    while (!options.signal.aborted) {
      const { value, done } = await reader.read()
      if (done) break
      if (value && value.byteLength > 0) {
        parser.push(decoder.decode(value, { stream: true }))
      }
    }
    const tail = decoder.decode()
    if (tail) {
      parser.push(tail)
    }
    // Incomplete frames at EOF are intentionally discarded without dispatching.
    parser.reset()
  } finally {
    try {
      await reader.cancel()
    } catch {
      // Stream already closed or aborted.
    }
  }
}
