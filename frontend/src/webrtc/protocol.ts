/** Control frames travel as JSON strings on the data channel; file bytes as binary frames. */

export const CONTROL_META = 'meta'
export const CONTROL_DONE = 'done'
export const CONTROL_ACK = 'ack'
export const CONTROL_CANCEL = 'cancel'
export const CONTROL_ERROR = 'error'

export interface DirectMeta {
  kind: typeof CONTROL_META
  transferId: string
  senderName: string
  type: 'TEXT' | 'FILE'
  createdAt: string
  text?: string
  fileName?: string
  sizeBytes?: number
  contentType?: string
}

export interface ControlFrame {
  kind: string
  transferId: string
  message?: string
}

export function encodeMeta(meta: Omit<DirectMeta, 'kind'>): string {
  return JSON.stringify({ kind: CONTROL_META, ...meta } satisfies DirectMeta)
}

export function encodeControl(kind: string, transferId: string, message?: string): string {
  return JSON.stringify({ kind, transferId, message } satisfies ControlFrame)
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
      if (meta.type === 'FILE' && typeof meta.fileName !== 'string') {
        return null
      }
      if (typeof meta.sizeBytes === 'number' && meta.sizeBytes > Number.MAX_SAFE_INTEGER) {
        return null
      }
      return { kind: meta.kind, transferId: meta.transferId, meta }
    }
    return {
      kind: parsed.kind,
      transferId: parsed.transferId,
      message: typeof parsed.message === 'string' ? parsed.message : undefined,
    }
  } catch {
    return null
  }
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
