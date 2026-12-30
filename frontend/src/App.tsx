import { useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { useBeam } from './app/useBeam'
import { ConnectionLamp } from './components/ConnectionLamp'
import { DeviceBoard } from './components/DeviceBoard'
import { DispatchPanel, type ComposeMode } from './components/DispatchPanel'
import { Inbox } from './components/Inbox'
import { NoticeBar } from './components/NoticeBar'
import { Outbox } from './components/Outbox'
import { PanelHeading } from './components/PanelHeading'
import { BeamMark, CheckIcon, CloseIcon, PencilIcon } from './components/icons'

export default function App() {
  const beam = useBeam()
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set())
  const [mode, setMode] = useState<ComposeMode>('TEXT')
  const [text, setText] = useState('')
  const [files, setFiles] = useState<File[]>([])
  const [sending, setSending] = useState(false)
  const [renaming, setRenaming] = useState(false)
  const [nameDraft, setNameDraft] = useState('')

  const { devices, session, notify, ice } = beam

  useEffect(() => {
    setSelectedIds((previous) => {
      const valid = new Set(devices.filter((device) => !device.self).map((device) => device.id))
      let changed = false
      const next = new Set<string>()
      for (const id of previous) {
        if (valid.has(id)) {
          next.add(id)
        } else {
          changed = true
        }
      }
      return changed ? next : previous
    })
  }, [devices])

  useEffect(() => {
    const params = new URLSearchParams(window.location.search)
    const title = params.get('title')?.trim()
    const shared = params.get('text')?.trim()
    const url = params.get('url')?.trim()
    const composed = [title, shared, url].filter((part) => part && part.length > 0).join('\n\n')
    if (!composed) return
    setMode('TEXT')
    setText(composed)
    window.history.replaceState({}, '', window.location.pathname)
    window.setTimeout(() => document.getElementById('dispatch-text')?.focus(), 0)
  }, [])

  const chosen = devices.filter((device) => selectedIds.has(device.id) && !device.self)
  const selectedNames = chosen.map((device) => device.name)

  function toggleDevice(deviceId: string) {
    setSelectedIds((previous) => {
      const next = new Set(previous)
      if (next.has(deviceId)) {
        next.delete(deviceId)
      } else {
        next.add(deviceId)
      }
      return next
    })
  }

  function selectOnline() {
    setSelectedIds(
      new Set(devices.filter((device) => !device.self && device.online).map((device) => device.id)),
    )
  }

  function clearSelection() {
    setSelectedIds(new Set())
  }

  async function handleSend() {
    if (sending) return
    if (chosen.length === 0) {
      notify('error', 'Select at least one device on the board.')
      return
    }
    if (mode === 'TEXT' && text.trim().length === 0) {
      notify('error', 'Write something to send.')
      return
    }
    if (mode === 'FILE' && files.length === 0) {
      notify('error', 'Choose at least one file to send.')
      return
    }
    setSending(true)
    const recipientIds = chosen.map((device) => device.id)
    const ok =
      mode === 'TEXT'
        ? await beam.dispatch({ kind: 'TEXT', text }, recipientIds)
        : await beam.dispatch({ kind: 'FILE', files }, recipientIds)
    setSending(false)
    if (ok) {
      setText('')
      setFiles([])
    }
  }

  function startRename() {
    setNameDraft(session?.name ?? '')
    setRenaming(true)
  }

  function cancelRename() {
    setRenaming(false)
    setNameDraft('')
  }

  async function submitRename(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!nameDraft.trim()) {
      notify('error', 'Give this device a name.')
      return
    }
    const saved = await beam.renameDevice(nameDraft)
    if (saved) {
      setRenaming(false)
      setNameDraft('')
    }
  }

  if (beam.phase !== 'ready' || !session || !ice) {
    return (
      <div className="boot">
        <div className="boot__plate">
          <BeamMark />
          <p className="eyebrow">Device dispatch</p>
          {beam.phase === 'failed' ? (
            <>
              <h1 className="boot__title">The desk is out of reach.</h1>
              <p className="boot__message">{beam.bootError ?? 'Beam could not start.'}</p>
              <button type="button" className="btn btn--primary" onClick={() => void beam.retry()}>
                Try again
              </button>
            </>
          ) : (
            <>
              <h1 className="boot__title">Wiring the desk</h1>
              <p className="boot__message" role="status">
                Registering this device and checking who is on the board
                <span className="boot__dots" aria-hidden="true">
                  …
                </span>
              </p>
            </>
          )}
        </div>
      </div>
    )
  }

  const waiting = beam.inbox.filter((item) => item.status === 'ready').length

  return (
    <div className="app-shell">
      <header className="masthead">
        <div className="masthead__brand">
          <BeamMark className="masthead__mark" />
          <div className="masthead__title">
            <p className="eyebrow">Device dispatch</p>
            <h1>Beam</h1>
          </div>
          <p className="masthead__tagline">
            One desk for every device.
            <br />
            Direct when nearby, relayed when not.
          </p>
        </div>

        <div className="masthead__status">
          <ConnectionLamp state={beam.connection} />
          <div className="device-chip">
            <span className="device-chip__label">This device</span>
            {renaming ? (
              <form className="rename-form" onSubmit={(event) => void submitRename(event)}>
                <label className="visually-hidden" htmlFor="device-name">
                  Device name
                </label>
                <input
                  id="device-name"
                  className="rename-form__input"
                  value={nameDraft}
                  onChange={(event) => setNameDraft(event.target.value)}
                  maxLength={32}
                  autoFocus
                />
                <button type="submit" className="icon-button" aria-label="Save device name">
                  <CheckIcon />
                </button>
                <button
                  type="button"
                  className="icon-button"
                  aria-label="Cancel renaming"
                  onClick={cancelRename}
                >
                  <CloseIcon />
                </button>
              </form>
            ) : (
              <button type="button" className="device-chip__name" onClick={startRename}>
                <span>{session.name}</span>
                <PencilIcon />
                <span className="visually-hidden">Rename this device</span>
              </button>
            )}
          </div>
        </div>
      </header>

      <main className="desk">
        <section className="panel panel--board" aria-labelledby="board-title">
          <PanelHeading
            id="board-title"
            index="01"
            title="The board"
            meta={`${chosen.length} selected`}
          />
          <DeviceBoard
            devices={devices}
            selectedIds={selectedIds}
            onToggle={toggleDevice}
            onSelectOnline={selectOnline}
            onClear={clearSelection}
            onNotify={notify}
          />
        </section>

        <section className="panel panel--dispatch" aria-labelledby="dispatch-title">
          <PanelHeading
            id="dispatch-title"
            index="02"
            title="Dispatch"
            meta={mode === 'TEXT' ? 'Note' : files.length > 1 ? `${files.length} files` : 'Files'}
          />
          <DispatchPanel
            mode={mode}
            onModeChange={setMode}
            text={text}
            onTextChange={setText}
            files={files}
            onFilesChange={setFiles}
            selectedNames={selectedNames}
            sending={sending}
            maxTextLength={ice.maxTextLength}
            maxRelayFileBytes={ice.maxRelayFileBytes}
            maxDirectFileBytes={ice.maxDirectFileBytes}
            maxTotalFileBytes={ice.maxTotalFileBytes}
            maxFiles={ice.maxFilesPerTransfer}
            onSend={() => void handleSend()}
          />
        </section>

        <section className="panel panel--outbox" aria-labelledby="outbox-title">
          <PanelHeading
            id="outbox-title"
            index="03"
            title="Sent"
            meta={beam.outbox.length === 0 ? 'Ledger empty' : `${beam.outbox.length} entries`}
          />
          <Outbox entries={beam.outbox} />
        </section>

        <section className="panel panel--inbox" aria-labelledby="inbox-title">
          <PanelHeading
            id="inbox-title"
            index="04"
            title="Received"
            meta={
              beam.inbox.length === 0
                ? 'Tray empty'
                : `${beam.inbox.length} items · ${waiting} waiting`
            }
          />
          <Inbox
            entries={beam.inbox}
            onAcknowledge={beam.acknowledgeInbox}
            onDownload={beam.downloadInbox}
            onMarkReceived={beam.markReceived}
            onNotify={notify}
          />
        </section>
      </main>

      <footer className="footer">
        <p className="footer__stamp">Beam · Device dispatch</p>
        <p className="footer__note">
          Direct transfers never touch the server. Relay items expire automatically.
        </p>
      </footer>

      <NoticeBar notice={beam.notice} onDismiss={beam.dismissNotice} />
    </div>
  )
}
