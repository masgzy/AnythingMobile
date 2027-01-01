import { RELEASES_API, parseReleaseList, type Release } from './releases.ts'

const MAX_BODY_BYTES = 1024 * 1024

// Only these locally authored messages may reach the UI. Do not attach a raw
// response, remote error text, request URL, or Error.cause to these errors.
class ReleaseFetchError extends Error {
  override name = 'ReleaseFetchError'
}

async function discardBody(response: Response): Promise<void> {
  try {
    await response.body?.cancel()
  } catch {
    // Cancellation must not mask the original request/validation failure.
  }
}

async function readBody(response: Response, signal: AbortSignal): Promise<string> {
  if (!response.body) throw new ReleaseFetchError('发布信息为空，请前往 GitHub Releases 查看。')
  const reader = response.body.getReader()
  const bytes = new Uint8Array(MAX_BODY_BYTES)
  let length = 0
  let complete = false
  let cancellation: Promise<void> | undefined
  const cancel = () => cancellation ??= reader.cancel().catch(() => {})
  const onAbort = () => { void cancel() }
  signal.addEventListener('abort', onAbort, { once: true })

  try {
    signal.throwIfAborted()
    while (true) {
      const chunk = await reader.read()
      signal.throwIfAborted()
      if (chunk.done) {
        complete = true
        break
      }
      if (!(chunk.value instanceof Uint8Array)) {
        throw new ReleaseFetchError('发布信息格式无效，请前往 GitHub Releases 查看。')
      }
      length += chunk.value.byteLength
      if (length > MAX_BODY_BYTES) {
        throw new ReleaseFetchError('发布信息超过大小限制，请前往 GitHub Releases 查看。')
      }
      bytes.set(chunk.value, length - chunk.value.byteLength)
    }
    try {
      return new TextDecoder('utf-8', { fatal: true }).decode(bytes.subarray(0, length))
    } catch {
      throw new ReleaseFetchError('发布信息格式无效，请前往 GitHub Releases 查看。')
    }
  } finally {
    signal.removeEventListener('abort', onAbort)
    if (!complete) await cancel()
    reader.releaseLock()
  }
}

/**
 * Fetch the public release list on explicit UI request only. The caller owns
 * its AbortController and 10-second timeout; this module creates no timers.
 */
export async function fetchReleases(signal: AbortSignal): Promise<Release[]> {
  signal.throwIfAborted()
  try {
    const response = await fetch(RELEASES_API, {
      method: 'GET',
      credentials: 'omit',
      redirect: 'error',
      referrerPolicy: 'no-referrer',
      cache: 'no-store',
      signal,
    })
    if (signal.aborted) {
      await discardBody(response)
      signal.throwIfAborted()
    }
    if (!response.ok || response.redirected) {
      await discardBody(response)
      throw new ReleaseFetchError('发布信息请求失败，请稍后重试或前往 GitHub Releases。')
    }

    // This is only an early rejection; actual streamed bytes are always counted.
    const advertisedLength = response.headers.get('content-length')
    if (advertisedLength !== null && /^\d+$/.test(advertisedLength)
      && Number(advertisedLength) > MAX_BODY_BYTES) {
      await discardBody(response)
      throw new ReleaseFetchError('发布信息超过大小限制，请前往 GitHub Releases 查看。')
    }

    const text = await readBody(response, signal)
    signal.throwIfAborted()
    let json: unknown
    try {
      json = JSON.parse(text)
    } catch {
      throw new ReleaseFetchError('发布信息格式无效，请前往 GitHub Releases 查看。')
    }
    if (!Array.isArray(json)) {
      throw new ReleaseFetchError('发布信息格式无效，请前往 GitHub Releases 查看。')
    }
    const releases = parseReleaseList(json)
    if (releases.length === 0) {
      throw new ReleaseFetchError('暂无可识别的公开发布，请前往 GitHub Releases 查看。')
    }
    return releases
  } catch (error) {
    // Preserve the caller's abort reason, including its timeout cancellation.
    signal.throwIfAborted()
    if (error instanceof ReleaseFetchError) throw error
    throw new ReleaseFetchError('暂时无法获取发布信息，请稍后重试或前往 GitHub Releases。')
  }
}
