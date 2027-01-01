<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { fetchReleases } from '../../lib/fetch-releases'
import { pickDownload, RELEASES_URL, type Architecture, type Release, type Variant } from '../../lib/releases'
import { DOWNLOAD_SOURCES, MIRROR_SOURCES, getDownloadUrl, probeMirror, type DownloadSourceId, type ProbeResult } from '../../lib/mirrors'
import AmIcon from './AmIcon.vue'

const architecture = ref<Architecture>('arm64-v8a')
const variant = ref<Variant>('standard')
const sourceId = ref<DownloadSourceId>('github')
const releases = ref<Release[]>([])
const state = ref<'idle' | 'loading' | 'ready' | 'error'>('idle')
const selection = computed(() => pickDownload(releases.value, architecture.value, variant.value))
const downloadUrl = computed(() => selection.value?.asset ? getDownloadUrl(selection.value.asset, sourceId.value) : null)
const packagePattern = computed(() => `…-${architecture.value}${variant.value === 'offline' ? '_offline' : ''}.apk`)
const label = computed(() => variant.value === 'offline' ? '离线版' : '标准版')
const size = computed(() => selection.value?.asset ? (selection.value.asset.size / 1024 / 1024).toFixed(2) + ' MiB' : '')
const probing = ref(false)
const probeResults = ref<Record<string, ProbeResult | { status: 'loading' }>>({})
let controller: AbortController | undefined
let requestId = 0
let probeController: AbortController | undefined
let probeId = 0

function probeLabel(id: string) {
  const result = probeResults.value[id]
  if (!result) return '未检测'
  if (result.status === 'loading') return '检测中…'
  if (result.status === 'response') return `响应 ${result.ms} ms${result.httpStatus >= 400 ? `（HTTP ${result.httpStatus}）` : ''}`
  if (result.status === 'timeout') return '超时（5 秒）'
  return '未能测得'
}

async function probeConnections() {
  if (probing.value) return
  const id = ++probeId
  const current = new AbortController()
  probeController = current
  probing.value = true
  probeResults.value = Object.fromEntries(MIRROR_SOURCES.map(source => [source.id, { status: 'loading' as const }]))
  try {
    await Promise.all(MIRROR_SOURCES.map(async source => {
      const result = await probeMirror(source.id, current.signal)
      if (id === probeId) probeResults.value[source.id] = result
    }))
  } finally { if (id === probeId) probing.value = false }
}

async function queryRelease() {
  if (state.value === 'loading') return
  const id = ++requestId
  const requestController = new AbortController()
  controller = requestController
  const signal = requestController.signal
  state.value = 'loading'
  const timeout = setTimeout(() => requestController.abort(), 10_000)
  try {
    const result = await fetchReleases(signal)
    if (id !== requestId) return
    releases.value = result
    state.value = 'ready'
  } catch {
    if (id === requestId) { releases.value = []; state.value = 'error' }
  } finally { clearTimeout(timeout) }
}
function stopRequests() {
  requestId++
  controller?.abort()
  probeId++
  probeController?.abort()
  if (state.value === 'loading') { releases.value = []; state.value = 'idle' }
  probing.value = false
  probeResults.value = {}
}
// Vue unmount covers SPA routes; pagehide also covers full navigation/BFCache.
onMounted(() => window.addEventListener('pagehide', stopRequests))
onBeforeUnmount(() => { window.removeEventListener('pagehide', stopRequests); stopRequests() })
</script>

<template>
  <div class="am-picker" aria-label="安装包选择" role="group" :aria-busy="state === 'loading'">
    <div class="am-picker-heading"><span class="am-eyebrow">CHOOSE YOUR BUILD</span><span class="am-picker-badge">发布版 · 包含 Alpha</span></div>
    <fieldset class="am-variant-picker"><legend>应用类型</legend><label><input v-model="variant" type="radio" name="variant" value="standard"><span><strong>标准版</strong><small>支持联网检查更新</small></span></label><label><input v-model="variant" type="radio" name="variant" value="offline"><span><strong>离线版</strong><small>不声明联网权限</small></span></label></fieldset>
    <label class="am-select-label" for="architecture">设备架构<span>默认推荐 ARM64，未自动识别设备</span></label>
    <select id="architecture" v-model="architecture"><option value="arm64-v8a">arm64-v8a · ARM64（推荐，大多数现代手机）</option><option value="universal">universal · 通用版（不确定架构时选择）</option><option value="armeabi-v7a">armeabi-v7a · 较早的 32 位设备</option><option value="x86_64">x86_64 · 模拟器 / ChromeOS</option></select>
    <p class="am-package-pattern" data-testid="package-pattern">文件名末尾：{{ packagePattern }}</p>
    <fieldset class="am-source-picker">
      <legend>下载线路 <span>大陆网络可尝试第三方镜像</span></legend>
      <label v-for="source in DOWNLOAD_SOURCES" :key="source.id" class="am-source-option" :data-testid="`source-${source.id}`">
        <input v-model="sourceId" type="radio" name="download-source" :value="source.id">
        <span class="am-source-info"><strong>{{ source.name }}</strong><small>{{ source.node }}<template v-if="source.prefix"> · {{ source.prefix.replace('https://', '').replace(/\/$/, '') }}</template></small></span>
        <span class="am-source-latency" :data-testid="`latency-${source.id}`">{{ source.id === 'github' ? '官方源' : probeLabel(source.id) }}</span>
      </label>
    </fieldset>
    <div class="am-probe-actions"><button type="button" class="am-button secondary" :disabled="probing" @click="probeConnections">{{ probing ? '检测中…' : '检测连接延迟' }}</button><span role="status" aria-live="polite">{{ probing ? '正在从你的浏览器检测 3 条镜像线路，最多 5 秒…' : Object.keys(probeResults).length ? '本次检测结束，结果仅供参考；下载线路不会自动切换。' : '仅点击才检测，不下载 APK。' }}</span></div>
    <p class="am-picker-note">检测通过镜像请求公开许可证文件的响应头，显示本次浏览器请求耗时，不是 Ping 或下载速度。HTTP 错误会注明状态码；有响应不保证 APK 可下载，未测得也可能是跨域策略限制。</p>
    <p class="am-mirror-warning">镜像为第三方服务。检测会请求全部三条镜像，下载仅使用所选线路；相应服务会收到 IP 等连接信息。节点描述仅作线路标识，不保证实际位置或协议。建议优先官方直连，使用镜像后核对 APK 签名。本站不替你验证安装包。</p>
    <div class="am-release-status" role="status" aria-live="polite">
      <template v-if="state === 'idle'"><strong>按需查询，不自动联网。</strong><span>点击后向 GitHub API 查询本仓库发布版本；不扫描或识别你的设备。</span></template>
      <template v-else-if="state === 'loading'"><strong>正在查询 GitHub 发布版本…</strong><span>最多等待 10 秒，失败后仍可手动打开发布页。</span></template>
      <template v-else-if="state === 'error'"><strong>暂时无法查询发布版本。</strong><span>可能是网络、超时、API 限流或发布数据暂不可用。可重试，或直接前往 GitHub Releases。</span></template>
      <template v-else-if="selection"><strong>{{ selection.release.tag }}<span class="am-pre-label">{{ selection.release.prerelease ? '预发布' : '发布版' }}</span></strong><span v-if="selection.asset">{{ label }} · {{ architecture }} · {{ size }}</span><span v-else>此发布缺少所选安装包，未自动替换成旧版本。请更换选项，或查看该发布的说明。</span></template>
    </div>
    <div class="am-picker-actions"><button type="button" class="am-button secondary" :disabled="state === 'loading'" @click="queryRelease"><AmIcon name="search" :size="17" />{{ state === 'loading' ? '查询中…' : state === 'idle' ? '查询发布版本' : '重新查询' }}</button><a v-if="state === 'ready' && downloadUrl" class="am-button" :href="downloadUrl" target="_blank" rel="noopener noreferrer" data-testid="apk-download"><AmIcon name="download" :size="17" />{{ sourceId === 'github' ? '下载' : '镜像下载' }}{{ label }} APK<AmIcon name="external" :size="15" /></a><a v-else class="am-button" :href="selection?.release.htmlUrl || RELEASES_URL" target="_blank" rel="noopener noreferrer"><AmIcon name="external" :size="17" />前往 GitHub 发布页</a></div>
    <a v-if="state === 'ready' && selection?.asset && sourceId !== 'github'" class="am-official-fallback" :href="selection.asset.url" target="_blank" rel="noopener noreferrer" data-testid="official-download">镜像失败？使用 GitHub 官方直连 ↗</a>
    <p class="am-picker-note">仅展示 GitHub 返回列表中的首个可识别非草稿发布，保留 Alpha / Beta / RC 预发布；不将 CI 包混入发布版。包名和下载地址须匹配本仓库。</p>
  </div>
</template>
