import assert from 'node:assert/strict'
import test from 'node:test'
import { fetchReleases } from '../.vitepress/lib/fetch-releases.ts'
import { RELEASES_API } from '../.vitepress/lib/releases.ts'

const MAX_BYTES = 1024 * 1024
const encoder = new TextEncoder()
const fixture = [{
  tag_name: 'v1.0.0-alpha32+sig',
  draft: false,
  prerelease: true,
  assets: [],
}]

function signal() {
  return new AbortController().signal
}

function trackedResponse(chunks: Uint8Array[], init: ResponseInit = {}, close = true) {
  let cancelled = 0
  let index = 0
  const body = new ReadableStream<Uint8Array>({
    pull(controller) {
      if (index < chunks.length) controller.enqueue(chunks[index++])
      else if (close) controller.close()
    },
    cancel() { cancelled++ },
  })
  const response = new Response(body, init)
  return { response, body, cancellations: () => cancelled }
}

function assertFriendly(error: unknown): boolean {
  assert.ok(error instanceof Error)
  assert.match(error.message, /GitHub Releases/)
  assert.doesNotMatch(error.message, /https?:|PRIVATE|server-secret|<html>/i)
  assert.equal(error.cause, undefined)
  return true
}

test('fetches alpha releases with a fixed public URL and hardened GET options', async (t) => {
  const abortSignal = signal()
  const tracked = trackedResponse([encoder.encode(JSON.stringify(fixture))])
  const mocked = t.mock.method(globalThis, 'fetch', async (input: Parameters<typeof fetch>[0], init?: Parameters<typeof fetch>[1]) => {
    assert.equal(input, RELEASES_API)
    assert.deepEqual(init, {
      method: 'GET', credentials: 'omit', redirect: 'error',
      referrerPolicy: 'no-referrer', cache: 'no-store', signal: abortSignal,
    })
    return tracked.response
  })
  const result = await fetchReleases(abortSignal)
  assert.equal(result[0].tag, 'v1.0.0-alpha32+sig')
  assert.equal(result[0].prerelease, true)
  assert.equal(mocked.mock.callCount(), 1)
  assert.equal(tracked.body.locked, false)
  assert.equal(tracked.cancellations(), 0)
})

test('rejects HTTP failures without disclosing response text and cancels bodies', async (t) => {
  for (const status of [301, 403, 404, 429, 500]) {
    const tracked = trackedResponse([encoder.encode('server-secret PRIVATE https://evil.test')], { status }, false)
    t.mock.method(globalThis, 'fetch', async () => tracked.response)
    await assert.rejects(fetchReleases(signal()), assertFriendly)
    assert.equal(tracked.cancellations(), 1)
    assert.equal(tracked.body.locked, false)
  }
})

test('rejects an already redirected successful response defensively', async (t) => {
  const tracked = trackedResponse([encoder.encode(JSON.stringify(fixture))], {}, false)
  Object.defineProperty(tracked.response, 'redirected', { value: true })
  t.mock.method(globalThis, 'fetch', async () => tracked.response)
  await assert.rejects(fetchReleases(signal()), assertFriendly)
  assert.equal(tracked.cancellations(), 1)
})

test('rejects non-array JSON, malformed JSON and empty/unrecognized/draft-only arrays', async (t) => {
  for (const value of ['{}', 'null', '"PRIVATE"', '[]', '[{}]', JSON.stringify([{ ...fixture[0], draft: true }]), '<html>server-secret</html>', '{"PRIVATE":', '']) {
    const tracked = trackedResponse([encoder.encode(value)])
    t.mock.method(globalThis, 'fetch', async () => tracked.response)
    await assert.rejects(fetchReleases(signal()), assertFriendly)
    assert.equal(tracked.body.locked, false)
  }
})

test('reports no recognizable public releases distinctly, without requiring an APK', async (t) => {
  t.mock.method(globalThis, 'fetch', async () => new Response('[]'))
  await assert.rejects(fetchReleases(signal()), /暂无可识别的公开发布/)
  t.mock.method(globalThis, 'fetch', async () => new Response(JSON.stringify(fixture)))
  assert.equal((await fetchReleases(signal()))[0].assets.length, 0)
})

test('rejects a missing response body', async (t) => {
  t.mock.method(globalThis, 'fetch', async () => new Response(null, { status: 204 }))
  await assert.rejects(fetchReleases(signal()), /发布信息为空/)
})

test('rejects advertised oversized responses before consuming their streams', async (t) => {
  const tracked = trackedResponse([], { headers: { 'content-length': String(MAX_BYTES + 1) } }, false)
  t.mock.method(globalThis, 'fetch', async () => tracked.response)
  await assert.rejects(fetchReleases(signal()), /超过大小限制/)
  assert.equal(tracked.cancellations(), 1)
  assert.equal(tracked.body.locked, false)
})

test('enforces actual streamed byte limits with absent, false-small and invalid lengths', async (t) => {
  for (const advertisedLength of [null, '1', 'nonsense', '-1']) {
    const headers = new Headers()
    if (advertisedLength !== null) headers.set('content-length', advertisedLength)
    const tracked = trackedResponse([new Uint8Array(MAX_BYTES), new Uint8Array(1)], { headers }, false)
    t.mock.method(globalThis, 'fetch', async () => tracked.response)
    await assert.rejects(fetchReleases(signal()), /超过大小限制/)
    assert.equal(tracked.cancellations(), 1)
    assert.equal(tracked.body.locked, false)
  }
})

test('accepts exactly 1 MiB and joins split multibyte UTF-8 correctly', async (t) => {
  const body = encoder.encode(JSON.stringify([{ ...fixture[0], name: '发布' }]))
  const padded = new Uint8Array(MAX_BYTES).fill(32)
  padded.set(body)
  const splitAt = body.indexOf(0xe5) + 1
  assert.ok(splitAt > 0)
  const tracked = trackedResponse([padded.subarray(0, splitAt), padded.subarray(splitAt)])
  t.mock.method(globalThis, 'fetch', async () => tracked.response)
  assert.equal((await fetchReleases(signal()))[0].name, '发布')
  assert.equal(tracked.body.locked, false)
})

test('counts UTF-8 bytes rather than decoded character count', async (t) => {
  const tracked = trackedResponse([encoder.encode('发'.repeat(Math.ceil(MAX_BYTES / 3)))], {}, false)
  t.mock.method(globalThis, 'fetch', async () => tracked.response)
  await assert.rejects(fetchReleases(signal()), /超过大小限制/)
  assert.equal(tracked.cancellations(), 1)
})

test('rejects invalid UTF-8 instead of silently replacing bytes', async (t) => {
  t.mock.method(globalThis, 'fetch', async () => new Response(new Uint8Array([0xff])))
  await assert.rejects(fetchReleases(signal()), /格式无效/)
})

test('sanitizes network failures and redirect rejection messages', async (t) => {
  for (const error of [new TypeError('PRIVATE https://evil.test/redirect'), new Error('server-secret')]) {
    t.mock.method(globalThis, 'fetch', async () => { throw error })
    await assert.rejects(fetchReleases(signal()), assertFriendly)
  }
})

test('does not fetch when the caller signal is already aborted', async (t) => {
  const controller = new AbortController()
  const reason = new DOMException('caller cancelled', 'AbortError')
  controller.abort(reason)
  const mocked = t.mock.method(globalThis, 'fetch', async () => { throw new Error('must not fetch') })
  await assert.rejects(fetchReleases(controller.signal), (error) => error === reason)
  assert.equal(mocked.mock.callCount(), 0)
})

test('passes through caller aborts while fetching without exposing remote errors', async (t) => {
  const controller = new AbortController()
  const reason = new DOMException('caller timeout', 'AbortError')
  t.mock.method(globalThis, 'fetch', async (_input: Parameters<typeof fetch>[0], init?: Parameters<typeof fetch>[1]) => {
    assert.equal(init?.signal, controller.signal)
    controller.abort(reason)
    throw new Error('PRIVATE https://api.example.test')
  })
  await assert.rejects(fetchReleases(controller.signal), (error) => error === reason)
})

test('cancels and unlocks an unconsumed response if aborted as fetch resolves', async (t) => {
  const controller = new AbortController()
  const tracked = trackedResponse([], {}, false)
  t.mock.method(globalThis, 'fetch', async () => {
    controller.abort()
    return tracked.response
  })
  await assert.rejects(fetchReleases(controller.signal), { name: 'AbortError' })
  assert.equal(tracked.cancellations(), 1)
  assert.equal(tracked.body.locked, false)
})

test('aborting a pending stream read cancels it and releases its reader', async (t) => {
  const controller = new AbortController()
  let pulled!: () => void
  const started = new Promise<void>((resolve) => { pulled = resolve })
  let cancellations = 0
  const body = new ReadableStream<Uint8Array>({
    pull() { pulled() },
    cancel() { cancellations++ },
  })
  t.mock.method(globalThis, 'fetch', async () => new Response(body))
  const pending = fetchReleases(controller.signal)
  await started
  assert.equal(body.locked, true)
  controller.abort()
  await assert.rejects(pending, { name: 'AbortError' })
  assert.equal(cancellations, 1)
  assert.equal(body.locked, false)
})

test('reader errors are sanitized and always release the lock', async (t) => {
  const body = new ReadableStream<Uint8Array>({
    pull(controller) { controller.error(new Error('server-secret https://evil.test')) },
  })
  t.mock.method(globalThis, 'fetch', async () => new Response(body))
  await assert.rejects(fetchReleases(signal()), assertFriendly)
  assert.equal(body.locked, false)
})
