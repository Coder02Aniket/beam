import { describe, expect, it } from 'vitest'
import {
  CONTROL_ACK,
  CONTROL_DONE,
  chunkRanges,
  encodeControl,
  encodeMeta,
  parseControl,
} from './protocol'

describe('data channel protocol', () => {
  it('round-trips a text meta frame', () => {
    const raw = encodeMeta({
      transferId: 'abc',
      senderName: 'Desk',
      type: 'TEXT',
      createdAt: '2026-01-01T00:00:00Z',
      text: 'hello',
    })
    const parsed = parseControl(raw)
    expect(parsed?.kind).toBe('meta')
    expect(parsed?.meta?.text).toBe('hello')
    expect(parsed?.meta?.senderName).toBe('Desk')
  })

  it('rejects malformed and incomplete frames', () => {
    expect(parseControl('not json')).toBeNull()
    expect(parseControl(JSON.stringify({ kind: 'meta', transferId: 'x', type: 'TEXT' }))).toBeNull()
    expect(parseControl(JSON.stringify({ kind: 'meta', transferId: 'x', type: 'FILE' }))).toBeNull()
    expect(parseControl(JSON.stringify({ transferId: 'x' }))).toBeNull()
  })

  it('round-trips control frames', () => {
    const parsed = parseControl(encodeControl(CONTROL_DONE, 't-1'))
    expect(parsed?.kind).toBe(CONTROL_DONE)
    expect(parsed?.transferId).toBe('t-1')
    const ack = parseControl(encodeControl(CONTROL_ACK, 't-1'))
    expect(ack?.kind).toBe(CONTROL_ACK)
  })

  it('splits a file into ordered, exact ranges', () => {
    expect(chunkRanges(10, 4)).toEqual([
      { start: 0, end: 4 },
      { start: 4, end: 8 },
      { start: 8, end: 10 },
    ])
    expect(chunkRanges(8, 4)).toEqual([
      { start: 0, end: 4 },
      { start: 4, end: 8 },
    ])
    expect(chunkRanges(0, 4)).toEqual([])
    expect(chunkRanges(3, 4096)).toEqual([{ start: 0, end: 3 }])
    expect(() => chunkRanges(3, 0)).toThrow()
  })
})
