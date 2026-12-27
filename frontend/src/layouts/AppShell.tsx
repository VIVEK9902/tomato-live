import type { ReactNode } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { useQueryClient } from '@tanstack/react-query'
import { Bike, LogOut, Play, ShieldAlert, Square, Store, User } from 'lucide-react'
import { TomatoLogo } from '../components/TomatoLogo.tsx'
import { ErrorBanner } from '../components/ErrorBanner.tsx'
import { shortId } from '../lib/format.ts'
import {
  selectAdminActor,
  selectDemoRoleActor,
  useSessionStore,
} from '../stores/sessionStore.ts'
import type { ActorRole, VerifiedActorSession } from '../types/api.ts'

export function AppShell({
  currentActor,
  children,
}: {
  currentActor: VerifiedActorSession | null
  children: ReactNode
}) {
  const location = useLocation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()

  const demoRoster = useSessionStore((s) => s.demoRoster)
  const customerActor = useSessionStore((s) => selectDemoRoleActor(s, 'customer'))
  const restaurantActor = useSessionStore((s) => selectDemoRoleActor(s, 'restaurant'))
  const riderActor = useSessionStore((s) => selectDemoRoleActor(s, 'rider'))
  const adminActor = useSessionStore((s) => selectAdminActor(s))
  const movement = useSessionStore((s) => s.movement)
  const expiredNotice = useSessionStore((s) => s.expiredNotice)
  const setMovementEnabled = useSessionStore((s) => s.setMovementEnabled)
  const setActiveActorKey = useSessionStore((s) => s.setActiveActorKey)
  const clearExpiredNotice = useSessionStore((s) => s.clearExpiredNotice)
  const clearAllSessions = useSessionStore((s) => s.clearAllSessions)

  const handleExitSession = () => {
    void queryClient.cancelQueries()
    queryClient.clear()
    clearAllSessions()
    navigate('/', { replace: true })
  }

  const navItems: {
    to: string
    label: string
    role: ActorRole
    key: 'customer' | 'restaurant' | 'rider' | 'standalone'
    Icon: typeof User
    available: boolean
  }[] = [
    {
      to: '/customer',
      label: 'Customer',
      role: 'CUSTOMER',
      key: demoRoster?.customer ? 'customer' : 'standalone',
      Icon: User,
      available: Boolean(customerActor),
    },
    {
      to: '/restaurant',
      label: 'Restaurant',
      role: 'RESTAURANT',
      key: demoRoster?.restaurant ? 'restaurant' : 'standalone',
      Icon: Store,
      available: Boolean(restaurantActor),
    },
    {
      to: '/rider',
      label: 'Rider',
      role: 'RIDER',
      key: demoRoster?.rider ? 'rider' : 'standalone',
      Icon: Bike,
      available: Boolean(riderActor),
    },
    {
      to: '/admin',
      label: 'Admin',
      role: 'ADMIN',
      key: 'standalone',
      Icon: ShieldAlert,
      available: Boolean(adminActor),
    },
  ]

  const visibleNav = navItems.filter((item) => item.available)

  return (
    <div className="min-h-screen bg-canvas text-ink">
      <header className="sticky top-0 z-20 border-b border-border-warm bg-surface/95 backdrop-blur">
        <div className="mx-auto flex max-w-7xl flex-wrap items-center justify-between gap-3 px-4 py-3 sm:px-6">
          <Link to="/" className="flex items-center gap-2 font-semibold tracking-tight text-ink">
            <TomatoLogo size={26} />
            <span className="text-base">Tomato Live</span>
          </Link>

          {visibleNav.length > 0 && (
            <nav aria-label="Role dashboards" className="flex flex-wrap items-center gap-1">
              {visibleNav.map(({ to, label, key, Icon }) => {
                const active = location.pathname === to
                return (
                  <Link
                    key={to}
                    to={to}
                    onClick={() => setActiveActorKey(key)}
                    className={`inline-flex items-center gap-1.5 rounded-md px-2.5 py-1.5 text-sm font-medium transition-colors ${
                      active
                        ? 'bg-tomato text-white'
                        : 'text-ink-muted hover:bg-surface-muted hover:text-ink'
                    }`}
                  >
                    <Icon className="h-4 w-4 shrink-0" aria-hidden="true" />
                    {label}
                  </Link>
                )
              })}
            </nav>
          )}

          <div className="flex flex-wrap items-center gap-2">
            {demoRoster?.rider && (
              <button
                type="button"
                onClick={() => setMovementEnabled(!movement.enabled)}
                className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs font-medium ${
                  movement.enabled
                    ? 'border-emerald-300 bg-emerald-50 text-emerald-900 hover:bg-emerald-100'
                    : 'border-border-warm bg-surface-muted text-ink hover:bg-border-warm/50'
                }`}
                title="Synthetic demo rider location ping loop (~5s cadence)"
              >
                {movement.enabled ? (
                  <>
                    <Square className="h-3 w-3 fill-current" aria-hidden="true" />
                    Demo pings ON ({movement.pingCount})
                  </>
                ) : (
                  <>
                    <Play className="h-3 w-3 fill-current" aria-hidden="true" />
                    Start demo pings
                  </>
                )}
              </button>
            )}

            {currentActor && (
              <div className="flex items-center gap-2 rounded-md border border-border-warm bg-surface-muted px-2.5 py-1 text-xs">
                <span className="font-semibold text-ink">{currentActor.role}</span>
                <span className="font-mono text-ink-muted" title={currentActor.id}>
                  {shortId(currentActor.id)}
                </span>
              </div>
            )}

            {(demoRoster || customerActor || restaurantActor || riderActor || adminActor) && (
              <button
                type="button"
                onClick={handleExitSession}
                className="inline-flex items-center gap-1 rounded-md border border-border-warm bg-surface px-2.5 py-1.5 text-xs font-medium text-ink hover:bg-surface-muted"
              >
                <LogOut className="h-3.5 w-3.5" aria-hidden="true" />
                Exit session
              </button>
            )}
          </div>
        </div>
      </header>

      <main className="mx-auto max-w-7xl px-4 py-5 sm:px-6">
        {expiredNotice && (
          <div className="mb-4">
            <ErrorBanner
              tone="warning"
              title="Session expired"
              error={new Error(expiredNotice)}
              onDismiss={clearExpiredNotice}
            />
          </div>
        )}
        {children}
      </main>
    </div>
  )
}
