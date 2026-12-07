<script setup lang="ts">
// 设备：统计、连接配置、表格（勾选后批量上线/下线/删除）、详情抽屉、新建和批量生成
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { api, type Device } from '../api'
import { fmtDuration, fmtTime, msgName } from '../proto'
import { setCurrent, store, toast } from '../store'

const { t } = useI18n()
const q = ref('')
const detailPhone = ref('')
const detail = ref<Record<string, unknown> | null>(null)
const dialog = ref<'' | 'create' | 'batch' | 'conn'>('')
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
  protocol: 'jt808' as 'jt808' | 'gb32960',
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
  perSecond: 50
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
    form.port = c.port
    Object.assign(conn, c, { applyToAll: false })
  }
  if (d === 'create') {
    const next = nextPhone()
    form.phone = next
  }
  if (d === 'batch') form.startPhone = nextPhone()
  dialog.value = d
}
function nextPhone(): string {
  const gb = form.protocol === 'gb32960'
  const same = store.devices.filter((d) => (d.protocol === 'gb32960') === gb)
  if (!same.length) return gb ? 'LWSIM000000000001' : '13800000001'
  const last = same[same.length - 1].phone
  const m = last.match(/^(.*?)(\d+)$/)
  if (!m) return last
  return m[1] + (BigInt(m[2]) + 1n).toString().padStart(m[2].length, '0')
}
function switchProtocol(p: 'jt808' | 'gb32960') {
  form.protocol = p
  form.phone = nextPhone()
  form.startPhone = nextPhone()
  form.plate = p === 'gb32960' ? '粤BD00001' : '粤BA0001'
  form.platePattern = p === 'gb32960' ? '粤BD{00001}' : '粤B{0001}'
  form.port = p === 'gb32960' ? 7814 : store.connection?.port || 7808
}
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
    out.push(`${phone}  ${plate}  ${form.protocol === 'gb32960' ? 'GB/T 32960' : form.versions[i % Math.max(1, form.versions.length)] || ''}`)
  }
  if (form.count > 3) out.push('…')
  return out
})

async function submit() {
  dialogError.value = ''
  try {
    if (dialog.value === 'create') {
      await api('POST', '/devices/create', {
        protocol: form.protocol, phone: form.phone.trim(), plate: form.plate.trim(), version: form.version, host: form.host, port: form.port, online: form.online
      })
      if (!store.current) setCurrent(form.phone.trim())
    } else if (dialog.value === 'batch') {
      if (form.protocol === 'jt808' && !form.versions.length) throw new Error(t('dev.pickVersion'))
      const r = await api<{ created: number }>('POST', '/devices/batch', {
        protocol: form.protocol,
        count: form.count, startPhone: form.startPhone.trim(), plate: form.platePattern, versions: form.versions,
        host: form.host, port: form.port, online: form.online, perSecond: form.perSecond
      })
      toast(t('dev.created', { n: r.created }))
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
  tick = window.setInterval(() => (now.value = Date.now()), 1000)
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
                <td class="mono">{{ x.protocol === 'gb32960' ? '32960' : x.version }}<span v-if="x.faults?.length" class="tag warn" style="margin-left: 6px" :title="x.faults.join(', ')">{{ t('dev.faultsN', { n: x.faults.length }) }}</span></td>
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
            <span>{{ t('dev.col.plate') }}</span><span>{{ d.plate }}</span>
            <span>{{ t('dev.col.version') }}</span><span>{{ d.protocol === 'gb32960' ? 'GB/T 32960' : 'JT/T 808-' + d.version }}</span>
            <template v-if="detail?.soc !== undefined"><span>SOC</span><span>{{ detail.soc }}%</span></template>
            <template v-if="d.faults?.length"><span>{{ t('dev.faults') }}</span><span>{{ d.faults.map((f) => t('sc.f.' + f + '.name')).join('、') }}{{ d.faultScale !== 1 ? ' ×' + Math.round(1 / d.faultScale) : '' }}</span></template>
            <span>{{ t('dev.col.platform') }}</span><span>{{ d.host }}:{{ d.port }}</span>
            <template v-if="d.protocol !== 'gb32960'"><span>{{ t('dev.authCode') }}</span><span>{{ (detail?.authCode as string) || '—' }}</span></template>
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
            <button class="btn danger" @click="act('delete', [d.phone])">{{ t('common.delete') }}</button>
          </div>
        </div>
      </div>
    </div>

    <!-- 对话框 -->
    <div class="mask on" v-if="dialog" @click.self="dialog = ''">
      <div class="dialog">
        <div class="dh">
          {{ dialog === 'create' ? t('dev.create') : dialog === 'batch' ? t('dev.batch') : t('dev.connection') }}
          <button @click="dialog = ''">×</button>
        </div>
        <div class="db">
          <div class="seg" v-if="dialog === 'create' || dialog === 'batch'" style="margin-bottom: 12px; width: fit-content">
            <button :class="{ on: form.protocol === 'jt808' }" @click="switchProtocol('jt808')">JT/T 808</button>
            <button :class="{ on: form.protocol === 'gb32960' }" @click="switchProtocol('gb32960')">GB/T 32960</button>
          </div>
          <div class="fgrid" v-if="dialog === 'create'">
            <div class="fitem"><label>{{ form.protocol === 'gb32960' ? 'VIN' : t('dev.col.phone') }}</label><input class="in mono" v-model="form.phone" /></div>
            <div class="fitem"><label>{{ t('dev.col.plate') }}</label><input class="in" v-model="form.plate" /></div>
            <div class="fitem" v-if="form.protocol === 'jt808'">
              <label>{{ t('dev.col.version') }}</label>
              <select class="in" v-model="form.version"><option>2019</option><option>2013</option><option>2011</option></select>
            </div>
            <div class="fitem"><label>{{ t('dev.platformAddr') }}</label>
              <div class="row"><input class="in mono" v-model="form.host" /><input class="in mono" type="number" v-model.number="form.port" style="width: 90px" /></div>
            </div>
            <label class="check wide"><input type="checkbox" class="chk" v-model="form.online" />{{ t('dev.onlineNow') }}</label>
          </div>

          <template v-if="dialog === 'batch'">
            <div class="fgrid">
              <div class="fitem"><label>{{ t('dev.count') }}</label><input class="in mono" type="number" min="1" max="10000" v-model.number="form.count" /></div>
              <div class="fitem"><label>{{ form.protocol === 'gb32960' ? t('dev.startVin') : t('dev.startPhone') }}</label><input class="in mono" v-model="form.startPhone" /></div>
              <div class="fitem"><label>{{ t('dev.plateRule') }} <span class="hint">{{ t('dev.plateRuleHint') }}</span></label><input class="in" v-model="form.platePattern" /></div>
              <div class="fitem"><label>{{ t('dev.perSecondLabel') }}</label><input class="in mono" type="number" min="1" v-model.number="form.perSecond" /></div>
              <div class="fitem wide" v-if="form.protocol === 'jt808'">
                <label>{{ t('dev.versionsMix') }}</label>
                <div class="row">
                  <label class="check" v-for="v in ['2019', '2013', '2011']" :key="v"><input type="checkbox" class="chk" :value="v" v-model="form.versions" />{{ v }}</label>
                </div>
              </div>
              <div class="fitem wide"><label>{{ t('dev.platformAddr') }}</label>
                <div class="row"><input class="in mono" v-model="form.host" /><input class="in mono" type="number" v-model.number="form.port" style="width: 90px" /></div>
              </div>
              <label class="check wide"><input type="checkbox" class="chk" v-model="form.online" />{{ t('dev.onlineNow') }}</label>
            </div>
            <div class="preview-list"><div v-for="(l, i) in batchPreview" :key="i">{{ l }}</div></div>
          </template>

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
