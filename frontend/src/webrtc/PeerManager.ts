import {
  CONTROL_ACK,
  CONTROL_CANCEL,
  CONTROL_DONE,
  CONTROL_ERROR,
  CONTROL_FILE,
  chunkRanges,
  encodeControl,
  encodeFileStart,
  expectedFileSizes,
  isControlFrame,
  metaFiles,
  metaTotalBytes,
  parseControl,
  type DirectMeta,
} from './protocol'

export interface SignalEnvelope {
  type: 'offer' | 'answer' | 'ice' | 'cancel' | 'error'
  transferId: string
  payload: unknown
  fromDeviceId: string
  fromName: string
}

export interface ReceivedDirectFile {
  fileName: string
  sizeBytes: number
  contentType: string
  blobUrl: string
}

export interface ReceivedDirect {
  transferId: string
  senderName: string
  type: 'TEXT' | 'FILE'
  text?: string
  files?: ReceivedDirectFile[]
  createdAt: string
}

interface Session {
  transferId: string
  peerId: string
  pc: RTCPeerConnection
  channel: RTCDataChannel | null
  pendingCandidates: RTCIceCandidateInit[]
  role: 'sender' | 'receiver'
  settled: boolean
  timer: number | null
  ackTimer: number | null
  resolve: ((ok: boolean) => void) | null
  onProgress: ((fraction: number) => void) | null
  meta: DirectMeta | null
  files: File[]
  chunks: ArrayBuffer[][]
  fileIndex: number
  receivedBytes: number
}

export interface PeerManagerOptions {
  sendSignal: (targetDeviceId: string, message: { type: string; transferId: string; payload: unknown }) => boolean
  iceServers: RTCIceServer[]
  chunkSize: number
  connectTimeoutMs: number
  maxReceiveBytes: number
  onReceive: (item: ReceivedDirect) => void
  onReceiveProgress?: (transferId: string, receivedBytes: number, totalBytes: number) => void
}

const HIGH_WATER = 1_048_576
const LOW_WATER = 262_144
const ACK_TIMEOUT_MS = 30_000

/**
 * One RTCPeerConnection per direct transfer. Signaling is relayed by the
 * server; file bytes never are. Every failure path resolves `false` so the
 * caller can fall back to the relay.
 */
export class PeerManager {
  private readonly options: PeerManagerOptions
  private readonly sessions = new Map<string, Session>()

  constructor(options: PeerManagerOptions) {
    this.options = options
  }

  dispose(): void {
    for (const session of [...this.sessions.values()]) {
      this.closeSession(session, false)
    }
    this.sessions.clear()
  }

  // ------------------------------------------------------------------ sending

  async send(
    targetDeviceId: string,
    meta: Omit<DirectMeta, 'kind'>,
    data: { text?: string; files?: File[] },
    onProgress?: (fraction: number) => void,
  ): Promise<boolean> {
    let session: Session
    try {
      session = this.newSession(meta.transferId, targetDeviceId, 'sender')
    } catch {
      return false
    }
    session.onProgress = onProgress ?? null
    session.meta = { kind: 'meta', ...meta }
    session.files = data.files ?? []
    const pc = session.pc

    try {
      const channel = pc.createDataChannel('beam', { ordered: true })
      session.channel = channel
      channel.binaryType = 'arraybuffer'

      const opened = new Promise<boolean>((resolve) => {
        session.resolve = resolve
      })

      channel.onopen = () => {
        void this.sendPayload(session)
      }
      channel.onmessage = (event) => {
        if (!isControlFrame(event.data)) {
          return
        }
        const frame = parseControl(event.data)
        if (frame?.kind === CONTROL_ACK) {
          this.finish(session, true)
        } else if (frame?.kind === CONTROL_ERROR) {
          this.finish(session, false)
        }
      }
      channel.onclose = () => {
        if (!session.settled) {
          this.finish(session, false)
        }
      }

      session.timer = window.setTimeout(() => {
        this.finish(session, false)
        this.options.sendSignal(targetDeviceId, { type: 'cancel', transferId: meta.transferId, payload: {} })
      }, this.options.connectTimeoutMs)

      const offer = await pc.createOffer()
      await pc.setLocalDescription(offer)
      const sent = this.options.sendSignal(targetDeviceId, {
        type: 'offer',
        transferId: meta.transferId,
        payload: { sdp: pc.localDescription?.sdp },
      })
      if (!sent) {
        this.finish(session, false)
        return false
      }
      return await opened
    } catch {
      this.finish(session, false)
      return false
    }
  }

  private async sendPayload(session: Session): Promise<void> {
    const channel = session.channel
    const meta = session.meta
    if (!channel || !meta) {
      this.finish(session, false)
      return
    }
    if (session.timer !== null) {
      window.clearTimeout(session.timer)
      session.timer = null
    }
    try {
      channel.send(JSON.stringify(meta))
      if (meta.type === 'FILE') {
        const total = session.files.reduce((sum, file) => sum + file.size, 0)
        let sentBytes = 0
        for (let index = 0; index < session.files.length; index += 1) {
          const file = session.files[index]
          channel.send(encodeFileStart(meta.transferId, index))
          for (const range of chunkRanges(file.size, this.options.chunkSize)) {
            if (channel.readyState !== 'open') {
              this.finish(session, false)
              return
            }
            await waitForDrain(channel)
            const buffer = await file.slice(range.start, range.end).arrayBuffer()
            channel.send(buffer)
            sentBytes += range.end - range.start
            session.onProgress?.(total === 0 ? 1 : sentBytes / total)
          }
        }
        if (total === 0) {
          session.onProgress?.(1)
        }
      }
      channel.send(encodeControl(CONTROL_DONE, meta.transferId))
      session.ackTimer = window.setTimeout(() => this.finish(session, false), ACK_TIMEOUT_MS)
    } catch {
      this.finish(session, false)
    }
  }

  // ---------------------------------------------------------------- receiving

  handleSignal(signal: SignalEnvelope): void {
    if (!signal || typeof signal.type !== 'string' || typeof signal.transferId !== 'string') {
      return
    }
    if (signal.type === 'error') {
      const session = this.sessions.get(signal.transferId)
      if (session) {
        this.finish(session, false)
      }
      return
    }
    if (signal.type === 'cancel') {
      const session = this.sessions.get(signal.transferId)
      if (session) {
        if (session.role === 'receiver' && session.channel) {
          try {
            session.channel.send(encodeControl(CONTROL_CANCEL, signal.transferId))
          } catch {
            // The peer may already be gone.
          }
        }
        this.finish(session, false)
      }
      return
    }
    if (signal.type === 'offer') {
      void this.acceptOffer(signal).catch(() => undefined)
      return
    }
    const session = this.sessions.get(signal.transferId)
    if (!session) {
      return
    }
    if (signal.type === 'answer') {
      const sdp = (signal.payload as { sdp?: string } | null)?.sdp
      if (sdp && session.pc.signalingState === 'have-local-offer') {
        void session.pc
          .setRemoteDescription({ type: 'answer', sdp })
          .then(() => this.flushCandidates(session))
          .catch(() => this.finish(session, false))
      }
    } else if (signal.type === 'ice') {
      const candidate = signal.payload as RTCIceCandidateInit | null
      if (!candidate?.candidate) {
        return
      }
      if (session.pc.remoteDescription) {
        void session.pc.addIceCandidate(candidate).catch(() => undefined)
      } else {
        session.pendingCandidates.push(candidate)
      }
    }
  }

  private async acceptOffer(signal: SignalEnvelope): Promise<void> {
    const sdp = (signal.payload as { sdp?: string } | null)?.sdp
    if (!sdp) {
      return
    }
    if (this.sessions.has(signal.transferId)) {
      return
    }
    let session: Session
    try {
      session = this.newSession(signal.transferId, signal.fromDeviceId, 'receiver')
    } catch {
      // WebRTC unavailable or blocked on this device; the sender will fall back.
      return
    }
    const pc = session.pc
    pc.ondatachannel = (event) => {
      const channel = event.channel
      session.channel = channel
      channel.binaryType = 'arraybuffer'
      channel.onmessage = (messageEvent) => this.receiveFrame(session, messageEvent.data)
      channel.onclose = () => {
        if (!session.settled) {
          this.finish(session, false)
        }
      }
    }
    session.timer = window.setTimeout(() => this.finish(session, false), Math.max(10_000, this.options.connectTimeoutMs * 4))
    try {
      await pc.setRemoteDescription({ type: 'offer', sdp })
      await this.flushCandidates(session)
      const answer = await pc.createAnswer()
      await pc.setLocalDescription(answer)
      this.options.sendSignal(signal.fromDeviceId, {
        type: 'answer',
        transferId: signal.transferId,
        payload: { sdp: pc.localDescription?.sdp },
      })
    } catch {
      this.finish(session, false)
    }
  }

  private receiveFrame(session: Session, data: unknown): void {
    if (session.settled) {
      return
    }
    if (isControlFrame(data)) {
      const frame = parseControl(data)
      if (!frame) {
        return
      }
      if (frame.kind === 'meta' && frame.meta) {
        session.meta = frame.meta
        session.chunks = []
        session.fileIndex = 0
        session.receivedBytes = 0
      } else if (frame.kind === CONTROL_FILE) {
        const meta = session.meta
        const index = frame.index
        if (
          !meta ||
          meta.type !== 'FILE' ||
          typeof index !== 'number' ||
          index < 0 ||
          index >= expectedFileSizes(meta).length
        ) {
          this.sendError(session, 'Invalid file frame')
          this.finish(session, false)
          return
        }
        session.fileIndex = index
        if (!session.chunks[index]) {
          session.chunks[index] = []
        }
      } else if (frame.kind === CONTROL_DONE) {
        this.completeReceive(session)
      } else if (frame.kind === CONTROL_CANCEL) {
        this.finish(session, false)
      } else if (frame.kind === CONTROL_ERROR) {
        this.finish(session, false)
      }
      return
    }
    if (data instanceof ArrayBuffer) {
      const meta = session.meta
      if (!meta || meta.type !== 'FILE') {
        return
      }
      if (session.receivedBytes + data.byteLength > this.options.maxReceiveBytes) {
        this.sendError(session, 'Files too large for this device')
        this.finish(session, false)
        return
      }
      const current = session.chunks[session.fileIndex] ?? (session.chunks[session.fileIndex] = [])
      current.push(data)
      session.receivedBytes += data.byteLength
      this.options.onReceiveProgress?.(
        session.transferId,
        session.receivedBytes,
        metaTotalBytes(meta),
      )
    }
  }

  private completeReceive(session: Session): void {
    const meta = session.meta
    if (!meta) {
      this.finish(session, false)
      return
    }
    try {
      if (meta.type === 'TEXT') {
        this.options.onReceive({
          transferId: meta.transferId,
          senderName: meta.senderName,
          type: 'TEXT',
          text: meta.text,
          createdAt: meta.createdAt,
        })
      } else {
        const fileMetas = metaFiles(meta)
        const expectedSizes = expectedFileSizes(meta)
        if (fileMetas.length === 0 || fileMetas.length !== expectedSizes.length) {
          this.finish(session, false)
          return
        }
        const blobUrls: string[] = []
        try {
          const received: ReceivedDirectFile[] = fileMetas.map((fileMeta, index) => {
            const chunks = session.chunks[index] ?? []
            const bytes = chunks.reduce((sum, chunk) => sum + chunk.byteLength, 0)
            const expected = expectedSizes[index]
            if (expected != null && bytes !== expected) {
              throw new Error('File length mismatch')
            }
            const contentType = fileMeta.contentType || 'application/octet-stream'
            const blob = new Blob(chunks, { type: contentType })
            const blobUrl = URL.createObjectURL(blob)
            blobUrls.push(blobUrl)
            return {
              fileName: fileMeta.fileName,
              sizeBytes: blob.size,
              contentType,
              blobUrl,
            }
          })
          this.options.onReceive({
            transferId: meta.transferId,
            senderName: meta.senderName,
            type: 'FILE',
            files: received,
            createdAt: meta.createdAt,
          })
        } catch (error) {
          for (const url of blobUrls) {
            URL.revokeObjectURL(url)
          }
          throw error
        }
      }
      session.channel?.send(encodeControl(CONTROL_ACK, session.transferId))
      // Give the ack a moment to flush before tearing the channel down.
      session.ackTimer = window.setTimeout(() => this.finish(session, true), 500)
    } catch {
      this.finish(session, false)
    }
  }

  private sendError(session: Session, message: string): void {
    try {
      session.channel?.send(encodeControl(CONTROL_ERROR, session.transferId, message))
    } catch {
      // Peer already closed.
    }
  }

  // ------------------------------------------------------------------ session

  private newSession(transferId: string, peerId: string, role: 'sender' | 'receiver'): Session {
    const pc = new RTCPeerConnection({ iceServers: this.options.iceServers })
    const session: Session = {
      transferId,
      peerId,
      pc,
      channel: null,
      pendingCandidates: [],
      role,
      settled: false,
      timer: null,
      ackTimer: null,
      resolve: null,
      onProgress: null,
      meta: null,
      files: [],
      chunks: [],
      fileIndex: 0,
      receivedBytes: 0,
    }
    pc.onicecandidate = (event) => {
      if (event.candidate) {
        this.options.sendSignal(peerId, {
          type: 'ice',
          transferId,
          payload: event.candidate.toJSON(),
        })
      }
    }
    pc.onconnectionstatechange = () => {
      if (pc.connectionState === 'failed' || pc.connectionState === 'closed') {
        this.finish(session, false)
      }
    }
    this.sessions.set(transferId, session)
    return session
  }

  private async flushCandidates(session: Session): Promise<void> {
    const queued = session.pendingCandidates.splice(0)
    for (const candidate of queued) {
      await session.pc.addIceCandidate(candidate).catch(() => undefined)
    }
  }

  private finish(session: Session, ok: boolean): void {
    if (session.settled) {
      return
    }
    session.settled = true
    if (session.timer !== null) {
      window.clearTimeout(session.timer)
    }
    if (session.ackTimer !== null) {
      window.clearTimeout(session.ackTimer)
    }
    const resolve = session.resolve
    session.resolve = null
    this.sessions.delete(session.transferId)
    try {
      session.channel?.close()
    } catch {
      // Already closed.
    }
    try {
      session.pc.close()
    } catch {
      // Already closed.
    }
    resolve?.(ok)
  }

  private closeSession(session: Session, ok: boolean): void {
    this.finish(session, ok)
  }
}

function waitForDrain(channel: RTCDataChannel): Promise<void> {
  if (channel.bufferedAmount < HIGH_WATER) {
    return Promise.resolve()
  }
  return new Promise<void>((resolve, reject) => {
    channel.bufferedAmountLowThreshold = LOW_WATER
    const onLow = () => {
      cleanup()
      resolve()
    }
    const onClose = () => {
      cleanup()
      reject(new Error('Data channel closed'))
    }
    const cleanup = () => {
      channel.removeEventListener('bufferedamountlow', onLow)
      channel.removeEventListener('close', onClose)
    }
    channel.addEventListener('bufferedamountlow', onLow)
    channel.addEventListener('close', onClose)
  })
}
