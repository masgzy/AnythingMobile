import assert from 'node:assert/strict'
import test from 'node:test'
import {
  RELEASES_API,
  RELEASES_URL,
  parseReleaseList,
  pickDownload,
  type Architecture,
  type Variant,
} from '../.vitepress/lib/releases.ts'

const TAG = 'v1.0.0-alpha32+sig'
const VERSION = '1.0.0-alpha32+sig'
const ARCHITECTURES: Architecture[] = ['universal', 'arm64-v8a', 'armeabi-v7a', 'x86_64']
const VARIANTS: Variant[] = ['standard', 'offline']

function asset(architecture: Architecture = 'arm64-v8a', variant: Variant = 'standard', tag = TAG) {
  const name = `AnythingMobile-${tag.replace(/^v/, '')}-${architecture}${variant === 'offline' ? '_offline' : ''}.apk`
  return {
    name,
    size: 10_091_743,
    state: 'uploaded',
    browser_download_url: `${RELEASES_URL}/download/${encodeURIComponent(tag)}/${encodeURIComponent(name)}`,
  }
}

function release(overrides: Record<string, unknown> = {}) {
  return {
    tag_name: TAG,
    name: `AnythingMobile ${TAG}`,
    draft: false,
    prerelease: true,
    published_at: '2026-12-27T18:38:17Z',
    html_url: `${RELEASES_URL}/tag/${encodeURIComponent(TAG)}`,
    assets: [asset()],
    ...overrides,
  }
}

function selected(raw: unknown, architecture: Architecture = 'arm64-v8a', variant: Variant = 'standard') {
  return pickDownload(parseReleaseList(raw), architecture, variant)
}

test('uses the public release list, not /latest or authenticated/CI APIs', () => {
  assert.equal(RELEASES_URL, 'https://github.com/masgzy/AnythingMobile/releases')
  assert.equal(RELEASES_API, 'https://api.github.com/repos/masgzy/AnythingMobile/releases?per_page=20')
})

test('parses alpha prereleases and +sig without removing the signature marker', () => {
  const result = selected([release()])!
  assert.equal(result.release.tag, TAG)
  assert.equal(result.release.version, VERSION)
  assert.equal(result.release.prerelease, true)
  assert.equal(result.release.publishedAt, '2026-12-27T18:38:17Z')
  assert.equal(result.asset?.name, `AnythingMobile-${VERSION}-arm64-v8a.apk`)
  assert.ok(result.asset?.url.includes('alpha32%2Bsig/AnythingMobile-1.0.0-alpha32%2Bsig-'))
})

test('matches all eight architecture/variant combinations exactly', () => {
  const assets = ARCHITECTURES.flatMap((architecture) => VARIANTS.map((variant) => asset(architecture, variant)))
  for (const architecture of ARCHITECTURES) {
    for (const variant of VARIANTS) {
      const result = selected([release({ assets })], architecture, variant)!
      assert.equal(result.asset?.name, asset(architecture, variant).name)
      assert.equal(result.asset?.architecture, architecture)
      assert.equal(result.asset?.variant, variant)
    }
  }
})

test('offline is never substituted for standard, nor one architecture for another', () => {
  const raw = [release({ assets: [asset('arm64-v8a', 'offline')] })]
  assert.equal(selected(raw)!.asset, null)
  assert.equal(selected(raw, 'universal', 'offline')!.asset, null)
  assert.ok(selected(raw, 'arm64-v8a', 'offline')!.asset)
})

test('keeps API order rather than comparing version numbers, dates, or prerelease status', () => {
  const first = release({ tag_name: 'v1.0.0-alpha9', assets: [asset('arm64-v8a', 'standard', 'v1.0.0-alpha9')], published_at: '2025-01-01T00:00:00Z' })
  const later = release({ tag_name: 'v2.0.0', prerelease: false, assets: [asset('arm64-v8a', 'standard', 'v2.0.0')] })
  assert.equal(selected([first, later])!.release.tag, 'v1.0.0-alpha9')
})

test('a missing package stays null on the newest recognized release, with no old fallback', () => {
  const newest = release({ assets: [asset('universal')] })
  const old = release({ tag_name: 'v1.0.0-alpha31+sig', assets: [asset('arm64-v8a', 'standard', 'v1.0.0-alpha31+sig')] })
  const result = selected([newest, old])!
  assert.equal(result.release.tag, TAG)
  assert.equal(result.asset, null)
  for (const assets of [null, {}, 'assets', [], [null], [asset('arm64-v8a', 'standard', 'v1.0.0-alpha31+sig')]]) {
    const missing = selected([release({ assets }), old])!
    assert.equal(missing.release.tag, TAG)
    assert.equal(missing.asset, null)
  }
})

test('drafts and unidentified releases are filtered before selection', () => {
  assert.equal(selected([release({ draft: true }), release()])!.release.tag, TAG)
  assert.equal(selected([release({ draft: true })]), null)
  assert.equal(selected([release({ tag_name: 'nightly' }), release()])!.release.tag, TAG)
  assert.equal(selected([release({ tag_name: 'v1.0.0-alpha32-ci.123' })]), null)
})

test('invalid top-level JSON shapes are safe and produce no release', () => {
  for (const raw of [null, undefined, true, 42, '', '{}', {}, { message: 'API rate limit exceeded' }, { releases: [release()] }]) {
    assert.deepEqual(parseReleaseList(raw), [])
    assert.equal(selected(raw), null)
  }
})

test('validates required release fields rather than coercing remote values', () => {
  for (const bad of [null, [], 'release', 1, {}, release({ draft: 'false' }), release({ draft: undefined }), release({ prerelease: 'true' }), release({ prerelease: undefined }), release({ tag_name: 32 }), release({ tag_name: 'v1.0.0/../../evil' }), release({ tag_name: 'v1.0.0%2Fother' }), release({ tag_name: 'v1.0.0\n' }), release({ tag_name: 'v' + '1'.repeat(200) })]) {
    assert.equal(selected([bad]), null)
  }
})

test('supports normal stable, old alpha, dotted alpha, beta and rc release tags', () => {
  for (const tag of ['v1.0.0', '1.0.0', 'v1.0.0+sig', 'v1.0.0-alpha30', 'v1.0.0-alpha.33', 'v1.0.0-beta2', 'v1.0.0-rc1']) {
    assert.equal(selected([release({ tag_name: tag, assets: [asset('arm64-v8a', 'standard', tag)] })])!.asset?.name, asset('arm64-v8a', 'standard', tag).name)
  }
})

test('never trusts remote release HTML URLs; optional display metadata has safe fallbacks', () => {
  const result = selected([release({ html_url: 'javascript:alert(1)', name: '\u0000unsafe', published_at: {} })])!
  assert.equal(result.release.htmlUrl, `${RELEASES_URL}/tag/v1.0.0-alpha32%2Bsig`)
  assert.equal(result.release.name, `AnythingMobile ${TAG}`)
  assert.equal(result.release.publishedAt, null)
})

test('rejects URL domain, scheme, repository, userinfo, port and path tricks', () => {
  const good = asset()
  const url = good.browser_download_url
  const hostile = [
    url.replace('https:', 'http:'),
    url.replace('github.com', 'evil.test'),
    url.replace('github.com', 'github.com.evil.test'),
    url.replace('github.com', 'github.com@evil.test'),
    url.replace('github.com', 'evil.test@github.com'),
    url.replace('github.com', 'github.com:443'),
    url.replace('github.com', 'github.com:8443'),
    url.replace('github.com', 'objects.githubusercontent.com'),
    url.replace('/masgzy/', '/attacker/'),
    url.replace('/AnythingMobile/', '/AnotherRepo/'),
    url.replace('/releases/', '/wrong/../releases/'),
    url.replace('/download/', '//download/'),
    url.replace('alpha32%2Bsig/', 'alpha31%2Bsig/'),
    url.replace('%2B', '+'),
    url.replaceAll('%2B', '%252B'),
    url.replaceAll('%2B', '%2b'),
    url.replace('https://', '//'),
    `${url}?download=1`, `${url}#fragment`, `${url}?`, `${url}#`,
    ` ${url}`, `${url}\n`, `${url}/other.apk`,
    url.replace('/releases/', '\\releases/'),
    'https://github.com/' + 'a'.repeat(3000),
  ]
  for (const browser_download_url of hostile) {
    assert.equal(selected([release({ assets: [{ ...good, browser_download_url }] })])!.asset, null, browser_download_url)
  }
})

test('rejects arbitrary APK names, CI packages, archives, wrong versions and renamed URLs', () => {
  const good = asset()
  const names = [
    'source.zip', 'source.tar.gz', `${good.name}.zip`, good.name.replace('.apk', '.aab'),
    good.name.replace('.apk', '.APK'), good.name.replace('AnythingMobile', 'OtherApp'),
    good.name.replace('alpha32', 'alpha31'), good.name.replace('+sig', ''),
    good.name.replace('alpha32+sig', 'alpha32-ci.123'),
    good.name.replace('arm64-v8a', 'arm64-v8a-standard'),
    good.name.replace('arm64-v8a', 'arm64-v8a_offline_debug'),
    `../${good.name}`, `${good.name}?x`, `${good.name}\u0000`, 'a'.repeat(300),
  ]
  for (const name of names) {
    const browser_download_url = `${RELEASES_URL}/download/${encodeURIComponent(TAG)}/${encodeURIComponent(name)}`
    assert.equal(selected([release({ assets: [{ ...good, name, browser_download_url }] })])!.asset, null, name)
  }
  assert.equal(selected([release({ assets: [{ ...good, browser_download_url: asset('universal').browser_download_url }] })])!.asset, null)
})

test('rejects empty, malformed and not-uploaded assets without discarding the release', () => {
  const good = asset()
  for (const bad of [null, [], '', {}, { ...good, name: 12 }, { ...good, browser_download_url: null }, { ...good, size: 0 }, { ...good, size: -1 }, { ...good, size: 1.5 }, { ...good, size: '123' }, { ...good, size: NaN }, { ...good, size: Infinity }, { ...good, size: Number.MAX_SAFE_INTEGER + 1 }, { ...good, state: 'new' }]) {
    const result = selected([release({ assets: [bad] })])!
    assert.equal(result.release.tag, TAG)
    assert.equal(result.asset, null)
  }
})

test('ignores invalid assets alongside good ones and deduplicates exact names', () => {
  const parsed = parseReleaseList([release({ assets: [null, { ...asset(), size: 0 }, asset(), asset()] })])
  assert.equal(parsed[0].assets.length, 1)
  assert.ok(pickDownload(parsed, 'arm64-v8a', 'standard')?.asset)
})

test('bounds release and asset processing and retains a recognized oversized release', () => {
  assert.equal(parseReleaseList(Array.from({ length: 1000 }, () => release())).length, 20)
  assert.equal(selected([...Array.from({ length: 20 }, () => null), release()]), null)
  const result = selected([release({ assets: [...Array.from({ length: 128 }, () => null), asset()] })])!
  assert.equal(result.release.tag, TAG)
  assert.equal(result.asset, null)
})

test('parsing and selection do not mutate the JSON fixtures', () => {
  const raw = [release({ assets: [asset('universal', 'offline'), asset()] })]
  const original = JSON.stringify(raw)
  selected(raw)
  assert.equal(JSON.stringify(raw), original)
})
