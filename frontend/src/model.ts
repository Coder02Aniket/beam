import type { Transport } from './api/types'

export type SendKind = 'TEXT' | 'FILE'

/**
 * Everything the sender can see about one target. Relay states mirror the
 * server's recipient status; direct states only exist in this browser.
 */
export type DeliveryState =
  | 'queued'
  | 'uploading'
  | 'connecting'
  | 'direct'
  | 'held'
  | 'ready'
  | 'received'
  | 'failed'
  | 'expired'

export interface OutboxTarget {
  deviceId: string
  deviceName: string
  transport: Transport
  status: DeliveryState
  /** 0..1; only meaningful while a file is moving. */
  progress: number
}

export type OutboxPhase = 'sending' | 'complete' | 'partial' | 'failed'

export interface OutboxEntry {
  localId: string
  transferId: string | null
  kind: SendKind
  text?: string
  fileName?: string
  sizeBytes?: number
  contentType?: string
  createdAt: string
  targets: OutboxTarget[]
  phase: OutboxPhase
  error?: string
}

export type InboxState = 'ready' | 'received' | 'expired'

export interface InboxEntry {
  key: string
  transferId: string
  senderName: string
  kind: SendKind
  text?: string
  fileName?: string
  sizeBytes?: number
  contentType?: string
  createdAt: string
  expiresAt: string | null
  transport: Transport
  status: InboxState
  /** True for peer-to-peer items that never reached the relay. */
  direct: boolean
  blobUrl?: string
}

export type NoticeTone = 'ok' | 'error' | 'info'

export interface Notice {
  id: number
  tone: NoticeTone
  message: string
}
