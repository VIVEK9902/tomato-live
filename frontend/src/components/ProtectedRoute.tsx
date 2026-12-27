import type { ReactNode } from 'react'
import { Navigate, useLocation } from 'react-router-dom'
import {
  selectAdminActor,
  selectDemoRoleActor,
  useSessionStore,
} from '../stores/sessionStore.ts'
import type { ActorRole } from '../types/api.ts'

export function ProtectedRoute({
  requiredRole,
  children,
}: {
  requiredRole: ActorRole
  children: ReactNode
}) {
  const location = useLocation()
  const actor = useSessionStore((s) =>
    requiredRole === 'ADMIN'
      ? selectAdminActor(s)
      : selectDemoRoleActor(
          s,
          requiredRole.toLowerCase() as 'customer' | 'restaurant' | 'rider',
        ),
  )

  if (!actor) {
    return <Navigate to="/" replace state={{ from: location.pathname, requiredRole }} />
  }

  return <>{children}</>
}
