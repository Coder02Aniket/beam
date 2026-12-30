import { deliveryLabel, firstLine, outboxSummary, phaseLabel } from '../lib/delivery'
import { formatBytes, formatClock, totalBytes } from '../lib/format'
import type { OutboxEntry } from '../model'

function outboxTitle(entry: OutboxEntry): string {
  if (entry.kind === 'TEXT') {
    return firstLine(entry.text) || 'Empty note'
  }
  const files = entry.files ?? []
  if (files.length === 0) return 'File'
  if (files.length === 1) return files[0].fileName
  return `${files.length} files`
}

export function Outbox({ entries }: { entries: OutboxEntry[] }) {
  if (entries.length === 0) {
    return (
      <div className="empty-note">
        <p className="empty-note__title">Nothing dispatched yet.</p>
        <p>Pick a device, write a note or attach files, and the delivery ledger fills in here.</p>
      </div>
    )
  }

  return (
    <ul className="outbox-list" aria-label="Sent items">
      {entries.map((entry) => {
        const files = entry.kind === 'FILE' ? (entry.files ?? []) : []
        return (
          <li key={entry.localId}>
            <article className="outbox-item">
              <header className="outbox-item__head">
                <span className={`kind-mark kind-mark--${entry.kind.toLowerCase()}`} aria-hidden="true">
                  {entry.kind === 'TEXT' ? 'TXT' : files.length > 1 ? `${files.length} FILES` : 'FILE'}
                </span>
                <div className="outbox-item__preview">
                  <p className="outbox-item__title" title={outboxTitle(entry)}>
                    {outboxTitle(entry)}
                  </p>
                  <p className="outbox-item__meta">
                    {formatClock(entry.createdAt)}
                    {files.length > 0 ? ` · ${formatBytes(totalBytes(files))}` : ''}
                    {` · ${outboxSummary(entry)}`}
                  </p>
                </div>
                <span className={`phase-stamp phase-stamp--${entry.phase}`}>
                  {phaseLabel(entry.phase)}
                </span>
              </header>

              {files.length > 1 ? (
                <p className="outbox-item__files" title={files.map((file) => file.fileName).join('\n')}>
                  {files.map((file) => file.fileName).join(' · ')}
                </p>
              ) : null}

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
        )
      })}
    </ul>
  )
}
