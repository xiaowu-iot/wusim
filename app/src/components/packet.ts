// 报文视图的着色：字段树里「消息头」「消息体」这类分组拆成子字段，每段一种颜色，字节和字段互相高亮
import type { Field, Frame } from '../api'

export type Seg = { field: Field; color: number }

export function segments(frame: Frame | null): Seg[] {
  if (!frame) return []
  const out: Seg[] = []
  let c = 0
  for (const f of frame.fields) {
    const kids = f.children && f.children.length ? f.children : [f]
    for (const k of kids) {
      if (k.length <= 0) continue
      const isCs = f === kids[0] && kids.length === 1 && f.name.includes('校验')
      out.push({ field: k, color: isCs ? 0 : (c++ % 7) + 1 })
    }
  }
  return out
}

/** 每个字节属于第几段，-1 表示不属于任何段 */
export function byteSegs(frame: Frame | null, segs: Seg[]): number[] {
  if (!frame) return []
  const n = frame.hex.length / 2
  const arr = new Array<number>(n).fill(-1)
  segs.forEach((s, i) => {
    for (let b = s.field.offset; b < s.field.offset + s.field.length && b < n; b++) arr[b] = i
  })
  return arr
}

export function hexBytes(hex: string): string[] {
  const clean = hex.replace(/\s+/g, '')
  const out: string[] = []
  for (let i = 0; i < clean.length; i += 2) out.push(clean.slice(i, i + 2).toUpperCase())
  return out
}
