export type Transport = 'DIRECT' | 'RELAY'
export type RecipientStatus = 'PENDING' | 'NOTIFIED' | 'DOWNLOADED' | 'FAILED' | 'EXPIRED'
export type TransferType = 'TEXT' | 'FILE'

export interface DeviceDto {
  id: string
  name: string
  online: boolean
  nearby: boolean
  self: boolean
  lastSeen: string
}

export interface RegisterResponse {
  device: DeviceDto
  token: string
  expiresAt: string
}

export interface RecipientDto {
  deviceId: string
  deviceName: string
  transport: Transport
  status: RecipientStatus
  updatedAt: string
}

export interface TransferFileDto {
  id: string
  fileName: string
  sizeBytes: number
  contentType: string
}

export interface TransferDto {
  id: string
  senderDeviceId: string
  senderName: string
  type: TransferType
  textContent: string | null
  /** Legacy first-file view; prefer {@link files}. */
  fileName: string | null
  sizeBytes: number | null
  contentType: string | null
  files: TransferFileDto[]
  createdAt: string
  expiresAt: string
  recipients: RecipientDto[]
}

export interface InboxItemDto {
  transferId: string
  senderDeviceId: string
  senderName: string
  type: TransferType
  textContent: string | null
  /** Legacy first-file view; prefer {@link files}. */
  fileName: string | null
  sizeBytes: number | null
  contentType: string | null
  files: TransferFileDto[]
  createdAt: string
  expiresAt: string
  transport: Transport
  status: RecipientStatus
  updatedAt: string
}

export interface TransferStatusEvent {
  transferId: string
  senderDeviceId: string
  deviceId: string
  transport: Transport
  status: RecipientStatus
  updatedAt: string
}

export interface IceConfig {
  iceServers: RTCIceServer[]
  connectTimeoutMs: number
  chunkSize: number
  maxDirectFileBytes: number
  maxRelayFileBytes: number
  maxTotalFileBytes: number
  maxFilesPerTransfer: number
  maxTextLength: number
  maxTargets: number
}

export interface ApiErrorBody {
  code: string
  message: string
  fieldErrors?: Record<string, string>
}
