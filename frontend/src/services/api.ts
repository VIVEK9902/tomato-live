import type { AxiosInstance } from 'axios'
import { ApiClientError, isCanceledError } from '../lib/errors.ts'
import type {
  AcceptOfferResponse,
  AdminDelaysResponse,
  CreateOrderRequest,
  EvalActorsRequest,
  EvalActorsResponse,
  MeResponse,
  OrderPageResponse,
  OrderResponse,
  OrderStatus,
  RiderLocationRequest,
  RiderLocationResponse,
  RiderOffersResponse,
  SupportRequest,
  SupportResponse,
  UpdateOrderStatusRequest,
} from '../types/api.ts'
import { createActorClient } from './http.ts'

export interface HealthWaitProgress {
  attempt: number
  elapsedSeconds: number
  message: string
}

function isUpHealthPayload(data: unknown): boolean {
  return (
    typeof data === 'object' &&
    data !== null &&
    !Array.isArray(data) &&
    (data as { status?: unknown }).status === 'UP'
  )
}

function abortableDelay(ms: number, signal?: AbortSignal): Promise<void> {
  if (!signal) {
    return new Promise((resolve) => setTimeout(resolve, ms))
  }
  if (signal.aborted) {
    const err = new Error('Aborted')
    err.name = 'AbortError'
    return Promise.reject(err)
  }
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      signal.removeEventListener('abort', onAbort)
      resolve()
    }, ms)
    const onAbort = () => {
      clearTimeout(timer)
      const err = new Error('Aborted')
      err.name = 'AbortError'
      reject(err)
    }
    signal.addEventListener('abort', onAbort, { once: true })
  })
}

/**
 * Cancellable, bounded GET /actuator/health readiness check used only on an explicit
 * Start delivery demo click so sleeping free hosts can wake before POST /api/eval/actors.
 * Never retries writes and never runs in the background.
 */
export async function waitForBackendHealth(options?: {
  signal?: AbortSignal
  baseUrl?: string
  maxWaitMs?: number
  retryDelayMs?: number
  requestTimeoutMs?: number
  onProgress?: (progress: HealthWaitProgress) => void
  healthCheckFn?: (signal?: AbortSignal) => Promise<unknown>
}): Promise<void> {
  const maxWaitMs = options?.maxWaitMs ?? 65_000
  const retryDelayMs = options?.retryDelayMs ?? 3_000
  const requestTimeoutMs = options?.requestTimeoutMs ?? 8_000
  const startedAt = Date.now()
  const deadline = startedAt + maxWaitMs
  const client = options?.healthCheckFn
    ? null
    : createActorClient({ baseUrl: options?.baseUrl, timeoutMs: requestTimeoutMs })

  let attempt = 0
  while (true) {
    attempt += 1
    const elapsedSeconds = Math.floor((Date.now() - startedAt) / 1000)
    options?.onProgress?.({
      attempt,
      elapsedSeconds,
      message:
        attempt === 1
          ? 'Checking backend readiness…'
          : `Waiting for backend to wake… (attempt ${attempt}, ${elapsedSeconds}s elapsed)`,
    })

    try {
      const payload = options?.healthCheckFn
        ? await options.healthCheckFn(options.signal)
        : (await client!.get<unknown>('/actuator/health', { signal: options?.signal })).data

      if (isUpHealthPayload(payload)) {
        return
      }
      throw new ApiClientError({
        status: 503,
        code: 'BACKEND_NOT_READY',
        message: 'Backend /actuator/health did not return {"status":"UP"}.',
      })
    } catch (err) {
      if (options?.signal?.aborted || isCanceledError(err)) {
        throw err
      }
      if (
        err instanceof ApiClientError &&
        (err.code === 'CONFIG_ERROR' || (err.status >= 400 && err.status < 500 && err.status !== 408 && err.status !== 429))
      ) {
        throw err
      }
      const remainingMs = deadline - Date.now()
      if (remainingMs <= 0) {
        throw new ApiClientError({
          status: err instanceof ApiClientError ? err.status : 0,
          code: 'BACKEND_UNAVAILABLE',
          message:
            'Backend did not become ready with {"status":"UP"} within the wake window. Free hosts may still be starting or experiencing an outage — wait a moment and try again.',
          requestId: err instanceof ApiClientError ? err.requestId : null,
          isNetworkError: true,
        })
      }
      await abortableDelay(Math.min(retryDelayMs, remainingMs), options?.signal)
    }
  }
}

export async function provisionEvalActors(
  request: EvalActorsRequest,
  options?: { signal?: AbortSignal; baseUrl?: string },
): Promise<EvalActorsResponse> {
  const client = createActorClient({ baseUrl: options?.baseUrl })
  const res = await client.post<EvalActorsResponse>('/api/eval/actors', request, {
    signal: options?.signal,
  })
  return res.data
}

export async function verifyActorToken(
  token: string,
  options?: { signal?: AbortSignal; baseUrl?: string },
): Promise<MeResponse> {
  const client = createActorClient({ baseUrl: options?.baseUrl, token })
  const res = await client.get<MeResponse>('/api/auth/me', {
    signal: options?.signal,
  })
  return res.data
}

export function createActorApi(client: AxiosInstance) {
  return {
    async me(signal?: AbortSignal): Promise<MeResponse> {
      const res = await client.get<MeResponse>('/api/auth/me', { signal })
      return res.data
    },

    async createOrder(
      payload: CreateOrderRequest,
      idempotencyKey: string,
      signal?: AbortSignal,
    ): Promise<OrderResponse> {
      const res = await client.post<OrderResponse>('/api/orders', payload, {
        signal,
        headers: {
          'Idempotency-Key': idempotencyKey,
        },
      })
      return res.data
    },

    async listOrders(
      params: { page?: number; size?: number; status?: OrderStatus | '' },
      signal?: AbortSignal,
    ): Promise<OrderPageResponse> {
      const query: Record<string, string | number> = {
        page: params.page ?? 0,
        size: params.size ?? 20,
      }
      if (params.status) {
        query.status = params.status
      }
      const res = await client.get<OrderPageResponse>('/api/orders', {
        params: query,
        signal,
      })
      return res.data
    },

    async getOrder(orderId: string, signal?: AbortSignal): Promise<OrderResponse> {
      const res = await client.get<OrderResponse>(`/api/orders/${encodeURIComponent(orderId)}`, {
        signal,
      })
      return res.data
    },

    async updateOrderStatus(
      orderId: string,
      payload: UpdateOrderStatusRequest,
      signal?: AbortSignal,
    ): Promise<OrderResponse> {
      const res = await client.post<OrderResponse>(
        `/api/orders/${encodeURIComponent(orderId)}/status`,
        payload,
        { signal },
      )
      return res.data
    },

    async updateRiderLocation(
      riderId: string,
      payload: RiderLocationRequest,
      signal?: AbortSignal,
    ): Promise<RiderLocationResponse> {
      const res = await client.post<RiderLocationResponse>(
        `/api/riders/${encodeURIComponent(riderId)}/location`,
        payload,
        { signal },
      )
      return res.data
    },

    async getRiderOffers(riderId: string, signal?: AbortSignal): Promise<RiderOffersResponse> {
      const res = await client.get<RiderOffersResponse>(
        `/api/riders/${encodeURIComponent(riderId)}/offers`,
        { signal },
      )
      return res.data
    },

    async acceptRiderOffer(
      riderId: string,
      offerId: string,
      signal?: AbortSignal,
    ): Promise<AcceptOfferResponse> {
      const res = await client.post<AcceptOfferResponse>(
        `/api/riders/${encodeURIComponent(riderId)}/offers/${encodeURIComponent(offerId)}/accept`,
        undefined,
        { signal },
      )
      return res.data
    },

    async askSupport(payload: SupportRequest, signal?: AbortSignal): Promise<SupportResponse> {
      const res = await client.post<SupportResponse>('/api/support/ask', payload, {
        signal,
        timeout: 20_000,
      })
      return res.data
    },

    async getAdminDelays(
      params: {
        reason?: string
        status?: string
        is_delayed?: boolean | ''
        page?: number
        size?: number
      },
      signal?: AbortSignal,
    ): Promise<AdminDelaysResponse> {
      const query: Record<string, string | number | boolean> = {
        page: params.page ?? 0,
        size: params.size ?? 20,
      }
      if (params.reason) query.reason = params.reason
      if (params.status) query.status = params.status
      if (typeof params.is_delayed === 'boolean') query.is_delayed = params.is_delayed
      const res = await client.get<AdminDelaysResponse>('/api/admin/delays', {
        params: query,
        signal,
      })
      return res.data
    },
  }
}

export type ActorApi = ReturnType<typeof createActorApi>

/**
 * Fetches all assigned READY and PICKED_UP orders across pages (max size 100),
 * deduplicating by order ID so capacity accounting never double counts.
 */
export async function fetchAllRiderActiveAssignments(
  api: ActorApi,
  riderId: string,
  signal?: AbortSignal,
): Promise<OrderResponse[]> {
  const byId = new Map<string, OrderResponse>()
  const statuses: OrderStatus[] = ['READY', 'PICKED_UP']

  for (const status of statuses) {
    let page = 0
    let totalPages = 1
    while (page < totalPages && page < 20) {
      const data = await api.listOrders({ page, size: 100, status }, signal)
      for (const order of data.orders) {
        if (order.assigned_rider_id === riderId) {
          byId.set(order.id, order)
        }
      }
      totalPages = data.total_pages
      page += 1
      if (data.orders.length === 0) break
    }
  }

  return Array.from(byId.values())
}
