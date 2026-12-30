import { useCallback, useEffect, useRef, useState } from 'react'
import { ApiError, BeamApi, errorMessage } from '../api/client'
import type {
  DeviceDto,
  IceConfig,
  InboxItemDto,
  TransferDto,
  TransferFileDto,
  TransferStatusEvent,
} from '../api/types'
import { mapInboxStatus, mapRecipientStatus, partitionTargets, phaseForTargets, sortInbox } from '../lib/delivery'
import { newId } from '../lib/id'
import type {
  InboxEntry,
  InboxFile,
  Notice,
  NoticeTone,
  OutboxEntry,
  OutboxTarget,
} from '../model'
import { RealtimeClient, type ConnectionState } from '../realtime/RealtimeClient'
import { clearSession, loadSession, saveSession, type Session } from '../session'
import { PeerManager, type ReceivedDirect } from '../webrtc/PeerManager'

type Phase = 'booting' | 'ready' | 'failed'

type SendPayload =
  | { kind: 'TEXT'; text: string }
  | { kind: 'FILE'; files: File[] }

function inboxFile(file: TransferFileDto): InboxFile {
  return {
    id: file.id,
    fileName: file.fileName,
    sizeBytes: file.sizeBytes,
    contentType: file.contentType,
  }
}

function toInboxFiles(
  files: TransferFileDto[] | null | undefined,
  legacy?: { fileName: string | null; sizeBytes: number | null; contentType: string | null },
): InboxFile[] {
  if (files && files.length > 0) {
    return files.map(inboxFile)
  }
  if (legacy?.fileName) {
    return [
      {
        id: 'legacy',
        fileName: legacy.fileName,
        sizeBytes: legacy.sizeBytes ?? 0,
        contentType: legacy.contentType ?? 'application/octet-stream',
      },
    ]
  }
  return []
}

function isAuthError(error: unknown): boolean {
  return (
    error instanceof ApiError &&
    (error.status === 401 || error.code === 'UNAUTHENTICATED' || error.code === 'DEVICE_UNKNOWN')
  )
}

function relayInbox(item: InboxItemDto): InboxEntry {
  return {
    key: `relay:${item.transferId}`,
    transferId: item.transferId,
    senderName: item.senderName,
    kind: item.type,
    text: item.textContent ?? undefined,
    files: toInboxFiles(item.files, item),
    createdAt: item.createdAt,
    expiresAt: item.expiresAt,
    transport: 'RELAY',
    status: mapInboxStatus(item.status),
    direct: false,
  }
}

function incomingInbox(transfer: TransferDto, selfId: string | null): InboxEntry {
  const own = transfer.recipients.find((recipient) => recipient.deviceId === selfId) ?? transfer.recipients[0]
  return {
    key: `relay:${transfer.id}`,
    transferId: transfer.id,
    senderName: transfer.senderName,
    kind: transfer.type,
    text: transfer.textContent ?? undefined,
    files: toInboxFiles(transfer.files, transfer),
    createdAt: transfer.createdAt,
    expiresAt: transfer.expiresAt,
    transport: 'RELAY',
    status: own ? mapInboxStatus(own.status) : 'ready',
    direct: false,
  }
}

export function useBeam() {
  const [phase, setPhase] = useState<Phase>('booting')
  const [bootError, setBootError] = useState<string | null>(null)
  const [session, setSession] = useState<Session | null>(null)
  const [devices, setDevices] = useState<DeviceDto[]>([])
  const [inbox, setInbox] = useState<InboxEntry[]>([])
  const [outbox, setOutbox] = useState<OutboxEntry[]>([])
  const [ice, setIce] = useState<IceConfig | null>(null)
  const [connection, setConnection] = useState<ConnectionState>('connecting')
  const [notice, setNotice] = useState<Notice | null>(null)

  const apiRef = useRef<BeamApi | null>(null)
  const sessionRef = useRef<Session | null>(null)
  const devicesRef = useRef<DeviceDto[]>([])
  const iceRef = useRef<IceConfig | null>(null)
  const directInboxRef = useRef<InboxEntry[]>([])
  const realtimeRef = useRef<RealtimeClient | null>(null)
  const peerRef = useRef<PeerManager | null>(null)
  const resetRef = useRef<(() => Promise<void>) | null>(null)
  const bootingRef = useRef(false)
  const noticeIdRef = useRef(0)

  const notify = useCallback((tone: NoticeTone, message: string) => {
    noticeIdRef.current += 1
    setNotice({ id: noticeIdRef.current, tone, message })
  }, [])

  const dismissNotice = useCallback(() => setNotice(null), [])

  useEffect(() => {
    if (!notice) return
    const timer = window.setTimeout(() => {
      setNotice((current) => (current?.id === notice.id ? null : current))
    }, 5000)
    return () => window.clearTimeout(timer)
  }, [notice])

  const mergeInbox = useCallback((incoming: InboxEntry[]) => {
    setInbox((previous) => {
      const byKey = new Map(previous.map((item) => [item.key, item]))
      for (const item of incoming) {
        byKey.set(item.key, item)
      }
      return sortInbox([...byKey.values()])
    })
  }, [])

  const handleIncoming = useCallback(
    (transfer: TransferDto) => {
      const entry = incomingInbox(transfer, sessionRef.current?.deviceId ?? null)
      mergeInbox([entry])
      const fileCount = Math.max(transfer.files?.length ?? 0, transfer.fileName ? 1 : 0)
      notify(
        'info',
        `${transfer.senderName} sent you ${
          transfer.type === 'TEXT' ? 'a note' : fileCount === 1 ? 'a file' : `${fileCount} files`
        }.`,
      )
    },
    [mergeInbox, notify],
  )

  const handleDirectReceive = useCallback(
    (item: ReceivedDirect) => {
      const receivedFiles = item.files ?? []
      const entry: InboxEntry = {
        key: `direct:${item.transferId}`,
        transferId: item.transferId,
        senderName: item.senderName,
        kind: item.type,
        text: item.text,
        files: receivedFiles.map((file, index) => ({
          id: `direct-${index}`,
          fileName: file.fileName,
          sizeBytes: file.sizeBytes,
          contentType: file.contentType,
          blobUrl: file.blobUrl,
        })),
        createdAt: item.createdAt,
        expiresAt: null,
        transport: 'DIRECT',
        status: 'ready',
        direct: true,
      }
      directInboxRef.current = [
        entry,
        ...directInboxRef.current.filter((existing) => existing.key !== entry.key),
      ]
      mergeInbox([entry])
      notify(
        'ok',
        item.type === 'TEXT'
          ? `Direct note from ${item.senderName}.`
          : receivedFiles.length === 1
            ? `${item.senderName} sent ${receivedFiles[0].fileName} directly.`
            : `${item.senderName} sent ${receivedFiles.length} files directly.`,
      )
    },
    [mergeInbox, notify],
  )

  const handleStatus = useCallback((event: TransferStatusEvent) => {
    setOutbox((previous) =>
      previous.map((entry) => {
        if (entry.transferId !== event.transferId) {
          return entry
        }
        let changed = false
        const targets = entry.targets.map((target) => {
          if (target.deviceId !== event.deviceId) {
            return target
          }
          changed = true
          return {
            ...target,
            transport: 'RELAY' as const,
            status: mapRecipientStatus(event.status),
            progress: 1,
          }
        })
        if (!changed) {
          return entry
        }
        return { ...entry, targets, phase: phaseForTargets(targets) }
      }),
    )
    if (event.deviceId === sessionRef.current?.deviceId) {
      setInbox((previous) =>
        previous.map((item) =>
          item.transferId === event.transferId && !item.direct
            ? { ...item, status: mapInboxStatus(event.status) }
            : item,
        ),
      )
    }
  }, [])

  const handleAuthFailure = useCallback(async () => {
    const reset = resetRef.current
    if (reset) {
      await reset()
    }
  }, [])

  const refreshDevices = useCallback(async () => {
    const api = apiRef.current
    if (!api) return
    try {
      const list = await api.devices()
      devicesRef.current = list
      setDevices(list)
    } catch (error) {
      if (isAuthError(error)) {
        await handleAuthFailure()
      }
    }
  }, [handleAuthFailure])

  const refreshInbox = useCallback(async () => {
    const api = apiRef.current
    if (!api) return
    try {
      const items = await api.inbox()
      setInbox(sortInbox([...items.map(relayInbox), ...directInboxRef.current]))
    } catch (error) {
      if (isAuthError(error)) {
        await handleAuthFailure()
      }
    }
  }, [handleAuthFailure])

  const connectRealtime = useCallback(
    (currentSession: Session, config: IceConfig) => {
      realtimeRef.current?.stop()
      realtimeRef.current = null
      peerRef.current?.dispose()
      peerRef.current = new PeerManager({
        sendSignal: (targetDeviceId, message) =>
          realtimeRef.current?.signal(targetDeviceId, message) ?? false,
        iceServers: config.iceServers,
        chunkSize: config.chunkSize,
        connectTimeoutMs: config.connectTimeoutMs,
        maxReceiveBytes: config.maxDirectFileBytes,
        onReceive: handleDirectReceive,
      })
      const client = new RealtimeClient(currentSession.token, {
        onDevicesChanged: () => {
          void refreshDevices()
        },
        onIncoming: handleIncoming,
        onStatus: handleStatus,
        onSignal: (signal) => peerRef.current?.handleSignal(signal),
        onState: (state) => {
          setConnection(state)
          if (state === 'online') {
            void refreshDevices()
            void refreshInbox()
            // Presence is bound by the server right after the CONNECT frame.
            window.setTimeout(() => {
              void refreshDevices()
            }, 900)
          }
        },
      })
      realtimeRef.current = client
      client.start()
    },
    [handleDirectReceive, handleIncoming, handleStatus, refreshDevices, refreshInbox],
  )

  const bootstrap = useCallback(async () => {
    if (bootingRef.current) return
    bootingRef.current = true
    setPhase('booting')
    setBootError(null)
    setConnection('connecting')
    realtimeRef.current?.stop()
    realtimeRef.current = null
    peerRef.current?.dispose()
    peerRef.current = null
    try {
      let stored = loadSession()
      let api: BeamApi
      if (stored) {
        api = new BeamApi(stored.token)
      } else {
        const registered = await new BeamApi().register()
        stored = {
          deviceId: registered.device.id,
          token: registered.token,
          name: registered.device.name,
          expiresAt: registered.expiresAt,
        }
        saveSession(stored)
        api = new BeamApi(stored.token)
      }

      let data: [DeviceDto[], InboxItemDto[], IceConfig]
      try {
        data = await Promise.all([api.devices(), api.inbox(), api.ice()])
      } catch (error) {
        if (!stored || !isAuthError(error)) {
          throw error
        }
        // The token outlived its signing key or the in-memory device record.
        clearSession()
        const registered = await new BeamApi().register()
        stored = {
          deviceId: registered.device.id,
          token: registered.token,
          name: registered.device.name,
          expiresAt: registered.expiresAt,
        }
        saveSession(stored)
        api = new BeamApi(stored.token)
        data = await Promise.all([api.devices(), api.inbox(), api.ice()])
      }

      const [deviceList, inboxItems, iceConfig] = data
      sessionRef.current = stored
      apiRef.current = api
      devicesRef.current = deviceList
      iceRef.current = iceConfig
      directInboxRef.current = []
      setSession(stored)
      setDevices(deviceList)
      setIce(iceConfig)
      setInbox(sortInbox(inboxItems.map(relayInbox)))
      setOutbox([])
      setPhase('ready')
      connectRealtime(stored, iceConfig)
    } catch (error) {
      setBootError(errorMessage(error))
      setPhase('failed')
    } finally {
      bootingRef.current = false
    }
  }, [connectRealtime])

  const resetForAuth = useCallback(async () => {
    clearSession()
    await bootstrap()
  }, [bootstrap])

  useEffect(() => {
    resetRef.current = resetForAuth
  }, [resetForAuth])

  useEffect(() => {
    void bootstrap()
    return () => {
      realtimeRef.current?.stop()
      peerRef.current?.dispose()
    }
  }, [bootstrap])

  useEffect(() => {
    if (phase !== 'ready') return
    const deviceTimer = window.setInterval(() => {
      void refreshDevices()
    }, 20_000)
    const inboxTimer = window.setInterval(() => {
      void refreshInbox()
    }, 60_000)
    const onVisible = () => {
      if (document.visibilityState === 'visible') {
        void refreshDevices()
        void refreshInbox()
      }
    }
    document.addEventListener('visibilitychange', onVisible)
    return () => {
      window.clearInterval(deviceTimer)
      window.clearInterval(inboxTimer)
      document.removeEventListener('visibilitychange', onVisible)
    }
  }, [phase, refreshDevices, refreshInbox])

  const updateDirectInbox = useCallback(
    (transferId: string, changes: Partial<InboxEntry>) => {
      directInboxRef.current = directInboxRef.current.map((item) =>
        item.transferId === transferId ? { ...item, ...changes } : item,
      )
    },
    [],
  )

  const markReceived = useCallback(
    (transferId: string, direct: boolean) => {
      setInbox((previous) =>
        previous.map((item) =>
          item.transferId === transferId && item.direct === direct
            ? { ...item, status: 'received' }
            : item,
        ),
      )
      if (direct) {
        updateDirectInbox(transferId, { status: 'received' })
      }
    },
    [updateDirectInbox],
  )

  const acknowledgeInbox = useCallback(
    async (item: InboxEntry): Promise<boolean> => {
      if (item.status === 'received') {
        return true
      }
      if (item.direct) {
        markReceived(item.transferId, true)
        return true
      }
      const api = apiRef.current
      if (!api) return false
      try {
        await api.ack(item.transferId)
        markReceived(item.transferId, false)
        return true
      } catch (error) {
        if (isAuthError(error)) {
          await handleAuthFailure()
        } else {
          notify('error', errorMessage(error))
        }
        return false
      }
    },
    [handleAuthFailure, markReceived, notify],
  )

  const downloadInbox = useCallback(
    async (item: InboxEntry, targetFiles?: InboxFile[]): Promise<void> => {
      const api = apiRef.current
      if (!api) return
      const targets = targetFiles && targetFiles.length > 0 ? targetFiles : item.files
      if (targets.length === 0) return
      try {
        let savedCount = 0
        let delivered = false
        for (const file of targets) {
          const result = await api.download(item.transferId, file.id, file.fileName)
          if (!result.saved) {
            if (savedCount === 0) return
            break
          }
          savedCount += 1
          if (result.delivered) {
            delivered = true
          }
        }
        if (savedCount === 0) return
        if (delivered) {
          markReceived(item.transferId, false)
        }
        if (item.status !== 'received') {
          notify('ok', savedCount > 1 ? `${savedCount} files saved.` : 'File saved.')
        }
      } catch (error) {
        if (isAuthError(error)) {
          await handleAuthFailure()
        } else {
          notify('error', errorMessage(error))
        }
      }
    },
    [handleAuthFailure, markReceived, notify],
  )

  const dispatch = useCallback(
    async (payload: SendPayload, recipientIds: string[]): Promise<boolean> => {
      const currentSession = sessionRef.current
      const api = apiRef.current
      const config = iceRef.current
      if (!currentSession || !api || !config) {
        notify('error', 'Beam is still starting up. Try again in a moment.')
        return false
      }
      const targets = devicesRef.current.filter(
        (device) => recipientIds.includes(device.id) && !device.self,
      )
      if (targets.length === 0) {
        notify('error', 'Select at least one device on the board.')
        return false
      }
      if (payload.kind === 'TEXT') {
        if (payload.text.trim().length === 0) {
          notify('error', 'Write something to send.')
          return false
        }
        if (payload.text.length > config.maxTextLength) {
          notify('error', `Notes can be at most ${config.maxTextLength.toLocaleString()} characters.`)
          return false
        }
      } else {
        if (payload.files.length === 0) {
          notify('error', 'Choose at least one file to send.')
          return false
        }
        if (payload.files.length > config.maxFilesPerTransfer) {
          notify('error', `You can send up to ${config.maxFilesPerTransfer} files at once.`)
          return false
        }
        for (const file of payload.files) {
          if (file.size > config.maxRelayFileBytes) {
            notify(
              'error',
              `${file.name} is larger than the ${formatLimit(config.maxRelayFileBytes)} per-file relay limit.`,
            )
            return false
          }
        }
        const totalBytes = payload.files.reduce((sum, file) => sum + file.size, 0)
        if (totalBytes > config.maxTotalFileBytes) {
          notify(
            'error',
            `Those files add up to more than the ${formatLimit(config.maxTotalFileBytes)} relay limit.`,
          )
          return false
        }
      }

      const supportsDirect =
        typeof RTCPeerConnection === 'function' && typeof RTCDataChannel === 'function'
      const fileSize =
        payload.kind === 'FILE'
          ? payload.files.reduce((sum, file) => sum + file.size, 0)
          : undefined
      const { direct, relay } = partitionTargets(targets, {
        supportsDirect,
        maxDirectFileBytes: config.maxDirectFileBytes,
        fileSize,
      })

      const localId = newId()
      const createdAt = new Date().toISOString()
      const directIds = new Set(direct.map((device) => device.id))
      const entry: OutboxEntry = {
        localId,
        transferId: null,
        kind: payload.kind,
        text: payload.kind === 'TEXT' ? payload.text : undefined,
        files:
          payload.kind === 'FILE'
            ? payload.files.map((file) => ({
                fileName: file.name,
                sizeBytes: file.size,
                contentType: file.type || 'application/octet-stream',
              }))
            : undefined,
        createdAt,
        targets: targets.map((device) => ({
          deviceId: device.id,
          deviceName: device.name,
          transport: directIds.has(device.id) ? 'DIRECT' : 'RELAY',
          status: directIds.has(device.id) ? 'connecting' : 'uploading',
          progress: 0,
        })),
        phase: 'sending',
      }
      setOutbox((previous) => [entry, ...previous].slice(0, 24))

      const patchTargets = (
        deviceIds: string[],
        update: (target: OutboxTarget) => OutboxTarget,
      ) => {
        const wanted = new Set(deviceIds)
        setOutbox((previous) =>
          previous.map((current) => {
            if (current.localId !== localId) {
              return current
            }
            const nextTargets = current.targets.map((target) =>
              wanted.has(target.deviceId) ? update(target) : target,
            )
            return {
              ...current,
              targets: nextTargets,
              phase: phaseForTargets(nextTargets),
            }
          }),
        )
      }

      const applyRelayDto = (dto: TransferDto, deviceIds: string[]) => {
        const wanted = new Set(deviceIds)
        setOutbox((previous) =>
          previous.map((current) => {
            if (current.localId !== localId) {
              return current
            }
            const nextTargets = current.targets.map((target) => {
              if (!wanted.has(target.deviceId)) {
                return target
              }
              const row = dto.recipients.find(
                (recipient) => recipient.deviceId === target.deviceId,
              )
              return {
                ...target,
                transport: 'RELAY' as const,
                status: row ? mapRecipientStatus(row.status) : 'ready',
                progress: 1,
              }
            })
            return {
              ...current,
              transferId: current.transferId ?? dto.id,
              targets: nextTargets,
              phase: phaseForTargets(nextTargets),
            }
          }),
        )
      }

      const uploadToRelay = async (deviceIds: string[]): Promise<TransferDto> => {
        if (payload.kind === 'TEXT') {
          return api.createText(payload.text, deviceIds)
        }
        return api.createFiles(payload.files, deviceIds, (fraction) => {
          patchTargets(deviceIds, (target) => ({ ...target, progress: fraction }))
        })
      }

      const relayIds = relay.map((device) => device.id)
      let relayDto: TransferDto | null = null
      let entryError: string | null = null
      let usedFallback = false

      const relayPromise = relayIds.length
        ? uploadToRelay(relayIds)
            .then((dto) => {
              relayDto = dto
              applyRelayDto(dto, relayIds)
              return dto
            })
            .catch((error) => {
              entryError = errorMessage(error)
              patchTargets(relayIds, (target) => ({ ...target, status: 'failed' }))
              return null
            })
        : Promise.resolve(null)

      const attemptDirect = async (device: DeviceDto): Promise<boolean> => {
        const transferId = newId()
        const meta =
          payload.kind === 'TEXT'
            ? {
                transferId,
                senderName: currentSession.name,
                type: 'TEXT' as const,
                createdAt,
                text: payload.text,
              }
            : {
                transferId,
                senderName: currentSession.name,
                type: 'FILE' as const,
                createdAt,
                files: payload.files.map((file) => ({
                  fileName: file.name,
                  sizeBytes: file.size,
                  contentType: file.type || 'application/octet-stream',
                })),
              }
        const data: { text?: string; files?: File[] } =
          payload.kind === 'TEXT' ? { text: payload.text } : { files: payload.files }
        patchTargets([device.id], (target) => ({ ...target, status: 'connecting', progress: 0 }))
        let ok = false
        try {
          ok =
            (await peerRef.current?.send(device.id, meta, data, (fraction) => {
              patchTargets([device.id], (target) => ({ ...target, progress: fraction }))
            })) ?? false
        } catch {
          ok = false
        }
        patchTargets([device.id], (target) => ({
          ...target,
          status: ok ? 'direct' : 'failed',
          progress: ok ? 1 : target.progress,
        }))
        return ok
      }

      const directResults = await Promise.all(direct.map(attemptDirect))
      const relayOutcome = await relayPromise
      if (relayOutcome) {
        relayDto = relayOutcome
      }

      const failedDirect = direct.filter((_, index) => !directResults[index])
      if (failedDirect.length > 0) {
        const failedIds = failedDirect.map((device) => device.id)
        if (relayDto) {
          usedFallback = true
          patchTargets(failedIds, (target) => ({
            ...target,
            transport: 'RELAY',
            status: 'uploading',
            progress: 0,
          }))
          try {
            const updated = await api.addRecipients(relayDto.id, failedIds)
            relayDto = updated
            applyRelayDto(updated, failedIds)
          } catch (error) {
            entryError = errorMessage(error)
            patchTargets(failedIds, (target) => ({
              ...target,
              transport: 'RELAY',
              status: 'failed',
            }))
          }
        } else {
          // The first relay upload failed (or there were no relay targets yet).
          // Retry once with every target that has not already gone direct.
          const directSucceeded = new Set(
            direct.filter((_, index) => directResults[index]).map((device) => device.id),
          )
          const retryIds = targets
            .filter((device) => !directSucceeded.has(device.id))
            .map((device) => device.id)
          usedFallback = true
          patchTargets(retryIds, (target) => ({
            ...target,
            transport: 'RELAY',
            status: 'uploading',
            progress: 0,
          }))
          try {
            const dto = await uploadToRelay(retryIds)
            relayDto = dto
            entryError = null
            applyRelayDto(dto, retryIds)
          } catch (error) {
            entryError = errorMessage(error)
            patchTargets(retryIds, (target) => ({
              ...target,
              transport: 'RELAY',
              status: 'failed',
            }))
          }
        }
      }

      setOutbox((previous) =>
        previous.map((current) =>
          current.localId === localId
            ? {
                ...current,
                phase: phaseForTargets(current.targets),
                error: entryError ?? undefined,
              }
            : current,
        ),
      )

      if (entryError) {
        notify('error', entryError)
        return false
      }
      if (usedFallback) {
        notify('info', 'Some devices could not connect directly, so the relay took them.')
      } else {
        notify(
          'ok',
          payload.kind === 'TEXT'
            ? 'Note dispatched.'
            : payload.files.length === 1
              ? `${payload.files[0].name} dispatched.`
              : `${payload.files.length} files dispatched.`,
        )
      }
      return true
    },
    [notify],
  )

  const renameDevice = useCallback(
    async (name: string): Promise<boolean> => {
      const api = apiRef.current
      const currentSession = sessionRef.current
      if (!api || !currentSession) return false
      try {
        const updated = await api.rename(currentSession.deviceId, name.trim())
        const next = { ...currentSession, name: updated.name }
        sessionRef.current = next
        saveSession(next)
        setSession(next)
        await refreshDevices()
        notify('ok', 'This device has a new name.')
        return true
      } catch (error) {
        if (isAuthError(error)) {
          await handleAuthFailure()
        } else {
          notify('error', errorMessage(error))
        }
        return false
      }
    },
    [handleAuthFailure, notify, refreshDevices],
  )

  return {
    phase,
    bootError,
    session,
    devices,
    inbox,
    outbox,
    ice,
    connection,
    notice,
    dismissNotice,
    retry: bootstrap,
    refresh: async () => {
      await Promise.all([refreshDevices(), refreshInbox()])
    },
    renameDevice,
    dispatch,
    acknowledgeInbox,
    downloadInbox,
    markReceived,
    notify,
  }
}

function formatLimit(bytes: number): string {
  if (bytes >= 1024 * 1024 * 1024) {
    return `${(bytes / (1024 * 1024 * 1024)).toFixed(0)} GB`
  }
  return `${(bytes / (1024 * 1024)).toFixed(0)} MB`
}
