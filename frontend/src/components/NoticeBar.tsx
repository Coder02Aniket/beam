import type { Notice } from '../model'
import { CloseIcon } from './icons'

export function NoticeBar({ notice, onDismiss }: { notice: Notice | null; onDismiss: () => void }) {
  if (!notice) return null
  return (
    <div
      className={`notice notice--${notice.tone}`}
      role="status"
      aria-live={notice.tone === 'error' ? 'assertive' : 'polite'}
    >
      <span className="notice__mark" aria-hidden="true">
        {notice.tone === 'error' ? '!' : notice.tone === 'ok' ? '✓' : '·'}
      </span>
      <p className="notice__text">{notice.message}</p>
      <button type="button" className="notice__close" onClick={onDismiss} aria-label="Dismiss message">
        <CloseIcon />
      </button>
    </div>
  )
}
