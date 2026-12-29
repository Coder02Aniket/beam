import type { DeviceDto, RecipientStatus } from '../api/types'
import type {
  DeliveryState,
  InboxEntry,
  InboxState,
  OutboxEntry,
  OutboxPhase,
  OutboxTarget,
} from '../model'

export const PENDING_STATES: ReadonlySet<DeliveryState> = new Set([
  'queued',
  'uploading',
  'connecting',
])

export const SUCCESS_STATES: ReadonlySet<DeliveryState> = new Set([
  'direct',
  'ready',
  'held',
  'received',
])

export const FAILURE_STATES: ReadonlySet<DeliveryState> = new Set(['failed', 'expired'])

export function mapRecipientStatus(status: RecipientStatus): DeliveryState {
  switch (status) {
    case 'PENDING':
      return 'held'
    case 'NOTIFIED':
      return 'ready'
    case 'DOWNLOADED':
      return 'received'
    case 'FAILED':
      return 'failed'
    case 'EXPIRED':
      return 'expired'
    default:
      return 'queued'
  }
}

export function mapInboxStatus(status: RecipientStatus): InboxState {
  switch (status) {
    case 'DOWNLOADED':
      return 'received'
    case 'EXPIRED':
    case 'FAILED':
      return 'expired'
    default:
      return 'ready'
  }
}

export function deliveryLabel(state: DeliveryState): string {
  switch (state) {
    case 'queued':
      return 'Queued'
    case 'uploading':
      return 'Uploading'
    case 'connecting':
      return 'Connecting'
    case 'direct':
      return 'Direct'
    case 'held':
      return 'At relay'
    case 'ready':
      return 'Ready'
    case 'received':
      return 'Received'
    case 'failed':
      return 'Failed'
    case 'expired':
      return 'Expired'
    default:
      return 'Working'
  }
}

export function phaseLabel(phase: OutboxPhase): string {
  switch (phase) {
    case 'sending':
      return 'In flight'
    case 'complete':
      return 'Dispatched'
    case 'partial':
      return 'Partly sent'
    case 'failed':
      return 'Failed'
    default:
      return 'Working'
  }
}

export function phaseForTargets(targets: OutboxTarget[]): OutboxPhase {
  if (targets.some((target) => PENDING_STATES.has(target.status))) {
    return 'sending'
  }
  const successes = targets.filter((target) => SUCCESS_STATES.has(target.status)).length
  const failures = targets.filter((target) => FAILURE_STATES.has(target.status)).length
  if (failures > 0 && successes > 0) {
    return 'partial'
  }
  if (failures > 0) {
    return 'failed'
  }
  return 'complete'
}

export function outboxSummary(entry: OutboxEntry): string {
  const delivered = entry.targets.filter((target) => target.status === 'direct').length
  const relayed = entry.targets.filter(
    (target) => target.status === 'ready' || target.status === 'held',
  ).length
  const received = entry.targets.filter((target) => target.status === 'received').length
  const failed = entry.targets.filter(
    (target) => target.status === 'failed' || target.status === 'expired',
  ).length
  const parts: string[] = []
  if (delivered > 0) parts.push(`${delivered} direct`)
  if (relayed > 0) parts.push(`${relayed} at relay`)
  if (received > 0) parts.push(`${received} received`)
  if (failed > 0) parts.push(`${failed} failed`)
  if (parts.length === 0) {
    return entry.targets.length === 1 ? '1 device' : `${entry.targets.length} devices`
  }
  return parts.join(' · ')
}

/**
 * Nearby, online devices get a direct attempt. Everything else is relayed,
 * including large files that exceed the direct-transfer ceiling.
 */
export function partitionTargets(
  devices: DeviceDto[],
  options: {
    supportsDirect: boolean
    maxDirectFileBytes: number
    fileSize?: number
  },
): { direct: DeviceDto[]; relay: DeviceDto[] } {
  const direct: DeviceDto[] = []
  const relay: DeviceDto[] = []
  const tooLarge =
    options.fileSize !== undefined && options.fileSize > options.maxDirectFileBytes
  for (const device of devices) {
    const eligible =
      options.supportsDirect &&
      device.online &&
      device.nearby &&
      !device.self &&
      !tooLarge
    if (eligible) {
      direct.push(device)
    } else {
      relay.push(device)
    }
  }
  return { direct, relay }
}

export function deviceCondition(device: DeviceDto): 'self' | 'nearby' | 'remote' | 'offline' {
  if (device.self) return 'self'
  if (!device.online) return 'offline'
  return device.nearby ? 'nearby' : 'remote'
}

export function sortInbox(entries: InboxEntry[]): InboxEntry[] {
  return [...entries].sort((a, b) => {
    const delta = Date.parse(b.createdAt) - Date.parse(a.createdAt)
    return Number.isNaN(delta) ? 0 : delta
  })
}

export function firstLine(text: string | undefined, max = 96): string {
  if (!text) return ''
  const line = text.split(/\r?\n/).find((part) => part.trim().length > 0) ?? text
  const trimmed = line.trim()
  return trimmed.length > max ? `${trimmed.slice(0, max - 1)}…` : trimmed
}
