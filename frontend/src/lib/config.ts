export interface ApiBaseConfigResult {
  apiBaseUrl: string | null
  error: string | null
}

/**
 * Validates VITE_API_BASE_URL as a bare HTTP(S) origin with no /api suffix, path,
 * credentials, query, or fragment. In production builds, refuses to fall back to
 * a visitor's localhost when unset.
 */
export function resolveApiConfig(
  rawBase: string | undefined,
  isProduction: boolean,
): ApiBaseConfigResult {
  const trimmed = rawBase?.trim() ?? ''
  if (!trimmed) {
    if (isProduction) {
      return {
        apiBaseUrl: null,
        error:
          'VITE_API_BASE_URL is missing in this production build. Set it to the exact backend HTTPS origin (for example https://api.example.com) with no /api path and rebuild.',
      }
    }
    return { apiBaseUrl: 'http://localhost:9090', error: null }
  }

  let parsed: URL
  try {
    parsed = new URL(trimmed)
  } catch {
    return {
      apiBaseUrl: null,
      error: `VITE_API_BASE_URL is not a valid URL ("${trimmed}"). Use a bare origin such as https://api.example.com.`,
    }
  }

  if (parsed.username || parsed.password) {
    return {
      apiBaseUrl: null,
      error: 'VITE_API_BASE_URL must not contain credentials.',
    }
  }

  if (parsed.search || parsed.hash) {
    return {
      apiBaseUrl: null,
      error: 'VITE_API_BASE_URL must not include query parameters or fragments.',
    }
  }

  if (parsed.pathname !== '/' && parsed.pathname !== '') {
    return {
      apiBaseUrl: null,
      error: `VITE_API_BASE_URL must be the API origin only without a path such as "${parsed.pathname}" (the app adds /api automatically).`,
    }
  }

  if (!/^[a-z0-9.-]+$/.test(parsed.hostname)) {
    return {
      apiBaseUrl: null,
      error: 'VITE_API_BASE_URL hostname contains unsupported characters.',
    }
  }

  const isLoopback = parsed.hostname === 'localhost' || parsed.hostname === '127.0.0.1'
  if (parsed.protocol !== 'https:' && !(isLoopback && parsed.protocol === 'http:')) {
    return {
      apiBaseUrl: null,
      error: 'VITE_API_BASE_URL must use https:// for non-local origins (http:// is allowed only for localhost or 127.0.0.1).',
    }
  }

  return { apiBaseUrl: parsed.origin, error: null }
}

const rawEnvBase =
  typeof import.meta !== 'undefined' && import.meta.env
    ? (import.meta.env.VITE_API_BASE_URL as string | undefined)
    : undefined

const isProd =
  typeof import.meta !== 'undefined' && import.meta.env
    ? Boolean(import.meta.env.PROD)
    : false

const resolvedApiConfig = resolveApiConfig(rawEnvBase, isProd)

export const API_BASE_URL = resolvedApiConfig.apiBaseUrl ?? ''
export const API_CONFIG_ERROR = resolvedApiConfig.error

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
  if (!baseUrl) {
    throw new Error(API_CONFIG_ERROR ?? 'Backend API origin is not configured.')
  }
  const base = new URL(baseUrl)
  const resolved = new URL(targetUrl, base)
  if (resolved.origin !== base.origin) {
    throw new Error(`Refusing to send credentials to unexpected origin: ${resolved.origin}`)
  }
  return resolved.toString()
}
