// 构建前检查：中英文界面语言包的键必须一致（jt808.*、tree.* 是协议字段的英文名，中文直接用内核给的名字，不检查）
import { readFileSync } from 'node:fs'

const load = (f) => JSON.parse(readFileSync(new URL('../src/locales/' + f, import.meta.url), 'utf8'))
const keys = (o, p = '') =>
  Object.entries(o).flatMap(([k, v]) => (p === '' && (k === 'jt808' || k === 'tree' || k === 'gb32960') ? [] : v && typeof v === 'object' ? keys(v, p + k + '.') : [p + k]))

const zh = new Set(keys(load('zh-CN.json')))
const en = new Set(keys(load('en.json')))
const onlyZh = [...zh].filter((k) => !en.has(k))
const onlyEn = [...en].filter((k) => !zh.has(k))
if (onlyZh.length || onlyEn.length) {
  if (onlyZh.length) console.error('en.json 缺少：' + onlyZh.join(', '))
  if (onlyEn.length) console.error('zh-CN.json 缺少：' + onlyEn.join(', '))
  process.exit(1)
}
console.log(`语言包检查通过：${zh.size} 个键`)
