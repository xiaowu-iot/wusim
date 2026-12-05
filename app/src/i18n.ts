import { createI18n } from 'vue-i18n'
import zhCN from './locales/zh-CN.json'
import en from './locales/en.json'

export type Lang = 'zh-CN' | 'en'

function detect(): Lang {
  const saved = localStorage.getItem('wusim-lang')
  if (saved === 'zh-CN' || saved === 'en') return saved
  return (navigator.language || '').toLowerCase().startsWith('zh') ? 'zh-CN' : 'en'
}

export const i18n = createI18n({
  legacy: false,
  locale: detect(),
  fallbackLocale: 'en',
  messages: { 'zh-CN': zhCN, en }
})

export function setLang(l: Lang): void {
  i18n.global.locale.value = l
  localStorage.setItem('wusim-lang', l)
  document.documentElement.lang = l
}
