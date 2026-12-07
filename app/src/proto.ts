// 协议字段名、消息名的多语言：内核给 i18n 键和中文名，当前语言有翻译就用翻译，否则用中文名
import { i18n } from './i18n'

export function pt(key: string | undefined, fallback: string): string {
  const g = i18n.global
  if (key && g.te(key, g.locale.value)) return g.t(key)
  return fallback
}

/** 消息名：jt808.m.0200 */
const GB_NAMES: Record<string, string> = { 注册: 'gb28181.n.register', '注册（带认证）': 'gb28181.n.registerAuth', 注销: 'gb28181.n.unregister' }

export function msgName(id: string, fallback: string): string {
  // GB/T 28181：消息 ID 是 SIP 方法名或状态码，名字是 MANSCDP 的 CmdType（本身就是英文）
  if (id && !id.startsWith('0x')) return GB_NAMES[fallback] ? pt(GB_NAMES[fallback], fallback) : fallback
  if (!id) return fallback
  // 808 的消息 ID 是 2 字节（0x0200），32960 的命令是 1 字节（0x02）
  if (id.length === 4) return pt('gb32960.m.' + id.slice(2).toUpperCase(), fallback)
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

// ---------------------------------------------------------------- 字段树的英文
// 字段树来自协议库的解析器，名字和值是中文；英文界面按词典翻译常见的，认不出的保持原样

function treeDict(): Record<string, string> {
  const m = i18n.global.getLocaleMessage(i18n.global.locale.value) as Record<string, unknown>
  return (m.tree as Record<string, string>) || {}
}

function treeOne(n: string, dict: Record<string, string>): string {
  if (dict[n]) return dict[n]
  const x = n.match(/^附加信息 0x([0-9A-F]{2}) (.*)$/)
  if (x) return 'Additional info 0x' + x[1] + ' ' + pt('jt808.x.' + x[1], x[2])
  return n
}

export function treeName(name: string): string {
  if (i18n.global.locale.value === 'zh-CN') return name
  const dict = treeDict()
  return name
    .split(' / ')
    .map((p) => treeOne(p, dict))
    .join(' / ')
}

const VALUE_RULES: [RegExp, string][] = [
  [/^不加密$/, 'None'],
  [/^是$/, 'Yes'],
  [/^否$/, 'No'],
  [/^1：2019 版$/, '1: 2019'],
  [/^0：2011 \/ 2013 版$/, '0: 2011 / 2013'],
  [/（正确）/, ' (OK)'],
  [/（无报警）/, ' (no alarm)'],
  [/(\d+) 字节/g, '$1 bytes'],
  [/，附加信息 (\d+) 项/, ', $1 additional items'],
  [/ 颗$/, ' sats'],
  [/^(\d+) 项$/, '$1 items'],
  [/^（空）$/, '(empty)']
]

export function treeValue(v: string | null): string {
  if (!v || i18n.global.locale.value === 'zh-CN') return v || ''
  const m = v.match(/^0x([0-9A-F]{4}) (.+)$/)
  if (m) return '0x' + m[1] + ' ' + msgName('0x' + m[1], m[2])
  let s = v
  for (const [re, to] of VALUE_RULES) s = s.replace(re, to)
  return s
}
