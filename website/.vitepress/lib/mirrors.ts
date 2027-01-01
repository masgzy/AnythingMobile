import { parseReleaseList, RELEASES_URL, type ReleaseAsset } from './releases'

/** Only these explicitly configured services may receive a download/probe URL. */
export const DOWNLOAD_SOURCES = [
  { id: 'github', name: 'GitHub 官方直连', node: '原始发布源', prefix: '' },
  { id: 'v4', name: 'GH-Proxy · v4', node: 'Cloudflare IPv4', prefix: 'https://v4.gh-proxy.org/' },
  { id: 'v6', name: 'GH-Proxy · v6', node: 'Cloudflare IPv4 / IPv6', prefix: 'https://v6.gh-proxy.org/' },
  { id: 'us', name: '小白镜像', node: 'US 节点', prefix: 'https://github.cnxiaobai.com/' },
] as const

export type DownloadSourceId = typeof DOWNLOAD_SOURCES[number]['id']
export const MIRROR_SOURCES = DOWNLOAD_SOURCES.filter(source => source.id !== 'github')
export const PROBE_TARGET = 'https://raw.githubusercontent.com/masgzy/AnythingMobile/main/LICENSE'
export const PROBE_TIMEOUT_MS = 5_000
export type ProbeResult = { status: 'response'; ms: number; httpStatus: number } | { status: 'timeout' | 'error' | 'cancelled' }

/** Revalidate even typed inputs: a proxy must never wrap an arbitrary remote URL. */
export function getDownloadUrl(asset: ReleaseAsset, sourceId: string): string | null {
  const source = DOWNLOAD_SOURCES.find(source => source.id === sourceId)
  if (!source || typeof asset?.url !== 'string') return null
  const prefix = `${RELEASES_URL}/download/`
  if (!asset.url.startsWith(prefix)) return null
  const parts = asset.url.slice(prefix.length).split('/')
  if (parts.length !== 2) return null
  try {
    const releases = parseReleaseList([{
      tag_name: decodeURIComponent(parts[0]), draft: false, prerelease: false,
      assets: [{ name: asset.name, size: asset.size, state: 'uploaded', browser_download_url: asset.url }],
    }])
    if (!releases[0]?.assets.some(candidate => candidate.url === asset.url
      && candidate.architecture === asset.architecture && candidate.variant === asset.variant)) return null
    return source.prefix + asset.url
  } catch { return null }
}

/**
 * Browser response timing, NOT ICMP ping or bandwidth. CORS is required so
 * redirects can be rejected and HTTP errors disclosed instead of hidden.
 * HEAD targets a small public source file, never a release APK or private URL.
 */
export async function probeMirror(sourceId: string, signal: AbortSignal): Promise<ProbeResult> {
  const source = MIRROR_SOURCES.find(source => source.id === sourceId)
  if (!source) return { status: 'error' }
  if (signal.aborted) return { status: 'cancelled' }
  const controller = new AbortController()
  let timedOut = false
  const abort = () => controller.abort()
  signal.addEventListener('abort', abort, { once: true })
  const timer = setTimeout(() => { timedOut = true; controller.abort() }, PROBE_TIMEOUT_MS)
  const started = performance.now()
  try {
    const response = await fetch(source.prefix + PROBE_TARGET, {
      method: 'HEAD', mode: 'cors', credentials: 'omit', cache: 'no-store',
      redirect: 'error', referrerPolicy: 'no-referrer', signal: controller.signal,
    })
    const ms = Math.max(1, Math.round(performance.now() - started))
    // A HEAD response has no body; cancel any unexpected stream without reading.
    void response.body?.cancel().catch(() => {})
    if (signal.aborted) return { status: 'cancelled' }
    if (timedOut) return { status: 'timeout' }
    if (response.redirected || response.type === 'opaque' || response.type === 'opaqueredirect' || response.type === 'error') return { status: 'error' }
    return { status: 'response', ms, httpStatus: response.status }
  } catch {
    return { status: signal.aborted ? 'cancelled' : timedOut ? 'timeout' : 'error' }
  } finally {
    clearTimeout(timer)
    signal.removeEventListener('abort', abort)
  }
}
