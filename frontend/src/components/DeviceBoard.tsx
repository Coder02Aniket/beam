import type { DeviceDto } from '../api/types'
import { copyText } from '../lib/clipboard'
import { deviceCondition } from '../lib/delivery'
import { formatRelative } from '../lib/format'
import type { NoticeTone } from '../model'
import { CheckIcon, LinkIcon } from './icons'

interface DeviceBoardProps {
  devices: DeviceDto[]
  selectedIds: Set<string>
  onToggle: (deviceId: string) => void
  onSelectOnline: () => void
  onClear: () => void
  onNotify: (tone: NoticeTone, message: string) => void
}

function conditionText(device: DeviceDto): string {
  switch (deviceCondition(device)) {
    case 'self':
      return device.online ? 'Connected' : 'Offline'
    case 'nearby':
      return 'Same network · direct is available'
    case 'remote':
      return 'Different network · relay only'
    case 'offline':
      return `Last seen ${formatRelative(device.lastSeen)}`
    default:
      return ''
  }
}

export function DeviceBoard({
  devices,
  selectedIds,
  onToggle,
  onSelectOnline,
  onClear,
  onNotify,
}: DeviceBoardProps) {
  const others = devices.filter((device) => !device.self)
  const online = others.filter((device) => device.online)
  const nearby = online.filter((device) => device.nearby)

  async function copyLink() {
    const copied = await copyText(window.location.origin)
    if (copied) {
      onNotify('ok', 'Beam link copied. Open it on another device.')
    } else {
      onNotify('error', 'Could not copy the link. Copy it from the address bar.')
    }
  }

  return (
    <div className="board">
      <div className="board__toolbar">
        <p className="board__tally" aria-live="polite">
          {others.length === 0
            ? 'No other devices yet'
            : `${others.length} ${others.length === 1 ? 'device' : 'devices'} · ${nearby.length} nearby`}
        </p>
        {others.length > 0 ? (
          <div className="board__tools">
            <button type="button" className="link-button" onClick={onSelectOnline} disabled={online.length === 0}>
              Select online
            </button>
            <button type="button" className="link-button" onClick={onClear} disabled={selectedIds.size === 0}>
              Clear
            </button>
          </div>
        ) : null}
      </div>

      {others.length === 0 ? (
        <div className="board__empty">
          <p className="board__empty-title">The board is quiet.</p>
          <p>
            Open Beam on your phone, laptop, or tablet. Devices appear here the moment they connect.
          </p>
          <button type="button" className="btn btn--small" onClick={() => void copyLink()}>
            <LinkIcon />
            Copy Beam link
          </button>
        </div>
      ) : (
        <ul className="device-list" aria-label="Devices">
          {devices.map((device) => {
            const selected = selectedIds.has(device.id)
            const condition = deviceCondition(device)
            const describedBy = `device-${device.id}-meta`
            return (
              <li key={device.id}>
                <label
                  className="device-card"
                  data-condition={condition}
                  data-selected={selected || undefined}
                >
                  <input
                    className="visually-hidden"
                    type="checkbox"
                    checked={selected}
                    disabled={device.self}
                    onChange={() => onToggle(device.id)}
                    aria-describedby={describedBy}
                  />
                  <span className="port" aria-hidden="true">
                    <span className="port__ring" />
                    <span className="port__core" />
                  </span>
                  <span className="device-card__body">
                    <span className="device-card__name">{device.name}</span>
                    <span className="device-card__meta" id={describedBy}>
                      {conditionText(device)}
                    </span>
                  </span>
                  <span className="device-card__flags">
                    <span className={`badge badge--${condition}`}>
                      {condition === 'self'
                        ? 'This device'
                        : condition === 'nearby'
                          ? 'Nearby'
                          : condition === 'remote'
                            ? 'Remote'
                            : 'Offline'}
                    </span>
                    <span className="device-card__tick" aria-hidden="true">
                      {selected ? <CheckIcon /> : null}
                    </span>
                  </span>
                </label>
              </li>
            )
          })}
        </ul>
      )}

      <p className="board__hint">
        Nearby devices connect peer to peer. Remote and offline devices use the relay and can receive
        when they come back.
      </p>
    </div>
  )
}
