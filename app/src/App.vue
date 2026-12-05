<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { api, connectWs, shell, type Push } from './api'
import { setLang, type Lang } from './i18n'
import FieldTree, { type Field } from './FieldTree.vue'

const { t, locale } = useI18n()

type Health = {
  version: string
  edition: string
  shell: string
  java: string
  os: string
  startupMs: number
  heapUsedMB: number
  heapMaxMB: number
  protocols: { id: string; name: string; standard: string }[]
}
type Frame = { messageId: string; messageName: string; hex: string; fields: Field[]; problems: string[]; notes: string[] }
type Check = { current: string; latest: string; available: boolean; canAutoInstall: boolean; notes: Record<string, string> }

const health = ref<Health | null>(null)
const uiLoadMs = ref(0)
const wsOpen = ref(false)
const heap = ref('')
const hex = ref('')
const frames = ref<Frame[]>([])
const err = ref('')
const check = ref<Check | null>(null)
const checking = ref(false)
const upd = ref<{ stage: string; component?: string; percent?: number; message?: string } | null>(null)

const edition = computed(() => (health.value ? t('core.editions.' + health.value.edition) : '…'))
const shellName = computed(() => t('core.shells.' + (health.value?.shell === 'none' ? shell : health.value?.shell || shell)))

function onPush(m: Push) {
  if (m.type === 'stats') heap.value = `${m.heapUsedMB} / ${m.heapMaxMB} MB`
  if (m.type === 'update') upd.value = m as never
}

async function buildDemo() {
  err.value = ''
  try {
    const r = await api<{ hex: string }>('POST', '/build', {
      protocol: 'jt808',
      messageId: '0x0200',
      values: { version: '2019', phone: '13800000001', serial: '1', lat: '22.543096', lng: '114.057865', speed: '45.5', direction: '90', altitude: '30', mileage: '12345.6', alarm: '00000000', status: '00000003' }
    })
    hex.value = r.hex
    await parse()
  } catch (e) {
    err.value = String((e as Error).message)
  }
}

async function parse() {
  err.value = ''
  try {
    const r = await api<{ frames: Frame[] }>('POST', '/inspect', { hex: hex.value })
    frames.value = r.frames
  } catch (e) {
    err.value = String((e as Error).message)
    frames.value = []
  }
}

async function doCheck() {
  checking.value = true
  err.value = ''
  try {
    check.value = await api<Check>('GET', '/update/check')
  } catch (e) {
    err.value = String((e as Error).message)
  } finally {
    checking.value = false
  }
}

async function install() {
  const r = await api<{ ok: boolean; error?: string }>('POST', '/update/apply')
  if (!r.ok) err.value = r.error || ''
}

async function restart() {
  await api('POST', '/restart')
}

function switchLang(l: Lang) {
  setLang(l)
}

onMounted(async () => {
  connectWs(onPush, (o) => (wsOpen.value = o))
  health.value = await api<Health>('GET', '/health')
  uiLoadMs.value = Math.round(performance.now())
  api('POST', '/ui-hello', { shell, loadMs: uiLoadMs.value, userAgent: navigator.userAgent }).catch(() => {})
  await buildDemo()
})
</script>

<template>
  <header class="top">
    <img src="/logo.svg" alt="Wusim" class="logo" />
    <div class="brand">
      <b>Wusim</b><small>{{ t('brandBy') }}</small>
    </div>
    <span class="tag">{{ t('m0') }}</span>
    <div class="spacer"></div>
    <div class="seg">
      <button :class="{ on: locale === 'zh-CN' }" @click="switchLang('zh-CN')">中文</button>
      <button :class="{ on: locale === 'en' }" @click="switchLang('en')">EN</button>
    </div>
  </header>

  <main>
    <section class="card">
      <h3>{{ t('core.title') }}</h3>
      <div class="kv" v-if="health">
        <span>{{ t('core.version') }}</span><b class="mono">{{ health.version }}</b>
        <span>{{ t('core.edition') }}</span><b>{{ edition }}</b>
        <span>{{ t('core.shell') }}</span><b>{{ shellName }}</b>
        <span>{{ t('core.startup') }}</span><b class="mono">{{ health.startupMs }} ms</b>
        <span>{{ t('core.uiLoad') }}</span><b class="mono">{{ uiLoadMs }} ms</b>
        <span>{{ t('core.heap') }}</span><b class="mono">{{ heap || health.heapUsedMB + ' / ' + health.heapMaxMB + ' MB' }}</b>
        <span>{{ t('core.java') }}</span><b class="mono">{{ health.java }}</b>
        <span>{{ t('core.os') }}</span><b class="mono">{{ health.os }}</b>
        <span>{{ t('core.ws') }}</span><b :class="wsOpen ? 'ok' : 'bad'">{{ wsOpen ? t('core.online') : t('core.offline') }}</b>
      </div>
    </section>

    <section class="card">
      <h3>{{ t('update.title') }}</h3>
      <div class="row">
        <button class="btn primary" :disabled="checking" @click="doCheck">{{ checking ? t('update.checking') : t('update.check') }}</button>
        <span v-if="check && !check.available" class="ok">{{ t('update.latest', { v: check.current }) }}</span>
        <template v-if="check && check.available">
          <b>{{ t('update.found', { v: check.latest }) }}</b>
          <button v-if="check.canAutoInstall && !upd" class="btn" @click="install">{{ t('update.install') }}</button>
          <span v-if="!check.canAutoInstall" class="muted">{{ t('update.manual') }}</span>
        </template>
      </div>
      <p v-if="check && check.available && check.notes" class="muted">{{ check.notes[locale] || check.notes['en'] }}</p>
      <div v-if="upd" class="upd">
        <div>{{ t('update.stage.' + upd.stage, { c: upd.component || '', m: upd.message || '' }) }}</div>
        <div class="progress" v-if="upd.stage === 'download'"><div :style="{ width: Math.max(0, upd.percent || 0) + '%' }"></div></div>
        <button v-if="upd.stage === 'ready'" class="btn primary" @click="restart">{{ t('update.restart') }}</button>
      </div>
    </section>

    <section class="card wide">
      <h3>{{ t('packet.title') }}</h3>
      <p class="muted">{{ t('packet.desc') }}</p>
      <div class="row">
        <button class="btn" @click="buildDemo">{{ t('packet.build') }}</button>
        <button class="btn" @click="parse">{{ t('packet.parse') }}</button>
      </div>
      <textarea v-model="hex" class="hex mono" rows="3"></textarea>
      <div v-for="(f, i) in frames" :key="i" class="frame">
        <div class="fh">
          <b class="mono">{{ f.messageId }}</b> {{ f.messageName }}
          <span v-if="f.problems.length" class="bad">· {{ t('packet.problems') }}: {{ f.problems.join('；') }}</span>
        </div>
        <FieldTree :fields="f.fields" />
      </div>
    </section>

    <p v-if="err" class="error">{{ err }}</p>
  </main>

  <footer>
    <img src="/logo.svg" alt="" /> {{ t('brandBy') }} ·
    <a href="https://wusim.xiaowuiot.com" target="_blank">{{ t('links.site') }}</a> ·
    <a href="https://github.com/xiaowu-iot/wusim" target="_blank">GitHub</a> ·
    <a href="https://learn.xiaowuiot.com" target="_blank">{{ t('links.learn') }}</a>
  </footer>
</template>
