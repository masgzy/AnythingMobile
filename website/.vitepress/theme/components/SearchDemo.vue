<script setup lang="ts">
import { computed, ref } from 'vue'
import { withBase } from 'vitepress'
import AmIcon from './AmIcon.vue'
import DemoHighlight from './DemoHighlight.vue'

type Mode = 'name' | 'content' | 'directory'
type Example = { name: string; path: string; size: string; kind: string; content?: string }
const modes: { id: Mode; label: string }[] = [
  { id: 'name', label: '文件名' }, { id: 'content', label: '文档正文' }, { id: 'directory', label: '目录名' }
]
const examples: Example[] = [
  { name: '项目计划书.docx', path: 'Documents / 工作', size: '286 KB', kind: 'word', content: '新项目的阶段安排与预算规划，在这里逐项记录。' },
  { name: '项目需求说明.pdf', path: 'Download / 项目资料', size: '1.2 MB', kind: 'pdf', content: '本次产品的核心需求、交付范围与验收标准。' },
  { name: '项目预算表.xlsx', path: 'Documents / 表格', size: '42 KB', kind: 'sheet', content: '项目预算分为设计、开发和测试三个部分。' },
  { name: '项目复盘纪要.docx', path: 'Download / 会议', size: '128 KB', kind: 'word', content: '回顾项目进度与本月预算执行情况，讨论下一步计划。' },
  { name: '旅行清单.pdf', path: 'Download / 生活', size: '76 KB', kind: 'pdf', content: '出发前的证件、衣物和相机清单，以及交通预算。' },
  { name: '年度总结.pptx', path: 'Documents / 演示', size: '3.4 MB', kind: 'word', content: '年度成果、团队协作与下一年的计划。' },
  { name: '海边日落.jpg', path: 'DCIM / Camera', size: '2.8 MB', kind: 'image' }
]
const directories: Example[] = [
  { name: 'Download', path: '内部存储', kind: 'folder', size: '目录' },
  { name: '项目资料', path: '内部存储 / Download', kind: 'folder', size: '目录' },
  { name: 'Documents', path: '内部存储', kind: 'folder', size: '目录' },
  { name: 'Camera', path: '内部存储 / DCIM', kind: 'folder', size: '目录' }
]
const query = ref('项目')
const mode = ref<Mode>('name')
const resultList = ref<HTMLElement>()
const input = ref<HTMLInputElement>()
const needle = computed(() => query.value.trim())
const matches = computed(() => (mode.value === 'directory' ? directories : examples).filter(file => {
  const text = mode.value === 'content' ? file.content : file.name
  return text !== undefined && text.toLowerCase().includes(needle.value.toLowerCase())
}))
function choose(nextMode: Mode, nextQuery?: string) {
  mode.value = nextMode
  if (nextQuery !== undefined) query.value = nextQuery
  if (resultList.value) resultList.value.scrollTop = 0
}
function clear() { query.value = ''; input.value?.focus() }
</script>

<template>
  <div class="am-demo" role="group" aria-label="使用虚构样例的搜索概念演示，非应用截图">
    <div class="am-demo-backdrop" aria-hidden="true"></div>
    <div class="am-demo-topline"><span>LESS BROWSING.</span><span>MORE FINDING. ↙</span></div>
    <div class="am-phone">
      <div class="am-phone-status" aria-hidden="true"><span>9:41</span><span>▂▄▆ &nbsp; ▰</span></div>
      <div class="am-phone-body">
        <div class="am-phone-heading"><strong>Anything</strong><img :src="withBase('/logo.svg')" alt="" width="30" height="30"></div>
        <div class="am-demo-search">
          <AmIcon name="search" :size="18" />
          <input id="demo-query" ref="input" v-model="query" type="search" maxlength="80" placeholder="输入样例关键词" aria-label="在样例文件中搜索" autocomplete="off" spellcheck="false">
          <button type="button" :disabled="!query" aria-label="清空样例搜索" @click="clear"><AmIcon name="close" :size="14" /></button>
        </div>
        <div class="am-demo-tabs" role="group" aria-label="样例搜索范围">
          <button v-for="item in modes" :key="item.id" type="button" :aria-pressed="mode === item.id" @click="choose(item.id)">{{ item.label }}</button>
        </div>
        <div class="am-demo-meta"><span role="status" aria-live="polite">{{ matches.length }} 个样例结果</span><span>仅页面内样例</span></div>
        <div ref="resultList" class="am-demo-results" tabindex="0" role="region" aria-label="样例搜索结果">
          <div v-for="file in matches" :key="file.name" class="am-file">
            <span class="am-file-icon" :class="file.kind"><AmIcon :name="file.kind === 'folder' ? 'folder' : 'file'" :size="18" /></span>
            <div class="am-file-text"><div class="am-file-name"><DemoHighlight :text="file.name" :query="mode === 'content' ? '' : needle" /></div><div class="am-file-path">{{ file.path }}</div><div v-if="mode === 'content' && file.content" class="am-file-snippet"><DemoHighlight :text="file.content" :query="needle" /></div></div>
            <span class="am-file-size">{{ file.size }}</span>
          </div>
          <p v-if="!matches.length" class="am-demo-empty">样例中没有匹配项，换个关键词试试。</p>
        </div>
      </div>
      <div class="am-phone-bottom" aria-hidden="true"><span class="selected"><AmIcon name="search" :size="18" />搜索</span><span><AmIcon name="folder" :size="18" />目录</span><span><AmIcon name="settings" :size="18" />设置</span></div>
    </div>
    <div class="am-floating-note"><AmIcon name="shield" :size="25" /><div><strong>你的文件，只在本机。</strong><small>LOCAL SEARCH. YOUR CONTROL.</small></div></div>
    <p class="am-demo-caption">概念示意 · 非应用截图，仅作简化样例匹配</p>
    <div class="am-demo-try"><span>试着搜搜</span><button type="button" @click="choose('name', '项目')">项目</button><button type="button" @click="choose('content', '预算')">正文：预算</button><button type="button" @click="choose('directory', 'Download')">目录：Download</button></div>
  </div>
</template>
