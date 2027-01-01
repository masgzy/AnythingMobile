import type { Theme } from 'vitepress'
import DefaultTheme from 'vitepress/theme-without-fonts'
import HomePage from './components/HomePage.vue'
import DownloadPicker from './components/DownloadPicker.vue'
import './style.css'

export default {
  extends: DefaultTheme,
  enhanceApp({ app }) {
    app.component('HomePage', HomePage)
    app.component('DownloadPicker', DownloadPicker)
  }
} satisfies Theme
