// Renders the Beam app icons as real PNGs without any image dependency:
// shapes are drawn with 4x supersampling and encoded with node:zlib.
import { deflateSync } from 'node:zlib'
import { mkdirSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const outDir = join(here, '..', 'public', 'icons')
mkdirSync(outDir, { recursive: true })

const INK = [25, 28, 21]
const BONE = [242, 238, 227]
const VERMILION = [228, 87, 46]

/** Draws at scale 4 and averages down for anti-aliasing. */
function render(size, { maskable = false } = {}) {
  const ss = 4
  const n = size * ss
  const pixels = new Float64Array(n * n * 3)
  for (let i = 0; i < n * n; i++) {
    pixels[i * 3] = INK[0]
    pixels[i * 3 + 1] = INK[1]
    pixels[i * 3 + 2] = INK[2]
  }

  // Everything is designed on a 512 grid, scaled into the canvas.
  const scale = n / 512
  const cx = 148
  const cy = 372
  const dotR = 46
  const arcs = [
    { inner: 118, outer: 152, start: -90, end: -18, alpha: 1 },
    { inner: 196, outer: 230, start: -90, end: -18, alpha: 0.55 },
  ]
  // Maskable icons must keep the glyph inside the inner 80% safe zone.
  const inset = maskable ? 0.8 : 1
  const gx = 256
  const gy = 256
  const place = (x, y) => [gx + (x - gx) * inset, gy + (y - gy) * inset]

  const [dcx, dcy] = place(cx, cy)
  const [ocx, ocy] = place(cx, cy)

  const paint = (x, y, color, alpha) => {
    const idx = (y * n + x) * 3
    pixels[idx] = pixels[idx] * (1 - alpha) + color[0] * alpha
    pixels[idx + 1] = pixels[idx + 1] * (1 - alpha) + color[1] * alpha
    pixels[idx + 2] = pixels[idx + 2] * (1 - alpha) + color[2] * alpha
  }

  for (let y = 0; y < n; y++) {
    for (let x = 0; x < n; x++) {
      const px = (x + 0.5) / scale
      const py = (y + 0.5) / scale
      const dx = px - dcx
      const dy = py - dcy
      const dist = Math.hypot(dx, dy)
      if (dist <= dotR * inset) {
        paint(x, y, VERMILION, 1)
        continue
      }
      const angle = (Math.atan2(dy, dx) * 180) / Math.PI
      for (const arc of arcs) {
        const inner = arc.inner * inset
        const outer = arc.outer * inset
        if (dist >= inner && dist <= outer && angle >= arc.start && angle <= arc.end) {
          // Soft rounded caps: fade the last 6 degrees.
          const edge = Math.min(angle - arc.start, arc.end - angle)
          const capAlpha = Math.max(0, Math.min(1, edge / 6))
          paint(x, y, BONE, arc.alpha * capAlpha)
        }
      }
    }
  }

  // Downsample.
  const out = Buffer.alloc(size * size * 3)
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      let r = 0
      let g = 0
      let b = 0
      for (let sy = 0; sy < ss; sy++) {
        for (let sx = 0; sx < ss; sx++) {
          const idx = ((y * ss + sy) * n + (x * ss + sx)) * 3
          r += pixels[idx]
          g += pixels[idx + 1]
          b += pixels[idx + 2]
        }
      }
      const count = ss * ss
      const o = (y * size + x) * 3
      out[o] = Math.round(r / count)
      out[o + 1] = Math.round(g / count)
      out[o + 2] = Math.round(b / count)
    }
  }
  return out
}

const crcTable = (() => {
  const table = new Uint32Array(256)
  for (let n = 0; n < 256; n++) {
    let c = n
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
    table[n] = c >>> 0
  }
  return table
})()

function crc32(buffer) {
  let crc = 0xffffffff
  for (const byte of buffer) crc = crcTable[(crc ^ byte) & 0xff] ^ (crc >>> 8)
  return (crc ^ 0xffffffff) >>> 0
}

function chunk(type, data) {
  const length = Buffer.alloc(4)
  length.writeUInt32BE(data.length)
  const body = Buffer.concat([Buffer.from(type, 'ascii'), data])
  const crc = Buffer.alloc(4)
  crc.writeUInt32BE(crc32(body))
  return Buffer.concat([length, body, crc])
}

function png(size, rgb) {
  const ihdr = Buffer.alloc(13)
  ihdr.writeUInt32BE(size, 0)
  ihdr.writeUInt32BE(size, 4)
  ihdr[8] = 8 // bit depth
  ihdr[9] = 2 // truecolor
  const raw = Buffer.alloc(size * (size * 3 + 1))
  for (let y = 0; y < size; y++) {
    raw[y * (size * 3 + 1)] = 0 // filter: none
    rgb.copy(raw, y * (size * 3 + 1) + 1, y * size * 3, (y + 1) * size * 3)
  }
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0)),
  ])
}

for (const size of [192, 512]) {
  writeFileSync(join(outDir, `icon-${size}.png`), png(size, render(size)))
}
writeFileSync(join(outDir, 'icon-maskable-512.png'), png(512, render(512, { maskable: true })))
console.log('Wrote icons to', outDir)
