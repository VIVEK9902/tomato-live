import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { useQueryClient } from '@tanstack/react-query'
import { ArrowRight, Bike, KeyRound, Play, ShieldAlert, Store, User } from 'lucide-react'
import { TomatoLogo } from '../components/TomatoLogo.tsx'
import { ErrorBanner } from '../components/ErrorBanner.tsx'
import { ActionGuard } from '../lib/actionGuard.ts'
import { API_BASE_URL, API_CONFIG_ERROR, DEMO_CENTER } from '../lib/config.ts'
import { ApiClientError, isCanceledError } from '../lib/errors.ts'
import { shortId } from '../lib/format.ts'
import { provisionEvalActors, verifyActorToken, waitForBackendHealth } from '../services/api.ts'
import {
  selectAdminActor,
  selectDemoRoleActor,
  useSessionStore,
} from '../stores/sessionStore.ts'
import type { ActorRole } from '../types/api.ts'

function routeForRole(role: ActorRole): string {
  switch (role) {
    case 'CUSTOMER':
      return '/customer'
    case 'RESTAURANT':
      return '/restaurant'
    case 'RIDER':
      return '/rider'
    case 'ADMIN':
      return '/admin'
  }
}

export function HomePage() {
  const navigate = useNavigate()
  const location = useLocation()
  const queryClient = useQueryClient()
  const guardRef = useRef(new ActionGuard())

  const demoRoster = useSessionStore((s) => s.demoRoster)
  const customerActor = useSessionStore((s) => selectDemoRoleActor(s, 'customer'))
  const restaurantActor = useSessionStore((s) => selectDemoRoleActor(s, 'restaurant'))
  const riderActor = useSessionStore((s) => selectDemoRoleActor(s, 'rider'))
  const adminActor = useSessionStore((s) => selectAdminActor(s))
  const setDemoRoster = useSessionStore((s) => s.setDemoRoster)
  const setStandaloneActor = useSessionStore((s) => s.setStandaloneActor)
  const setActiveActorKey = useSessionStore((s) => s.setActiveActorKey)

  const [startingDemo, setStartingDemo] = useState(false)
  const [startStatus, setStartStatus] = useState<string | null>(null)
  const [demoError, setDemoError] = useState<unknown>(null)
  const [evalDisabled, setEvalDisabled] = useState(false)
  const startAbortRef = useRef<AbortController | null>(null)

  const [showTokenForm, setShowTokenForm] = useState(false)
  const [tokenInput, setTokenInput] = useState('')
  const [verifyingToken, setVerifyingToken] = useState(false)
  const [tokenError, setTokenError] = useState<unknown>(null)

  useEffect(() => {
    return () => {
      startAbortRef.current?.abort()
    }
  }, [])

  const redirectState = location.state as { from?: string; requiredRole?: ActorRole } | null

  const handleCancelStartDemo = () => {
    startAbortRef.current?.abort()
    setStartStatus(null)
    setStartingDemo(false)
  }

  const handleStartDemo = async () => {
    if (API_CONFIG_ERROR) {
      setDemoError(new Error(API_CONFIG_ERROR))
      return
    }
    setDemoError(null)
    setEvalDisabled(false)

    await guardRef.current.run('start-demo', async () => {
      const controller = new AbortController()
      startAbortRef.current = controller
      setStartingDemo(true)
      setStartStatus('Checking backend readiness…')
      try {
        await waitForBackendHealth({
          signal: controller.signal,
          onProgress: (p) => setStartStatus(p.message),
        })

        setStartStatus('Provisioning synthetic demo actors…')
        const provisioned = await provisionEvalActors(
          {
            riders: 1,
            restaurants: 1,
            customers: 1,
            near: { lat: DEMO_CENTER.lat, lng: DEMO_CENTER.lng },
            rider_capacity: 2,
          },
          { signal: controller.signal },
        )

        const riderSeed = provisioned.riders[0]
        const restaurantSeed = provisioned.restaurants[0]
        const customerSeed = provisioned.customers[0]
        if (!riderSeed || !restaurantSeed || !customerSeed) {
          throw new Error('Backend did not return the requested demo roster.')
        }

        // Verify every issued identity through GET /api/auth/me before trusting roles or IDs.
        setStartStatus('Verifying issued actor identities…')
        const [customerMe, restaurantMe, riderMe] = await Promise.all([
          verifyActorToken(customerSeed.token, { signal: controller.signal }),
          verifyActorToken(restaurantSeed.token, { signal: controller.signal }),
          verifyActorToken(riderSeed.token, { signal: controller.signal }),
        ])

        if (
          customerMe.role !== 'CUSTOMER' ||
          restaurantMe.role !== 'RESTAURANT' ||
          riderMe.role !== 'RIDER'
        ) {
          throw new Error('Verified actor roles did not match the requested demo roster.')
        }

        void queryClient.cancelQueries()
        queryClient.clear()
        setDemoRoster({
          customer: { ...customerMe, token: customerSeed.token, source: 'demo' },
          restaurant: { ...restaurantMe, token: restaurantSeed.token, source: 'demo' },
          rider: { ...riderMe, token: riderSeed.token, source: 'demo' },
        })
        navigate('/customer')
      } catch (err) {
        if (isCanceledError(err)) {
          setStartStatus(null)
          return
        }
        if (err instanceof ApiClientError && err.status === 404) {
          setEvalDisabled(true)
          setShowTokenForm(true)
          setDemoError(
            new ApiClientError({
              status: 404,
              code: err.code,
              requestId: err.requestId,
              message:
                'Synthetic actor provisioning is disabled on this backend (EVAL_ENABLED=false). Use an existing bearer token instead.',
            }),
          )
        } else {
          setDemoError(err)
        }
      } finally {
        startAbortRef.current = null
        setStartStatus(null)
        setStartingDemo(false)
      }
    })
  }

  const handleVerifyToken = async (e: FormEvent) => {
    e.preventDefault()
    const raw = tokenInput.trim()
    if (!raw) {
      setTokenError(new Error('Paste a bearer JWT token to verify.'))
      return
    }
    setTokenError(null)
    await guardRef.current.run('verify-token', async () => {
      setVerifyingToken(true)
      try {
        const me = await verifyActorToken(raw)
        setStandaloneActor({
          ...me,
          token: raw,
          source: 'token',
        })
        navigate(routeForRole(me.role))
      } catch (err) {
        setTokenError(err)
      } finally {
        // Always clear sensitive token input immediately after verification completes.
        setTokenInput('')
        setVerifyingToken(false)
      }
    })
  }

  const hasAnySession = Boolean(customerActor || restaurantActor || riderActor || adminActor)

  return (
    <div className="mx-auto max-w-2xl space-y-6 py-4 sm:py-8">
      <div className="rounded-xl border border-border-warm bg-surface p-6 shadow-xs space-y-5">
        <div className="flex items-start gap-3">
          <TomatoLogo size={36} />
          <div className="space-y-1">
            <h1 className="text-2xl font-semibold tracking-tight text-ink">Tomato Live</h1>
            <p className="text-sm text-ink-muted">
              Live food delivery dispatch, SSE tracking, and grounded support connected directly to
              the Spring Boot API at{' '}
              <span className="font-mono text-xs text-ink break-all">
                {API_BASE_URL || 'unconfigured backend origin'}
              </span>
              .
            </p>
          </div>
        </div>

        {API_CONFIG_ERROR && (
          <ErrorBanner
            title="Configuration error"
            error={new Error(API_CONFIG_ERROR)}
          />
        )}

        {redirectState?.requiredRole && (
          <ErrorBanner
            tone="warning"
            title="Authentication required"
            error={
              new Error(
                `Sign in with a verified ${redirectState.requiredRole} session to open ${redirectState.from ?? 'that route'}.`,
              )
            }
          />
        )}

        <p className="text-sm text-ink-muted">
          Starting the demo calls <code className="rounded bg-surface-muted px-1 py-0.5 font-mono text-xs">POST /api/eval/actors</code>{' '}
          once to create <strong>1 customer</strong>, <strong>1 restaurant</strong>, and{' '}
          <strong>1 rider</strong> (capacity 2) near{' '}
          <span className="font-mono text-xs">16.5062, 80.6480</span>. No admin account is created
          in the demo roster.
        </p>

        {startStatus && (
          <div
            role="status"
            className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border-warm bg-surface-muted px-3.5 py-2.5 text-sm text-ink"
          >
            <span>{startStatus}</span>
            <button
              type="button"
              onClick={handleCancelStartDemo}
              className="rounded border border-border-warm bg-surface px-2.5 py-1 text-xs font-medium text-ink hover:bg-canvas"
            >
              Cancel
            </button>
          </div>
        )}

        {demoError !== null && <ErrorBanner error={demoError} />}

        <div className="flex flex-wrap items-center gap-3">
          <button
            type="button"
            onClick={() => void handleStartDemo()}
            disabled={startingDemo || Boolean(API_CONFIG_ERROR)}
            className="inline-flex items-center justify-center gap-2 rounded-lg bg-tomato px-4 py-2.5 text-sm font-medium text-white hover:bg-tomato-hover disabled:cursor-not-allowed disabled:opacity-60"
          >
            <Play className="h-4 w-4 fill-current" aria-hidden="true" />
            {startingDemo ? 'Starting demo…' : 'Start delivery demo'}
          </button>

          <button
            type="button"
            onClick={() => {
              setShowTokenForm((v) => !v)
              setTokenError(null)
            }}
            disabled={Boolean(API_CONFIG_ERROR)}
            className="inline-flex items-center justify-center gap-2 rounded-lg border border-border-warm bg-surface px-4 py-2.5 text-sm font-medium text-ink hover:bg-surface-muted disabled:cursor-not-allowed disabled:opacity-60"
          >
            <KeyRound className="h-4 w-4" aria-hidden="true" />
            Use existing token
          </button>
        </div>

        {(showTokenForm || evalDisabled) && (
          <form
            onSubmit={(e) => void handleVerifyToken(e)}
            className="space-y-3 rounded-lg border border-border-warm bg-surface-muted p-4"
            autoComplete="off"
          >
            <div className="space-y-1">
              <label htmlFor="existing-token" className="block text-sm font-medium text-ink">
                Bearer JWT token
              </label>
              <p className="text-xs text-ink-muted">
                Verified via <code className="font-mono">GET /api/auth/me</code>. Role comes solely
                from the backend response (including separate <strong>ADMIN</strong> sessions).
              </p>
            </div>
            <input
              id="existing-token"
              type="password"
              value={tokenInput}
              onChange={(e) => setTokenInput(e.target.value)}
              placeholder="Paste bearer JWT (hidden)"
              autoComplete="off"
              spellCheck={false}
              className="w-full rounded-md border border-border-warm bg-surface px-3 py-2 text-sm text-ink placeholder:text-ink-muted"
            />
            {tokenError !== null && <ErrorBanner error={tokenError} />}
            <div className="flex flex-wrap items-center gap-2">
              <button
                type="submit"
                disabled={verifyingToken}
                className="inline-flex items-center gap-1.5 rounded-md bg-ink px-3.5 py-2 text-sm font-medium text-white hover:bg-ink/90 disabled:opacity-60"
              >
                {verifyingToken ? 'Verifying…' : 'Verify token'}
              </button>
              <button
                type="button"
                onClick={() => {
                  setTokenInput('')
                  setTokenError(null)
                  setShowTokenForm(false)
                }}
                className="rounded-md px-3 py-2 text-sm text-ink-muted hover:text-ink"
              >
                Cancel
              </button>
            </div>
          </form>
        )}

        <p className="border-t border-border-warm pt-3 text-xs text-ink-muted">
          Security note: tokens are held in memory only (never stored in localStorage, sessionStorage,
          URLs, or build variables). Refreshing this tab clears all active sessions.
        </p>
      </div>

      {hasAnySession && (
        <section className="rounded-xl border border-border-warm bg-surface p-5 space-y-3">
          <h2 className="text-sm font-semibold text-ink">Active verified sessions</h2>
          <div className="grid gap-2.5 sm:grid-cols-2">
            {customerActor && (
              <Link
                to="/customer"
                onClick={() => setActiveActorKey(demoRoster?.customer ? 'customer' : 'standalone')}
                className="flex items-center justify-between rounded-lg border border-border-warm p-3 hover:bg-surface-muted"
              >
                <span className="flex items-center gap-2 text-sm font-medium text-ink">
                  <User className="h-4 w-4 text-tomato" aria-hidden="true" />
                  Customer ({shortId(customerActor.id)})
                </span>
                <ArrowRight className="h-4 w-4 text-ink-muted" aria-hidden="true" />
              </Link>
            )}
            {restaurantActor && (
              <Link
                to="/restaurant"
                onClick={() =>
                  setActiveActorKey(demoRoster?.restaurant ? 'restaurant' : 'standalone')
                }
                className="flex items-center justify-between rounded-lg border border-border-warm p-3 hover:bg-surface-muted"
              >
                <span className="flex items-center gap-2 text-sm font-medium text-ink">
                  <Store className="h-4 w-4 text-tomato" aria-hidden="true" />
                  Restaurant ({shortId(restaurantActor.id)})
                </span>
                <ArrowRight className="h-4 w-4 text-ink-muted" aria-hidden="true" />
              </Link>
            )}
            {riderActor && (
              <Link
                to="/rider"
                onClick={() => setActiveActorKey(demoRoster?.rider ? 'rider' : 'standalone')}
                className="flex items-center justify-between rounded-lg border border-border-warm p-3 hover:bg-surface-muted"
              >
                <span className="flex items-center gap-2 text-sm font-medium text-ink">
                  <Bike className="h-4 w-4 text-tomato" aria-hidden="true" />
                  Rider ({shortId(riderActor.id)})
                </span>
                <ArrowRight className="h-4 w-4 text-ink-muted" aria-hidden="true" />
              </Link>
            )}
            {adminActor && (
              <Link
                to="/admin"
                onClick={() => setActiveActorKey('standalone')}
                className="flex items-center justify-between rounded-lg border border-border-warm p-3 hover:bg-surface-muted"
              >
                <span className="flex items-center gap-2 text-sm font-medium text-ink">
                  <ShieldAlert className="h-4 w-4 text-tomato" aria-hidden="true" />
                  Admin ({shortId(adminActor.id)})
                </span>
                <ArrowRight className="h-4 w-4 text-ink-muted" aria-hidden="true" />
              </Link>
            )}
          </div>
        </section>
      )}
    </div>
  )
}
