import { deliveryLabel, firstLine, outboxSummary, phaseLabel } from '../lib/delivery'
import { formatBytes, formatClock } from '../lib/format'
import type { OutboxEntry } from '../model'

export function Outbox({ entries }: { entries: OutboxEntry[] }) {
  if (entries.length === 0) {
    return (
      <div className="empty-note">
        <p className="empty-note__title">Nothing dispatched yet.</p>
        <p>Pick a device, write a note or attach a file, and the delivery ledger fills in here.</p>
      </div>
    )
  }

  return (
    <ul className="outbox-list" aria-label="Sent items">
      {entries.map((entry) => (
        <li key={entry.localId}>
          <article className="outbox-item">
            <header className="outbox-item__head">
              <span className={`kind-mark kind-mark--${entry.kind.toLowerCase()}`} aria-hidden="true">
                {entry.kind === 'TEXT' ? 'TXT' : 'FILE'}
              </span>
              <div className="outbox-item__preview">
                <p className="outbox-item__title">
                  {entry.kind === 'TEXT'
                    ? firstLine(entry.text) || 'Empty note'
                    : entry.fileName ?? 'File'}
                </p>
                <p className="outbox-item__meta">
                  {formatClock(entry.createdAt)}
                  {entry.kind === 'FILE' && entry.sizeBytes != null
                    ? ` · ${formatBytes(entry.sizeBytes)}`
                    : ''}
                  {` · ${outboxSummary(entry)}`}
                </p>
              </div>
              <span className={`phase-stamp phase-stamp--${entry.phase}`}>
                {phaseLabel(entry.phase)}
              </span>
            </header>

            {entry.error ? (
              <p className="inline-error" role="alert">
                {entry.error}
              </p>
            ) : null}

            <ul className="target-list">
              {entry.targets.map((target) => {
                const showProgress =
                  (target.status === 'uploading' && entry.kind === 'FILE') ||
                  target.status === 'connecting'
                return (
                  <li className="target-row" key={target.deviceId}>
                    <span className="target-row__name">{target.deviceName}</span>
                    <span
                      className={`transport transport--${target.transport.toLowerCase()}`}
                      title={target.transport === 'DIRECT' ? 'Peer to peer' : 'Through the relay'}
                    >
                      {target.transport}
                    </span>
                    <span className={`delivery delivery--${target.status}`}>
                      {deliveryLabel(target.status)}
                    </span>
                    {showProgress ? (
                      target.status === 'connecting' ? (
                        <progress
                          className="meter"
                          aria-label={`Connecting to ${target.deviceName}`}
                        />
                      ) : (
                        <progress
                          className="meter"
                          max={100}
                          value={Math.round(target.progress * 100)}
                          aria-label={`Uploading to ${target.deviceName}`}
                        />
                      )
                    ) : null}
                  </li>
                )
              })}
            </ul>
          </article>
        </li>
      ))}
    </ul>
  )
}
