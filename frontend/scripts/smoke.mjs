// Browser smoke test for Beam. Drives two isolated Edge contexts against a
// running server (default http://localhost:8080) and exercises presence, relay
// text/files, direct WebRTC, and automatic relay fallback.
//
// Usage: bun run smoke   (server must already be running)
import { chromium } from 'playwright-core'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'

const BASE = process.env.BEAM_BASE_URL ?? 'http://localhost:8080'
const EDGE =
  process.env.MSEDGE_PATH ?? 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe'
const OUT = join(process.cwd(), '..', 'docs', 'screenshots')
mkdirSync(OUT, { recursive: true })
// Unique names make the script rerunnable against a long-lived server.
const RUN_ID = Date.now().toString(36).slice(-4)
const NAME_A = `Desk Alpha ${RUN_ID}`
const NAME_B = `Pocket Beta ${RUN_ID}`

const browser = await chromium.launch({
  executablePath: EDGE,
  headless: true,
  args: ['--disable-gpu'],
})

const contextA = await browser.newContext({
  viewport: { width: 1440, height: 1120 },
  acceptDownloads: true,
})
const contextB = await browser.newContext({
  viewport: { width: 1440, height: 1120 },
  acceptDownloads: true,
})
// Clipboard permissions can only be granted on trustworthy origins; a LAN HTTP
// origin exercises the app's execCommand fallback instead.
const clipboardGrantable =
  BASE.startsWith('https://') || /^http:\/\/(localhost|127\.0\.0\.1|\[::1\])(?::|\/|$)/.test(BASE)
if (clipboardGrantable) {
  await contextB.grantPermissions(['clipboard-read', 'clipboard-write'], { origin: BASE })
}

const pageA = await contextA.newPage()
const pageB = await contextB.newPage()

const failures = []
function watch(page, label) {
  page.on('pageerror', (error) => failures.push(`${label} page error: ${error.message}`))
  page.on('console', (message) => {
    // Chromium warns that COOP is ignored on plain-HTTP LAN origins; this is a
    // browser notice about a header that is only meaningful on HTTPS.
    if (
      message.type() === 'error' &&
      !message.text().startsWith('The Cross-Origin-Opener-Policy header has been ignored')
    ) {
      failures.push(`${label} console error: ${message.text()}`)
    }
  })
}
watch(pageA, 'A')
watch(pageB, 'B')

function step(name) {
  console.log(`\n▶ ${name}`)
}

async function waitFor(predicate, message, timeout = 25_000) {
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    if (await predicate()) return
    await new Promise((resolve) => setTimeout(resolve, 200))
  }
  throw new Error(`Timed out: ${message}`)
}

async function rename(page, name) {
  await page.locator('.device-chip__name').click()
  await page.locator('#device-name').fill(name)
  await page.getByRole('button', { name: 'Save device name' }).click()
  await page.locator('.device-chip__name').filter({ hasText: name }).waitFor()
}

async function waitForPeer(page, name) {
  await page
    .locator('.device-card')
    .filter({ hasText: name })
    .locator('.badge--nearby')
    .waitFor({ timeout: 25_000 })
}

async function selectTarget(page, name) {
  const card = page.locator('.device-card').filter({ hasText: name })
  if ((await card.getAttribute('data-selected')) !== 'true') {
    await card.click()
  }
  await page
    .locator('.device-card[data-selected="true"]')
    .filter({ hasText: name })
    .waitFor({ timeout: 5_000 })
}

async function sendNote(page, text) {
  await page.getByRole('button', { name: 'Note', exact: true }).click()
  await page.locator('#dispatch-text').fill(text)
  await page.locator('.btn--send').click()
}

async function sendFiles(page, files) {
  await page.getByRole('button', { name: 'Files', exact: true }).click()
  await page.locator('#dispatch-file').setInputFiles(
    files.map(({ name, contents }) => ({
      name,
      mimeType: 'text/plain',
      buffer: Buffer.from(contents),
    })),
  )
  await page.locator('.btn--send').click()
}

async function sendFile(page, name, contents) {
  await sendFiles(page, [{ name, contents }])
}

try {
  step('Load both devices')
  await Promise.all([pageA.goto(BASE), pageB.goto(BASE)])
  await pageA.locator('.device-chip__name').waitFor({ timeout: 25_000 })
  await pageB.locator('.device-chip__name').waitFor({ timeout: 25_000 })
  console.log('both devices registered')

  step('Rename and presence')
  await rename(pageA, NAME_A)
  await rename(pageB, NAME_B)
  await waitForPeer(pageA, NAME_B)
  await waitForPeer(pageB, NAME_A)
  console.log('presence and nearby badges reached both boards')

  step('Relay and direct send of a note')
  await selectTarget(pageA, NAME_B)
  const directNote = `direct-note-${Date.now()}`
  await sendNote(pageA, directNote)
  const directInbox = pageB.locator('.inbox-item').filter({ hasText: directNote })
  await directInbox.locator('.transport--direct').waitFor({ timeout: 20_000 })
  await pageA
    .locator('.outbox-item')
    .filter({ hasText: directNote })
    .locator('.delivery--direct')
    .waitFor({ timeout: 20_000 })
  console.log('note arrived over the data channel')

  step('Direct file')
  const directFile = `beam-direct-${Date.now()}.txt`
  await sendFile(pageA, directFile, 'direct file payload')
  const directFileInbox = pageB.locator('.inbox-item').filter({ hasText: directFile })
  await directFileInbox.locator('.transport--direct').waitFor({ timeout: 20_000 })
  await directFileInbox.getByRole('link', { name: `Save ${directFile}` }).waitFor({ timeout: 20_000 })
  await pageA
    .locator('.outbox-item')
    .filter({ hasText: directFile })
    .locator('.delivery--direct')
    .waitFor({ timeout: 20_000 })
  console.log('file arrived over the data channel')

  step('Direct failure falls back to the relay without a re-upload')
  await pageB.evaluate(() => {
    window.__beamRealRtc = window.RTCPeerConnection
    window.RTCPeerConnection = function BlockedPeerConnection() {
      throw new Error('blocked for the fallback test')
    }
  })
  const fallbackNote = `fallback-note-${Date.now()}`
  await sendNote(pageA, fallbackNote)
  const fallbackOutbox = pageA.locator('.outbox-item').filter({ hasText: fallbackNote })
  await fallbackOutbox.locator('.transport--relay').waitFor({ timeout: 25_000 })
  await fallbackOutbox.locator('.delivery--ready').waitFor({ timeout: 25_000 })
  const fallbackInbox = pageB.locator('.inbox-item').filter({ hasText: fallbackNote })
  await fallbackInbox.locator('.transport--relay').waitFor({ timeout: 25_000 })
  await pageB.evaluate(() => {
    window.RTCPeerConnection = window.__beamRealRtc
  })
  console.log('timed-out direct attempt landed on the relay')

  step('Relay file and download')
  await pageA.evaluate(() => {
    window.__beamRealRtc = window.RTCPeerConnection
    window.RTCPeerConnection = undefined
  })
  const relayFile = `beam-relay-${Date.now()}.txt`
  await sendFile(pageA, relayFile, 'relay file payload')
  const relayFileInbox = pageB.locator('.inbox-item').filter({ hasText: relayFile })
  await relayFileInbox.locator('.transport--relay').waitFor({ timeout: 25_000 })
  await pageA
    .locator('.outbox-item')
    .filter({ hasText: relayFile })
    .locator('.transport--relay')
    .waitFor({ timeout: 25_000 })
  await pageA.evaluate(() => {
    window.RTCPeerConnection = window.__beamRealRtc
  })

  await pageB.evaluate(() => {
    window.showSaveFilePicker = undefined
  })
  const downloadPromise = pageB.waitForEvent('download', { timeout: 20_000 })
  await relayFileInbox.getByRole('button', { name: `Download ${relayFile}` }).click()
  const download = await downloadPromise
  if (download.suggestedFilename() !== relayFile) {
    throw new Error(`unexpected download name: ${download.suggestedFilename()}`)
  }
  await relayFileInbox.locator('.received-stamp').waitFor({ timeout: 15_000 })
  await pageA
    .locator('.outbox-item')
    .filter({ hasText: relayFile })
    .locator('.delivery--received')
    .waitFor({ timeout: 15_000 })
  console.log('relay file downloaded and the sender saw the receipt')

  step('Relay multi-file and download all')
  await pageA.evaluate(() => {
    window.__beamRealRtc = window.RTCPeerConnection
    window.RTCPeerConnection = undefined
  })
  const multiOne = `beam-multi-one-${Date.now()}.txt`
  const multiTwo = `beam-multi-two-${Date.now()}.txt`
  await sendFiles(pageA, [
    { name: multiOne, contents: 'first relay file payload' },
    { name: multiTwo, contents: 'second relay file payload' },
  ])
  const multiInbox = pageB.locator('.inbox-item').filter({ hasText: multiTwo })
  await multiInbox.locator('.transport--relay').waitFor({ timeout: 25_000 })
  await pageA.evaluate(() => {
    window.RTCPeerConnection = window.__beamRealRtc
  })
  const downloads = []
  pageB.on('download', (item) => downloads.push(item.suggestedFilename()))
  const downloadAll = multiInbox.getByRole('button', { name: 'Download all (2)' })
  await downloadAll.click()
  await waitFor(
    async () => downloads.length === 2,
    'both multi-file downloads to start',
    20_000,
  )
  const names = [...downloads].sort()
  if (names[0] !== [multiOne, multiTwo].sort()[0] || names[1] !== [multiOne, multiTwo].sort()[1]) {
    throw new Error(`unexpected multi-file download names: ${downloads.join(', ')}`)
  }
  await multiInbox.locator('.received-stamp').waitFor({ timeout: 15_000 })
  await pageA
    .locator('.outbox-item')
    .filter({ hasText: multiTwo })
    .locator('.delivery--received')
    .waitFor({ timeout: 15_000 })
  console.log('multi-file relay transfer downloaded and receipt reached the sender')

  step('Copy a note acknowledges the sender')
  await fallbackInbox.getByRole('button', { name: 'Copy' }).click()
  await fallbackInbox.locator('.received-stamp').waitFor({ timeout: 15_000 })
  await fallbackOutbox.locator('.delivery--received').waitFor({ timeout: 15_000 })
  console.log('copy acknowledgement reached the sender')

  step('Screenshots and mobile reflow')
  await pageA.screenshot({ path: join(OUT, 'desktop.png'), fullPage: true })
  await pageA.emulateMedia({ colorScheme: 'dark' })
  await pageA.waitForTimeout(300)
  await pageA.screenshot({ path: join(OUT, 'desktop-dark.png'), fullPage: true })
  await pageA.emulateMedia({ colorScheme: 'light' })

  for (const width of [390, 320]) {
    await pageB.setViewportSize({ width, height: 844 })
    await pageB.waitForTimeout(400)
    const overflow = await pageB.evaluate(
      () => document.documentElement.scrollWidth - window.innerWidth,
    )
    if (overflow > 1) {
      throw new Error(`layout at ${width}px overflows horizontally by ${overflow}px`)
    }
    await pageB.screenshot({
      path: join(OUT, width === 390 ? 'mobile.png' : 'mobile-320.png'),
      fullPage: true,
    })
  }
  await pageB.emulateMedia({ colorScheme: 'dark' })
  await pageB.setViewportSize({ width: 390, height: 844 })
  await pageB.waitForTimeout(300)
  await pageB.screenshot({ path: join(OUT, 'mobile-dark.png'), fullPage: true })
  await pageB.emulateMedia({ colorScheme: 'light' })
  console.log('screenshots written to docs/screenshots')

  if (failures.length > 0) {
    throw new Error(`browser errors:\n${failures.join('\n')}`)
  }
  console.log('\nAll browser checks passed.')
} catch (error) {
  console.error('\nSmoke test failed:', error)
  await pageA.screenshot({ path: join(OUT, 'failure-a.png'), fullPage: true }).catch(() => {})
  await pageB.screenshot({ path: join(OUT, 'failure-b.png'), fullPage: true }).catch(() => {})
  if (failures.length > 0) {
    console.error(failures.join('\n'))
  }
  process.exitCode = 1
} finally {
  await browser.close()
}
