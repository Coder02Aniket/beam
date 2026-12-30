import { describe, expect, it } from 'vitest'
import type { DeviceDto } from '../api/types'
import type { OutboxTarget } from '../model'
import {
  deviceCondition,
  mapInboxStatus,
  mapRecipientStatus,
  outboxSummary,
  partitionTargets,
  phaseForTargets,
  sortInbox,
} from './delivery'

function device(overrides: Partial<DeviceDto>): DeviceDto {
  return {
    id: 'device-1',
    name: 'Desk',
    online: true,
    nearby: true,
    self: false,
    lastSeen: '2026-01-01T00:00:00Z',
    ...overrides,
  }
}

function target(overrides: Partial<OutboxTarget>): OutboxTarget {
  return {
    deviceId: 'device-1',
    deviceName: 'Desk',
    transport: 'DIRECT',
    status: 'connecting',
    progress: 0,
    ...overrides,
  }
}

describe('recipient status mapping', () => {
  it('maps relay delivery states', () => {
    expect(mapRecipientStatus('PENDING')).toBe('held')
    expect(mapRecipientStatus('NOTIFIED')).toBe('ready')
    expect(mapRecipientStatus('DOWNLOADED')).toBe('received')
    expect(mapRecipientStatus('FAILED')).toBe('failed')
    expect(mapRecipientStatus('EXPIRED')).toBe('expired')
  })

  it('maps inbox states without treating pending as unreadable', () => {
    expect(mapInboxStatus('PENDING')).toBe('ready')
    expect(mapInboxStatus('NOTIFIED')).toBe('ready')
    expect(mapInboxStatus('DOWNLOADED')).toBe('received')
    expect(mapInboxStatus('EXPIRED')).toBe('expired')
  })
})

describe('phaseForTargets', () => {
  it('stays in flight while any target is pending', () => {
    expect(
      phaseForTargets([target({ status: 'direct' }), target({ status: 'connecting' })]),
    ).toBe('sending')
  })

  it('reports complete, partial and failed outcomes', () => {
    expect(phaseForTargets([target({ status: 'direct' }), target({ status: 'ready' })])).toBe(
      'complete',
    )
    expect(phaseForTargets([target({ status: 'direct' }), target({ status: 'failed' })])).toBe(
      'partial',
    )
    expect(phaseForTargets([target({ status: 'expired' })])).toBe('failed')
  })
})

describe('partitionTargets', () => {
  it('only sends directly to online nearby devices that support it', () => {
    const devices = [
      device({ id: 'near', nearby: true, online: true }),
      device({ id: 'remote', nearby: false, online: true }),
      device({ id: 'offline', nearby: true, online: false }),
      device({ id: 'self', self: true }),
    ]
    const result = partitionTargets(devices, {
      supportsDirect: true,
      maxDirectFileBytes: 100,
    })
    expect(result.direct.map((item) => item.id)).toEqual(['near'])
    expect(result.relay.map((item) => item.id)).toEqual(['remote', 'offline', 'self'])
  })

  it('relays everything when the file is above the direct ceiling', () => {
    const result = partitionTargets([device({ id: 'near' })], {
      supportsDirect: true,
      maxDirectFileBytes: 100,
      fileSize: 101,
    })
    expect(result.direct).toHaveLength(0)
    expect(result.relay.map((item) => item.id)).toEqual(['near'])
  })

  it('relays everything when WebRTC is unavailable', () => {
    const result = partitionTargets([device({ id: 'near' })], {
      supportsDirect: false,
      maxDirectFileBytes: 100,
    })
    expect(result.direct).toHaveLength(0)
    expect(result.relay.map((item) => item.id)).toEqual(['near'])
  })
})

describe('outboxSummary', () => {
  it('describes mixed delivery outcomes', () => {
    const summary = outboxSummary({
      localId: 'local',
      transferId: 'transfer',
      kind: 'TEXT',
      createdAt: '2026-01-01T00:00:00Z',
      phase: 'partial',
      targets: [
        target({ status: 'direct', transport: 'DIRECT' }),
        target({ deviceId: 'two', status: 'ready', transport: 'RELAY' }),
        target({ deviceId: 'three', status: 'failed', transport: 'RELAY' }),
      ],
    })
    expect(summary).toBe('1 direct · 1 at relay · 1 failed')
  })
})

describe('deviceCondition and inbox sort', () => {
  it('labels the board', () => {
    expect(deviceCondition(device({ self: true }))).toBe('self')
    expect(deviceCondition(device({ nearby: true, online: true }))).toBe('nearby')
    expect(deviceCondition(device({ nearby: false, online: true }))).toBe('remote')
    expect(deviceCondition(device({ online: false }))).toBe('offline')
  })

  it('orders newest first without mutating the input', () => {
    const older = {
      key: 'a',
      transferId: 'a',
      senderName: 'A',
      kind: 'TEXT' as const,
      files: [],
      createdAt: '2026-01-01T00:00:00Z',
      expiresAt: null,
      transport: 'RELAY' as const,
      status: 'ready' as const,
      direct: false,
    }
    const newer = { ...older, key: 'b', transferId: 'b', createdAt: '2026-01-02T00:00:00Z' }
    const input = [older, newer]
    expect(sortInbox(input).map((item) => item.key)).toEqual(['b', 'a'])
    expect(input[0]).toBe(older)
  })
})
