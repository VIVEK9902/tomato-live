import { Route, Routes } from 'react-router-dom'
import { ProtectedRoute } from './components/ProtectedRoute.tsx'
import { useRiderMovementLoop } from './hooks/useRiderMovementLoop.ts'
import { AppShell } from './layouts/AppShell.tsx'
import { AdminPage } from './pages/AdminPage.tsx'
import { CustomerPage } from './pages/CustomerPage.tsx'
import { HomePage } from './pages/HomePage.tsx'
import { NotFoundPage } from './pages/NotFoundPage.tsx'
import { RestaurantPage } from './pages/RestaurantPage.tsx'
import { RiderPage } from './pages/RiderPage.tsx'
import { selectActiveActor, useSessionStore } from './stores/sessionStore.ts'

function HomeRoute() {
  const activeActor = useSessionStore((s) => selectActiveActor(s))
  return (
    <AppShell currentActor={activeActor}>
      <HomePage />
    </AppShell>
  )
}

function NotFoundRoute() {
  const activeActor = useSessionStore((s) => selectActiveActor(s))
  return (
    <AppShell currentActor={activeActor}>
      <NotFoundPage />
    </AppShell>
  )
}

export default function App() {
  // Mounted above all routes so the single demo rider location loop persists
  // across switching between Customer, Restaurant, and Rider dashboards.
  useRiderMovementLoop()

  return (
    <Routes>
      <Route path="/" element={<HomeRoute />} />
      <Route
        path="/customer"
        element={
          <ProtectedRoute requiredRole="CUSTOMER">
            <CustomerPage />
          </ProtectedRoute>
        }
      />
      <Route
        path="/restaurant"
        element={
          <ProtectedRoute requiredRole="RESTAURANT">
            <RestaurantPage />
          </ProtectedRoute>
        }
      />
      <Route
        path="/rider"
        element={
          <ProtectedRoute requiredRole="RIDER">
            <RiderPage />
          </ProtectedRoute>
        }
      />
      <Route
        path="/admin"
        element={
          <ProtectedRoute requiredRole="ADMIN">
            <AdminPage />
          </ProtectedRoute>
        }
      />
      <Route path="*" element={<NotFoundRoute />} />
    </Routes>
  )
}
