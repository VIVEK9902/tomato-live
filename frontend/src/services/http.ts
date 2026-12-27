import axios, { AxiosError, type AxiosInstance } from 'axios'
import { API_BASE_URL, API_CONFIG_ERROR, assertSameBackendOrigin } from '../lib/config.ts'
import { ApiClientError, toApiClientErrorFromResponse } from '../lib/errors.ts'

export interface ActorClientOptions {
  baseUrl?: string
  token?: string
  onUnauthorized?: (err: ApiClientError) => void
  timeoutMs?: number
}

/**
 * Creates an isolated Axios instance bound strictly to one actor token (or unauthenticated).
 * Never mutates global Axios defaults so concurrent role views cannot leak credentials.
 */
export function createActorClient(options: ActorClientOptions = {}): AxiosInstance {
  const rawBase = options.baseUrl ?? API_BASE_URL
  const baseUrl = rawBase.replace(/\/+$/, '')
  const token = options.token

  const client = axios.create({
    baseURL: baseUrl || undefined,
    timeout: options.timeoutMs ?? 15_000,
    headers: {
      Accept: 'application/json',
    },
  })

  client.interceptors.request.use((config) => {
    if (!baseUrl) {
      throw new ApiClientError({
        status: 0,
        code: 'CONFIG_ERROR',
        message: API_CONFIG_ERROR ?? 'Backend API origin is not configured.',
        isNetworkError: true,
      })
    }
    const rawUrl = config.url ?? ''
    const resolved = assertSameBackendOrigin(rawUrl, baseUrl)
    config.url = resolved
    config.baseURL = undefined

    if (token) {
      config.headers.set('Authorization', `Bearer ${token}`)
    } else {
      config.headers.delete('Authorization')
    }
    return config
  })

  client.interceptors.response.use(
    (response) => response,
    (error: unknown) => {
      if (axios.isCancel(error)) {
        return Promise.reject(error)
      }
      if (error instanceof AxiosError) {
        if (!error.response) {
          return Promise.reject(
            new ApiClientError({
              status: 0,
              code: error.code === 'ECONNABORTED' ? 'TIMEOUT' : 'NETWORK_ERROR',
              message:
                error.code === 'ECONNABORTED'
                  ? 'Request timed out. The write may have succeeded; verify current state before retrying.'
                  : 'Cannot reach the Tomato Live backend. Check that the server is running and CORS allows this origin.',
              isNetworkError: true,
            }),
          )
        }
        const apiErr = toApiClientErrorFromResponse(
          error.response.status,
          error.response.data,
          error.response.headers as Record<string, unknown>,
        )
        if (apiErr.status === 401 && options.onUnauthorized) {
          options.onUnauthorized(apiErr)
        }
        return Promise.reject(apiErr)
      }
      return Promise.reject(
        new ApiClientError({
          status: 0,
          code: 'UNKNOWN_ERROR',
          message: error instanceof Error ? error.message : 'Unexpected client error.',
          isNetworkError: true,
        }),
      )
    },
  )

  return client
}
