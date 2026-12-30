import { useState } from 'react'
import type { DragEvent, KeyboardEvent } from 'react'
import { formatBytes } from '../lib/format'
import { ArrowIcon, CloseIcon, FileIcon } from './icons'

export type ComposeMode = 'TEXT' | 'FILE'

interface DispatchPanelProps {
  mode: ComposeMode
  onModeChange: (mode: ComposeMode) => void
  text: string
  onTextChange: (text: string) => void
  files: File[]
  onFilesChange: (files: File[]) => void
  selectedNames: string[]
  sending: boolean
  maxTextLength: number
  maxRelayFileBytes: number
  maxDirectFileBytes: number
  maxTotalFileBytes: number
  maxFiles: number
  onSend: () => void
}

function fileKey(file: File): string {
  return `${file.name}:${file.size}:${file.lastModified}`
}

export function DispatchPanel({
  mode,
  onModeChange,
  text,
  onTextChange,
  files,
  onFilesChange,
  selectedNames,
  sending,
  maxTextLength,
  maxRelayFileBytes,
  maxDirectFileBytes,
  maxTotalFileBytes,
  maxFiles,
  onSend,
}: DispatchPanelProps) {
  const [dragging, setDragging] = useState(false)

  const totalBytes = files.reduce((sum, file) => sum + file.size, 0)
  const overTextLimit = text.length > maxTextLength
  const overCount = files.length > maxFiles
  const oversizedFile = files.find((file) => file.size > maxRelayFileBytes) ?? null
  const overTotalLimit = totalBytes > maxTotalFileBytes
  const hasContent = mode === 'TEXT' ? text.trim().length > 0 : files.length > 0
  const canSend =
    selectedNames.length > 0 &&
    hasContent &&
    !overTextLimit &&
    !overCount &&
    !oversizedFile &&
    !overTotalLimit &&
    !sending

  function addFiles(incoming: FileList | File[] | null | undefined) {
    if (!incoming) return
    const list = Array.from(incoming)
    if (list.length === 0) return
    const seen = new Set(files.map(fileKey))
    const next = [...files]
    for (const file of list) {
      const key = fileKey(file)
      if (seen.has(key)) continue
      seen.add(key)
      next.push(file)
    }
    if (next.length !== files.length) {
      onFilesChange(next)
    }
  }

  function removeFile(key: string) {
    onFilesChange(files.filter((file) => fileKey(file) !== key))
  }

  function onDrop(event: DragEvent<HTMLDivElement>) {
    event.preventDefault()
    setDragging(false)
    addFiles(event.dataTransfer.files)
  }

  function onKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if ((event.ctrlKey || event.metaKey) && event.key === 'Enter') {
      event.preventDefault()
      if (canSend) {
        onSend()
      }
    }
  }

  const targetLabel =
    selectedNames.length === 0
      ? 'No devices selected'
      : selectedNames.length <= 2
        ? selectedNames.join(' + ')
        : `${selectedNames.slice(0, 2).join(' + ')} +${selectedNames.length - 2}`

  return (
    <div className="dispatch">
      <div className="mode-switch" role="group" aria-label="What are you sending?">
        <button
          type="button"
          className="mode-switch__option"
          aria-pressed={mode === 'TEXT'}
          onClick={() => onModeChange('TEXT')}
        >
          <span className="mode-switch__index" aria-hidden="true">
            A
          </span>
          Note
        </button>
        <button
          type="button"
          className="mode-switch__option"
          aria-pressed={mode === 'FILE'}
          onClick={() => onModeChange('FILE')}
        >
          <span className="mode-switch__index" aria-hidden="true">
            B
          </span>
          Files
        </button>
      </div>

      {mode === 'TEXT' ? (
        <div className="field">
          <div className="field__label-row">
            <label className="field__label" htmlFor="dispatch-text">
              Message
            </label>
            <span className="field__counter" data-over={overTextLimit || undefined}>
              {text.length.toLocaleString()} / {maxTextLength.toLocaleString()}
            </span>
          </div>
          <textarea
            id="dispatch-text"
            className="note-input"
            value={text}
            onChange={(event) => onTextChange(event.target.value)}
            onKeyDown={onKeyDown}
            placeholder="Paste a link, a code, a thought…"
            rows={6}
            spellCheck
            aria-describedby="dispatch-help"
          />
          <p className="field__help" id="dispatch-help">
            Ctrl + Enter sends. Nearby devices get it directly; the rest go through the relay.
          </p>
          {overTextLimit ? (
            <p className="inline-error" role="alert">
              This note is {(text.length - maxTextLength).toLocaleString()} characters over the limit.
            </p>
          ) : null}
        </div>
      ) : (
        <div className="field">
          <div className="field__label-row">
            <span className="field__label">Attachments</span>
            <span className="field__counter" data-over={overCount || !!oversizedFile || overTotalLimit || undefined}>
              {files.length === 0
                ? `Up to ${maxFiles} files`
                : `${files.length} of ${maxFiles} files · ${formatBytes(totalBytes)}`}
            </span>
          </div>
          <div
            className="dropzone"
            data-dragging={dragging || undefined}
            data-filled={files.length > 0 || undefined}
            onDragOver={(event) => {
              event.preventDefault()
              setDragging(true)
            }}
            onDragLeave={() => setDragging(false)}
            onDrop={onDrop}
          >
            <input
              id="dispatch-file"
              className="visually-hidden"
              type="file"
              multiple
              onChange={(event) => {
                addFiles(event.target.files)
                event.currentTarget.value = ''
              }}
            />
            {files.length === 0 ? (
              <label className="dropzone__label" htmlFor="dispatch-file">
                <span className="dropzone__mark" aria-hidden="true">
                  <FileIcon />
                </span>
                <span className="dropzone__title">Drop files here</span>
                <span className="dropzone__hint">or choose one or more from this device</span>
                <span className="btn btn--small dropzone__button">Choose files</span>
              </label>
            ) : (
              <>
                <ul className="file-queue" aria-label="Files ready to send">
                  {files.map((file) => (
                    <li key={fileKey(file)} className="file-chip">
                      <span className="file-chip__icon" aria-hidden="true">
                        <FileIcon />
                      </span>
                      <span className="file-chip__body">
                        <span className="file-chip__name" title={file.name}>
                          {file.name}
                        </span>
                        <span className="file-chip__meta">{formatBytes(file.size)}</span>
                      </span>
                      <span className="file-chip__actions">
                        <button
                          type="button"
                          className="icon-button"
                          onClick={() => removeFile(fileKey(file))}
                          aria-label={`Remove ${file.name}`}
                          title={`Remove ${file.name}`}
                        >
                          <CloseIcon />
                        </button>
                      </span>
                    </li>
                  ))}
                </ul>
                <div className="file-queue__foot">
                  <label className="link-button" htmlFor="dispatch-file">
                    Add more files
                  </label>
                  <span className="file-queue__count">
                    {files.length} / {maxFiles} files · {formatBytes(totalBytes)}
                  </span>
                </div>
              </>
            )}
          </div>
          <p className="field__help" id="dispatch-help">
            Up to {maxFiles} files, {formatBytes(maxRelayFileBytes)} each and {formatBytes(maxTotalFileBytes)}{' '}
            total through the relay. Nearby devices can take up to {formatBytes(maxDirectFileBytes)} peer to
            peer.
          </p>
          {overCount ? (
            <p className="inline-error" role="alert">
              You can send up to {maxFiles} files at once. Remove {files.length - maxFiles} before sending.
            </p>
          ) : null}
          {oversizedFile ? (
            <p className="inline-error" role="alert">
              {oversizedFile.name} is {formatBytes(oversizedFile.size - maxRelayFileBytes)} over the{' '}
              {formatBytes(maxRelayFileBytes)} per-file relay limit.
            </p>
          ) : null}
          {overTotalLimit ? (
            <p className="inline-error" role="alert">
              These files add up to {formatBytes(totalBytes - maxTotalFileBytes)} over the{' '}
              {formatBytes(maxTotalFileBytes)} relay limit.
            </p>
          ) : null}
        </div>
      )}

      <div className="send-strip">
        <p className="send-strip__targets">
          <span className="send-strip__label">To</span>
          <span className="send-strip__value" title={selectedNames.join(', ')}>
            {targetLabel}
          </span>
        </p>
        <button
          type="button"
          className="btn btn--send"
          disabled={!canSend}
          onClick={onSend}
          aria-describedby="dispatch-help"
        >
          {sending ? 'Dispatching…' : mode === 'FILE' && files.length > 1 ? `Send ${files.length} files` : 'Send'}
          <ArrowIcon />
        </button>
      </div>
    </div>
  )
}
