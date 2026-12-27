import type { AxiosInstance } from 'axios'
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
