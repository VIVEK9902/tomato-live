import { useEffect, useState } from 'react'
import { divIcon, latLngBounds } from 'leaflet'
import { MapContainer, Marker, Polyline, Popup, TileLayer, useMap } from 'react-leaflet'
import { MapPin } from 'lucide-react'
import type { LocationDto, TrackedRiderLocation } from '../types/api.ts'
import { formatCoords, formatTimestamp } from '../lib/format.ts'

function pinIcon(label: string, bg: string) {
  return divIcon({
    className: 'tomato-custom-pin',
    html: `<div style="display:flex;align-items:center;justify-content:center;width:28px;height:28px;border-radius:9999px;background:${bg};color:#fff;font-size:11px;font-weight:700;border:2px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,0.3);">${label}</div>`,
    iconSize: [28, 28],
    iconAnchor: [14, 14],
  })
}

const pickupIcon = pinIcon('R', '#1f1d1b')
const deliveryIcon = pinIcon('D', '#b42318')
const riderIcon = pinIcon('B', '#0f766e')

function FitBounds({
  pickup,
  delivery,
  rider,
}: {
  pickup: LocationDto
  delivery: LocationDto
  rider: TrackedRiderLocation | null
}) {
  const map = useMap()
  const riderLat = rider?.lat ?? null
  const riderLng = rider?.lng ?? null
  useEffect(() => {
    const points: [number, number][] = [
      [pickup.lat, pickup.lng],
      [delivery.lat, delivery.lng],
    ]
    if (riderLat !== null && riderLng !== null) {
      points.push([riderLat, riderLng])
    }
    const bounds = latLngBounds(points)
    map.fitBounds(bounds, { padding: [38, 38], maxZoom: 15, animate: false })
  }, [map, pickup.lat, pickup.lng, delivery.lat, delivery.lng, riderLat, riderLng])

  return null
}

export function TrackingMap({
  pickup,
  delivery,
  riderLocation,
  riderOnline,
  locationStale,
  terminal,
}: {
  pickup: LocationDto
  delivery: LocationDto
  riderLocation: TrackedRiderLocation | null
  riderOnline: boolean | null
  locationStale: boolean
  terminal: boolean
}) {
  const [tileError, setTileError] = useState(false)
  const [textMode, setTextMode] = useState(false)

  const showRider = !terminal && riderLocation !== null && riderOnline !== false && !locationStale
  const routeLine: [number, number][] = showRider
    ? [
        [riderLocation.lat, riderLocation.lng],
        [pickup.lat, pickup.lng],
        [delivery.lat, delivery.lng],
      ]
    : [
        [pickup.lat, pickup.lng],
        [delivery.lat, delivery.lng],
      ]

  const center: [number, number] = [
    (pickup.lat + delivery.lat) / 2,
    (pickup.lng + delivery.lng) / 2,
  ]

  return (
    <div className="space-y-2">
      <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-ink-muted">
        <span className="inline-flex items-center gap-1.5">
          <MapPin className="h-3.5 w-3.5 text-tomato" aria-hidden="true" />
          Simulated straight-line indicator (not street navigation)
        </span>
        <button
          type="button"
          onClick={() => setTextMode((v) => !v)}
          className="rounded border border-border-warm bg-surface px-2 py-0.5 font-medium text-ink hover:bg-surface-muted"
        >
          {textMode ? 'Show map' : 'Text view'}
        </button>
      </div>

      {!textMode && !tileError ? (
        <div className="h-[340px] w-full overflow-hidden rounded-lg border border-border-warm bg-surface-muted sm:h-[420px]">
          <MapContainer center={center} zoom={14} className="h-full w-full" scrollWheelZoom={false}>
            <TileLayer
              attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
              url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"
              eventHandlers={{
                tileerror: () => setTileError(true),
              }}
            />
            <FitBounds
              pickup={pickup}
              delivery={delivery}
              rider={showRider ? riderLocation : null}
            />
            <Polyline
              positions={routeLine}
              pathOptions={{ color: '#b42318', weight: 2, dashArray: '6 6', opacity: 0.75 }}
            />
            <Marker position={[pickup.lat, pickup.lng]} icon={pickupIcon}>
              <Popup>Restaurant pickup ({formatCoords(pickup)})</Popup>
            </Marker>
            <Marker position={[delivery.lat, delivery.lng]} icon={deliveryIcon}>
              <Popup>Delivery destination ({formatCoords(delivery)})</Popup>
            </Marker>
            {showRider && (
              <Marker position={[riderLocation.lat, riderLocation.lng]} icon={riderIcon}>
                <Popup>
                  Rider live ping ({formatCoords(riderLocation)})
                  <br />
                  Updated: {formatTimestamp(riderLocation.updated_at)}
                </Popup>
              </Marker>
            )}
          </MapContainer>
        </div>
      ) : (
        <div className="rounded-lg border border-border-warm bg-surface-muted p-4 text-sm space-y-2">
          {tileError && !textMode && (
            <div className="flex items-center justify-between gap-2 text-xs text-amber-900">
              <span>Map tiles unavailable; showing coordinate text view.</span>
              <button
                type="button"
                onClick={() => setTileError(false)}
                className="underline font-medium"
              >
                Retry tiles
              </button>
            </div>
          )}
          <dl className="grid gap-2 sm:grid-cols-3">
            <div className="rounded border border-border-warm bg-surface p-3">
              <dt className="text-xs font-medium text-ink-muted">Pickup (R)</dt>
              <dd className="mt-1 font-mono text-xs text-ink">{formatCoords(pickup)}</dd>
            </div>
            <div className="rounded border border-border-warm bg-surface p-3">
              <dt className="text-xs font-medium text-ink-muted">Delivery (D)</dt>
              <dd className="mt-1 font-mono text-xs text-ink">{formatCoords(delivery)}</dd>
            </div>
            <div className="rounded border border-border-warm bg-surface p-3">
              <dt className="text-xs font-medium text-ink-muted">Rider (B)</dt>
              <dd className="mt-1 font-mono text-xs text-ink">
                {showRider
                  ? `${formatCoords(riderLocation)} (${formatTimestamp(riderLocation.updated_at)})`
                  : terminal
                    ? 'Removed (terminal order)'
                    : locationStale || riderOnline === false
                      ? 'Hidden (offline / stale)'
                      : 'Not assigned / awaiting ping'}
              </dd>
            </div>
          </dl>
        </div>
      )}

      <div className="flex flex-wrap gap-4 text-xs text-ink-muted">
        <span className="inline-flex items-center gap-1.5">
          <span className="inline-flex h-4 w-4 items-center justify-center rounded-full bg-ink text-[10px] font-bold text-white">R</span>
          Pickup: <span className="font-mono">{formatCoords(pickup)}</span>
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="inline-flex h-4 w-4 items-center justify-center rounded-full bg-tomato text-[10px] font-bold text-white">D</span>
          Delivery: <span className="font-mono">{formatCoords(delivery)}</span>
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="inline-flex h-4 w-4 items-center justify-center rounded-full bg-teal-700 text-[10px] font-bold text-white">B</span>
          Rider:{' '}
          <span className="font-mono">
            {showRider ? formatCoords(riderLocation) : terminal ? 'Cleared' : 'None'}
          </span>
        </span>
      </div>
    </div>
  )
}
