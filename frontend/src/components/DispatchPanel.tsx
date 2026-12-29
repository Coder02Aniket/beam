import { useRef, useState } from 'react'
import type { DragEvent, KeyboardEvent } from 'react'
import { formatBytes } from '../lib/format'
import { ArrowIcon, CloseIcon, FileIcon } from './icons'

export type ComposeMode = 'TEXT' | 'FILE'

interface DispatchPanelProps {
  mode: ComposeMode
  onModeChange: (mode: ComposeMode) => void
  text: string
  onTextChange: (text: string) => void
  file: File | null
  onFileChange: (file: File | null) => void
  selectedNames: string[]
  sending: boolean
  maxTextLength: number
  maxRelayFileBytes: number
  maxDirectFileBytes: number
  onSend: () => void
}

export function DispatchPanel({
  mode,
  onModeChange,
  text,
  onTextChange,
  file,
  onFileChange,
  selectedNames,
  sending,
  maxTextLength,
  maxRelayFileBytes,
  maxDirectFileBytes,
  onSend,
}: DispatchPanelProps) {
  const [dragging, setDragging] = useState(false)
  const inputRef = useRef<HTMLInputElement>(null)

  const overTextLimit = text.length > maxTextLength
  const overFileLimit = file !== null && file.size > maxRelayFileBytes
  const hasContent = mode === 'TEXT' ? text.trim().length > 0 : file !== null
  const canSend =
    selectedNames.length > 0 && hasContent && !overTextLimit && !overFileLimit && !sending

  function clearFile() {
    onFileChange(null)
    if (inputRef.current) {
      inputRef.current.value = ''
    }
  }

  function takeFile(next: File | null | undefined) {
    if (!next) return
    onFileChange(next)
  }

  function onDrop(event: DragEvent<HTMLDivElement>) {
    event.preventDefault()
    setDragging(false)
    takeFile(event.dataTransfer.files?.[0])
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
          File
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
            <span className="field__label">Attachment</span>
            <span className="field__counter">{file ? formatBytes(file.size) : 'One file'}</span>
          </div>
          <div
            className="dropzone"
            data-dragging={dragging || undefined}
            onDragOver={(event) => {
              event.preventDefault()
              setDragging(true)
            }}
            onDragLeave={() => setDragging(false)}
            onDrop={onDrop}
          >
            <input
              ref={inputRef}
              id="dispatch-file"
              className="visually-hidden"
              type="file"
              onChange={(event) => {
                takeFile(event.target.files?.[0])
                event.currentTarget.value = ''
              }}
            />
            {file ? (
              <div className="file-chip">
                <span className="file-chip__icon" aria-hidden="true">
                  <FileIcon />
                </span>
                <span className="file-chip__body">
                  <span className="file-chip__name" title={file.name}>
                    {file.name}
                  </span>
                  <span className="file-chip__meta">{formatBytes(file.size)} · ready to send</span>
                </span>
                <span className="file-chip__actions">
                  <label className="link-button" htmlFor="dispatch-file">
                    Replace
                  </label>
                  <button
                    type="button"
                    className="icon-button"
                    onClick={clearFile}
                    aria-label="Remove attached file"
                  >
                    <CloseIcon />
                  </button>
                </span>
              </div>
            ) : (
              <label className="dropzone__label" htmlFor="dispatch-file">
                <span className="dropzone__mark" aria-hidden="true">
                  <FileIcon />
                </span>
                <span className="dropzone__title">Drop a file here</span>
                <span className="dropzone__hint">or choose one from this device</span>
                <span className="btn btn--small dropzone__button">Choose file</span>
              </label>
            )}
          </div>
          <p className="field__help" id="dispatch-help">
            Up to {formatBytes(maxRelayFileBytes)} through the relay. Nearby devices can take files up
            to {formatBytes(maxDirectFileBytes)} peer to peer.
          </p>
          {overFileLimit && file ? (
            <p className="inline-error" role="alert">
              This file is {formatBytes(file.size - maxRelayFileBytes)} over the relay limit.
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
          {sending ? 'Dispatching…' : 'Send'}
          <ArrowIcon />
        </button>
      </div>
    </div>
  )
}
