import assert from 'node:assert/strict'
import test from 'node:test'
import {
  DOWNLOAD_SOURCES, MIRROR_SOURCES, PROBE_TARGET, PROBE_TIMEOUT_MS,
  getDownloadUrl, probeMirror,
} from '../.vitepress/lib/mirrors.ts'
import { RELEASES_URL, type Architecture, type ReleaseAsset, type Variant } from '../.vitepress/lib/releases.ts'

const TAG = 'v1.0.0-alpha32+sig'
const PREFIXES = {
  github: '',
  v4: 'https://v4.gh-proxy.org/',
  v6: 'https://v6.gh-proxy.org/',
  us: 'https://github.cnxiaobai.com/',
} as const

function asset(architecture: Architecture = 'arm64-v8a', variant: Variant = 'standard'): ReleaseAsset {
  const name = `AnythingMobile-${TAG.slice(1)}-${architecture}${variant === 'offline' ? '_offline' : ''}.apk`
  return { name, size: 10_000_000, architecture, variant, url: `${RELEASES_URL}/download/${encodeURIComponent(TAG)}/${encodeURIComponent(name)}` }
}

function signal() { return new AbortController().signal }

test('download sources are an explicit official source and three fixed mirror prefixes', () => {
  assert.deepEqual(DOWNLOAD_SOURCES.map(({ id, prefix }) => [id, prefix]), Object.entries(PREFIXES))
  assert.deepEqual(MIRROR_SOURCES.map(source => source.id), ['v4', 'v6', 'us'])
  assert.equal(PROBE_TARGET, 'https://raw.githubusercontent.com/masgzy/AnythingMobile/main/LICENSE')
  assert.equal(PROBE_TIMEOUT_MS, 5_000)
})

test('wraps only validated official APK URLs, preserving +sig encoding for every architecture and variant', () => {
  for (const architecture of ['universal', 'arm64-v8a', 'armeabi-v7a', 'x86_64'] as const) {
    for (const variant of ['standard', 'offline'] as const) {
      const selected = asset(architecture, variant)
      for (const [id, prefix] of Object.entries(PREFIXES)) {
        assert.equal(getDownloadUrl(selected, id), prefix + selected.url)
        assert.equal(getDownloadUrl(selected, id)?.match(/%2Bsig/g)?.length, 2)
        assert.ok(!getDownloadUrl(selected, id)?.includes('%252B'))
      }
    }
  }
})

test('rejects arbitrary sources without treating them as user-supplied proxy prefixes', () => {
  for (const id of ['', 'unknown', 'GitHub', '__proto__', 'constructor', 'https://evil.test/', 'v4/']) {
    assert.equal(getDownloadUrl(asset(), id), null, id)
  }
})

test('rejects hostile domains, local addresses, schemes, credentials, ports and repository paths', () => {
  const selected = asset()
  const bad = [
    selected.url.replace('https:', 'http:'),
    selected.url.replace('github.com', 'evil.test'),
    selected.url.replace('github.com', 'github.com.evil.test'),
    selected.url.replace('github.com', 'github.com@evil.test'),
    selected.url.replace('github.com', 'evil.test@github.com'),
    selected.url.replace('github.com', 'github.com:443'),
    selected.url.replace('github.com', 'github.com:8443'),
    selected.url.replace('github.com', '127.0.0.1'),
    selected.url.replace('github.com', '[::1]'),
    selected.url.replace('github.com', '192.168.1.1'),
    selected.url.replace('github.com', '169.254.169.254'),
    selected.url.replace('/masgzy/', '/attacker/'),
    selected.url.replace('/AnythingMobile/', '/OtherRepo/'),
    selected.url.replace('https://', '//'),
    'javascript:alert(1)', 'data:application/vnd.android.package-archive;base64,AA==',
    PREFIXES.v4 + selected.url,
  ]
  for (const url of bad) {
    for (const id of Object.keys(PREFIXES)) assert.equal(getDownloadUrl({ ...selected, url }, id), null, `${id}: ${url}`)
  }
})

test('revalidates canonical paths, encoded tags, exact APK filenames and typed metadata', () => {
  const selected = asset()
  const bad = [
    `${selected.url}?download=1`, `${selected.url}#fragment`, `${selected.url}?`, `${selected.url}#`,
    ` ${selected.url}`, `${selected.url}\n`, `${selected.url}/other.apk`,
    selected.url.replace('/releases/', '/wrong/../releases/'),
    selected.url.replace('/download/', '//download/'),
    selected.url.replace('/download/', '/download/../download/'),
    selected.url.replace('alpha32%2Bsig/', 'alpha31%2Bsig/'),
    selected.url.replaceAll('%2B', '+'),
    selected.url.replaceAll('%2B', '%2b'),
    selected.url.replaceAll('%2B', '%252B'),
    selected.url.replace('/v1.0.0', '/%ZZ1.0.0'),
    selected.url.replace('.apk', '.zip'),
    selected.url.replace('/releases/', '\\releases/'),
  ]
  for (const url of bad) assert.equal(getDownloadUrl({ ...selected, url }, 'v4'), null, url)
  for (const changed of [
    { name: 'payload.apk' }, { name: selected.name.replace('+sig', '') },
    { architecture: 'universal' }, { variant: 'offline' },
    { size: 0 }, { size: -1 }, { size: Infinity }, { size: 1.5 },
    { url: undefined }, { url: 42 },
  ]) assert.equal(getDownloadUrl({ ...selected, ...changed } as ReleaseAsset, 'v4'), null)
  assert.equal(getDownloadUrl(null as unknown as ReleaseAsset, 'v4'), null)
})

test('rejects unknown and official probe IDs and already-aborted callers without fetching', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => { throw new Error('must not fetch') })
  for (const id of ['github', '', 'unknown', '__proto__', 'https://evil.test/']) {
    assert.deepEqual(await probeMirror(id, signal()), { status: 'error' })
  }
  const caller = new AbortController()
  caller.abort()
  for (const { id } of MIRROR_SOURCES) assert.deepEqual(await probeMirror(id, caller.signal), { status: 'cancelled' })
  assert.equal(fetch.mock.callCount(), 0)
})

test('probes only the fixed public LICENSE URL with credential-free, nonredirecting CORS HEAD requests', async (t) => {
  const caller = signal()
  const fetch = t.mock.method(globalThis, 'fetch', async (input: Parameters<typeof globalThis.fetch>[0], init?: RequestInit) => {
    assert.ok(Object.values(PREFIXES).filter(Boolean).some(prefix => input === prefix + PROBE_TARGET))
    assert.ok(init?.signal instanceof AbortSignal)
    assert.notEqual(init.signal, caller)
    assert.equal(init.signal.aborted, false)
    assert.deepEqual(init, {
      method: 'HEAD', mode: 'cors', credentials: 'omit', cache: 'no-store',
      redirect: 'error', referrerPolicy: 'no-referrer', signal: init.signal,
    })
    return new Response(null, { status: 204 })
  })
  for (const { id, prefix } of MIRROR_SOURCES) {
    const result = await probeMirror(id, caller)
    assert.equal(result.status, 'response')
    if (result.status === 'response') {
      assert.ok(Number.isInteger(result.ms) && result.ms >= 1)
      assert.equal(result.httpStatus, 204)
    }
    assert.equal(fetch.mock.calls.at(-1)?.arguments[0], prefix + PROBE_TARGET)
  }
  assert.equal(fetch.mock.callCount(), 3)
})

test('all three mirror probes can start in parallel without waiting for another response', async (t) => {
  const complete: Array<(response: Response) => void> = []
  const fetch = t.mock.method(globalThis, 'fetch', () => new Promise<Response>(resolve => complete.push(resolve)))
  const pending = Promise.all(MIRROR_SOURCES.map(source => probeMirror(source.id, signal())))
  assert.equal(fetch.mock.callCount(), 3)
  complete.forEach(resolve => resolve(new Response(null)))
  assert.ok((await pending).every(result => result.status === 'response'))
})

test('HTTP responses retain their status without verifying APK availability and unexpected opaque responses are rejected', async (t) => {
  for (const status of [200, 403, 404, 429, 500, 503]) {
    const response = new Response(null, { status })
    t.mock.method(globalThis, 'fetch', async () => response)
    const result = await probeMirror('v4', signal())
    assert.equal(result.status, 'response', `HTTP ${status}`)
    if (result.status === 'response') assert.equal(result.httpStatus, status)
  }
  const opaque = new Response(null)
  Object.defineProperty(opaque, 'type', { value: 'opaque' })
  Object.defineProperty(opaque, 'status', { value: 0 })
  t.mock.method(globalThis, 'fetch', async () => opaque)
  assert.deepEqual(await probeMirror('v6', signal()), { status: 'error' })
})

test('network and redirect failures return error without retrying another source', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => { throw new TypeError('PRIVATE https://evil.test') })
  assert.deepEqual(await probeMirror('us', signal()), { status: 'error' })
  assert.equal(fetch.mock.callCount(), 1)
  for (const response of [Response.error(), new Response(null)]) {
    if (response.type !== 'error') Object.defineProperty(response, 'type', { value: 'opaqueredirect' })
    t.mock.method(globalThis, 'fetch', async () => response)
    assert.deepEqual(await probeMirror('v4', signal()), { status: 'error' })
  }
  const redirected = new Response(null)
  Object.defineProperty(redirected, 'redirected', { value: true })
  t.mock.method(globalThis, 'fetch', async () => redirected)
  assert.deepEqual(await probeMirror('v4', signal()), { status: 'error' })
})

test('cancels an unexpected response body without reading it and tolerates cancellation rejection', async (t) => {
  for (const rejects of [false, true]) {
    let reads = 0
    let cancellations = 0
    const body = new ReadableStream({
      pull() { reads++ },
      cancel() { cancellations++; if (rejects) throw new Error('PRIVATE') },
    }, { highWaterMark: 0 })
    t.mock.method(globalThis, 'fetch', async () => new Response(body))
    assert.equal((await probeMirror('v4', signal())).status, 'response')
    assert.equal(cancellations, 1)
    assert.equal(reads, 0)
    assert.equal(body.locked, false)
  }
})

test('caller abort cancels the in-flight fetch without retrying and removes its listener', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const caller = new AbortController()
  const add = t.mock.method(caller.signal, 'addEventListener')
  const remove = t.mock.method(caller.signal, 'removeEventListener')
  const clear = t.mock.method(globalThis, 'clearTimeout')
  let internal!: AbortSignal
  const fetch = t.mock.method(globalThis, 'fetch', (_input: Parameters<typeof globalThis.fetch>[0], init?: RequestInit) => new Promise<Response>((_resolve, reject) => {
    internal = init!.signal!
    internal.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')), { once: true })
  }))
  const pending = probeMirror('v4', caller.signal)
  caller.abort()
  assert.deepEqual(await pending, { status: 'cancelled' })
  assert.equal(internal.aborted, true)
  assert.equal(fetch.mock.callCount(), 1)
  assert.equal(remove.mock.callCount(), 1)
  assert.equal(remove.mock.calls[0].arguments[1], add.mock.calls[0].arguments[1])
  assert.equal(clear.mock.callCount(), 1)
})

test('a pending request times out at exactly five seconds and clears timer and abort listener', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const caller = signal()
  const remove = t.mock.method(caller, 'removeEventListener')
  const clear = t.mock.method(globalThis, 'clearTimeout')
  let internal!: AbortSignal
  const fetch = t.mock.method(globalThis, 'fetch', (_input: Parameters<typeof globalThis.fetch>[0], init?: RequestInit) => new Promise<Response>((_resolve, reject) => {
    internal = init!.signal!
    internal.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')), { once: true })
  }))
  const pending = probeMirror('us', caller)
  t.mock.timers.tick(4_999)
  assert.equal(internal.aborted, false)
  t.mock.timers.tick(1)
  assert.deepEqual(await pending, { status: 'timeout' })
  assert.equal(internal.aborted, true)
  assert.equal(caller.aborted, false)
  assert.equal(fetch.mock.callCount(), 1)
  assert.equal(remove.mock.callCount(), 1)
  assert.equal(clear.mock.callCount(), 1)
})

test('success and network errors always clear the timeout and detach caller cancellation', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  for (const fail of [false, true]) {
    const caller = new AbortController()
    const add = t.mock.method(caller.signal, 'addEventListener')
    const remove = t.mock.method(caller.signal, 'removeEventListener')
    let internal!: AbortSignal
    t.mock.method(globalThis, 'fetch', async (_input: Parameters<typeof globalThis.fetch>[0], init?: RequestInit) => {
      internal = init!.signal!
      if (fail) throw new Error('network failure')
      return new Response(null)
    })
    assert.equal((await probeMirror('v6', caller.signal)).status, fail ? 'error' : 'response')
    assert.equal(remove.mock.callCount(), 1)
    assert.equal(remove.mock.calls[0].arguments[1], add.mock.calls[0].arguments[1])
    t.mock.timers.tick(5_001)
    caller.abort()
    assert.equal(internal.aborted, false, 'neither cleared timeout nor removed caller listener may abort completed requests')
  }
})

test('abort and timeout racing with a late response never become successful measurements', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  for (const reason of ['cancelled', 'timeout'] as const) {
    const caller = new AbortController()
    let resolve!: (response: Response) => void
    let cancellations = 0
    t.mock.method(globalThis, 'fetch', () => new Promise<Response>(done => { resolve = done }))
    const pending = probeMirror('v4', caller.signal)
    if (reason === 'cancelled') caller.abort()
    else t.mock.timers.tick(5_000)
    resolve(new Response(new ReadableStream({ cancel() { cancellations++ } })))
    assert.deepEqual(await pending, { status: reason })
    assert.equal(cancellations, 1)
  }
})
