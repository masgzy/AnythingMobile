import { expect, test, type Route } from '@playwright/test'
import { RELEASES_API } from '../.vitepress/lib/releases'

const MIRROR_PREFIXES = {
  v4: 'https://v4.gh-proxy.org/',
  v6: 'https://v6.gh-proxy.org/',
  us: 'https://github.cnxiaobai.com/',
} as const
const MIRROR_REQUEST = /^https:\/\/(?:v4\.gh-proxy\.org|v6\.gh-proxy\.org|github\.cnxiaobai\.com)\//
const LICENSE_URL = 'https://raw.githubusercontent.com/masgzy/AnythingMobile/main/LICENSE'
const PROBE_URLS = Object.values(MIRROR_PREFIXES).map(prefix => prefix + LICENSE_URL)

function release(tag = 'v1.0.0-alpha32+sig', offline = true) {
  const version = tag.replace(/^v/, '')
  return {
    tag_name: tag, name: `Anything ${version}`, draft: false, prerelease: true,
    published_at: '2027-01-01T00:00:00Z',
    assets: (['universal', 'arm64-v8a', 'armeabi-v7a', 'x86_64'] as const).flatMap(architecture => (offline ? ['', '_offline'] : ['']).map(suffix => {
      const name = `AnythingMobile-${version}-${architecture}${suffix}.apk`
      return { name, size: 10_000_000, state: 'uploaded', browser_download_url: `https://github.com/masgzy/AnythingMobile/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(name)}` }
    }))
  }
}

test.beforeEach(async ({ page }) => {
  // Block every external request, including APKs, analytics and unexpected hosts.
  await page.route('**/*', route => new URL(route.request().url()).origin === 'http://127.0.0.1:4173'
    ? route.continue() : route.abort())
  await page.route('https://api.github.com/**', route => route.abort())
  // Playwright runs the most recently registered matching route first. Each test
  // may override these defaults with a mock, never with live mirror traffic.
  await page.route(MIRROR_REQUEST, route => route.abort())
})

test('home renders offline-capable content and switches sample scopes', async ({ page }, testInfo) => {
  const errors: string[] = []
  const outside: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  page.on('request', request => { if (!request.url().startsWith('http://127.0.0.1:4173')) outside.push(request.url()) })
  await page.goto('/')
  await expect(page.locator('h1')).toHaveText('文件很多，找到很简单。')
  const results = page.getByRole('region', { name: '样例搜索结果' })
  await expect(results.locator('.am-file')).toHaveCount(4)
  await page.getByRole('button', { name: '正文：预算', exact: true }).click()
  await expect(results.locator('.am-file')).toHaveCount(4)
  await expect(results.locator('mark')).toHaveCount(4)
  await page.getByRole('button', { name: '目录：Download', exact: true }).click()
  await expect(results.locator('.am-file')).toHaveCount(1)
  await expect(results.locator('.am-file-name')).toHaveText('Download')
  await page.getByRole('searchbox', { name: '在样例文件中搜索' }).fill('<img src=x onerror=alert(1)>')
  await expect(results.locator('.am-file')).toHaveCount(0)
  await expect(results.locator('img')).toHaveCount(0)
  await page.getByRole('button', { name: '清空样例搜索', exact: true }).click()
  await expect(results.locator('.am-file')).toHaveCount(4)
  await page.getByRole('button', { name: '项目', exact: true }).click()
  await expect(results.locator('.am-file')).toHaveCount(4)
  expect(errors).toEqual([])
  expect(outside).toEqual([])
  await page.screenshot({ path: `test-results/${testInfo.project.name}-home.png`, fullPage: true })
})

test('all main pages fit the viewport and direct routes work', async ({ page }) => {
  for (const route of ['/', '/download', '/guide/', '/guide/search', '/guide/indexing', '/guide/appearance', '/guide/performance', '/faq', '/privacy', '/changelog', '/about']) {
    await page.goto(route)
    await expect(page.locator('h1')).toHaveCount(1)
    await expect(page.locator('h1')).toBeVisible()
    const overflowing = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1)
    expect(overflowing, `Horizontal overflow on ${route}`).toBe(false)
  }
})

test('small phones and intermediate tablet widths have no page overflow', async ({ page }) => {
  for (const width of [320, 360, 768, 1024]) {
    await page.setViewportSize({ width, height: 900 })
    for (const route of ['/', '/download', '/guide/search']) {
      await page.goto(route)
      const overflowing = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1)
      expect(overflowing, `Horizontal overflow at ${width}px on ${route}`).toBe(false)
    }
  }
})

test('navigation and theme switch remain accessible', async ({ page, isMobile }, testInfo) => {
  await page.goto('/')
  if (isMobile) await page.getByRole('button', { name: 'mobile navigation', exact: true }).click()
  const toggle = page.locator(isMobile ? '.VPNavScreenAppearance .VPSwitchAppearance' : '.VPNavBarAppearance .VPSwitchAppearance')
  await expect(toggle).toBeVisible()
  await toggle.click()
  await expect(page.locator('html')).toHaveClass(/dark/)
  if (isMobile) await page.getByRole('button', { name: 'mobile navigation', exact: true }).click()
  await page.screenshot({ path: `test-results/${testInfo.project.name}-dark.png`, fullPage: true })
  await page.reload()
  await expect(page.locator('html')).toHaveClass(/dark/)
  await page.locator('.am-hero').getByRole('link', { name: '快速上手' }).click()
  await expect(page).toHaveURL(/\/guide\/$/)
})

test('local document search finds indexed content', async ({ page, isMobile }) => {
  await page.goto('/guide/search')
  await page.locator('.VPNavBarSearch button').click()
  const search = page.locator('#localsearch-input')
  await expect(search).toBeVisible()
  await search.fill('权限')
  await expect(page.locator('.VPLocalSearchBox .result').first()).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(search).not.toBeVisible()
  if (isMobile) await expect(page.locator('.VPNavBarHamburger')).toBeVisible()
})

test('downloads do not query until clicked and select exact offline APK', async ({ page }) => {
  let requests = 0
  await page.route(RELEASES_API, route => { requests++; return route.fulfill({ json: [release()] }) })
  await page.goto('/download')
  await expect(page.getByText('按需查询，不自动联网。')).toBeVisible()
  await expect(page.locator('#architecture')).toHaveValue('arm64-v8a')
  await expect(page.getByTestId('source-github').getByRole('radio')).toBeChecked()
  expect(requests).toBe(0)
  await page.getByRole('radio', { name: '离线版 不声明联网权限' }).check()
  await expect(page.getByTestId('package-pattern')).toContainText('arm64-v8a_offline.apk')
  await page.getByRole('button', { name: '查询发布版本', exact: true }).click()
  await expect(page.getByTestId('apk-download')).toHaveAttribute('href', /v1\.0\.0-alpha32%2Bsig\/AnythingMobile-1\.0\.0-alpha32%2Bsig-arm64-v8a_offline\.apk$/)
  expect(requests).toBe(1)
  await page.locator('#architecture').selectOption('universal')
  await expect(page.getByTestId('apk-download')).toHaveAttribute('href', /-universal_offline\.apk$/)
  expect(requests).toBe(1)
})

test('mirror selection is local and exact APK links follow architecture and offline choices without refetching', async ({ page }) => {
  let apiRequests = 0
  const externalRequests: string[] = []
  page.on('request', request => { if (!request.url().startsWith('http://127.0.0.1:4173/')) externalRequests.push(request.url()) })
  const fixture = release()
  await page.route(RELEASES_API, route => { apiRequests++; return route.fulfill({ json: [fixture] }) })
  await page.goto('/download')
  await expect(page.locator('#architecture')).toHaveValue('arm64-v8a')
  await expect(page.getByTestId('source-github').getByRole('radio')).toBeChecked()
  for (const id of Object.keys(MIRROR_PREFIXES)) {
    await page.getByTestId(`source-${id}`).getByRole('radio').check()
    await expect(page.getByTestId(`latency-${id}`)).toHaveText('未检测')
  }
  await page.locator('#architecture').selectOption('universal')
  await page.getByRole('radio', { name: '离线版 不声明联网权限' }).check()
  expect(apiRequests).toBe(0)
  expect(externalRequests).toEqual([])

  await page.getByTestId('source-github').getByRole('radio').check()
  await page.getByRole('button', { name: '查询发布版本', exact: true }).click()
  const official = fixture.assets.find(asset => asset.name.endsWith('-universal_offline.apk'))!.browser_download_url
  await expect(page.getByTestId('apk-download')).toHaveAttribute('href', official)
  await expect(page.getByTestId('official-download')).toHaveCount(0)

  for (const [id, architecture, offline] of [
    ['v4', 'arm64-v8a', false], ['v6', 'universal', true],
    ['us', 'armeabi-v7a', false], ['us', 'x86_64', true],
  ] as const) {
    await page.getByTestId(`source-${id}`).getByRole('radio').check()
    await page.locator('#architecture').selectOption(architecture)
    await page.getByRole('radio', { name: offline ? '离线版 不声明联网权限' : '标准版 支持联网检查更新' }).check()
    const suffix = `-${architecture}${offline ? '_offline' : ''}.apk`
    const url = fixture.assets.find(asset => asset.name.endsWith(suffix))!.browser_download_url
    await expect(page.getByTestId('apk-download')).toHaveAttribute('href', MIRROR_PREFIXES[id] + url)
    await expect(page.getByTestId('apk-download')).toHaveAttribute('href', /alpha32%2Bsig\/AnythingMobile-1\.0\.0-alpha32%2Bsig-/)
    await expect(page.getByTestId('official-download')).toHaveAttribute('href', url)
    await expect(page.getByTestId('apk-download')).toHaveAttribute('rel', 'noopener noreferrer')
  }
  await page.getByTestId('source-github').getByRole('radio').check()
  await expect(page.getByTestId('apk-download')).toHaveAttribute('href', /^https:\/\/github\.com\/masgzy\/AnythingMobile\/releases\/download\//)
  await expect(page.getByTestId('official-download')).toHaveCount(0)
  expect(apiRequests).toBe(1)
  expect(externalRequests).toEqual([RELEASES_API])
})

test('only the probe button starts three parallel public LICENSE HEAD requests and responses do not verify downloads', async ({ page }) => {
  const pending: Route[] = []
  const outside: string[] = []
  page.on('request', request => { if (!request.url().startsWith('http://127.0.0.1:4173/')) outside.push(request.url()) })
  await page.route(MIRROR_REQUEST, route => { pending.push(route) })
  await page.goto('/download')
  for (const id of Object.keys(MIRROR_PREFIXES)) await expect(page.getByTestId(`latency-${id}`)).toHaveText('未检测')
  expect(outside).toEqual([])
  await page.getByRole('button', { name: '检测连接延迟', exact: true }).click()
  await expect.poll(() => pending.length).toBe(3)
  await expect(page.getByRole('button', { name: '检测中…', exact: true })).toBeDisabled()
  for (const route of pending) {
    expect(PROBE_URLS).toContain(route.request().url())
    expect(route.request().method()).toBe('HEAD')
    expect(route.request().headers()['referer']).toBeUndefined()
  }
  // All requests must have started before any is answered. CORS permits reading
  // HTTP status, but even an HTTP response does not verify a release/APK.
  await Promise.all(pending.map(route => route.fulfill({
    status: route.request().url().startsWith(MIRROR_PREFIXES.v4) ? 200
      : route.request().url().startsWith(MIRROR_PREFIXES.v6) ? 403 : 503,
    headers: { 'access-control-allow-origin': '*' }, body: '',
  })))
  await expect(page.getByTestId('latency-v4')).toHaveText(/^响应 \d+ ms$/)
  await expect(page.getByTestId('latency-v6')).toHaveText(/^响应 \d+ ms（HTTP 403）$/)
  await expect(page.getByTestId('latency-us')).toHaveText(/^响应 \d+ ms（HTTP 503）$/)
  await expect(page.getByRole('button', { name: '检测连接延迟', exact: true })).toBeEnabled()
  await expect(page.getByText('有响应不保证 APK 可下载', { exact: false })).toBeVisible()
  await expect(page.getByText('不是 Ping 或下载速度', { exact: false })).toBeVisible()
  await expect(page.getByText('本次检测结束，结果仅供参考；下载线路不会自动切换。')).toBeVisible()
  await expect(page.getByTestId('source-github').getByRole('radio')).toBeChecked()
  await expect(page.getByText('按需查询，不自动联网。')).toBeVisible()
  expect(outside.sort()).toEqual([...PROBE_URLS].sort())
})

test('probe errors and five-second timeout never switch the selected download source', async ({ page }) => {
  await page.clock.install()
  let apiRequests = 0
  const requested: string[] = []
  await page.route(RELEASES_API, route => { apiRequests++; return route.fulfill({ json: [release()] }) })
  await page.route(MIRROR_REQUEST, route => {
    requested.push(route.request().url())
    if (route.request().url().startsWith(MIRROR_PREFIXES.v4)) return route.fulfill({ status: 200, headers: { 'access-control-allow-origin': '*' }, body: '' })
    if (route.request().url().startsWith(MIRROR_PREFIXES.v6)) return route.abort('failed')
    // The third route intentionally never responds; the browser timer aborts it.
  })
  await page.goto('/download')
  await page.getByTestId('source-us').getByRole('radio').check()
  await page.getByRole('button', { name: '查询发布版本', exact: true }).click()
  await expect(page.getByTestId('apk-download')).toHaveAttribute('href', new RegExp(`^${MIRROR_PREFIXES.us.replaceAll('.', '\\.')}`))
  const selectedUrl = await page.getByTestId('apk-download').getAttribute('href')
  await page.getByRole('button', { name: '检测连接延迟', exact: true }).click()
  await expect.poll(() => requested.length).toBe(3)
  await expect(page.getByTestId('latency-v4')).toHaveText(/^响应 \d+ ms$/)
  await expect(page.getByTestId('latency-v6')).toHaveText('未能测得')
  // The exact 4,999/5,000 ms boundary is covered with node mock.timers; allow
  // browser/route setup time here instead of depending on real-time scheduling.
  await page.clock.fastForward(5_100)
  await expect(page.getByTestId('latency-us')).toHaveText('超时（5 秒）')
  await expect(page.getByRole('button', { name: '检测连接延迟', exact: true })).toBeEnabled()
  await expect(page.getByTestId('source-us').getByRole('radio')).toBeChecked()
  await expect(page.getByTestId('apk-download')).toHaveAttribute('href', selectedUrl!)
  await expect(page.getByTestId('official-download')).toHaveAttribute('href', /^https:\/\/github\.com\//)
  expect(apiRequests).toBe(1)
  expect(requested.sort()).toEqual([...PROBE_URLS].sort())
})

test('leaving the page cancels all mirror probes and a fresh visit has idle probe state', async ({ page }) => {
  const requested: string[] = []
  const cancelled: string[] = []
  const errors: string[] = []
  page.on('requestfailed', request => { if (MIRROR_REQUEST.test(request.url())) cancelled.push(request.url()) })
  page.on('pageerror', error => errors.push(error.message))
  await page.route(MIRROR_REQUEST, route => { requested.push(route.request().url()) })
  await page.goto('/download')
  await page.getByTestId('source-v6').getByRole('radio').check()
  await page.getByRole('button', { name: '检测连接延迟', exact: true }).click()
  await expect.poll(() => requested.length).toBe(3)
  await page.locator('.VPNavBarTitle a').click()
  await expect(page).toHaveURL('http://127.0.0.1:4173/')
  await expect.poll(() => cancelled.length).toBe(3)
  await page.locator('.am-hero').getByRole('link', { name: '下载 Android 版' }).click()
  for (const id of Object.keys(MIRROR_PREFIXES)) await expect(page.getByTestId(`latency-${id}`)).toHaveText('未检测')
  await expect(page.getByRole('button', { name: '检测连接延迟', exact: true })).toBeEnabled()
  await expect(page.getByTestId('source-github').getByRole('radio')).toBeChecked()
  await expect(page.locator('#architecture')).toHaveValue('arm64-v8a')
  await expect(page.getByText('按需查询，不自动联网。')).toBeVisible()
  expect(requested.length).toBe(3)
  expect(errors).toEqual([])
})

test('persisted pagehide cancels release and mirror requests and resets the live page for retry', async ({ page }) => {
  let apiRequests = 0
  const mirrorRequests: string[] = []
  const cancelled: string[] = []
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  page.on('requestfailed', request => {
    if (request.url() === RELEASES_API || MIRROR_REQUEST.test(request.url())) cancelled.push(request.url())
  })
  await page.route(RELEASES_API, route => {
    apiRequests++
    if (apiRequests > 1) return route.fulfill({ json: [release()] })
    // Keep the first query pending until pagehide aborts its controller.
  })
  await page.route(MIRROR_REQUEST, route => {
    mirrorRequests.push(route.request().url())
    if (mirrorRequests.length > 3) return route.fulfill({ status: 200, headers: { 'access-control-allow-origin': '*' }, body: '' })
    // Keep the first three probes pending alongside the release query.
  })
  await page.goto('/download')
  await page.getByTestId('source-v6').getByRole('radio').check()
  await page.getByRole('button', { name: '查询发布版本', exact: true }).click()
  await page.getByRole('button', { name: '检测连接延迟', exact: true }).click()
  await expect.poll(() => apiRequests).toBe(1)
  await expect.poll(() => mirrorRequests.length).toBe(3)
  await expect(page.getByRole('button', { name: '查询中…', exact: true })).toBeDisabled()
  await expect(page.getByRole('button', { name: '检测中…', exact: true })).toBeDisabled()
  await page.evaluate(() => window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true })))
  await expect.poll(() => [...cancelled].sort()).toEqual([RELEASES_API, ...PROBE_URLS].sort())
  await expect(page).toHaveURL('http://127.0.0.1:4173/download')
  await expect(page.locator('.am-picker')).toHaveAttribute('aria-busy', 'false')
  await expect(page.getByText('按需查询，不自动联网。')).toBeVisible()
  await expect(page.getByText('暂时无法查询发布版本。')).toHaveCount(0)
  await expect(page.getByText('仅点击才检测，不下载 APK。')).toBeVisible()
  for (const id of Object.keys(MIRROR_PREFIXES)) await expect(page.getByTestId(`latency-${id}`)).toHaveText('未检测')
  await expect(page.getByTestId('source-v6').getByRole('radio')).toBeChecked()
  await expect(page.getByRole('button', { name: '查询发布版本', exact: true })).toBeEnabled()
  await expect(page.getByRole('button', { name: '检测连接延迟', exact: true })).toBeEnabled()

  // Simulated BFCache retention keeps this component mounted: it must accept a
  // new generation of requests, rather than stale cancellation results winning.
  await page.getByRole('button', { name: '检测连接延迟', exact: true }).click()
  for (const id of Object.keys(MIRROR_PREFIXES)) await expect(page.getByTestId(`latency-${id}`)).toHaveText(/^响应 \d+ ms$/)
  await expect(page.getByRole('button', { name: '检测连接延迟', exact: true })).toBeEnabled()
  expect(mirrorRequests.length).toBe(6)
  expect(apiRequests).toBe(1)
  await page.getByRole('button', { name: '查询发布版本', exact: true }).click()
  await expect(page.getByTestId('apk-download')).toHaveAttribute('href', /^https:\/\/v6\.gh-proxy\.org\/https:\/\/github\.com\//)
  expect(apiRequests).toBe(2)
  expect(errors).toEqual([])
})

test('missing selected APK does not silently fall back to an older release', async ({ page }) => {
  await page.route(RELEASES_API, route => route.fulfill({ json: [release('v1.0.0-alpha33+sig', false), release()] }))
  await page.goto('/download')
  await page.getByRole('radio', { name: '离线版 不声明联网权限' }).check()
  await page.getByRole('button', { name: '查询发布版本', exact: true }).click()
  await expect(page.getByText('此发布缺少所选安装包', { exact: false })).toBeVisible()
  await expect(page.getByTestId('apk-download')).toHaveCount(0)
  await expect(page.locator('.am-picker-actions a')).toHaveAttribute('href', /\/tag\/v1\.0\.0-alpha33%2Bsig$/)
})

test('API failure preserves the manual releases fallback', async ({ page }) => {
  await page.route(RELEASES_API, route => route.fulfill({ status: 403, json: { message: 'rate limited' } }))
  await page.goto('/download')
  await page.getByRole('button', { name: '查询发布版本', exact: true }).click()
  await expect(page.getByText('暂时无法查询发布版本。')).toBeVisible()
  await expect(page.locator('.am-picker-actions a')).toHaveAttribute('href', 'https://github.com/masgzy/AnythingMobile/releases')
  await expect(page.getByRole('button', { name: '重新查询', exact: true })).toBeEnabled()
})

test('stalled API times out after ten seconds and restores manual fallback', async ({ page }) => {
  await page.clock.install()
  let started = false
  await page.route(RELEASES_API, () => { started = true })
  await page.goto('/download')
  await page.getByRole('button', { name: '查询发布版本', exact: true }).click()
  await expect.poll(() => started).toBe(true)
  await expect(page.getByRole('button', { name: '查询中…', exact: true })).toBeDisabled()
  await page.clock.fastForward(10_100)
  await expect(page.getByText('暂时无法查询发布版本。')).toBeVisible()
  await expect(page.getByRole('button', { name: '重新查询', exact: true })).toBeEnabled()
  await expect(page.locator('.am-picker-actions a')).toHaveAttribute('href', 'https://github.com/masgzy/AnythingMobile/releases')
})

test('leaving download page aborts the pending request and a new visit starts idle', async ({ page }) => {
  let started = false
  let cancelled = false
  const errors: string[] = []
  page.on('requestfailed', request => { if (request.url() === RELEASES_API) cancelled = true })
  page.on('pageerror', error => errors.push(error.message))
  await page.route(RELEASES_API, () => { started = true })
  await page.goto('/download')
  await page.getByRole('button', { name: '查询发布版本', exact: true }).click()
  await expect.poll(() => started).toBe(true)
  await page.locator('.VPNavBarTitle a').click()
  await expect(page).toHaveURL('http://127.0.0.1:4173/')
  await expect.poll(() => cancelled).toBe(true)
  await page.locator('.am-hero').getByRole('link', { name: '下载 Android 版' }).click()
  await expect(page.getByText('按需查询，不自动联网。')).toBeVisible()
  expect(errors).toEqual([])
})
