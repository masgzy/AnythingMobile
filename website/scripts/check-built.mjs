import assert from 'node:assert/strict'
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs'
import { dirname, join, relative, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../.vitepress/dist')
const base = process.env.SITE_BASE || '/'
const origin = 'https://anything.996855.xyz'
const required = ['index.html', 'download.html', 'guide/index.html', 'guide/search.html', 'guide/indexing.html', 'guide/appearance.html', 'guide/performance.html', 'faq.html', 'privacy.html', 'changelog.html', 'about.html', '404.html', 'logo.svg', 'icon.png', 'sitemap.xml', 'robots.txt', 'CNAME']
for (const file of required) assert.ok(existsSync(join(root, file)), `Missing output: ${file}`)
assert.equal(readFileSync(join(root, 'CNAME'), 'utf8').trim(), 'anything.996855.xyz')
assert.ok(readFileSync(join(root, 'robots.txt'), 'utf8').includes(`${origin}/sitemap.xml`))
const sitemap = readFileSync(join(root, 'sitemap.xml'), 'utf8')
for (const path of ['', 'download', 'guide/search', 'privacy']) {
  assert.ok(sitemap.includes(`<loc>${origin}${base}${path}</loc>`), `Sitemap must respect SITE_BASE: ${path}`)
}

function walk(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap(entry => entry.isDirectory() ? walk(join(dir, entry.name)) : [join(dir, entry.name)])
}
const htmlFiles = walk(root).filter(file => file.endsWith('.html'))
let checked = 0
for (const file of htmlFiles) {
  const html = readFileSync(file, 'utf8')
  const rel = relative(root, file).split(sep).join('/')
  assert.ok(!/^(?:tests|e2e|scripts|test-results|playwright-report)\//.test(rel), `Test or tooling output leaked into the site: ${rel}`)
  assert.ok(html.includes('lang="zh-CN"'), `Missing Chinese language: ${rel}`)
  assert.ok(!/<(?:HomePage|DownloadPicker)(?:\s|\/|>)/i.test(html), `Unrendered component in ${rel}`)
  if (rel !== '404.html') assert.ok(html.includes('rel="canonical"'), `Missing canonical in ${rel}`)
  assert.ok(!/<script\b[^>]*src="https?:/i.test(html), `Remote script in ${rel}`)
  assert.ok(!/<(?:img|iframe)\b[^>]*src="(?:https?:)?\/\//i.test(html), `Remote embedded content in ${rel}`)
  for (const [tag] of html.matchAll(/<link\b[^>]*>/gi)) {
    const relationship = /\brel="([^"]+)"/i.exec(tag)?.[1] || ''
    const href = /\bhref="([^"]+)"/i.exec(tag)?.[1] || ''
    if (relationship.split(/\s+/).includes('stylesheet')) assert.ok(!/^(?:https?:)?\/\//i.test(href), `Remote stylesheet in ${rel}`)
  }
  const pageUrl = new URL(base + rel.replace(/index\.html$/, '').replace(/\.html$/, ''), origin)
  for (const match of html.matchAll(/<(?:a|link|script|img)\b[^>]*?\b(?:href|src)="([^"]+)"/g)) {
    const raw = match[1].replaceAll('&amp;', '&')
    if (/^(?:data:|mailto:|tel:)/.test(raw)) continue
    const url = new URL(raw, pageUrl)
    if (url.origin !== origin) continue
    assert.ok(url.pathname.startsWith(base), `Link escapes SITE_BASE: ${rel} -> ${raw}`)
    const path = decodeURIComponent(url.pathname.slice(base.length))
    const target = [join(root, path), join(root, path + '.html'), join(root, path, 'index.html')].find(candidate => existsSync(candidate) && statSync(candidate).isFile())
    assert.ok(target, `Broken local link: ${rel} -> ${raw}`)
    if (url.hash && target.endsWith('.html')) {
      const targetHtml = readFileSync(target, 'utf8')
      const id = decodeURIComponent(url.hash.slice(1))
      assert.ok(targetHtml.includes(`id="${id}"`), `Missing anchor: ${rel} -> ${raw}`)
    }
    checked++
  }
}
const home = readFileSync(join(root, 'index.html'), 'utf8')
assert.ok(home.includes('文件很多，'), 'Home headline must be rendered at build time')
assert.ok(home.includes('非应用截图'), 'Demo must remain clearly labelled')
const download = readFileSync(join(root, 'download.html'), 'utf8')
assert.ok(download.includes('按需查询，不自动联网。'), 'Download must not require a network request to render')
assert.ok(download.includes('检测连接延迟'), 'Mirror probes must have an explicit user action')
assert.ok(/<option\b(?=[^>]*value="arm64-v8a")(?=[^>]*\bselected)[^>]*>/.test(download), 'ARM64 must be the pre-rendered recommended default')
for (const domain of ['v4.gh-proxy.org', 'v6.gh-proxy.org', 'github.cnxiaobai.com']) {
  assert.ok(download.includes(domain), `Missing configured mirror: ${domain}`)
}
for (const file of walk(join(root, 'assets')).filter(file => file.endsWith('.css'))) {
  const css = readFileSync(file, 'utf8')
  assert.ok(!/@import\s+(?:url\(\s*)?['"]?(?:https?:)?\/\//i.test(css), 'No remote CSS imports')
  assert.ok(!/url\(\s*['"]?(?:https?:)?\/\//i.test(css), 'No remote CSS images or fonts')
}
console.log(`Built site checked: ${htmlFiles.length} HTML pages, ${checked} local links/resources, root ${base}`)
