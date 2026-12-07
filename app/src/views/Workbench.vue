<script setup lang="ts">
// 报文工作台：消息树 | 表单（生成）/ 粘贴解析 | 报文区
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { api, type Catalog, type Favorite, type Frame, type MessageDef, type Modes, type Parsed, type Values } from '../api'
import FrameDiff from '../components/FrameDiff.vue'
import GbWorkbench from '../components/GbWorkbench.vue'
import FieldForm from '../components/FieldForm.vue'
import PacketView from '../components/PacketView.vue'
import { msgName, pt } from '../proto'
import { store, toast } from '../store'

const { t } = useI18n()

const catalog = ref<Catalog | null>(null)
const query = ref('')
const selected = ref(localStorage.getItem('wusim-wb-msg') || '0x0200')
const schemas = reactive<Record<string, MessageDef>>({})
const forms = reactive<Record<string, Values>>({})
const modes = reactive<Record<string, Modes>>({})
const favorites = ref<Favorite[]>([])
const comparing = ref(false)
function modesOf(id: string): Modes {
  if (!modes[id]) modes[id] = {}
  return modes[id]
}
const head = reactive({ version: '2019', phone: '', follow: true, serial: 1, autoSerial: true })
const tab = ref<'build' | 'paste'>('build')
// GB/T 28181 模式：SIP 是文本，不走 808 的表单和字节视图
type GbTpl = { id: string; name: string; text: string }
const gbTemplates = ref<GbTpl[]>([])
const gbTpl = ref<GbTpl | null>(null)
const gbPaste: GbTpl = { id: 'paste', name: '', text: '' }

const built = ref<{ hex: string; frame: Frame } | null>(null)
const buildError = ref('')

type ParsedFrame = { frame: Frame; form?: Parsed; formError?: string }
const pasteText = ref('')
const pasted = ref<ParsedFrame[]>([])
const pasteError = ref('')
const pasteIdx = ref(0)

const schema = computed(() => schemas[selected.value])
const versions = computed(() => schema.value?.versions || ['2011', '2013', '2019'])
const targets = computed(() => (store.selected.length ? store.selected : store.current ? [store.current] : []))
const targetLabel = computed(() =>
  targets.value.length > 1 ? t('wb.toDevices', { n: targets.value.length }) : targets.value[0] || t('wb.noDevice')
)

const filtered = computed(() => {
  const q = query.value.trim().toLowerCase().replace(/^0x/, '')
  const list = catalog.value?.messages || []
  if (!q) return list
  return list.filter((m) => m.id.toLowerCase().includes(q) || msgName(m.id, m.name).toLowerCase().includes(q) || m.name.includes(q))
})

async function loadCatalog() {
  catalog.value = await api<Catalog>('GET', '/wb/catalog')
  await select(selected.value, false)
}

async function select(id: string, switchTab = true) {
  const m = catalog.value?.messages.find((x) => x.id === id)
  if (!m) return
  if (!m.buildable) {
    toast(t('wb.parseOnly', { id }))
    return
  }
  if (!schemas[id]) schemas[id] = await api<MessageDef>('GET', '/wb/schema?id=' + encodeURIComponent(id))
  if (!forms[id]) {
    const v: Values = {}
    for (const f of schemas[id].fields || []) v[f.key] = f.def === undefined ? undefined : JSON.parse(JSON.stringify(f.def))
    forms[id] = v
  }
  selected.value = id
  localStorage.setItem('wusim-wb-msg', id)
  if (!versions.value.includes(head.version)) head.version = versions.value[versions.value.length - 1]
  if (switchTab) tab.value = 'build'
}

// ---------------------------------------------------------------- 生成（改任何字段 200 毫秒后重算）

let timer = 0
function scheduleBuild() {
  clearTimeout(timer)
  timer = window.setTimeout(build, 200)
}
async function build() {
  if (!schema.value) return
  const phone = head.follow ? store.current || '13800000001' : head.phone
  try {
    const r = await api<{ hex: string; frame: Frame; serial: number }>('POST', '/wb/build', {
      id: selected.value,
      device: store.current,
      head: { version: head.version, phone, serial: head.serial },
      values: forms[selected.value],
      modes: modesOf(selected.value)
    })
    built.value = r
    buildError.value = ''
  } catch (e) {
    buildError.value = (e as Error).message
  }
}
watch([selected, () => forms[selected.value], () => modes[selected.value], head, () => store.current], scheduleBuild, { deep: true })
watch(
  () => store.current,
  (p) => {
    const d = store.byPhone[p]
    if (d && head.follow && versions.value.includes(d.version)) head.version = d.version
  }
)

// ---------------------------------------------------------------- 粘贴解析

let pasteTimer = 0
watch(pasteText, () => {
  clearTimeout(pasteTimer)
  pasteTimer = window.setTimeout(parse, 300)
})
async function parse() {
  if (!pasteText.value.trim()) {
    pasted.value = []
    pasteError.value = ''
    return
  }
  try {
    const r = await api<{ frames: ParsedFrame[] }>('POST', '/wb/parse', { hex: pasteText.value })
    pasted.value = r.frames
    pasteIdx.value = 0
    pasteError.value = ''
  } catch (e) {
    pasted.value = []
    pasteError.value = (e as Error).message
  }
}

async function backfill(p: ParsedFrame) {
  if (!p.form) return
  const f = p.form
  if (!schemas[f.messageId]) await select(f.messageId)
  forms[f.messageId] = JSON.parse(JSON.stringify(f.values))
  modes[f.messageId] = {}
  await select(f.messageId)
  head.version = f.head.version
  head.follow = false
  head.phone = f.head.phone.replace(/^0+(?=\d{11})/, '')
  head.autoSerial = false
  head.serial = f.head.serial
  tab.value = 'build'
  toast(f.problem ? t('wb.backfilledHex', { why: f.problem }) : t('wb.backfilled'))
}

watch(
  () => store.openInWorkbench,
  (hex) => {
    if (!hex) return
    tab.value = 'paste'
    pasteText.value = hex
    store.openInWorkbench = ''
  },
  { immediate: true }
)

// ---------------------------------------------------------------- 发送、复制

/** 生成页：每台设备按自己的变量、随机、自增各生成一帧再发 */
async function sendForm() {
  if (!targets.value.length) {
    toast(t('wb.noDevice'))
    return
  }
  try {
    const r = await api<{ devices: number; offline: string[] }>('POST', '/wb/sendForm', {
      id: selected.value,
      follow: head.follow,
      phones: targets.value,
      head: { version: head.version, phone: head.phone, serial: head.serial },
      values: forms[selected.value],
      modes: modesOf(selected.value)
    })
    report(r)
    if (head.autoSerial) head.serial = head.serial >= 65535 ? 1 : head.serial + 1
    scheduleBuild()
  } catch (e) {
    toast((e as Error).message)
  }
}

function report(r: { devices: number; offline: string[] }) {
  if (r.devices === 0) toast(t('wb.allOffline'))
  else toast(t('wb.sent', { n: r.devices }) + (r.offline.length ? ' · ' + t('wb.someOffline', { n: r.offline.length }) : ''))
}

// ---------------------------------------------------------------- 收藏

async function loadFavorites() {
  favorites.value = await api<Favorite[]>('GET', '/favorites')
}
async function addFavorite() {
  const name = prompt(t('wb.favName'), msgName(selected.value, schema.value?.name || ''))
  if (!name) return
  try {
    await api('POST', '/favorites/add', {
      name,
      msg: selected.value,
      head: { version: head.version, phone: head.phone, follow: head.follow },
      values: forms[selected.value],
      modes: modesOf(selected.value)
    })
    await loadFavorites()
    toast(t('wb.favAdded'))
  } catch (e) {
    toast((e as Error).message)
  }
}
async function openFavorite(f: Favorite) {
  await select(f.msg)
  forms[f.msg] = JSON.parse(JSON.stringify(f.values || {}))
  modes[f.msg] = JSON.parse(JSON.stringify(f.modes || {}))
  if (f.head?.version && versions.value.includes(f.head.version)) head.version = f.head.version
  head.follow = f.head?.follow !== false
  if (f.head?.phone) head.phone = f.head.phone
}
async function deleteFavorite(f: Favorite) {
  if (!confirm(t('wb.favDelete', { name: f.name }))) return
  await api('POST', '/favorites/delete', { id: f.id })
  await loadFavorites()
}

async function send(hex: string, mode: 'raw' | 'fix' | 'retarget') {
  if (!targets.value.length) {
    toast(t('wb.noDevice'))
    return
  }
  try {
    const r = await api<{ devices: number; offline: string[] }>('POST', '/wb/send', { phones: targets.value, hex, mode })
    report(r)
  } catch (e) {
    toast((e as Error).message)
  }
}

const copyAs = ref('')
async function copy(hex: string, how: string) {
  const bytes = hex.replace(/\s+/g, '').match(/../g) || []
  let text = bytes.join(' ')
  if (how === 'compact') text = bytes.join('')
  if (how === 'c') text = '{ ' + bytes.map((b) => '0x' + b).join(', ') + ' }'
  if (how === 'base64') text = btoa(String.fromCharCode(...bytes.map((b) => parseInt(b, 16))))
  try {
    await navigator.clipboard.writeText(text)
    toast(t('wb.copied'))
  } catch {
    toast(t('wb.copyFailed'))
  }
  copyAs.value = ''
}

const right = computed<{ frame: Frame | null; wire: string; title: string }>(() => {
  if (tab.value === 'paste') {
    const p = pasted.value[pasteIdx.value]
    return { frame: p?.frame || null, wire: p?.frame.rawHex || '', title: t('wb.pastedFrame', { n: pasteIdx.value + 1 }) }
  }
  return { frame: built.value?.frame || null, wire: built.value?.hex || '', title: t('wb.packet') }
})

onMounted(() => {
  loadCatalog().catch((e) => (buildError.value = (e as Error).message))
  loadFavorites().catch(() => {})
  api<GbTpl[]>('GET', '/gb/templates').then((l) => (gbTemplates.value = l)).catch(() => {})
})
</script>

<template>
  <div class="wb">
    <!-- 消息树 -->
    <div class="card">
      <div class="tree-search"><input class="in" v-model="query" :placeholder="t('wb.search')" /></div>
      <div class="scroll tree">
        <template v-if="favorites.length">
          <div class="proto">★ {{ t('wb.favorites') }}</div>
          <div v-for="f in favorites" :key="f.id" class="msg" @click="openFavorite(f)">
            <code>{{ f.msg === 'custom' ? '····' : f.msg }}</code><span>{{ f.name }}</span>
            <span class="dir" :title="t('common.delete')" @click.stop="deleteFavorite(f)">×</span>
          </div>
        </template>
        <div class="proto">▾ JT/T 808 <span class="ver">2011 / 2013 / 2019</span></div>
        <template v-for="g in catalog?.groups || []" :key="g.key">
          <template v-if="filtered.some((m) => m.group === g.key)">
            <div class="grp">{{ pt(g.i18n, g.name) }}</div>
            <div
              v-for="m in filtered.filter((x) => x.group === g.key)"
              :key="m.id"
              class="msg"
              :class="{ on: m.id === selected && tab === 'build' && !gbTpl, na: !m.buildable }"
              :title="m.buildable ? '' : t('wb.parseOnlyShort')"
              @click="gbTpl = null; select(m.id)"
            >
              <code>{{ m.id === 'custom' ? '····' : m.id }}</code>
              <span>{{ msgName(m.id, m.name) === m.name ? pt(m.i18n, m.name) : msgName(m.id, m.name) }}</span>
            </div>
          </template>
        </template>
        <div class="proto">▾ GB/T 28181 <span class="ver">SIP</span></div>
        <div v-for="g in gbTemplates" :key="g.id" class="msg" :class="{ on: gbTpl?.id === g.id }" @click="gbTpl = g">
          <code>SIP</code><span>{{ g.name }}</span>
        </div>
        <div class="msg" :class="{ on: gbTpl?.id === 'paste' }" @click="gbTpl = gbPaste">
          <code>SIP</code><span>{{ t('wb.tabPaste') }}</span>
        </div>
      </div>
    </div>

    <GbWorkbench v-if="gbTpl" :text="gbTpl.text" :name="gbTpl.name" />

    <!-- 表单 / 粘贴 -->
    <div class="card" v-if="!gbTpl">
      <div class="tabs">
        <button :class="{ on: tab === 'build' }" @click="tab = 'build'">{{ t('wb.tabBuild') }}</button>
        <button :class="{ on: tab === 'paste' }" @click="tab = 'paste'">{{ t('wb.tabPaste') }}</button>
      </div>
      <div class="scroll" v-if="tab === 'build'">
        <div class="form" v-if="schema">
          <div class="fgroup">
            <div class="gh">{{ t('wb.header') }}</div>
            <div class="fgrid">
              <div class="fitem">
                <label>{{ t('wb.version') }}</label>
                <select class="in" v-model="head.version">
                  <option v-for="v in versions" :key="v" :value="v">{{ v }}</option>
                </select>
              </div>
              <div class="fitem">
                <label>{{ t('wb.phone') }}
                  <span class="mode" :class="{ var: head.follow }" @click="head.follow = !head.follow">{{ head.follow ? t('wb.followCurrent') : t('wb.fixed') }}</span>
                </label>
                <input class="in mono" :disabled="head.follow" :value="head.follow ? store.current : head.phone" @input="head.phone = ($event.target as HTMLInputElement).value" />
              </div>
              <div class="fitem">
                <label>{{ t('wb.serial') }}</label>
                <div class="row">
                  <input class="in mono" type="number" min="0" max="65535" v-model.number="head.serial" style="width: 110px" />
                  <label class="check"><input type="checkbox" class="chk" v-model="head.autoSerial" />{{ t('wb.autoSerial') }}</label>
                </div>
              </div>
              <div class="fitem">
                <label>{{ t('wb.msgId') }}</label>
                <input class="in mono" disabled :value="selected === 'custom' ? '—' : selected" />
              </div>
            </div>
          </div>
          <div class="fgroup">
            <div class="gh">{{ t('wb.body') }} · {{ msgName(selected, schema.name) === schema.name ? pt(schema.i18n, schema.name) : msgName(selected, schema.name) }}</div>
            <FieldForm v-if="schema.fields && schema.fields.length" :fields="schema.fields" :model="forms[selected]" :version="head.version" :modes="modesOf(selected)" />
            <div v-else class="muted" style="font-size: 13px">{{ t('wb.noBody') }}</div>
          </div>
          <div v-if="buildError" class="notice err">{{ buildError }}</div>
        </div>
        <div v-else class="empty">{{ buildError || t('common.loading') }}</div>
      </div>

      <div class="scroll" v-else>
        <div class="paste">
          <textarea class="in" v-model="pasteText" :placeholder="t('wb.pastePlaceholder')"></textarea>
          <div v-if="pasteError" class="notice err">{{ pasteError }}</div>
          <div v-if="pasted.length >= 2" class="row" style="margin-top: 10px">
            <button class="btn sm" @click="comparing = !comparing">{{ comparing ? t('wb.hideCompare') : t('wb.compare12') }}</button>
          </div>
          <FrameDiff v-if="comparing && pasted.length >= 2" :a="pasted[0].frame" :b="pasted[1].frame" />
          <div v-for="(p, i) in pasted" :key="i" class="framecard" :style="{ outline: i === pasteIdx ? '2px solid var(--brand)' : '' }" @click="pasteIdx = i">
            <div class="fh">
              <b>{{ p.frame.messageId || '?' }}</b>
              <span>{{ msgName(p.frame.messageId, p.frame.messageName) }}</span>
              <span class="tag" :class="p.frame.problems.length ? 'err' : 'ok'">{{ p.frame.problems.length ? t('wb.problems', { n: p.frame.problems.length }) : t('wb.noProblem') }}</span>
            </div>
            <div class="probs" v-if="p.frame.problems.length || p.frame.notes.length || p.form?.problem">
              <div v-for="(x, j) in p.frame.problems" :key="'p' + j">{{ x }}</div>
              <div v-for="(x, j) in p.frame.notes" :key="'n' + j" class="note">{{ x }}</div>
              <div v-if="p.form?.problem" class="note">{{ t('wb.formNote') }}：{{ p.form.problem }}</div>
            </div>
            <div class="acts">
              <button class="btn sm" @click.stop="send(p.frame.rawHex, 'raw')">{{ t('wb.sendRaw') }}</button>
              <button class="btn sm" @click.stop="send(p.frame.rawHex, 'fix')">{{ t('wb.sendFixed') }}</button>
              <button class="btn sm" @click.stop="send(p.frame.rawHex, 'retarget')" :title="t('wb.sendRetargetTip')">{{ t('wb.sendRetarget') }}</button>
              <button class="btn sm" :disabled="!p.form" @click.stop="backfill(p)">{{ t('wb.backfill') }}</button>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- 报文区 -->
    <PacketView v-if="!gbTpl" :frame="right.frame" :wire="right.wire" :title="right.title">
      <template #actions>
        <div class="pkt-actions" v-if="tab === 'build'">
          <button class="btn primary" :disabled="!built || !!buildError" @click="sendForm">
            <svg viewBox="0 0 24 24"><path d="M22 2L11 13"/><path d="M22 2l-7 20-4-9-9-4z"/></svg>{{ t('wb.send') }} → {{ targetLabel }}
          </button>
          <div class="r">
            <button class="btn" :disabled="!schema" @click="addFavorite">☆ {{ t('wb.favorite') }}</button>
            <select class="in" style="width: 150px" v-model="copyAs" @change="built && copyAs && copy(built.hex, copyAs)">
              <option value="">{{ t('wb.copyAs') }}</option>
              <option value="spaced">{{ t('wb.copySpaced') }}</option>
              <option value="compact">{{ t('wb.copyCompact') }}</option>
              <option value="c">{{ t('wb.copyC') }}</option>
              <option value="base64">Base64</option>
            </select>
          </div>
        </div>
      </template>
    </PacketView>
  </div>
</template>
