// 日志「摘要」列：内核给结构化的值，这里按当前语言拼成一行
import type { LogEntry } from './api'
import { i18n } from './i18n'

export function summary(e: LogEntry): string {
  const s = e.sum || {}
  const t = i18n.global.t
  if (s.lat !== undefined) {
    let r = `${(s.lat as number).toFixed(6)}, ${(s.lng as number).toFixed(6)} · ${(s.speed as number).toFixed(1)} km/h`
    if (s.alarm) r += ' · ' + t('log.sum.alarm') + ' 0x' + (s.alarm as number).toString(16).toUpperCase().padStart(8, '0')
    return r
  }
  if (s.replyId !== undefined) return `→ ${s.replyId} #${s.replySerial} · ${t('log.sum.result')} ${s.result}`
  if (s.authCode !== undefined) return `${t('log.sum.result')} ${s.result} · ${t('log.sum.authCode')} ${s.authCode}`
  if (s.replySerial !== undefined) return t('log.sum.reply', { n: s.replySerial })
  if (s.result !== undefined) return `${t('log.sum.result')} ${s.result}`
  if (s.count !== undefined) return `${s.count} ${t('log.sum.items')}${s.blind ? ' · ' + t('log.sum.blind') : ''}`
  if (s.plate !== undefined) return String(s.plate)
  if (s.cseq !== undefined) return 'CSeq ' + s.cseq
  return ''
}
