import { defineConfig } from 'vitepress'

const origin = 'https://anything.996855.xyz'
// Root on the planned custom domain; SITE_BASE also permits a project-Pages preview.
const base = process.env.SITE_BASE || '/'
if (!/^\/(?:[A-Za-z0-9_-]+\/)*$/.test(base)) {
  throw new Error('SITE_BASE must be / or a slash-delimited path such as /AnythingMobile/')
}

export default defineConfig({
  lang: 'zh-CN',
  title: 'Anything',
  titleTemplate: ':title · Anything',
  description: '开源的 Android 本地文件搜索工具，搜索文件名、Office 与 PDF 正文。文件很多，找到很简单。',
  base,
  cleanUrls: true,
  lastUpdated: false,
  srcExclude: ['README.md', 'tests/**', 'e2e/**', 'scripts/**', 'test-results/**', 'playwright-report/**', 'node_modules/**'],
  sitemap: { hostname: origin + base },
  head: [
    ['link', { rel: 'icon', type: 'image/svg+xml', href: base + 'logo.svg' }],
    ['meta', { name: 'theme-color', content: '#f8f8f3' }],
    ['meta', { property: 'og:type', content: 'website' }],
    ['meta', { property: 'og:locale', content: 'zh_CN' }],
    ['meta', { property: 'og:site_name', content: 'Anything' }],
    ['meta', { property: 'og:image', content: origin + base + 'icon.png' }]
  ],
  transformHead({ pageData }) {
    const path = pageData.relativePath.replace(/(^|\/)index\.md$/, '$1').replace(/\.md$/, '')
    if (pageData.relativePath === '404.md') return [['meta', { name: 'robots', content: 'noindex' }]]
    const url = origin + base + path
    return [
      ['link', { rel: 'canonical', href: url }],
      ['meta', { property: 'og:url', content: url }],
      ['meta', { property: 'og:title', content: pageData.title ? `${pageData.title} · Anything` : 'Anything' }],
      ['meta', { property: 'og:description', content: pageData.description || '文件很多，找到很简单。开源的 Android 本地文件搜索工具。' }]
    ]
  },
  themeConfig: {
    logo: '/logo.svg',
    siteTitle: 'Anything',
    nav: [
      { text: '首页', link: '/' },
      { text: '下载', link: '/download' },
      { text: '使用指南', link: '/guide/', activeMatch: '/guide/' },
      { text: '常见问题', link: '/faq' },
      { text: '了解更多', items: [
        { text: '更新记录', link: '/changelog' },
        { text: '隐私说明', link: '/privacy' },
        { text: '关于与贡献', link: '/about' }
      ] }
    ],
    socialLinks: [{ icon: 'github', link: 'https://github.com/masgzy/AnythingMobile', ariaLabel: '在 GitHub 查看 Anything 源码' }],
    sidebar: [
      { text: '开始使用', items: [
        { text: '下载安装', link: '/download' },
        { text: '快速上手', link: '/guide/' }
      ] },
      { text: '使用指南', items: [
        { text: '搜索与筛选', link: '/guide/search' },
        { text: '权限与索引', link: '/guide/indexing' },
        { text: '外观与主题', link: '/guide/appearance' },
        { text: '理解性能测试', link: '/guide/performance' }
      ] },
      { text: '更多信息', items: [
        { text: '常见问题', link: '/faq' },
        { text: '更新记录', link: '/changelog' },
        { text: '隐私说明', link: '/privacy' },
        { text: '关于与贡献', link: '/about' }
      ] }
    ],
    outline: { label: '本页目录', level: [2, 3] },
    search: {
      provider: 'local',
      options: {
        translations: {
          button: { buttonText: '搜索文档', buttonAriaLabel: '搜索站内文档' },
          modal: {
            displayDetails: '显示详细内容', resetButtonTitle: '清空搜索',
            backButtonTitle: '关闭搜索', noResultsText: '没有找到相关文档',
            footer: { selectText: '选择', navigateText: '切换', closeText: '关闭' }
          }
        }
      }
    },
    editLink: { pattern: 'https://github.com/masgzy/AnythingMobile/edit/main/website/:path', text: '在 GitHub 改进此页' },
    docFooter: { prev: '上一页', next: '下一页' },
    sidebarMenuLabel: '文档导航',
    returnToTopLabel: '返回顶部',
    darkModeSwitchLabel: '切换主题',
    lightModeSwitchTitle: '切换到浅色模式',
    darkModeSwitchTitle: '切换到深色模式',
    skipToContentLabel: '跳至主要内容',
    footer: {
      message: '免费开源 · GPL-3.0 · 索引与搜索在本机完成',
      copyright: 'Anything / AnythingMobile · Made for finding, not tracking.'
    }
  }
})
