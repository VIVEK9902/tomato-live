import assert from 'node:assert/strict'
import test from 'node:test'
import axios from 'axios'
import { ActionGuard } from '../src/lib/actionGuard.ts'
import { assertSameBackendOrigin, resolveApiConfig } from '../src/lib/config.ts'
import { ApiClientError, toApiClientErrorFromResponse } from '../src/lib/errors.ts'
import { formatEta } from '../src/lib/format.ts'
import { mergeOrderIfNewer, resolveOrderDraft } from '../src/lib/idempotency.ts'
import { buildPaymentCommand } from '../src/lib/paymentCommand.ts'
import { computeNextSimulatedPosition } from '../src/lib/riderRoute.ts'
import { SseStreamParser, type ParsedSseEvent } from '../src/lib/sseParser.ts'
import { applyTrackingEvent, createInitialTrackingState } from '../src/lib/trackingState.ts'
import { fetchAllRiderActiveAssignments, waitForBackendHealth, type ActorApi } from '../src/services/api.ts'
import { createActorClient } from '../src/services/http.ts'
import { isNonRetryableSseError, streamOrderTracking } from '../src/services/sse.ts'
import {
  selectAdminActor,
  selectDemoRoleActor,
  useSessionStore,
} from '../src/stores/sessionStore.ts'
import type { OrderResponse, TrackingSnapshot } from '../src/types/api.ts'

const ORDER_ID = '11111111-1111-4111-8111-111111111111'
const REST_ID = '22222222-2222-4222-8222-222222222222'
const CUST_ID = '33333333-3333-4333-8333-333333333333'
const RIDER_ID = '44444444-4444-4444-8444-444444444444'
const ADMIN_ID = '55555555-5555-4555-8555-555555555555'

function makeOrder(overrides: Partial<OrderResponse> = {}): OrderResponse {
  return {
    id: ORDER_ID,
    status: 'PLACED',
    total: 250.0,
    payment_status: 'PENDING',
    customer_id: CUST_ID,
    restaurant_id: REST_ID,
    assigned_rider_id: null,
    pickup_location: { lat: 16.5062, lng: 80.648 },
    delivery_location: { lat: 16.5162, lng: 80.658 },
    created_at: '2026-12-27T10:00:00Z',
    updated_at: '2026-12-27T10:00:00Z',
    paid_at: null,
    accepted_at: null,
    ready_at: null,
    picked_up_at: null,
    delivered_at: null,
    cancelled_at: null,
    cancellation_reason: null,
    version: 1,
    ...overrides,
  }
}

function makeSnapshot(overrides: Partial<TrackingSnapshot> = {}): TrackingSnapshot {
  return {
    order_id: ORDER_ID,
    status: 'READY',
    order_version: 3,
    rider_id: RIDER_ID,
    rider_location: { lat: 16.5062, lng: 80.648, updated_at: '2026-12-27T10:05:00Z' },
    rider_online: true,
    location_stale: false,
    eta_seconds: 320,
    estimated_delivery_at: '2026-12-27T10:10:20Z',
    eta_available: true,
    eta_unavailable_reason: null,
    event_time: '2026-12-27T10:05:00Z',
    ...overrides,
  }
}

test('actor isolation: store expires only the 401 actor, keeps admin separate, and clears all on logout', () => {
  const store = useSessionStore.getState()
  store.clearAllSessions()

  store.setStandaloneActor({
    id: ADMIN_ID,
    role: 'ADMIN',
    display_name: 'Operator',
    token: 'tok-admin',
    source: 'token',
  })
  store.setDemoRoster({
    customer: { id: CUST_ID, role: 'CUSTOMER', display_name: 'C', token: 'tok-c', source: 'demo' },
    restaurant: { id: REST_ID, role: 'RESTAURANT', display_name: 'R', token: 'tok-r', source: 'demo' },
    rider: { id: RIDER_ID, role: 'RIDER', display_name: 'B', capacity: 2, token: 'tok-b', source: 'demo' },
  })

  // Admin stays strictly separate from demo roster.
  assert.equal(selectAdminActor(useSessionStore.getState())?.id, ADMIN_ID)
  assert.equal(selectDemoRoleActor(useSessionStore.getState(), 'customer')?.id, CUST_ID)

  // Enable movement then expire only rider token -> stops movement & removes rider only.
  useSessionStore.getState().setMovementEnabled(true)
  useSessionStore.getState().expireActorById(RIDER_ID)
  const afterRiderExpiry = useSessionStore.getState()
  assert.equal(afterRiderExpiry.demoRoster?.rider, null)
  assert.equal(afterRiderExpiry.demoRoster?.customer?.id, CUST_ID)
  assert.equal(afterRiderExpiry.demoRoster?.restaurant?.id, REST_ID)
  assert.equal(afterRiderExpiry.movement.enabled, false)

  useSessionStore.getState().clearAllSessions()
  const cleared = useSessionStore.getState()
  assert.equal(cleared.demoRoster, null)
  assert.equal(cleared.standaloneActor, null)
  assert.equal(cleared.activeActorKey, null)
})

test('actor-bound HTTP client never mutates global axios defaults or leaks tokens cross-origin', () => {
  assert.equal(axios.defaults.headers.common.Authorization, undefined)
  createActorClient({ baseUrl: 'http://localhost:9090', token: 'tok-isolated' })
  assert.equal(axios.defaults.headers.common.Authorization, undefined)
  assert.throws(
    () => assertSameBackendOrigin('https://evil.example/api/orders', 'http://localhost:9090'),
    /unexpected origin/i,
  )
})

test('duplicate click guard blocks concurrent executions and resets after error', async () => {
  const guard = new ActionGuard()
  let calls = 0
  let release!: () => void
  const barrier = new Promise<void>((resolve) => {
    release = resolve
  })

  const first = guard.run('submit', async () => {
    calls += 1
    await barrier
    return 'ok'
  })
  const second = await guard.run('submit', async () => {
    calls += 1
    return 'dup'
  })
  assert.equal(second.executed, false)
  release()
  const firstRes = await first
  assert.deepEqual(firstRes, { executed: true, value: 'ok' })
  assert.equal(calls, 1)

  await assert.rejects(
    guard.run('fail-key', async () => {
      throw new Error('boom')
    }),
    /boom/,
  )
  assert.equal(guard.isPending('fail-key'), false)
})

test('idempotent retries preserve key for unchanged payload and prevent replay regressions', () => {
  let seq = 0
  const keyFactory = () => `key-${++seq}`
  const base = {
    restaurant_id: REST_ID,
    total: 250,
    delivery_location: { lat: 16.5162, lng: 80.658 },
  }
  const d1 = resolveOrderDraft(null, base, keyFactory)
  const d2 = resolveOrderDraft(d1, { ...base, total: 250.0 }, keyFactory)
  assert.equal(d2.idempotencyKey, d1.idempotencyKey)

  const d3 = resolveOrderDraft(d2, { ...base, total: 300 }, keyFactory)
  assert.notEqual(d3.idempotencyKey, d1.idempotencyKey)

  const newer = makeOrder({ version: 4, status: 'READY', eta_available: true, eta_seconds: 180 })
  const replay = makeOrder({ version: 1, status: 'PLACED' })
  assert.equal(mergeOrderIfNewer(newer, replay).version, 4)
  assert.equal(mergeOrderIfNewer(newer, replay).status, 'READY')
  assert.equal(
    mergeOrderIfNewer(newer, makeOrder({ version: 4, status: 'READY' })).eta_seconds,
    180,
  )
})

test('SSE parser handles split CRLF, multi-line data, comments, multiple events, and incomplete frames', () => {
  const events: ParsedSseEvent[] = []
  let comments = 0
  const parser = new SseStreamParser({
    onEvent: (ev) => events.push(ev),
    onComment: () => {
      comments += 1
    },
  })

  parser.push(': heartbeat\r')
  parser.push('\nevent: snapshot\r\n')
  parser.push('data: {"a":1,\r\n')
  parser.push('data: "b":2}\r\n\r')
  parser.push('\nevent: location\ndata: {"x":3}\n\nevent: partial\ndata: {"truncated":')

  assert.equal(comments, 1)
  assert.equal(events.length, 2)
  assert.equal(events[0].event, 'snapshot')
  assert.equal(events[0].data, '{"a":1,\n"b":2}')
  assert.equal(events[1].event, 'location')
  assert.equal(events[1].data, '{"x":3}')

  parser.reset()
  assert.equal(events.length, 2)
})

test('SSE stream client rejects JSON errors as non-retryable and verifies text/event-stream content type', async () => {
  const ac = new AbortController()
  const errFetch: typeof fetch = async () =>
    new Response(
      JSON.stringify({
        error: { code: 'ORDER_NOT_FOUND', message: 'Order not found', request_id: 'req-404' },
      }),
      { status: 404, headers: { 'Content-Type': 'application/json' } },
    )

  await assert.rejects(
    streamOrderTracking({
      orderId: ORDER_ID,
      token: 'tok-c',
      signal: ac.signal,
      baseUrl: 'http://localhost:9090',
      fetchImpl: errFetch,
      onEvent: () => {},
    }),
    (err: unknown) => {
      assert.ok(err instanceof ApiClientError)
      assert.equal(err.status, 404)
      assert.equal(err.code, 'ORDER_NOT_FOUND')
      assert.equal(err.requestId, 'req-404')
      assert.equal(isNonRetryableSseError(err), true)
      return true
    },
  )

  const wrongCtFetch: typeof fetch = async () =>
    new Response('<html>oops</html>', { status: 200, headers: { 'Content-Type': 'text/html' } })
  await assert.rejects(
    streamOrderTracking({
      orderId: ORDER_ID,
      token: 'tok-c',
      signal: ac.signal,
      baseUrl: 'http://localhost:9090',
      fetchImpl: wrongCtFetch,
      onEvent: () => {},
    }),
    (err: unknown) => err instanceof ApiClientError && err.code === 'UNEXPECTED_CONTENT_TYPE',
  )
})

test('tracking reducer allows equal-version movement, rejects stale offline pings, and cleans up terminal state', () => {
  let state = createInitialTrackingState(ORDER_ID)
  state = applyTrackingEvent(state, 'snapshot', makeSnapshot({ order_id: 'wrong-id' }))
  assert.equal(state.snapshot, null)

  state = applyTrackingEvent(state, 'snapshot', makeSnapshot())
  assert.equal(state.snapshot?.rider_location?.lat, 16.5062)

  // Equal lifecycle version (3) with strictly newer location timestamp advances marker.
  state = applyTrackingEvent(
    state,
    'location',
    makeSnapshot({
      order_version: 3,
      rider_location: { lat: 16.508, lng: 80.65, updated_at: '2026-12-27T10:05:05Z' },
      eta_seconds: 260,
      event_time: '2026-12-27T10:05:05Z',
    }),
  )
  assert.equal(state.snapshot?.rider_location?.lat, 16.508)
  assert.equal(state.snapshot?.eta_seconds, 260)

  // Older ping at same version is ignored.
  state = applyTrackingEvent(
    state,
    'location',
    makeSnapshot({
      order_version: 3,
      rider_location: { lat: 16.501, lng: 80.641, updated_at: '2026-12-27T10:04:00Z' },
      event_time: '2026-12-27T10:05:06Z',
    }),
  )
  assert.equal(state.snapshot?.rider_location?.lat, 16.508)

  // Offline event hides marker; older ping cannot resurrect it; unknown online stays null.
  state = applyTrackingEvent(
    state,
    'rider_offline',
    makeSnapshot({
      order_version: 3,
      rider_location: null,
      rider_online: false,
      location_stale: true,
      eta_available: false,
      eta_seconds: null,
      event_time: '2026-12-27T10:06:10Z',
    }),
  )
  assert.equal(state.snapshot?.rider_location, null)
  assert.equal(state.snapshot?.rider_online, false)

  state = applyTrackingEvent(
    state,
    'location',
    makeSnapshot({
      order_version: 3,
      rider_location: { lat: 16.509, lng: 80.651, updated_at: '2026-12-27T10:06:00Z' },
      event_time: '2026-12-27T10:06:12Z',
    }),
  )
  assert.equal(state.snapshot?.rider_location, null)

  // Recovery after offline with newer ping succeeds.
  state = applyTrackingEvent(
    state,
    'rider_online',
    makeSnapshot({
      order_version: 3,
      rider_location: { lat: 16.51, lng: 80.652, updated_at: '2026-12-27T10:06:20Z' },
      rider_online: true,
      location_stale: false,
      event_time: '2026-12-27T10:06:20Z',
    }),
  )
  assert.equal(state.snapshot?.rider_online, true)
  assert.equal(state.snapshot?.rider_location?.lat, 16.51)

  // Terminal delivered snapshot/event removes coordinates permanently and blocks late updates.
  state = applyTrackingEvent(
    state,
    'delivered',
    makeSnapshot({
      status: 'DELIVERED',
      order_version: 5,
      rider_location: { lat: 16.5162, lng: 80.658, updated_at: '2026-12-27T10:12:00Z' },
      eta_available: false,
      eta_seconds: null,
      event_time: '2026-12-27T10:12:00Z',
    }),
  )
  assert.equal(state.terminated, true)
  assert.equal(state.snapshot?.rider_location, null)
  assert.equal(state.snapshot?.rider_online, null)

  state = applyTrackingEvent(
    state,
    'location',
    makeSnapshot({
      order_version: 6,
      status: 'PICKED_UP',
      rider_location: { lat: 16.51, lng: 80.65, updated_at: '2026-12-27T10:12:30Z' },
      event_time: '2026-12-27T10:12:30Z',
    }),
  )
  assert.equal(state.snapshot?.status, 'DELIVERED')
  assert.equal(state.snapshot?.rider_location, null)
})

test('error envelope parses Retry-After and ETA formatter never renders unavailable as zero', () => {
  const err = toApiClientErrorFromResponse(
    429,
    { error: { code: 'RATE_LIMITED', message: 'Slow down', request_id: 'req-429' } },
    new Headers({ 'Retry-After': '17' }),
  )
  assert.equal(err.retryAfterSeconds, 17)
  assert.equal(err.requestId, 'req-429')
  assert.equal(formatEta(0, false, 'AWAITING_RIDER'), 'Unavailable (Awaiting Rider)')
  assert.equal(formatEta(null, false), 'Unavailable')
  assert.equal(formatEta(0, true), 'Arrived')
})

test('signed demo command targets the configured API without including credentials', () => {
  const local = 'http://localhost:9090'
  assert.equal(buildPaymentCommand('invalid', 250, local), null)
  assert.equal(buildPaymentCommand(ORDER_ID, 0, local), null)
  for (const origin of [local, 'http://127.0.0.1:19090', 'https://api.example.com']) {
    assert.equal(
      buildPaymentCommand(ORDER_ID, 250, origin),
      `python scripts/send-payment.py --base-url ${origin} --order-id ${ORDER_ID} --amount 250.00`,
    )
  }
})

test('payment command rejects unsafe origins and malformed values', () => {
  for (const base of ['', 'http://example.com', 'https://x.example;echo', 'https://user@api.test',
    'https://api.test/detail', 'https://api.test?x=1', 'https://api.test#section', 'https://api.test&x']) {
    assert.equal(buildPaymentCommand(ORDER_ID, 250, base), null)
  }
  assert.equal(buildPaymentCommand(ORDER_ID, '250.001', 'https://api.example.com'), null)
})

test('resolveApiConfig rejects localhost fallback in prod and rejects paths, credentials, queries, or non-https origins', () => {
  assert.deepEqual(resolveApiConfig(undefined, false), {
    apiBaseUrl: 'http://localhost:9090',
    error: null,
  })
  const missingProd = resolveApiConfig(undefined, true)
  assert.equal(missingProd.apiBaseUrl, null)
  assert.match(missingProd.error ?? '', /VITE_API_BASE_URL/)

  assert.deepEqual(resolveApiConfig('https://tomato-placeholder.invalid/', true), {
    apiBaseUrl: 'https://tomato-placeholder.invalid',
    error: null,
  })
  assert.deepEqual(resolveApiConfig('http://localhost:9090', true), {
    apiBaseUrl: 'http://localhost:9090',
    error: null,
  })

  for (const bad of [
    'https://api.example.com/api',
    'https://api.example.com/v1',
    'https://user:pass@api.example.com',
    'https://api.example.com?foo=1',
    'https://api.example.com#frag',
    'http://api.example.com',
    'not-a-url',
  ]) {
    const res = resolveApiConfig(bad, true)
    assert.equal(res.apiBaseUrl, null, `expected ${bad} to be rejected`)
    assert.ok(res.error)
  }
})

test('waitForBackendHealth polls until genuine UP, cancels cleanly, and bounds wait time', async () => {
  let calls = 0
  const progressMessages: string[] = []
  await waitForBackendHealth({
    maxWaitMs: 5000,
    retryDelayMs: 5,
    onProgress: (p) => progressMessages.push(p.message),
    healthCheckFn: async () => {
      calls += 1
      if (calls === 1) throw new Error('waking')
      if (calls === 2) return { status: 'DOWN' }
      return { status: 'UP' }
    },
  })
  assert.equal(calls, 3)
  assert.equal(progressMessages.length, 3)

  const ac = new AbortController()
  const waitPromise = waitForBackendHealth({
    signal: ac.signal,
    maxWaitMs: 10_000,
    retryDelayMs: 1000,
    healthCheckFn: async () => {
      throw new Error('still sleeping')
    },
  })
  setTimeout(() => ac.abort(), 20)
  await assert.rejects(waitPromise, (err: unknown) => err instanceof Error && err.name === 'AbortError')

  await assert.rejects(
    waitForBackendHealth({
      maxWaitMs: 10,
      retryDelayMs: 5,
      healthCheckFn: async () => ({ status: 'STARTING' }),
    }),
    (err: unknown) => err instanceof ApiClientError && err.code === 'BACKEND_UNAVAILABLE',
  )
})

test('rider assignments paginate and deduplicate across READY/PICKED_UP without fake offer deadlines', async () => {
  const o1 = makeOrder({ id: 'o-1', status: 'READY', assigned_rider_id: RIDER_ID })
  const o2 = makeOrder({ id: 'o-2', status: 'PICKED_UP', assigned_rider_id: RIDER_ID })
  const other = makeOrder({ id: 'o-other', status: 'READY', assigned_rider_id: 'other-rider' })

  const mockApi = {
    listOrders: async (params: { page?: number; size?: number; status?: string }) => {
      if (params.status === 'READY' && params.page === 0) {
        return { orders: [o1, other], page: 0, size: 100, total_elements: 3, total_pages: 2 }
      }
      if (params.status === 'READY' && params.page === 1) {
        return { orders: [o1], page: 1, size: 100, total_elements: 3, total_pages: 2 }
      }
      return { orders: [o2], page: 0, size: 100, total_elements: 1, total_pages: 1 }
    },
  } as unknown as ActorApi

  const assigned = await fetchAllRiderActiveAssignments(mockApi, RIDER_ID)
  assert.deepEqual(
    assigned.map((o) => o.id).sort(),
    ['o-1', 'o-2'],
  )

  // Verify simulated route heads toward pickup while READY, then delivery while PICKED_UP.
  const toPickup = computeNextSimulatedPosition({ lat: 16.5015, lng: 80.6425 }, [o1], 0.002)
  assert.equal(toPickup.targetLabel, 'Simulated route to pickup')
  assert.ok(toPickup.position.lat > 16.5015)

  const toDelivery = computeNextSimulatedPosition({ lat: 16.5062, lng: 80.648 }, [o2], 0.002)
  assert.equal(toDelivery.targetLabel, 'Simulated route to delivery')
  assert.ok(toDelivery.position.lat > 16.5062)
})
