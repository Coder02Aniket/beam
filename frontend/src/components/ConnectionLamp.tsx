import type { ConnectionState } from '../realtime/RealtimeClient'

const LABELS: Record<ConnectionState, string> = {
  connecting: 'Wiring up',
  online: 'Live',
  offline: 'Reconnecting',
}

export function ConnectionLamp({ state }: { state: ConnectionState }) {
  return (
    <span className={`lamp lamp--${state}`} title={LABELS[state]}>
      <span className="lamp__dot" aria-hidden="true" />
      <span className="lamp__label">{LABELS[state]}</span>
    </span>
  )
}
