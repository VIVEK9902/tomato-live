import { create } from 'zustand'
import { DEFAULT_DEMO_RIDER_START } from '../lib/config.ts'
import type {
  ActiveActorKey,
  DemoRoleKey,
  LocationDto,
  VerifiedActorSession,
} from '../types/api.ts'

export interface DemoRoster {
  customer: VerifiedActorSession | null
  restaurant: VerifiedActorSession | null
  rider: VerifiedActorSession | null
}

export interface RiderMovementState {
  enabled: boolean
  currentPosition: LocationDto
  lastConfirmedPingAt: string | null
  lastConfirmedCoords: LocationDto | null
  lastError: string | null
  activeRouteLabel: string | null
  activeRouteOrderId: string | null
  pingCount: number
  isSending: boolean
}

export interface SessionState {
  demoRoster: DemoRoster | null
  standaloneActor: VerifiedActorSession | null
  activeActorKey: ActiveActorKey | null
  sessionEpoch: number
  selectedCustomerOrderId: string | null
  expiredNotice: string | null
  movement: RiderMovementState

  setDemoRoster: (roster: {
    customer: VerifiedActorSession
    restaurant: VerifiedActorSession
    rider: VerifiedActorSession
  }) => void
  setStandaloneActor: (actor: VerifiedActorSession) => void
  setActiveActorKey: (key: ActiveActorKey | null) => void
  setSelectedCustomerOrderId: (orderId: string | null) => void
  clearExpiredNotice: () => void
  expireActorById: (actorId: string, reason?: string) => void
  setMovementEnabled: (enabled: boolean) => void
  recordMovementSending: (isSending: boolean) => void
  recordMovementSuccess: (params: {
    position: LocationDto
    confirmedAt: string
    routeLabel: string | null
    routeOrderId: string | null
  }) => void
  recordMovementError: (message: string, stopLoop: boolean) => void
  logoutStandalone: () => void
  clearAllSessions: () => void
}

function initialMovementState(): RiderMovementState {
  return {
    enabled: false,
    currentPosition: { ...DEFAULT_DEMO_RIDER_START },
    lastConfirmedPingAt: null,
    lastConfirmedCoords: null,
    lastError: null,
    activeRouteLabel: null,
    activeRouteOrderId: null,
    pingCount: 0,
    isSending: false,
  }
}

/**
 * In-memory ONLY session store. Intentionally omits persist() and devtools()
 * middleware so bearer JWTs are never written to Web Storage or debug tools.
 */
export const useSessionStore = create<SessionState>((set) => ({
  demoRoster: null,
  standaloneActor: null,
  activeActorKey: null,
  sessionEpoch: 0,
  selectedCustomerOrderId: null,
  expiredNotice: null,
  movement: initialMovementState(),

  setDemoRoster: (roster) =>
    set((state) => ({
      demoRoster: {
        customer: roster.customer,
        restaurant: roster.restaurant,
        rider: roster.rider,
      },
      // Preserve any separately verified ADMIN session outside the synthetic demo roster.
      standaloneActor: state.standaloneActor?.role === 'ADMIN' ? state.standaloneActor : null,
      activeActorKey: 'customer',
      sessionEpoch: state.sessionEpoch + 1,
      selectedCustomerOrderId: null,
      expiredNotice: null,
      movement: initialMovementState(),
    })),

  setStandaloneActor: (actor) =>
    set((state) => ({
      standaloneActor: actor,
      activeActorKey: 'standalone',
      sessionEpoch: state.sessionEpoch + 1,
      selectedCustomerOrderId: actor.role === 'CUSTOMER' ? null : state.selectedCustomerOrderId,
      expiredNotice: null,
    })),

  setActiveActorKey: (key) =>
    set((state) => ({
      activeActorKey: key,
      sessionEpoch: state.sessionEpoch + 1,
    })),

  setSelectedCustomerOrderId: (orderId) => set({ selectedCustomerOrderId: orderId }),

  clearExpiredNotice: () => set({ expiredNotice: null }),

  expireActorById: (actorId, reason) =>
    set((state) => {
      const nextRoster: DemoRoster | null = state.demoRoster ? { ...state.demoRoster } : null
      let expiredRole: string | null = null
      let stopMovement = false

      if (nextRoster) {
        if (nextRoster.customer?.id === actorId) {
          nextRoster.customer = null
          expiredRole = 'CUSTOMER'
        }
        if (nextRoster.restaurant?.id === actorId) {
          nextRoster.restaurant = null
          expiredRole = 'RESTAURANT'
        }
        if (nextRoster.rider?.id === actorId) {
          nextRoster.rider = null
          expiredRole = 'RIDER'
          stopMovement = true
        }
      }

      let nextStandalone = state.standaloneActor
      if (nextStandalone?.id === actorId) {
        expiredRole = nextStandalone.role
        nextStandalone = null
      }

      if (!expiredRole) {
        return state
      }

      const rosterEmpty =
        nextRoster !== null && !nextRoster.customer && !nextRoster.restaurant && !nextRoster.rider
      const activeCleared =
        (state.activeActorKey === 'customer' && !nextRoster?.customer) ||
        (state.activeActorKey === 'restaurant' && !nextRoster?.restaurant) ||
        (state.activeActorKey === 'rider' && !nextRoster?.rider) ||
        (state.activeActorKey === 'standalone' && !nextStandalone)

      return {
        demoRoster: rosterEmpty ? null : nextRoster,
        standaloneActor: nextStandalone,
        activeActorKey: activeCleared ? null : state.activeActorKey,
        sessionEpoch: state.sessionEpoch + 1,
        expiredNotice:
          reason ??
          `The ${expiredRole} session token expired or was rejected (401). Please sign in again for that role.`,
        movement: stopMovement
          ? {
              ...state.movement,
              enabled: false,
              isSending: false,
              lastError: 'Stopped because the rider token expired or was rejected (401).',
            }
          : state.movement,
      }
    }),

  setMovementEnabled: (enabled) =>
    set((state) => ({
      movement: {
        ...state.movement,
        enabled,
        lastError: enabled ? null : state.movement.lastError,
      },
    })),

  recordMovementSending: (isSending) =>
    set((state) => ({
      movement: { ...state.movement, isSending },
    })),

  recordMovementSuccess: ({ position, confirmedAt, routeLabel, routeOrderId }) =>
    set((state) => ({
      movement: {
        ...state.movement,
        currentPosition: position,
        lastConfirmedPingAt: confirmedAt,
        lastConfirmedCoords: position,
        activeRouteLabel: routeLabel,
        activeRouteOrderId: routeOrderId,
        lastError: null,
        pingCount: state.movement.pingCount + 1,
        isSending: false,
      },
    })),

  recordMovementError: (message, stopLoop) =>
    set((state) => ({
      movement: {
        ...state.movement,
        enabled: stopLoop ? false : state.movement.enabled,
        lastError: message,
        isSending: false,
      },
    })),

  logoutStandalone: () =>
    set((state) => ({
      standaloneActor: null,
      activeActorKey:
        state.activeActorKey === 'standalone'
          ? state.demoRoster?.customer
            ? 'customer'
            : null
          : state.activeActorKey,
      sessionEpoch: state.sessionEpoch + 1,
    })),

  clearAllSessions: () =>
    set((state) => ({
      demoRoster: null,
      standaloneActor: null,
      activeActorKey: null,
      sessionEpoch: state.sessionEpoch + 1,
      selectedCustomerOrderId: null,
      expiredNotice: null,
      movement: initialMovementState(),
    })),
}))

export function selectDemoRoleActor(
  state: Pick<SessionState, 'demoRoster' | 'standaloneActor'>,
  role: DemoRoleKey,
): VerifiedActorSession | null {
  const fromRoster = state.demoRoster?.[role] ?? null
  if (fromRoster) return fromRoster
  if (state.standaloneActor && state.standaloneActor.role.toLowerCase() === role) {
    return state.standaloneActor
  }
  return null
}

export function selectAdminActor(
  state: Pick<SessionState, 'standaloneActor'>,
): VerifiedActorSession | null {
  return state.standaloneActor?.role === 'ADMIN' ? state.standaloneActor : null
}

export function selectActiveActor(
  state: Pick<SessionState, 'demoRoster' | 'standaloneActor' | 'activeActorKey'>,
): VerifiedActorSession | null {
  if (!state.activeActorKey) return null
  if (state.activeActorKey === 'standalone') return state.standaloneActor
  return state.demoRoster?.[state.activeActorKey] ?? null
}
