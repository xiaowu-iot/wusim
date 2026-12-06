// 协议字段名、消息名的多语言：内核给 i18n 键和中文名，当前语言有翻译就用翻译，否则用中文名
import { i18n } from './i18n'

export function pt(key: string | undefined, fallback: string): string {
  const g = i18n.global
  if (key && g.te(key, g.locale.value)) return g.t(key)
  return fallback
}

/** 消息名：jt808.m.0200 */
export function msgName(id: string, fallback: string): string {
  if (!id || !id.startsWith('0x')) return fallback
  return pt('jt808.m.' + id.slice(2).toUpperCase().padStart(4, '0'), fallback)
}

export function fmtTime(ms: number, withMs = true): string {
  const d = new Date(ms)
  const p = (n: number, w = 2) => String(n).padStart(w, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}` + (withMs ? '.' + p(d.getMilliseconds(), 3) : '')
}

export function fmtDuration(ms: number): string {
  if (ms <= 0) return '—'
  const s = Math.floor(ms / 1000)
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const ss = s % 60
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${String(ss).padStart(2, '0')}` : `${m}:${String(ss).padStart(2, '0')}`
}
