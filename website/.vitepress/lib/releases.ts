/** Public Releases only: CI downloads deliberately belong to the workflow page. */
export const RELEASES_URL = 'https://github.com/masgzy/AnythingMobile/releases'
export const RELEASES_API = 'https://api.github.com/repos/masgzy/AnythingMobile/releases?per_page=20'

export type Architecture = 'universal' | 'arm64-v8a' | 'armeabi-v7a' | 'x86_64'
export type Variant = 'standard' | 'offline'

export interface ReleaseAsset {
  readonly name: string
  readonly url: string
  readonly size: number
  readonly architecture: Architecture
  readonly variant: Variant
}

export interface Release {
  readonly tag: string
  /** APK versions omit only the optional leading v, never the +sig marker. */
  readonly version: string
  readonly name: string
  readonly prerelease: boolean
  readonly publishedAt: string | null
  readonly htmlUrl: string
  readonly assets: readonly ReleaseAsset[]
}

export interface DownloadSelection {
  readonly release: Release
  /** Missing in this release; never silently substituted with an older APK. */
  readonly asset: ReleaseAsset | null
}

const MAX_RELEASES = 20
const MAX_ASSETS = 128
const MAX_TAG_LENGTH = 128
const MAX_NAME_LENGTH = 256
const MAX_URL_LENGTH = 2048
const ARCHITECTURES: readonly Architecture[] = ['universal', 'arm64-v8a', 'armeabi-v7a', 'x86_64']
const VARIANTS: readonly Variant[] = ['standard', 'offline']

// Match this project's release naming, including alpha32+sig and alpha.32.
// CI versions (e.g. alpha32-ci.123) are intentionally not release versions.
const RELEASE_TAG = /^v?((?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)(?:-(?:alpha|beta|rc)(?:\d+|\.\d+)(?:\.\d+)*)?(?:\+sig)?)$/

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function boundedString(value: unknown, maxLength: number): value is string {
  return typeof value === 'string' && value.length > 0 && value.length <= maxLength
}

function parseAsset(value: unknown, tag: string, version: string): ReleaseAsset | null {
  if (!isRecord(value)
    || !boundedString(value.name, MAX_NAME_LENGTH)
    || !boundedString(value.browser_download_url, MAX_URL_LENGTH)
    || typeof value.size !== 'number'
    || !Number.isSafeInteger(value.size)
    || value.size <= 0
    || (value.state !== undefined && value.state !== 'uploaded')) return null

  for (const architecture of ARCHITECTURES) {
    for (const variant of VARIANTS) {
      const name = `AnythingMobile-${version}-${architecture}${variant === 'offline' ? '_offline' : ''}.apk`
      if (value.name !== name) continue

      // Compare the original string, not URL's normalized output: this also
      // rejects userinfo, ports (including :443), dot paths, query/hash, raw +,
      // alternate domains, and paths which only normalize to the official URL.
      const url = `${RELEASES_URL}/download/${encodeURIComponent(tag)}/${encodeURIComponent(name)}`
      if (value.browser_download_url !== url) return null
      return { name, url, size: value.size, architecture, variant }
    }
  }
  return null
}

function publishedDate(value: unknown): string | null {
  return typeof value === 'string'
    && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/.test(value)
    && Number.isFinite(Date.parse(value)) ? value : null
}

/**
 * Validate untrusted GitHub JSON and preserve API order, including prereleases.
 * Invalid top-level data yields []; drafts and unknown version tags are omitted.
 * A recognized release with absent/malformed/empty assets remains in the list:
 * bad or missing APKs must not make the UI advertise an older version as latest.
 * Work is bounded; request timeout/body size are responsibilities of the caller.
 */
export function parseReleaseList(value: unknown): Release[] {
  if (!Array.isArray(value)) return []
  const releases: Release[] = []
  for (const item of value.slice(0, MAX_RELEASES)) {
    if (!isRecord(item) || item.draft !== false
      || typeof item.prerelease !== 'boolean'
      || !boundedString(item.tag_name, MAX_TAG_LENGTH)) continue

    const match = RELEASE_TAG.exec(item.tag_name)
    if (!match) continue
    const tag = item.tag_name
    const version = match[1]
    const assets: ReleaseAsset[] = []
    const seen = new Set<string>()
    if (Array.isArray(item.assets)) {
      for (const candidate of item.assets.slice(0, MAX_ASSETS)) {
        const asset = parseAsset(candidate, tag, version)
        if (asset && !seen.has(asset.name)) {
          seen.add(asset.name)
          assets.push(asset)
        }
      }
    }

    releases.push({
      tag,
      version,
      name: boundedString(item.name, MAX_NAME_LENGTH) && !/[\u0000-\u001f\u007f]/.test(item.name)
        ? item.name : `AnythingMobile ${tag}`,
      prerelease: item.prerelease,
      publishedAt: publishedDate(item.published_at),
      // Never accept a remote html_url as a navigation target.
      htmlUrl: `${RELEASES_URL}/tag/${encodeURIComponent(tag)}`,
      assets,
    })
  }
  return releases
}

/** Select only within the first recognized release; no version/date sorting. */
export function pickDownload(
  releases: readonly Release[],
  architecture: Architecture,
  variant: Variant,
): DownloadSelection | null {
  const release = releases[0]
  if (!release) return null
  const asset = release.assets.find((candidate) => candidate.architecture === architecture && candidate.variant === variant) ?? null
  return { release, asset }
}
