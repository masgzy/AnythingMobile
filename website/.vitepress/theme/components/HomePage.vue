<script setup lang="ts">
import { withBase } from 'vitepress'
import AmIcon from './AmIcon.vue'
import SearchDemo from './SearchDemo.vue'

const github = 'https://github.com/masgzy/AnythingMobile'
const features = [
  { icon: 'zap', title: 'Rust 检索引擎', detail: '为本地搜索而生' },
  { icon: 'file', title: '不止搜索文件名', detail: 'Office 与 PDF 全文检索' },
  { icon: 'phone', title: '数据留在设备上', detail: '索引、解析与搜索均在本地' },
  { icon: 'github', title: '代码公开可查', detail: '免费使用，欢迎一起改进' }
]
const steps = [
  { number: '01', icon: 'folder', title: '选好搜索范围', detail: '根据需要授予文件访问权限，或通过系统文件夹选择器添加目录。仅收录当前有权读取的内容。' },
  { number: '02', icon: 'zap', title: '等第一次索引完成', detail: '先用一点时间认识你的文件，之后按变化增量更新。实际耗时取决于设备、文件数量和文档复杂度。' },
  { number: '03', icon: 'search', title: '输入关键词，找到它', detail: '切换文件名、文档正文与目录名页签。找到后查看位置，直接打开，或分享给需要的人。' }
]
</script>

<template>
  <div class="am-home">
    <section class="am-wrap am-hero" aria-labelledby="hero-title">
      <div class="am-hero-copy">
        <div class="am-eyebrow"><span class="am-dot"></span>开源的 Android 本地文件搜索工具</div>
        <h1 id="hero-title">文件很多，<br>找到<span class="am-highlight">很简单。</span></h1>
        <p class="am-hero-desc">记得名字，或只记得文档里的关键词。<br>Anything 帮你找回散落在手机里的文件，<br>不用一层一层翻文件夹。</p>
        <div class="am-actions"><a class="am-button" :href="withBase('/download')"><AmIcon name="download" :size="18" />下载 Android 版<AmIcon name="arrow" :size="18" /></a><a class="am-button secondary" :href="withBase('/guide/')">快速上手<AmIcon name="external" :size="17" /></a></div>
        <p class="am-hero-footnote">Android 7.0+ · 免费开源 · 目前处于 Alpha 阶段</p>
        <div class="am-hero-values"><span><AmIcon name="check" :size="15" />本地检索</span><span><AmIcon name="check" :size="15" />没有广告</span><span><AmIcon name="check" :size="15" />没有追踪</span></div>
      </div>
      <SearchDemo />
    </section>
    <div class="am-wrap am-principles" role="group" aria-label="产品特点"><div v-for="feature in features" :key="feature.title"><AmIcon :name="feature.icon" /><div><strong>{{ feature.title }}</strong><small>{{ feature.detail }}</small></div></div></div>

    <section id="features" class="am-wrap am-section" aria-labelledby="features-title">
      <div class="am-section-head"><div><div class="am-eyebrow">01 / MADE TO FIND</div><h2 id="features-title">少一点翻找，多一点找到。</h2></div><p>下载目录里的合同、聊天里保存的表格、忘记放在哪的演示稿。让文件回到触手可及的地方。</p></div>
      <div class="am-feature-grid">
        <article class="am-feature-card primary"><div class="am-card-kicker"><span>不止名字，内容也算数</span><AmIcon name="file" :size="19" /></div><h3>只记得几个词？<br>那就搜关键词。</h3><p>为 Office 文档与 PDF 建立全文索引，配合中文分词检索。文件名忘了，正文还能帮你找到线索。</p><div class="am-formats" role="img" aria-label="支持 DOCX、PDF、XLSX、PPTX 等文档格式"><span v-for="format in ['DOCX', 'PDF', 'XLSX', 'PPTX']" :key="format"><AmIcon name="file" :size="17" />{{ format }}</span></div><a class="am-card-link" :href="withBase('/guide/search')">了解正文搜索的范围与限制<AmIcon name="arrow" :size="14" /></a></article>
        <article class="am-feature-card"><div class="am-card-kicker"><span>把范围缩小一点</span><AmIcon name="search" :size="19" /></div><h3>找什么，<br>你说了算。</h3><p>按文件名、文档正文或目录名分别搜索。再用文件类型、目录条件和排序，让结果更接近你要的。</p><div class="am-syntax"><AmIcon name="search" :size="16" /><code>dir:Download</code><span>合同</span></div><small>例如：查找父目录路径含 Download 的合同</small><a class="am-card-link" :href="withBase('/guide/search')">查看搜索语法<AmIcon name="arrow" :size="14" /></a></article>
        <article class="am-feature-card"><div class="am-card-kicker"><span>让搜索范围更贴近需要</span><AmIcon name="folder" :size="19" /></div><h3>搜索的边界，<br>由你来定。</h3><p>全盘或指定目录，按自己的需要选择。通过系统文件夹选择器授权目录，保留对收录范围的控制。</p><div class="am-scope" role="group" aria-label="指定目录范围示意"><span><AmIcon name="folder" :size="15" />Download<AmIcon name="check" :size="15" /></span><span><AmIcon name="folder" :size="15" />Documents<AmIcon name="check" :size="15" /></span><span><AmIcon name="shield" :size="15" />仅收录有权限读取的内容</span></div><a class="am-card-link" :href="withBase('/guide/indexing')">了解权限与索引<AmIcon name="arrow" :size="14" /></a></article>
      </div>
      <article class="am-privacy-panel"><span class="am-privacy-icon"><AmIcon name="shield" :size="30" /></span><div><h3>文件属于你，搜索也应该。</h3><p>索引、解析和检索不上传文件，不收集遥测。标准版仅为检查更新而联网；如果你希望应用完全不联网，还有不声明 INTERNET 权限的离线版。</p></div><a class="am-text-link" :href="withBase('/privacy')">阅读隐私说明<AmIcon name="arrow" :size="16" /></a></article>
    </section>

    <section class="am-wrap am-section" aria-labelledby="looks-title">
      <div class="am-section-head"><div><div class="am-eyebrow">02 / FEELS LIKE YOURS</div><h2 id="looks-title">一个工具，三种顺手的模样。</h2></div><p>Material Design 3、Miuix 与 Mochi。选择喜欢的设计语言，也保留熟悉的搜索方式。</p></div>
      <div class="am-looks-grid"><a v-for="(look, index) in ['Material Design 3', 'Miuix · HyperOS 风格', 'Mochi · 麻薯']" :key="look" :href="withBase('/guide/appearance')" class="am-look" :class="'look-' + index"><div class="am-look-sample" aria-hidden="true"><span>Anything</span><i><AmIcon name="search" :size="15" />搜索你的文件</i><div><b></b><b></b><b></b></div></div><div class="am-look-name"><strong>{{ look }}</strong><AmIcon name="external" :size="16" /></div></a></div><p class="am-small-note">上方为风格概念示意，不是应用截图；实际效果随系统、主题和应用版本变化。</p>
    </section>

    <section class="am-wrap am-section" aria-labelledby="start-title">
      <div class="am-section-head"><div><div class="am-eyebrow">03 / A SIMPLE START</div><h2 id="start-title">三步，让文件好找起来。</h2></div><a class="am-text-link" :href="withBase('/guide/')">阅读完整使用说明<AmIcon name="arrow" :size="16" /></a></div><div class="am-steps"><article v-for="step in steps" :key="step.number"><div class="am-step-number">{{ step.number }}</div><h3>{{ step.title }}</h3><p>{{ step.detail }}</p><AmIcon :name="step.icon" :size="19" /></article></div>
    </section>

    <section class="am-wrap am-section" aria-labelledby="download-title"><div class="am-download-banner"><div><div class="am-eyebrow">04 / LESS LOST. MORE FOUND.</div><h2 id="download-title">下一次找文件，<br>换个简单的方式。</h2><p>免费，不用注册账号。选一个适合你的版本，把它装进手机。</p><div class="am-actions"><a class="am-button" :href="withBase('/download')"><AmIcon name="download" :size="18" />选择安装包<AmIcon name="arrow" :size="18" /></a><a class="am-text-link" :href="withBase('/download#体验主分支-ci-版')">了解 CI 体验版<AmIcon name="external" :size="15" /></a></div></div><div class="am-download-art" aria-hidden="true"><img :src="withBase('/icon.png')" alt="" width="144" height="144" loading="lazy"><span>KEEP IT LOCAL.</span></div></div><p class="am-small-note">发布版仍处于 Alpha 阶段。升级前请阅读签名说明；CI 版独立安装，设置与索引不互通。</p></section>

    <section class="am-wrap am-section am-home-faq" aria-labelledby="faq-title"><div><div class="am-eyebrow">05 / GOOD TO KNOW</div><h2 id="faq-title">还有些问题？</h2><p>先了解它能做什么，<br>也了解它暂时做不到什么。</p><a class="am-text-link" :href="withBase('/faq')">查看全部常见问题<AmIcon name="arrow" :size="16" /></a></div><div class="am-faq-list"><details open><summary>我的文件会被上传吗？</summary><p>不会。索引、解析与检索都在本机完成。标准版仅为检查更新访问 GitHub API；离线版不声明联网权限。更多细节见<a :href="withBase('/privacy')">隐私说明</a>。</p></details><details><summary>支持搜索哪些文件的正文？</summary><p>支持 DOCX、XLSX、PPTX、PDF，以及旧版 DOC、XLS、PPT、WPS 的兜底解析。加密、损坏或无法提取文本的文件可能失败；TXT、Markdown、代码与 EPUB 暂不参与全文索引，但仍可搜索文件名。</p></details><details><summary>第一次索引要等多久？</summary><p>取决于设备、授权方式、文件数量与文档复杂度。我们不把合成样本或模拟器成绩当作真机承诺。详情见<a :href="withBase('/guide/performance')">性能测试说明</a>。</p></details><details><summary>我应该下载哪个版本？</summary><p>优先下载发布版，不确定架构时选 universal。标准版支持检查更新，离线版不联网。CI 版用于尝鲜，与发布版独立安装。前往<a :href="withBase('/download')">下载页</a>查看选择与升级说明。</p></details></div></section>

    <section class="am-wrap am-closing"><div><h2>一个小工具，一起把它做好。</h2><p>灵感来自 Everything，为 Android 而做。欢迎反馈问题、贡献代码，或留下一个 Star。</p></div><a class="am-button secondary" :href="github" target="_blank" rel="noopener noreferrer"><AmIcon name="github" :size="19" />在 GitHub 上认识它<AmIcon name="external" :size="16" /></a></section>
  </div>
</template>
