/** Control frames travel as JSON strings on the data channel; file bytes as binary frames. */

export const CONTROL_META = 'meta'
export const CONTROL_FILE = 'file'
export const CONTROL_DONE = 'done'
export const CONTROL_ACK = 'ack'
export const CONTROL_CANCEL = 'cancel'
export const CONTROL_ERROR = 'error'

/** Upper bound accepted from a peer, independent of the sender's configured limit. */
export const MAX_DIRECT_FILES = 64

export interface DirectFileMeta {
  fileName: string
  sizeBytes: number
  contentType?: string
}

export interface DirectMeta {
  kind: typeof CONTROL_META
  transferId: string
  senderName: string
  type: 'TEXT' | 'FILE'
  createdAt: string
  text?: string
  /** Multi-file payload. New senders always populate this for FILE transfers. */
  files?: DirectFileMeta[]
  /** Legacy single-file fields, still accepted from older peers. */
  fileName?: string
  sizeBytes?: number
  contentType?: string
}

export interface ControlFrame {
  kind: string
  transferId: string
  message?: string
  /** Zero-based file index for CONTROL_FILE frames. */
  index?: number
}

export function encodeMeta(meta: Omit<DirectMeta, 'kind'>): string {
  return JSON.stringify({ kind: CONTROL_META, ...meta } satisfies DirectMeta)
}

export function encodeControl(kind: string, transferId: string, message?: string): string {
  return JSON.stringify({ kind, transferId, message } satisfies ControlFrame)
}

export function encodeFileStart(transferId: string, index: number): string {
  return JSON.stringify({ kind: CONTROL_FILE, transferId, index } satisfies ControlFrame)
}

/** File metadata list from a new multi-file meta or a legacy single-file meta. */
export function metaFiles(meta: DirectMeta): DirectFileMeta[] {
  if (Array.isArray(meta.files) && meta.files.length > 0) {
    return meta.files
  }
  if (typeof meta.fileName === 'string') {
    return [
      {
        fileName: meta.fileName,
        sizeBytes: typeof meta.sizeBytes === 'number' ? meta.sizeBytes : 0,
        contentType: meta.contentType,
      },
    ]
  }
  return []
}

/**
 * Expected byte length per file. Legacy metadata without sizeBytes yields null
 * so the receiver can skip the length check instead of rejecting the file.
 */
export function expectedFileSizes(meta: DirectMeta): Array<number | null> {
  if (Array.isArray(meta.files) && meta.files.length > 0) {
    return meta.files.map((file) => file.sizeBytes)
  }
  return [typeof meta.sizeBytes === 'number' ? meta.sizeBytes : null]
}

export function metaTotalBytes(meta: DirectMeta): number {
  return expectedFileSizes(meta).reduce<number>((sum, size) => sum + (size ?? 0), 0)
}

export function parseControl(raw: string): (ControlFrame & { meta?: DirectMeta }) | null {
  try {
    const parsed = JSON.parse(raw) as Record<string, unknown>
    if (typeof parsed.kind !== 'string' || typeof parsed.transferId !== 'string') {
      return null
    }
    if (parsed.kind === CONTROL_META) {
      const meta = parsed as unknown as DirectMeta
      if (meta.type !== 'TEXT' && meta.type !== 'FILE') {
        return null
      }
      if (meta.type === 'TEXT' && typeof meta.text !== 'string') {
        return null
      }
      if (meta.type === 'FILE') {
        const hasFiles = Array.isArray(meta.files) && meta.files.length > 0
        const hasLegacy = typeof meta.fileName === 'string' && meta.fileName.length > 0
        if (!hasFiles && !hasLegacy) {
          return null
        }
        if (hasFiles) {
          const files = meta.files as unknown[]
          if (files.length > MAX_DIRECT_FILES) {
            return null
          }
          for (const file of files) {
            if (!file || typeof file !== 'object') {
              return null
            }
            const candidate = file as Record<string, unknown>
            if (typeof candidate.fileName !== 'string' || candidate.fileName.length === 0) {
              return null
            }
            if (!isValidSize(candidate.sizeBytes)) {
              return null
            }
            if (candidate.contentType !== undefined && typeof candidate.contentType !== 'string') {
              return null
            }
          }
        } else if (meta.sizeBytes !== undefined && !isValidSize(meta.sizeBytes)) {
          return null
        }
      }
      return { kind: meta.kind, transferId: meta.transferId, meta }
    }
    const frame: ControlFrame = {
      kind: parsed.kind,
      transferId: parsed.transferId,
      message: typeof parsed.message === 'string' ? parsed.message : undefined,
    }
    if (
      typeof parsed.index === 'number' &&
      Number.isInteger(parsed.index) &&
      parsed.index >= 0
    ) {
      frame.index = parsed.index
    }
    return frame
  } catch {
    return null
  }
}

function isValidSize(value: unknown): value is number {
  return (
    typeof value === 'number' &&
    Number.isFinite(value) &&
    value >= 0 &&
    value <= Number.MAX_SAFE_INTEGER
  )
}

/** Byte ranges for chunked sending, e.g. total 10 with chunk 4 gives [0,4), [4,8), [8,10). */
export function chunkRanges(total: number, chunkSize: number): Array<{ start: number; end: number }> {
  if (chunkSize <= 0) {
    throw new Error('chunkSize must be positive')
  }
  const ranges: Array<{ start: number; end: number }> = []
  for (let start = 0; start < total; start += chunkSize) {
    ranges.push({ start, end: Math.min(start + chunkSize, total) })
  }
  return ranges
}

export function isControlFrame(data: unknown): data is string {
  return typeof data === 'string'
}
