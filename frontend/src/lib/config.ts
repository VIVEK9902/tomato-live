const rawBase =
  typeof import.meta !== 'undefined' && import.meta.env
    ? (import.meta.env.VITE_API_BASE_URL as string | undefined)
    : undefined

export const API_BASE_URL = (rawBase && rawBase.trim() !== '' ? rawBase.trim() : 'http://localhost:9090').replace(
  /\/+$/,
  '',
)

export const APP_NAME =
  typeof import.meta !== 'undefined' && import.meta.env && import.meta.env.VITE_APP_NAME
    ? String(import.meta.env.VITE_APP_NAME)
    : 'Tomato Live'

export const DEMO_CENTER = { lat: 16.5062, lng: 80.648 } as const
export const DEFAULT_DEMO_DELIVERY = { lat: 16.5162, lng: 80.658 } as const
export const DEFAULT_DEMO_RIDER_START = { lat: 16.5015, lng: 80.6425 } as const

export const RIDER_OFFLINE_MS = 60_000
export const RIDER_PING_INTERVAL_MS = 5_000

export function assertSameBackendOrigin(targetUrl: string, baseUrl: string = API_BASE_URL): string {
  const base = new URL(baseUrl)
  const resolved = new URL(targetUrl, base)
  if (resolved.origin !== base.origin) {
    throw new Error(`Refusing to send credentials to unexpected origin: ${resolved.origin}`)
  }
  return resolved.toString()
}
