import { describe, expect, it } from 'vitest'
import {
  CONTROL_ACK,
  CONTROL_DONE,
  CONTROL_FILE,
  chunkRanges,
  encodeControl,
  encodeFileStart,
  encodeMeta,
  metaFiles,
  metaTotalBytes,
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

  it('round-trips a multi-file meta frame', () => {
    const raw = encodeMeta({
      transferId: 'abc',
      senderName: 'Desk',
      type: 'FILE',
      createdAt: '2026-01-01T00:00:00Z',
      files: [
        { fileName: 'one.txt', sizeBytes: 12, contentType: 'text/plain' },
        { fileName: 'two.bin', sizeBytes: 34, contentType: 'application/octet-stream' },
      ],
    })
    const parsed = parseControl(raw)
    expect(parsed?.meta?.files).toHaveLength(2)
    expect(metaFiles(parsed!.meta!)).toHaveLength(2)
    expect(metaFiles(parsed!.meta!)[1].fileName).toBe('two.bin')
    expect(metaTotalBytes(parsed!.meta!)).toBe(46)
  })

  it('still accepts a legacy single-file meta frame', () => {
    const parsed = parseControl(
      JSON.stringify({
        kind: 'meta',
        transferId: 'legacy',
        senderName: 'Old Desk',
        type: 'FILE',
        createdAt: '2026-01-01T00:00:00Z',
        fileName: 'old.txt',
        sizeBytes: 5,
        contentType: 'text/plain',
      }),
    )
    expect(parsed?.meta).toBeDefined()
    expect(metaFiles(parsed!.meta!)).toEqual([
      { fileName: 'old.txt', sizeBytes: 5, contentType: 'text/plain' },
    ])
    expect(metaTotalBytes(parsed!.meta!)).toBe(5)
  })

  it('rejects malformed and incomplete frames', () => {
    expect(parseControl('not json')).toBeNull()
    expect(parseControl(JSON.stringify({ kind: 'meta', transferId: 'x', type: 'TEXT' }))).toBeNull()
    expect(parseControl(JSON.stringify({ kind: 'meta', transferId: 'x', type: 'FILE' }))).toBeNull()
    expect(parseControl(JSON.stringify({ transferId: 'x' }))).toBeNull()
    expect(
      parseControl(
        JSON.stringify({
          kind: 'meta',
          transferId: 'x',
          type: 'FILE',
          files: [{ fileName: 'a.txt', sizeBytes: -1 }],
        }),
      ),
    ).toBeNull()
    expect(
      parseControl(
        JSON.stringify({
          kind: 'meta',
          transferId: 'x',
          type: 'FILE',
          files: [{ fileName: '', sizeBytes: 1 }],
        }),
      ),
    ).toBeNull()
  })

  it('round-trips control frames', () => {
    const parsed = parseControl(encodeControl(CONTROL_DONE, 't-1'))
    expect(parsed?.kind).toBe(CONTROL_DONE)
    expect(parsed?.transferId).toBe('t-1')
    const ack = parseControl(encodeControl(CONTROL_ACK, 't-1'))
    expect(ack?.kind).toBe(CONTROL_ACK)
  })

  it('encodes a per-file start frame with its index', () => {
    const parsed = parseControl(encodeFileStart('t-1', 2))
    expect(parsed?.kind).toBe(CONTROL_FILE)
    expect(parsed?.transferId).toBe('t-1')
    expect(parsed?.index).toBe(2)
    expect(parseControl(JSON.stringify({ kind: CONTROL_FILE, transferId: 't-1', index: -1 }))?.index).toBeUndefined()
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
