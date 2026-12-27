import { Link } from 'react-router-dom'

export function NotFoundPage() {
  return (
    <div className="mx-auto max-w-md rounded-xl border border-border-warm bg-surface p-6 text-center space-y-3 my-8">
      <h1 className="text-xl font-semibold text-ink">Page not found</h1>
      <p className="text-sm text-ink-muted">That route does not exist in Tomato Live.</p>
      <Link
        to="/"
        className="inline-flex rounded-md bg-tomato px-4 py-2 text-sm font-medium text-white hover:bg-tomato-hover"
      >
        Back to start
      </Link>
    </div>
  )
}
