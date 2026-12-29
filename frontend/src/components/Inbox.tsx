import { useEffect, useState } from 'react'
import { copyText } from '../lib/clipboard'
import { formatBytes, formatClock, formatRelative } from '../lib/format'
import type { InboxEntry, NoticeTone } from '../model'
import { CheckIcon, CopyIcon, DownloadIcon, FileIcon } from './icons'

interface InboxProps {
  entries: InboxEntry[]
  onAcknowledge: (item: InboxEntry) => Promise<boolean>
  onDownload: (item: InboxEntry) => Promise<void>
  onMarkReceived: (transferId: string, direct: boolean) => void
  onNotify: (tone: NoticeTone, message: string) => void
}

export function Inbox({ entries, onAcknowledge, onDownload, onMarkReceived, onNotify }: InboxProps) {
  if (entries.length === 0) {
    return (
      <div className="empty-note">
        <p className="empty-note__title">The tray is empty.</p>
        <p>Notes and files sent to this device land here. Direct transfers stay in this tab only.</p>
      </div>
    )
  }

  return (
    <ul className="inbox-list" aria-label="Received items">
      {entries.map((item) => (
        <li key={item.key}>
          <InboxItem
            item={item}
            onAcknowledge={onAcknowledge}
            onDownload={onDownload}
            onMarkReceived={onMarkReceived}
            onNotify={onNotify}
          />
        </li>
      ))}
    </ul>
  )
}

function InboxItem({
  item,
  onAcknowledge,
  onDownload,
  onMarkReceived,
  onNotify,
}: {
  item: InboxEntry
  onAcknowledge: (item: InboxEntry) => Promise<boolean>
  onDownload: (item: InboxEntry) => Promise<void>
  onMarkReceived: (transferId: string, direct: boolean) => void
  onNotify: (tone: NoticeTone, message: string) => void
}) {
  const [expanded, setExpanded] = useState(false)
  const [copied, setCopied] = useState(false)
  const [saving, setSaving] = useState(false)

  useEffect(() => {
    if (!copied) return
    const timer = window.setTimeout(() => setCopied(false), 2500)
    return () => window.clearTimeout(timer)
  }, [copied])

  const canExpand =
    item.kind === 'TEXT' &&
    ((item.text?.length ?? 0) > 340 || (item.text?.split(/\r?\n/).length ?? 0) > 7)

  async function handleCopy() {
    const ok = await copyText(item.text ?? '')
    if (!ok) {
      onNotify('error', 'Could not copy. Select the text and copy it manually.')
      return
    }
    setCopied(true)
    const acknowledged = await onAcknowledge(item)
    if (!acknowledged) {
      onNotify('error', 'Copied, but the sender could not be told.')
    }
  }

  async function handleDownload() {
    setSaving(true)
    await onDownload(item)
    setSaving(false)
  }

  return (
    <article className="inbox-item" data-received={item.status === 'received' || undefined}>
      <header className="inbox-item__meta">
        <span className={`kind-mark kind-mark--${item.kind.toLowerCase()}`} aria-hidden="true">
          {item.kind === 'TEXT' ? 'TXT' : 'FILE'}
        </span>
        <span className="inbox-item__sender">{item.senderName}</span>
        <span
          className={`transport transport--${item.transport.toLowerCase()}`}
          title={item.transport === 'DIRECT' ? 'Peer to peer' : 'Through the relay'}
        >
          {item.transport}
        </span>
        <span className="inbox-item__when">
          <span className="inbox-item__time">{formatClock(item.createdAt)}</span>
          <span className="inbox-item__expiry">
            {item.expiresAt ? `expires ${formatRelative(item.expiresAt)}` : 'not stored'}
          </span>
        </span>
        {item.status === 'received' ? (
          <span className="received-stamp">
            <CheckIcon />
            Received
          </span>
        ) : null}
        {item.status === 'expired' ? <span className="expired-stamp">Expired</span> : null}
      </header>

      {item.kind === 'TEXT' ? (
        <>
          <blockquote
            className="note-body"
            data-expanded={expanded || undefined}
            data-clamped={(canExpand && !expanded) || undefined}
          >
            {item.text}
          </blockquote>
          <div className="inbox-item__actions">
            {canExpand ? (
              <button
                type="button"
                className="link-button"
                onClick={() => setExpanded((value) => !value)}
                aria-expanded={expanded}
              >
                {expanded ? 'Collapse' : 'Read all'}
              </button>
            ) : null}
            <button type="button" className="btn btn--small" onClick={() => void handleCopy()}>
              {copied ? <CheckIcon /> : <CopyIcon />}
              {copied ? 'Copied' : 'Copy'}
            </button>
          </div>
        </>
      ) : (
        <>
          <div className="file-line">
            <span className="file-line__icon" aria-hidden="true">
              <FileIcon />
            </span>
            <span className="file-line__name" title={item.fileName ?? undefined}>
              {item.fileName ?? 'File'}
            </span>
            <span className="file-line__size">{formatBytes(item.sizeBytes)}</span>
          </div>
          <div className="inbox-item__actions">
            {item.direct && item.blobUrl ? (
              <a
                className="btn btn--small"
                href={item.blobUrl}
                download={item.fileName ?? 'beam-file'}
                onClick={() => onMarkReceived(item.transferId, true)}
              >
                <DownloadIcon />
                Save file
              </a>
            ) : (
              <button
                type="button"
                className="btn btn--small"
                onClick={() => void handleDownload()}
                disabled={saving || item.status === 'expired'}
              >
                <DownloadIcon />
                {saving ? 'Saving…' : 'Download'}
              </button>
            )}
          </div>
        </>
      )}
    </article>
  )
}
