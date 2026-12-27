import type { LocationDto, OrderResponse } from '../types/api.ts'

const STEP_FRACTION_DEG = 0.002 // ~220 m per 5s simulated ping so ETA updates clearly

export interface RouteStepResult {
  position: LocationDto
  targetLabel: string | null
  orderId: string | null
  arrived: boolean
}

function roundCoord(value: number): number {
  return Math.round(value * 1_000_000) / 1_000_000
}

function moveToward(current: LocationDto, target: LocationDto, maxStepDeg: number): { pos: LocationDto; arrived: boolean } {
  const dLat = target.lat - current.lat
  const dLng = target.lng - current.lng
  const dist = Math.hypot(dLat, dLng)
  if (dist <= maxStepDeg || dist < 1e-6) {
    return {
      pos: { lat: roundCoord(target.lat), lng: roundCoord(target.lng) },
      arrived: true,
    }
  }
  const ratio = maxStepDeg / dist
  return {
    pos: {
      lat: roundCoord(current.lat + dLat * ratio),
      lng: roundCoord(current.lng + dLng * ratio),
    },
    arrived: false,
  }
}

/**
 * Computes the next simulated straight-line step toward pickup (for assigned READY)
 * or delivery (for PICKED_UP). Clearly synthetic — never street navigation.
 */
export function computeNextSimulatedPosition(
  current: LocationDto,
  assignedOrders: OrderResponse[],
  stepDeg: number = STEP_FRACTION_DEG,
): RouteStepResult {
  const pickedUp = assignedOrders
    .filter((o) => o.status === 'PICKED_UP')
    .sort((a, b) => Date.parse(a.created_at) - Date.parse(b.created_at))[0]

  if (pickedUp) {
    const moved = moveToward(current, pickedUp.delivery_location, stepDeg)
    return {
      position: moved.pos,
      targetLabel: moved.arrived ? 'At delivery pin' : 'Simulated route to delivery',
      orderId: pickedUp.id,
      arrived: moved.arrived,
    }
  }

  const ready = assignedOrders
    .filter((o) => o.status === 'READY')
    .sort((a, b) => Date.parse(a.created_at) - Date.parse(b.created_at))[0]

  if (ready) {
    const moved = moveToward(current, ready.pickup_location, stepDeg)
    return {
      position: moved.pos,
      targetLabel: moved.arrived ? 'At pickup pin' : 'Simulated route to pickup',
      orderId: ready.id,
      arrived: moved.arrived,
    }
  }

  return {
    position: { lat: roundCoord(current.lat), lng: roundCoord(current.lng) },
    targetLabel: null,
    orderId: null,
    arrived: false,
  }
}
