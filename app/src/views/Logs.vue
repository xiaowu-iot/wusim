<script setup lang="ts">
// 收发日志：实时表（只画看得见的行，几千条也不卡）、筛选、暂停、导出；点一条看字段树，能在工作台打开或重发
import { computed, nextTick, onActivated, onDeactivated, onMounted, onUnmounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { api, type Frame, type LogEntry } from '../api'
import PacketView from '../components/PacketView.vue'
import { fmtTime, msgName } from '../proto'
import { go, loadLogs, store, toast } from '../store'
import { summary } from '../summary'

const { t } = useI18n()
const q = ref('')
const phone = ref('')
const dir = ref<'' | 'up' | 'down'>('')
const onlyProblems = ref(false)
const follow = ref(true)
const sel = ref<LogEntry | null>(null)
type Lat = { count: number; avgMs: number; maxMs: number }
const stats = ref<{ messages: { msgId: string; name: string; up: number; down: number }[]; platformLatency: Lat; terminalLatency: Lat } | null>(null)
const showStats = ref(false)
let statsTimer = 0
async function loadStats() {
  try {
    stats.value = await api('GET', '/logs/stats')
  } catch {
    // 下一轮再试
  }
}
watch(showStats, (on) => {
  clearInterval(statsTimer)
  if (on) {
    loadStats()
    statsTimer = window.setInterval(loadStats, 2000)
  }
})
onUnmounted(() => clearInterval(statsTimer))
// 页面被缓存起来（切到别的页）时不轮询，回来再接着
onDeactivated(() => clearInterval(statsTimer))
onActivated(() => {
  if (showStats.value) {
    loadStats()
    statsTimer = window.setInterval(loadStats, 2000)
  }
})
type SipNode = { name: string; value?: string; children?: SipNode[] }
const detail = ref<{ hex: string; frame: Frame | null; text?: string; sip?: { tree?: SipNode } } | null>(null)
// 国标报文：MANSCDP 字段树拍平成缩进的行
const sipRows = computed(() => {
  const out: { depth: number; name: string; value: string }[] = []
  const walk = (n: SipNode, depth: number) => {
    out.push({ depth, name: n.name, value: n.value ?? '' })
    for (const c of n.children || []) walk(c, depth + 1)
  }
  if (detail.value?.sip?.tree) walk(detail.value.sip.tree, 0)
  return out
})
async function copySip() {
  try {
    await navigator.clipboard.writeText(detail.value?.text || '')
    toast(t('common.copied'))
  } catch {
    toast(t('wb.copyFailed'))
  }
}
async function resendSip() {
  if (!detail.value?.text || !sel.value) return
  try {
    const r = await api<{ devices: number }>('POST', '/gb/send', { phones: [sel.value.phone], text: detail.value.text })
    toast(r.devices ? t('wb.sent', { n: 1 }) : t('wb.allOffline'))
  } catch (err) {
    toast((err as Error).message)
  }
}

const ROW = 37
const box = ref<HTMLElement | null>(null)
const scrollTop = ref(0)
const height = ref(600)

const rows = computed(() => {
  const s = q.value.trim().toUpperCase().replace(/^0X/, '')
  return store.logs.filter(
    (e) =>
      (!phone.value || e.phone === phone.value) &&
      (!dir.value || e.dir === dir.value) &&
      (!onlyProblems.value || e.state !== 'ok') &&
      (!s || e.msgId.toUpperCase().includes(s) || e.phone.includes(s) || e.name.includes(q.value.trim()) || msgName(e.msgId, e.name).toUpperCase().includes(s))
  )
})
const start = computed(() => Math.max(0, Math.floor(scrollTop.value / ROW) - 10))
const end = computed(() => Math.min(rows.value.length, start.value + Math.ceil(height.value / ROW) + 20))
const visible = computed(() => rows.value.slice(start.value, end.value))

function onScroll() {
  const el = box.value
  if (!el) return
  scrollTop.value = el.scrollTop
  height.value = el.clientHeight
  follow.value = el.scrollTop + el.clientHeight >= el.scrollHeight - ROW * 2
}
watch(
  () => rows.value.length,
  async () => {
    if (!follow.value) return
    await nextTick()
    const el = box.value
    if (el) {
      el.scrollTop = el.scrollHeight
      onScroll()
    }
  }
)

async function open(e: LogEntry) {
  sel.value = e
  try {
    detail.value = await api('GET', '/logs/detail?id=' + e.id)
  } catch (err) {
    detail.value = null
    toast((err as Error).message)
  }
}

function openInWorkbench() {
  if (!detail.value) return
  store.openInWorkbench = detail.value.hex
  go('wb')
}
async function resend() {
  if (!detail.value || !sel.value) return
  try {
    const r = await api<{ devices: number }>('POST', '/wb/send', { phones: [sel.value.phone], hex: detail.value.hex, mode: 'raw' })
    toast(r.devices ? t('wb.sent', { n: 1 }) : t('wb.allOffline'))
  } catch (err) {
    toast((err as Error).message)
  }
}

function togglePause() {
  store.logsPaused = !store.logsPaused
  if (!store.logsPaused && store.logsSkipped) {
    store.logsSkipped = 0
    loadLogs().catch(() => {})
  }
}
async function clear() {
  await api('POST', '/logs/clear')
  store.logs = []
  sel.value = null
  if (showStats.value) loadStats()
}
function exportCsv() {
  const head = ['time', 'device', 'direction', 'messageId', 'message', 'serial', 'length', 'state', 'summary']
  const lines = [head.join(',')]
  for (const e of rows.value) {
    const cols = [new Date(e.time).toISOString(), e.phone, e.dir, e.msgId, msgName(e.msgId, e.name), e.serial, e.length, e.state, summary(e)]
    lines.push(cols.map((c) => '"' + String(c).replace(/"/g, '""') + '"').join(','))
  }
  const blob = new Blob(['﻿' + lines.join('\n')], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = 'wusim-log-' + new Date().toISOString().slice(0, 19).replace(/[:T]/g, '') + '.csv'
  a.click()
  URL.revokeObjectURL(a.href)
}

onMounted(async () => {
  if (!store.logs.length) await loadLogs().catch(() => {})
  await nextTick()
  if (box.value) {
    box.value.scrollTop = box.value.scrollHeight
    onScroll()
  }
})
</script>

<template>
  <div>
    <div class="toolbar">
      <input class="in" v-model="q" :placeholder="t('log.search')" />
      <select class="in" v-model="phone" style="width: 170px">
        <option value="">{{ t('log.allDevices') }}</option>
        <option v-for="d in store.devices" :key="d.phone" :value="d.phone">{{ d.phone }}</option>
      </select>
      <div class="seg">
        <button :class="{ on: dir === '' }" @click="dir = ''">{{ t('log.all') }}</button>
        <button :class="{ on: dir === 'up' }" @click="dir = 'up'">{{ t('log.up') }}</button>
        <button :class="{ on: dir === 'down' }" @click="dir = 'down'">{{ t('log.down') }}</button>
      </div>
      <label class="check"><input type="checkbox" class="chk" v-model="onlyProblems" />{{ t('log.onlyProblems') }}</label>
      <div class="r">
        <span class="muted" style="font-size: 12px">{{ t('log.showing', { n: rows.length, total: store.logs.length }) }}</span>
        <button class="btn" @click="togglePause">{{ store.logsPaused ? '▶ ' + t('log.resume') + (store.logsSkipped ? ' (+' + store.logsSkipped + ')' : '') : '❚❚ ' + t('log.pause') }}</button>
        <button class="btn" :class="{ primary: showStats }" @click="showStats = !showStats">{{ t('log.stats') }}</button>
        <button class="btn" @click="clear">{{ t('log.clear') }}</button>
        <button class="btn" @click="exportCsv">{{ t('log.export') }}</button>
      </div>
    </div>
    <div class="card" v-if="showStats && stats" style="margin-bottom: 12px">
      <div class="card-h">{{ t('log.statsTitle') }}</div>
      <div class="card-b">
        <div class="stats" style="grid-template-columns: repeat(2, 1fr)">
          <div class="stat" v-for="k in ['platformLatency', 'terminalLatency'] as const" :key="k">
            <div class="k">{{ t('log.' + k) }}</div>
            <div class="v">{{ stats[k].avgMs }}<small>ms {{ t('log.avg') }} · {{ t('log.maxMs') }} {{ stats[k].maxMs }} ms · {{ t('log.count') }} {{ stats[k].count }}</small></div>
          </div>
        </div>
        <div style="max-height: 180px; overflow: auto">
          <table class="t">
            <thead><tr><th>{{ t('log.msgCol') }}</th><th>{{ t('log.upCol') }}</th><th>{{ t('log.downCol') }}</th></tr></thead>
            <tbody>
              <tr v-for="m in stats.messages" :key="m.msgId">
                <td><span class="mono">{{ m.msgId }}</span> {{ msgName(m.msgId, m.name) }}</td>
                <td class="mono">{{ m.up }}</td>
                <td class="mono">{{ m.down }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>
    <div class="logwrap" :class="{ detail: sel }">
      <div class="card">
        <div class="logbox" ref="box" @scroll="onScroll">
          <table class="t">
            <thead>
              <tr>
                <th style="width: 110px">{{ t('log.time') }}</th>
                <th>{{ t('log.device') }}</th>
                <th>{{ t('log.dir') }}</th>
                <th>{{ t('log.message') }}</th>
                <th>{{ t('log.length') }}</th>
                <th>{{ t('log.summary') }}</th>
                <th>{{ t('log.state') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr class="spacer-row" :style="{ height: start * ROW + 'px' }"><td colspan="7"></td></tr>
              <tr v-for="e in visible" :key="e.id" class="click" :class="{ sel: sel?.id === e.id, err: e.state !== 'ok' }" :style="{ height: ROW + 'px' }" @click="open(e)">
                <td class="tm">{{ fmtTime(e.time) }}</td>
                <td class="mono">{{ e.phone }}</td>
                <td class="dir" :class="e.dir">{{ e.dir === 'up' ? '↑' : '↓' }}</td>
                <td><span class="mono">{{ e.msgId }}</span> {{ msgName(e.msgId, e.name) }}</td>
                <td class="mono">{{ e.length }}</td>
                <td class="sum">{{ summary(e) }}</td>
                <td><span class="tag" :class="e.state === 'ok' ? 'ok' : 'err'">{{ t('log.st.' + e.state) }}</span></td>
              </tr>
              <tr class="spacer-row" :style="{ height: (rows.length - end) * ROW + 'px' }"><td colspan="7"></td></tr>
            </tbody>
          </table>
          <div v-if="!rows.length" class="empty">{{ t('log.empty') }}</div>
        </div>
      </div>
      <div class="logdetail card" v-if="sel && sel.protocol === 'gb28181'" style="display: flex; flex-direction: column; min-height: 0">
        <div class="card-h">{{ (sel.dir === 'up' ? '↑ ' : '↓ ') + sel.phone + ' · ' + fmtTime(sel.time) }}</div>
        <div class="pkt-actions" style="padding: 8px 12px">
          <button class="btn sm" @click="copySip">{{ t('common.copy') }}</button>
          <button class="btn sm" v-if="sel.dir === 'up'" @click="resendSip">{{ t('log.resend') }}</button>
          <div class="r"><button class="btn sm" @click="sel = null">{{ t('common.close') }}</button></div>
        </div>
        <div style="overflow: auto; flex: 1; min-height: 0; padding: 0 12px 12px">
          <pre class="sippre" style="max-height: none">{{ detail?.text || '' }}</pre>
          <table class="t" v-if="detail?.sip?.tree" style="margin-top: 10px">
            <tbody>
              <tr v-for="(r, i) in sipRows" :key="i">
                <td class="mono" :style="{ paddingLeft: 8 + r.depth * 16 + 'px' }">{{ r.name }}</td>
                <td class="mono">{{ r.value }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
      <div class="logdetail" v-else-if="sel">
        <PacketView :frame="detail?.frame || null" :wire="detail?.hex" :title="(sel.dir === 'up' ? '↑ ' : '↓ ') + sel.phone + ' · ' + fmtTime(sel.time)">
          <template #actions>
            <div class="pkt-actions">
              <button class="btn sm" @click="openInWorkbench">{{ t('log.openInWb') }}</button>
              <button class="btn sm" v-if="sel.dir === 'up'" @click="resend">{{ t('log.resend') }}</button>
              <div class="r"><button class="btn sm" @click="sel = null">{{ t('common.close') }}</button></div>
            </div>
          </template>
        </PacketView>
      </div>
    </div>
  </div>
</template>
