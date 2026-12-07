<script setup lang="ts">
// 设备：统计、连接配置、表格（勾选后批量上线/下线/删除）、详情抽屉、新建和批量生成
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { api, defaultGb, GB_FAULTS, type Device, type GbSettings } from '../api'
import { fmtDuration, fmtTime, msgName } from '../proto'
import { setCurrent, store, toast } from '../store'

const { t } = useI18n()
type Proto = 'jt808' | 'gb32960' | 'gb28181'
const q = ref('')
const detailPhone = ref('')
const detail = ref<Record<string, unknown> | null>(null)
const dialog = ref<'' | 'create' | 'batch' | 'conn' | 'gbedit'>('')
const now = ref(Date.now())
let tick = 0

const list = computed(() => {
  const s = q.value.trim()
  return s ? store.devices.filter((d) => d.phone.includes(s) || d.plate.includes(s)) : store.devices
})
const allChecked = computed(() => list.value.length > 0 && list.value.every((d) => store.selected.includes(d.phone)))
const problems = computed(() => store.devices.filter((d) => d.status === 'offline').length)

function toggleAll() {
  store.selected = allChecked.value ? [] : list.value.map((d) => d.phone)
}
function toggle(p: string) {
  const i = store.selected.indexOf(p)
  if (i >= 0) store.selected.splice(i, 1)
  else store.selected.push(p)
}

type StatusTag = { cls: string; key: string }
function tag(d: Device): StatusTag {
  switch (d.status) {
    case 'online':
      return { cls: 'ok', key: 'dev.st.online' }
    case 'connecting':
    case 'registering':
    case 'authenticating':
      return { cls: 'warn', key: 'dev.st.' + d.status }
    case 'offline':
      return { cls: 'err', key: 'dev.st.offline' }
    default:
      return { cls: '', key: 'dev.st.idle' }
  }
}

async function act(action: 'online' | 'offline' | 'delete', phones: string[]) {
  if (!phones.length) return
  if (action === 'delete' && !confirm(t('dev.confirmDelete', { n: phones.length }))) return
  try {
    await api('POST', '/devices/' + action, { phones, perSecond: 50 })
    if (action === 'delete') {
      if (phones.includes(detailPhone.value)) detailPhone.value = ''
      toast(t('dev.deleted', { n: phones.length }))
    }
  } catch (e) {
    toast((e as Error).message)
  }
}

async function openDetail(p: string) {
  detailPhone.value = p
  await refreshDetail()
}
async function refreshDetail() {
  if (!detailPhone.value) return
  try {
    detail.value = await api('GET', '/devices/detail?phone=' + encodeURIComponent(detailPhone.value))
  } catch {
    detailPhone.value = ''
  }
}
// 状态变化时刷新详情
watch(
  () => store.byPhone[detailPhone.value]?.status,
  () => refreshDetail()
)

// ---------------------------------------------------------------- 对话框
const form = reactive({
  protocol: 'jt808' as Proto,
  phone: '13800000001',
  plate: '粤BA0001',
  version: '2019',
  host: '',
  port: 7808,
  online: true,
  count: 10,
  startPhone: '13800000001',
  platePattern: '粤B{0001}',
  versions: ['2019'] as string[],
  perSecond: 50,
  heartbeat: 60,
  channelCount: 1,
  gb: defaultGb() as GbSettings
})
const conn = reactive({ name: '', host: '127.0.0.1', port: 7808, reportInterval: 10, heartbeatInterval: 30, applyToAll: false })
const dialogError = ref('')
const csvInput = ref<HTMLInputElement | null>(null)

function exportCsv() {
  const lines = ['phone,plate,version,host,port']
  for (const x of store.devices) lines.push([x.phone, x.plate, x.version, x.host, x.port].join(','))
  const blob = new Blob(['\ufeff' + lines.join('\n')], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = 'wusim-devices.csv'
  a.click()
  URL.revokeObjectURL(a.href)
}
async function importCsv(e: Event) {
  const file = (e.target as HTMLInputElement).files?.[0]
  if (!file) return
  try {
    const r = await api<{ imported: number; skipped: string[] }>('POST', '/devices/import', { csv: await file.text() })
    toast(t('dev.imported', { n: r.imported, s: r.skipped.length }))
  } catch (err) {
    toast((err as Error).message)
  } finally {
    ;(e.target as HTMLInputElement).value = ''
  }
}

function openDialog(d: 'create' | 'batch' | 'conn') {
  dialogError.value = ''
  const c = store.connection
  if (c) {
    form.host = c.host
    form.port = form.protocol === 'gb28181' ? 5060 : form.protocol === 'gb32960' ? 7814 : c.port
    Object.assign(conn, c, { applyToAll: false })
  }
  if (d === 'create') {
    const next = nextPhone()
    form.phone = next
  }
  if (d === 'batch') form.startPhone = nextPhone()
  dialog.value = d
}
const FIRST: Record<Proto, string> = { jt808: '13800000001', gb32960: 'LWSIM000000000001', gb28181: '34020000001320000001' }
function nextPhone(): string {
  const same = store.devices.filter((d) => (d.protocol || 'jt808') === form.protocol)
  if (!same.length) return FIRST[form.protocol]
  const last = same[same.length - 1].phone
  const m = last.match(/^(.*?)(\d+)$/)
  if (!m) return last
  return m[1] + (BigInt(m[2]) + 1n).toString().padStart(m[2].length, '0')
}
function switchProtocol(p: Proto) {
  form.protocol = p
  form.phone = nextPhone()
  form.startPhone = nextPhone()
  form.plate = p === 'gb32960' ? '粤BD00001' : p === 'gb28181' ? 'IPC-0001' : '粤BA0001'
  form.platePattern = p === 'gb32960' ? '粤BD{00001}' : p === 'gb28181' ? 'IPC-{0001}' : '粤B{0001}'
  form.port = p === 'gb32960' ? 7814 : p === 'gb28181' ? 5060 : store.connection?.port || 7808
}
const protoLabel = (x: Device) => (x.protocol === 'gb32960' ? 'GB/T 32960' : x.protocol === 'gb28181' ? 'GB/T 28181-' + x.version : 'JT/T 808-' + x.version)
const faultCount = (x: Device) => (x.protocol === 'gb28181' ? x.gb?.faults.length || 0 : x.faults?.length || 0)

/** 国标设备：改参数（含异常开关），在线的会按新参数重新注册 */
function openGbEdit(x: Device) {
  dialogError.value = ''
  form.protocol = 'gb28181'
  form.phone = x.phone
  form.plate = x.plate
  form.host = x.host
  form.port = x.port
  form.heartbeat = x.heartbeatInterval
  form.gb = JSON.parse(JSON.stringify(x.gb || defaultGb()))
  form.channelCount = form.gb.channels.length || 1
  dialog.value = 'gbedit'
}
function gbBody() {
  const gb = { ...form.gb }
  return { heartbeatInterval: form.heartbeat, gb }
}
async function hangup(callId: string) {
  try {
    await api('POST', '/gb/hangup', { phone: detailPhone.value, callId })
    setTimeout(refreshDetail, 500)
  } catch (e) {
    toast((e as Error).message)
  }
}
async function copyText(s: string) {
  try {
    await navigator.clipboard.writeText(s)
    toast(t('common.copied'))
  } catch {
    toast(s.slice(0, 60))
  }
}
const gbRt = computed(() => (detail.value?.gbRuntime as Record<string, any>) || null)
const sipOpen = ref<number | null>(null)
const batchPreview = computed(() => {
  const out: string[] = []
  const m = form.platePattern.match(/\{(\d+)}/)
  const sm = form.startPhone.match(/^(.*?)(\d+)$/)
  if (!sm) return []
  const start = BigInt(sm[2])
  const n = Math.min(form.count, 3)
  for (let i = 0; i < n; i++) {
    const phone = sm[1] + (start + BigInt(i)).toString().padStart(sm[2].length, '0')
    const plate = m ? form.platePattern.replace(m[0], String(Number(m[1]) + i).padStart(m[1].length, '0')) : form.platePattern
    const v = form.protocol === 'gb32960' ? 'GB/T 32960' : form.protocol === 'gb28181' ? 'GB/T 28181-' + form.gb.gbVersion + ' · ' + form.gb.transport
      : form.versions[i % Math.max(1, form.versions.length)] || ''
    out.push(`${phone}  ${plate}  ${v}`)
  }
  if (form.count > 3) out.push('…')
  return out
})

async function submit() {
  dialogError.value = ''
  try {
    const gbExtra = form.protocol === 'gb28181' ? { ...gbBody(), channelCount: form.channelCount } : {}
    if (dialog.value === 'create') {
      await api('POST', '/devices/create', {
        protocol: form.protocol, phone: form.phone.trim(), plate: form.plate.trim(), version: form.version, host: form.host, port: form.port, online: form.online,
        ...gbExtra
      })
      if (!store.current) setCurrent(form.phone.trim())
    } else if (dialog.value === 'batch') {
      if (form.protocol === 'jt808' && !form.versions.length) throw new Error(t('dev.pickVersion'))
      const r = await api<{ created: number }>('POST', '/devices/batch', {
        protocol: form.protocol,
        count: form.count, startPhone: form.startPhone.trim(), plate: form.platePattern, versions: form.versions,
        host: form.host, port: form.port, online: form.online, perSecond: form.perSecond, ...gbExtra
      })
      toast(t('dev.created', { n: r.created }))
    } else if (dialog.value === 'gbedit') {
      // 通道数变了才重新生成通道（会丢掉手工改的通道名）
      const same = form.channelCount === form.gb.channels.length
      await api('POST', '/devices/update', {
        phone: form.phone, plate: form.plate.trim(), host: form.host, port: form.port, ...gbBody(), ...(same ? {} : { channelCount: form.channelCount })
      })
      setTimeout(refreshDetail, 300)
    } else if (dialog.value === 'conn') {
      store.connection = await api('POST', '/connection', conn)
    }
    dialog.value = ''
  } catch (e) {
    dialogError.value = (e as Error).message
  }
}

const d = computed(() => (detailPhone.value ? store.byPhone[detailPhone.value] : null))
const evName = (s: string) => t('dev.ev.' + s)

onMounted(() => {
  tick = window.setInterval(() => {
    now.value = Date.now()
    // 国标设备的点播、订阅随时变，详情开着时每 2 秒刷新
    if (d.value?.protocol === 'gb28181' && d.value.status === 'online' && now.value % 2000 < 1000) refreshDetail()
  }, 1000)
})
onUnmounted(() => clearInterval(tick))
</script>

<template>
  <div>
    <div class="stats">
      <div class="stat"><div class="k">{{ t('dev.total') }}</div><div class="v">{{ store.stats.total }}</div></div>
      <div class="stat ok"><div class="k">{{ t('dev.online') }}</div><div class="v">{{ store.stats.online }}<small>/ {{ store.stats.total }}</small></div></div>
      <div class="stat"><div class="k">{{ t('dev.upRate') }}</div><div class="v">{{ store.stats.upRate }}<small>{{ t('dev.perSec') }}</small></div></div>
      <div class="stat"><div class="k">{{ t('dev.downRate') }}</div><div class="v">{{ store.stats.downRate }}<small>{{ t('dev.perSec') }}</small></div></div>
      <div class="stat"><div class="k">{{ t('dev.problems') }}</div><div class="v" :style="{ color: problems ? 'var(--err)' : '' }">{{ problems }}</div></div>
    </div>

    <div class="toolbar">
      <span class="tag info" v-if="store.connection">{{ t('dev.connection') }}: {{ store.connection.name ? store.connection.name + ' · ' : '' }}{{ store.connection.host }}:{{ store.connection.port }} · TCP</span>
      <button class="btn sm" @click="openDialog('conn')">{{ t('common.edit') }}</button>
      <input class="in" v-model="q" :placeholder="t('dev.search')" />
      <div class="r">
        <template v-if="store.selected.length">
          <span class="muted" style="font-size: 12px">{{ t('dev.selected', { n: store.selected.length }) }}</span>
          <button class="btn" @click="act('online', store.selected)">{{ t('dev.goOnline') }}</button>
          <button class="btn" @click="act('offline', store.selected)">{{ t('dev.goOffline') }}</button>
          <button class="btn danger" @click="act('delete', [...store.selected])">{{ t('common.delete') }}</button>
        </template>
        <button class="btn" :title="t('dev.csvHint')" @click="csvInput?.click()">{{ t('dev.importCsv') }}</button>
        <input ref="csvInput" type="file" accept=".csv,.txt" style="display: none" @change="importCsv" />
        <button class="btn" :disabled="!store.devices.length" @click="exportCsv">{{ t('dev.exportCsv') }}</button>
        <button class="btn" @click="openDialog('create')">+ {{ t('dev.create') }}</button>
        <button class="btn primary" @click="openDialog('batch')">{{ t('dev.batch') }}</button>
      </div>
    </div>

    <div class="devwrap" :class="{ nodetail: !d }">
      <div class="card">
        <div class="tablebox">
          <table class="t" v-if="list.length">
            <thead>
              <tr>
                <th><input type="checkbox" class="chk" :checked="allChecked" @change="toggleAll" /></th>
                <th>{{ t('dev.col.status') }}</th>
                <th>{{ t('dev.col.phone') }}</th>
                <th>{{ t('dev.col.plate') }}</th>
                <th>{{ t('dev.col.version') }}</th>
                <th>{{ t('dev.col.platform') }}</th>
                <th>{{ t('dev.col.up') }}</th>
                <th>{{ t('dev.col.down') }}</th>
                <th>{{ t('dev.col.last') }}</th>
                <th>{{ t('dev.col.uptime') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="x in list" :key="x.phone" class="click" :class="{ sel: x.phone === detailPhone }" @click="openDetail(x.phone)">
                <td @click.stop><input type="checkbox" class="chk" :checked="store.selected.includes(x.phone)" @change="toggle(x.phone)" /></td>
                <td><span class="tag" :class="tag(x).cls" :title="x.detail || ''"><i></i>{{ t(tag(x).key) }}</span></td>
                <td class="mono">
                  <b>{{ x.phone }}</b>
                  <span v-if="x.phone === store.current" class="tag info" style="margin-left: 6px">★</span>
                </td>
                <td>{{ x.plate }}</td>
                <td class="mono">{{ x.protocol === 'gb32960' ? '32960' : x.protocol === 'gb28181' ? '28181-' + x.version : x.version }}<span v-if="faultCount(x)" class="tag warn" style="margin-left: 6px" :title="(x.protocol === 'gb28181' ? x.gb?.faults || [] : x.faults).join(', ')">{{ t('dev.faultsN', { n: faultCount(x) }) }}</span></td>
                <td class="mono muted">{{ x.host }}:{{ x.port }}</td>
                <td class="mono">{{ x.up }}</td>
                <td class="mono">{{ x.down }}</td>
                <td>
                  <template v-if="x.lastMsgId"><span class="mono">{{ x.lastMsgId }}</span> {{ msgName(x.lastMsgId, x.lastMsgName || '') }}</template>
                  <span v-else class="muted">—</span>
                </td>
                <td class="mono muted">{{ x.status === 'online' ? fmtDuration(now - x.onlineSince) : '—' }}</td>
              </tr>
            </tbody>
          </table>
          <div v-else class="empty">
            <p>{{ store.devices.length ? t('dev.noMatch') : t('dev.empty') }}</p>
            <button v-if="!store.devices.length" class="btn primary" @click="openDialog('batch')">{{ t('dev.batch') }}</button>
          </div>
        </div>
      </div>

      <div class="card detail" v-if="d">
        <div class="card-h">
          {{ t('dev.detail') }} <span class="sub mono">{{ d.phone }}</span>
          <div class="r"><button class="iconbtn" style="width: 26px; height: 26px" @click="detailPhone = ''">×</button></div>
        </div>
        <div class="card-b">
          <div class="kv">
            <span>{{ d.protocol === 'gb28181' ? t('gb.name') : t('dev.col.plate') }}</span><span>{{ d.plate }}</span>
            <span>{{ t('dev.col.version') }}</span><span>{{ protoLabel(d) }}</span>
            <template v-if="detail?.soc !== undefined"><span>SOC</span><span>{{ detail.soc }}%</span></template>
            <template v-if="d.faults?.length"><span>{{ t('dev.faults') }}</span><span>{{ d.faults.map((f) => t('sc.f.' + f + '.name')).join('、') }}{{ d.faultScale !== 1 ? ' ×' + Math.round(1 / d.faultScale) : '' }}</span></template>
            <span>{{ t('dev.col.platform') }}</span><span>{{ d.host }}:{{ d.port }}</span>
            <template v-if="d.protocol === 'jt808'"><span>{{ t('dev.authCode') }}</span><span>{{ (detail?.authCode as string) || '—' }}</span></template>
            <template v-if="d.protocol === 'gb28181' && d.gb">
              <span>{{ t('gb.platformId') }}</span><span class="mono">{{ d.gb.platformId }} @ {{ d.gb.domain }}</span>
              <span>{{ t('gb.transport') }}</span><span>{{ d.gb.transport }}<template v-if="gbRt"> · {{ t('gb.local') }} {{ gbRt.local }}</template></span>
              <span>{{ t('gb.register') }}</span><span>{{ t('gb.reg.' + (gbRt?.register || 'idle')) }}<template v-if="gbRt?.expiresAt"> · {{ t('gb.expiresIn', { s: Math.max(0, Math.round((gbRt.expiresAt - now) / 1000)) }) }}</template></span>
              <template v-if="gbRt?.platformTime"><span>{{ t('gb.platformTime') }}</span><span>{{ gbRt.platformTime }}</span></template>
              <span>{{ t('gb.channels') }}</span><span class="mono" style="white-space: pre-line">{{ d.gb.channels.map((c) => c.id + ' ' + c.name).join('\n') }}</span>
              <template v-if="d.gb.faults.length"><span>{{ t('gb.faults') }}</span><span>{{ d.gb.faults.map((f) => t('gb.f.' + f)).join('、') }}</span></template>
            </template>
            <template v-if="detail?.imei"><span>IMEI</span><span>{{ detail.imei }}</span></template>
            <template v-if="detail?.terminalId"><span>{{ t('dev.terminalId') }}</span><span>{{ detail.terminalId }}</span></template>
            <template v-if="detail?.position">
              <span>{{ t('dev.position') }}</span>
              <span>{{ (detail.position as any).lat.toFixed(6) }}, {{ (detail.position as any).lng.toFixed(6) }} · {{ (detail.position as any).speed.toFixed(1) }} km/h</span>
              <span>{{ t('dev.route') }}</span><span>{{ (detail.position as any).route }}</span>
            </template>
            <span>{{ t('dev.interval') }}</span><span>{{ d.reportInterval }}s / {{ d.heartbeatInterval }}s</span>
          </div>
          <div v-if="d.status === 'offline' && d.detail" class="notice err">{{ d.detail }}</div>
          <template v-if="gbRt">
            <div style="font-weight: 600; font-size: 13px; margin-top: 14px">{{ t('gb.dialogs') }}</div>
            <div v-for="s in gbRt.streams" :key="s.callId" class="gbbox">
              <div class="row" style="justify-content: space-between">
                <b>{{ t('gb.play') }} · <span class="mono">{{ s.channelId }}</span></b>
                <button class="btn sm danger" @click="hangup(s.callId)">{{ t('gb.hangup') }}</button>
              </div>
              <div class="mono muted" style="font-size: 12px">→ {{ s.target }} · {{ s.transport }} · SSRC {{ s.ssrc }}</div>
              <div style="font-size: 12px">{{ t('gb.st.' + s.state) }} · {{ t('gb.packets', { n: s.packets }) }} · {{ s.kbps }} kbps</div>
            </div>
            <div v-for="s in gbRt.subscriptions" :key="s.callId" class="gbbox">
              <b>{{ t('gb.sub') }}</b>
              <div style="font-size: 12px">{{ t('gb.subInfo', { i: s.interval, n: s.sent, s: Math.max(0, Math.round((s.expiresAt - now) / 1000)) }) }}</div>
            </div>
            <div v-if="!gbRt.streams.length && !gbRt.subscriptions.length" class="muted" style="font-size: 12px">{{ t('gb.noDialogs') }}</div>
            <div style="font-weight: 600; font-size: 13px; margin-top: 14px">{{ t('gb.notes') }}</div>
            <div class="gbnotes">
              <div v-for="(n, i) in gbRt.notes.slice().reverse()" :key="i" :class="{ err: n.error }">
                <span class="tm">{{ fmtTime(n.time, false) }}</span> {{ n.text }}
              </div>
              <div v-if="!gbRt.notes.length" class="muted">—</div>
            </div>
            <div style="font-weight: 600; font-size: 13px; margin-top: 14px">{{ t('gb.recentSip') }}</div>
            <div class="gbsip">
              <div v-for="(m, i) in gbRt.sip.slice().reverse()" :key="i">
                <div class="click row" style="gap: 6px" @click="sipOpen = sipOpen === m.time ? null : m.time">
                  <span class="tag" :class="m.dir === 'up' ? 'info' : ''">{{ m.dir === 'up' ? '↑' : '↓' }}</span>
                  <span class="tm">{{ fmtTime(m.time) }}</span>
                  <span class="mono ell">{{ (m.text as string).split('\r\n')[0] }}</span>
                </div>
                <div v-if="sipOpen === m.time" class="sipbody">
                  <button class="btn sm" @click="copyText(m.text)">{{ t('common.copy') }}</button>
                  <pre>{{ m.text }}</pre>
                </div>
              </div>
            </div>
          </template>
          <div style="font-weight: 600; font-size: 13px; margin-top: 14px">{{ t('dev.handshake') }}</div>
          <div class="steps">
            <div v-for="(e, i) in ((detail?.events as any[]) || []).slice().reverse()" :key="i" class="step" :class="{ wait: e.status !== 'online' && e.status !== 'offline', no: e.status === 'idle' || e.status === 'stopped' }">
              <i :style="e.status === 'offline' ? 'background: var(--err)' : ''"></i>
              <div>
                {{ evName(e.status) }}
                <div v-if="e.detail" class="ds">{{ e.detail }}</div>
              </div>
              <span class="tm">{{ fmtTime(e.time, false) }}</span>
            </div>
            <div v-if="!((detail?.events as any[]) || []).length" class="muted" style="font-size: 12px">{{ t('dev.noEvents') }}</div>
          </div>
          <div class="row" style="margin-top: 14px; flex-wrap: wrap">
            <button class="btn primary" v-if="d.phone !== store.current" @click="setCurrent(d.phone)">{{ t('dev.setCurrent') }}</button>
            <button class="btn" v-if="d.status === 'idle'" @click="act('online', [d.phone])">{{ t('dev.goOnline') }}</button>
            <button class="btn" v-else @click="act('offline', [d.phone])">{{ t('dev.goOffline') }}</button>
            <button class="btn" v-if="d.protocol === 'gb28181'" @click="openGbEdit(d)">{{ t('gb.edit') }}</button>
            <button class="btn danger" @click="act('delete', [d.phone])">{{ t('common.delete') }}</button>
          </div>
        </div>
      </div>
    </div>

    <!-- 对话框 -->
    <div class="mask on" v-if="dialog" @click.self="dialog = ''">
      <div class="dialog">
        <div class="dh">
          {{ dialog === 'create' ? t('dev.create') : dialog === 'batch' ? t('dev.batch') : dialog === 'gbedit' ? t('gb.edit') + ' · ' + form.phone : t('dev.connection') }}
          <button @click="dialog = ''">×</button>
        </div>
        <div class="db">
          <div class="seg" v-if="dialog === 'create' || dialog === 'batch'" style="margin-bottom: 12px; width: fit-content">
            <button :class="{ on: form.protocol === 'jt808' }" @click="switchProtocol('jt808')">JT/T 808</button>
            <button :class="{ on: form.protocol === 'gb32960' }" @click="switchProtocol('gb32960')">GB/T 32960</button>
            <button :class="{ on: form.protocol === 'gb28181' }" @click="switchProtocol('gb28181')">GB/T 28181</button>
          </div>
          <div class="fgrid" v-if="dialog === 'create' || dialog === 'gbedit'">
            <div class="fitem" v-if="dialog === 'create'"><label>{{ form.protocol === 'gb32960' ? 'VIN' : form.protocol === 'gb28181' ? t('gb.deviceId') : t('dev.col.phone') }}</label><input class="in mono" v-model="form.phone" /></div>
            <div class="fitem"><label>{{ form.protocol === 'gb28181' ? t('gb.name') : t('dev.col.plate') }}</label><input class="in" v-model="form.plate" /></div>
            <div class="fitem" v-if="form.protocol === 'jt808'">
              <label>{{ t('dev.col.version') }}</label>
              <select class="in" v-model="form.version"><option>2019</option><option>2013</option><option>2011</option></select>
            </div>
            <div class="fitem"><label>{{ form.protocol === 'gb28181' ? t('gb.sipAddr') : t('dev.platformAddr') }}</label>
              <div class="row"><input class="in mono" v-model="form.host" /><input class="in mono" type="number" v-model.number="form.port" style="width: 90px" /></div>
            </div>
            <label class="check wide" v-if="dialog === 'create'"><input type="checkbox" class="chk" v-model="form.online" />{{ t('dev.onlineNow') }}</label>
          </div>

          <template v-if="dialog === 'batch'">
            <div class="fgrid">
              <div class="fitem"><label>{{ t('dev.count') }}</label><input class="in mono" type="number" min="1" max="10000" v-model.number="form.count" /></div>
              <div class="fitem"><label>{{ form.protocol === 'gb32960' ? t('dev.startVin') : form.protocol === 'gb28181' ? t('gb.startId') : t('dev.startPhone') }}</label><input class="in mono" v-model="form.startPhone" /></div>
              <div class="fitem"><label>{{ form.protocol === 'gb28181' ? t('gb.nameRule') : t('dev.plateRule') }} <span class="hint">{{ t('dev.plateRuleHint') }}</span></label><input class="in" v-model="form.platePattern" /></div>
              <div class="fitem"><label>{{ t('dev.perSecondLabel') }}</label><input class="in mono" type="number" min="1" v-model.number="form.perSecond" /></div>
              <div class="fitem wide" v-if="form.protocol === 'jt808'">
                <label>{{ t('dev.versionsMix') }}</label>
                <div class="row">
                  <label class="check" v-for="v in ['2019', '2013', '2011']" :key="v"><input type="checkbox" class="chk" :value="v" v-model="form.versions" />{{ v }}</label>
                </div>
              </div>
              <div class="fitem wide"><label>{{ form.protocol === 'gb28181' ? t('gb.sipAddr') : t('dev.platformAddr') }}</label>
                <div class="row"><input class="in mono" v-model="form.host" /><input class="in mono" type="number" v-model.number="form.port" style="width: 90px" /></div>
              </div>
              <label class="check wide"><input type="checkbox" class="chk" v-model="form.online" />{{ t('dev.onlineNow') }}</label>
            </div>
          </template>

          <!-- 国标设备参数：新建、批量、编辑共用 -->
          <div class="fgrid" v-if="form.protocol === 'gb28181' && (dialog === 'create' || dialog === 'batch' || dialog === 'gbedit')" style="margin-top: 10px">
            <div class="fitem"><label>{{ t('gb.platformId') }}</label><input class="in mono" v-model="form.gb.platformId" /></div>
            <div class="fitem"><label>{{ t('gb.domain') }}</label><input class="in mono" v-model="form.gb.domain" /></div>
            <div class="fitem"><label>{{ t('gb.password') }}</label><input class="in mono" v-model="form.gb.password" /></div>
            <div class="fitem"><label>{{ t('gb.transport') }}</label>
              <select class="in" v-model="form.gb.transport"><option>UDP</option><option>TCP</option></select>
            </div>
            <div class="fitem"><label>{{ t('gb.version') }}</label>
              <select class="in" v-model="form.gb.gbVersion"><option>2016</option><option>2022</option></select>
            </div>
            <div class="fitem" v-if="form.gb.gbVersion === '2022'"><label>{{ t('gb.versionHeader') }} <span class="hint">{{ t('gb.versionHeaderHint') }}</span></label>
              <div class="row"><input class="in mono" v-model="form.gb.versionHeader" /><input class="in mono" v-model="form.gb.versionValue" style="width: 70px" /></div>
            </div>
            <div class="fitem"><label>{{ t('gb.channelCount') }}</label><input class="in mono" type="number" min="1" max="256" v-model.number="form.channelCount" /></div>
            <div class="fitem"><label>{{ t('gb.catalogPerPacket') }}</label><input class="in mono" type="number" min="1" max="100" v-model.number="form.gb.catalogPerPacket" /></div>
            <div class="fitem"><label>{{ t('gb.heartbeat') }}</label><input class="in mono" type="number" min="1" v-model.number="form.heartbeat" /></div>
            <div class="fitem"><label>{{ t('gb.expires') }}</label><input class="in mono" type="number" min="60" v-model.number="form.gb.expires" /></div>
            <div class="fitem"><label>{{ t('gb.algorithm') }}</label>
              <select class="in" v-model="form.gb.algorithm"><option value="auto">{{ t('gb.algAuto') }}</option><option>MD5</option><option>SHA-256</option></select>
            </div>
            <div class="fitem"><label>{{ t('gb.charset') }}</label>
              <select class="in" v-model="form.gb.charset"><option>GB2312</option><option>UTF-8</option><option value="GB2312-UTF8">{{ t('gb.charsetMixed') }}</option></select>
            </div>
            <div class="fitem"><label>{{ t('gb.localIp') }}</label><input class="in mono" v-model="form.gb.localIp" :placeholder="t('gb.localIpHint')" /></div>
            <div class="fitem"><label>{{ t('gb.videoFile') }}</label><input class="in mono" v-model="form.gb.videoFile" :placeholder="t('gb.videoFileHint')" /></div>
            <label class="check wide"><input type="checkbox" class="chk" v-model="form.gb.positionByChannel" />{{ t('gb.positionByChannel') }}</label>
            <div class="fitem wide" v-if="dialog === 'gbedit'">
              <label>{{ t('gb.faults') }}</label>
              <div class="row" style="flex-wrap: wrap">
                <label class="check" v-for="f in GB_FAULTS" :key="f"><input type="checkbox" class="chk" :value="f" v-model="form.gb.faults" />{{ t('gb.f.' + f) }}</label>
              </div>
            </div>
          </div>
          <div class="preview-list" v-if="dialog === 'batch'"><div v-for="(l, i) in batchPreview" :key="i">{{ l }}</div></div>

          <div class="fgrid" v-if="dialog === 'conn'">
            <div class="fitem wide"><label>{{ t('dev.connName') }}</label><input class="in" v-model="conn.name" :placeholder="t('dev.connNameHint')" /></div>
            <div class="fitem"><label>{{ t('dev.host') }}</label><input class="in mono" v-model="conn.host" /></div>
            <div class="fitem"><label>{{ t('dev.port') }}</label><input class="in mono" type="number" v-model.number="conn.port" /></div>
            <div class="fitem"><label>{{ t('dev.reportInterval') }}</label><input class="in mono" type="number" min="1" v-model.number="conn.reportInterval" /></div>
            <div class="fitem"><label>{{ t('dev.heartbeatInterval') }}</label><input class="in mono" type="number" min="1" v-model.number="conn.heartbeatInterval" /></div>
            <label class="check wide"><input type="checkbox" class="chk" v-model="conn.applyToAll" />{{ t('dev.applyToAll') }}</label>
          </div>
          <div v-if="dialogError" class="notice err">{{ dialogError }}</div>
        </div>
        <div class="df">
          <button class="btn" @click="dialog = ''">{{ t('common.cancel') }}</button>
          <button class="btn primary" @click="submit">{{ t('common.ok') }}</button>
        </div>
      </div>
    </div>
  </div>
</template>
