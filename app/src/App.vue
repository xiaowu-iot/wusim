<script setup lang="ts">
// 外框：顶栏（当前设备、连接、语言、主题）、左侧导航、页面、底栏（在线数、速率、最近一条收发）
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { api, shell, type Health, type Push, type Upd } from './api'
import { setLang } from './i18n'
import { fmtTime, msgName } from './proto'
import { go, loadDevices, setCurrent, startPush, store, toast } from './store'
import Replies from './views/Replies.vue'
import Scenarios from './views/Scenarios.vue'
import Devices from './views/Devices.vue'
import Logs from './views/Logs.vue'
import Settings from './views/Settings.vue'
import Workbench from './views/Workbench.vue'

const { t, locale } = useI18n()
const health = ref<Health | null>(null)
const uiLoadMs = ref(0)
const upd = ref<Upd | null>(null)
const menu = ref(false)
const menuQ = ref('')
const theme = ref(localStorage.getItem('wusim-theme') || 'system')

const cur = computed(() => store.byPhone[store.current])
const dotCls = computed(() => {
  const s = cur.value?.status
  return s === 'online' ? '' : s === 'idle' || !s ? 'off' : 'wait'
})
const menuList = computed(() => {
  const q = menuQ.value.trim()
  return (q ? store.devices.filter((d) => d.phone.includes(q) || d.plate.includes(q)) : store.devices).slice(0, 200)
})
const lastLog = computed(() => store.logs[store.logs.length - 1])

function applyTheme(x: string) {
  theme.value = x
  localStorage.setItem('wusim-theme', x)
  const dark = x === 'dark' || (x === 'system' && window.matchMedia('(prefers-color-scheme: dark)').matches)
  document.documentElement.dataset.theme = dark ? 'dark' : 'light'
}
function cycleTheme() {
  applyTheme(document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark')
}

async function toggleConn() {
  const d = cur.value
  if (!d) {
    go('dev')
    return
  }
  try {
    await api('POST', d.status === 'idle' ? '/devices/online' : '/devices/offline', { phones: [d.phone] })
  } catch (e) {
    toast((e as Error).message)
  }
}

function onPush(m: Push) {
  if (m.type === 'update') upd.value = m as unknown as Upd
}

const nav = [
  { page: 'wb', icon: 'M4 6h16M4 12h10M4 18h7 M17 15l3 3-3 3' },
  { page: 'dev', icon: 'M3 5h7v6H3z M14 5h7v6h-7z M3 14h7v6H3z M14 14h7v6h-7z' },
  { page: 'sc', icon: 'M4 18c3-8 6 2 9-6s5-4 7-6' },
  { page: 'rp', icon: 'M9 14L4 9l5-5 M4 9h11a5 5 0 0 1 0 10h-3' },
  { page: 'log', icon: 'M4 5h16M4 10h16M4 15h10M4 20h6' }
]

onMounted(async () => {
  applyTheme(theme.value)
  startPush(onPush)
  try {
    health.value = await api<Health>('GET', '/health')
    store.version = health.value.version
  } catch (e) {
    toast((e as Error).message)
  }
  uiLoadMs.value = Math.round(performance.now())
  // CI 冒烟测试靠这一行判断窗口真的把界面加载出来了
  api('POST', '/ui-hello', { shell, loadMs: uiLoadMs.value, userAgent: navigator.userAgent }).catch(() => {})
  loadDevices().catch(() => {})
  autoCheck()
})

async function autoCheck() {
  try {
    const s = await api<{ autoCheckUpdate: boolean }>('GET', '/settings')
    if (!s.autoCheckUpdate || !health.value || health.value.edition === 'dev') return
    const c = await api<{ available: boolean; latest: string }>('GET', '/update/check')
    if (c.available) toast(t('update.autoFound', { v: c.latest }))
  } catch {
    // 没网、更新源不通都不打扰
  }
}
</script>

<template>
  <div class="app" @click="menu = false">
    <header class="top">
      <div class="logo"><img src="/logo.svg" alt="Wusim" /><div>Wusim<small>{{ t('brandBy') }}</small></div></div>
      <div class="devpick" @click.stop="menu = !menu">
        <i class="dot" :class="dotCls"></i>
        <span class="muted">{{ t('top.current') }}</span>
        <template v-if="cur">
          <b>{{ cur.phone }}</b>
          <span class="meta">{{ cur.plate }} · {{ cur.version }} · {{ t('dev.st.' + (cur.status === 'registering' || cur.status === 'authenticating' ? cur.status : cur.status)) }}</span>
        </template>
        <span v-else class="meta">{{ t('top.noDevice') }}</span>
        <span class="caret">▾</span>
        <div class="devmenu" v-if="menu" @click.stop>
          <input class="in" v-model="menuQ" :placeholder="t('dev.search')" style="margin-bottom: 6px" />
          <div v-for="d in menuList" :key="d.phone" @click="setCurrent(d.phone); menu = false">
            <i class="dot" :class="d.status === 'online' ? '' : d.status === 'idle' ? 'off' : 'wait'" style="width: 8px; height: 8px; border-radius: 50%; background: var(--ok)"></i>
            <b class="mono">{{ d.phone }}</b>
            <span class="muted" style="font-size: 12px">{{ d.plate }} · {{ d.version }}</span>
          </div>
          <div v-if="!store.devices.length" @click="go('dev'); menu = false" class="muted">{{ t('top.addDevice') }}</div>
        </div>
      </div>
      <button class="btn" @click="toggleConn">
        {{ !cur ? t('top.addDevice') : cur.status === 'idle' ? '▶ ' + t('top.connect') : '■ ' + t('top.disconnect') }}
      </button>
      <div class="spacer"></div>
      <span v-if="!store.wsOpen" class="tag err">{{ t('core.offline') }}</span>
      <div class="seg">
        <button :class="{ on: locale === 'zh-CN' }" @click="setLang('zh-CN')">中文</button>
        <button :class="{ on: locale === 'en' }" @click="setLang('en')">EN</button>
      </div>
      <button class="iconbtn" :title="t('set.theme')" @click="cycleTheme"><svg viewBox="0 0 24 24"><path d="M21 12.8A9 9 0 1 1 11.2 3a7 7 0 0 0 9.8 9.8z" /></svg></button>
    </header>

    <nav class="nav">
      <a v-for="n in nav" :key="n.page" :class="{ on: store.page === n.page }" @click="go(n.page)">
        <svg viewBox="0 0 24 24"><path :d="n.icon" /></svg><span>{{ t('nav.' + n.page) }}</span>
        <span class="badge" v-if="n.page === 'dev' && store.stats.total">{{ store.stats.online }}/{{ store.stats.total }}</span>
      </a>
      <div class="grow"></div>
      <a :class="{ on: store.page === 'set' }" @click="go('set')">
        <svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="3" /><path d="M12 2v3M12 19v3M2 12h3M19 12h3M4.9 4.9l2.1 2.1M17 17l2.1 2.1M4.9 19.1L7 17M17 7l2.1-2.1" /></svg><span>{{ t('nav.set') }}</span>
      </a>
      <div class="brandfoot"><img src="/logo.svg" alt="" /><span>{{ t('brandBy') }}</span></div>
    </nav>

    <main>
      <!-- 切页面不丢工作台的表单、取值方式和日志页的筛选 -->
      <KeepAlive :include="['Workbench', 'Logs', 'Replies']">
      <Workbench v-if="store.page === 'wb'" />
      <Devices v-else-if="store.page === 'dev'" />
      <Logs v-else-if="store.page === 'log'" />
      <Scenarios v-else-if="store.page === 'sc'" />
      <Replies v-else-if="store.page === 'rp'" />
      <Settings v-else :health="health" :ui-load-ms="uiLoadMs" :upd="upd" :theme="theme" @theme="applyTheme" />
      </KeepAlive>
    </main>

    <footer class="foot" @click="go('log')">
      <span class="stat"><b>{{ store.stats.online }}</b> {{ t('foot.online') }}</span>
      <span class="stat"><b>{{ (store.stats.upRate + store.stats.downRate).toFixed(1) }}</b> {{ t('foot.rate') }}</span>
      <span class="last" v-if="lastLog">
        {{ t('foot.last') }} {{ fmtTime(lastLog.time) }} {{ lastLog.dir === 'up' ? '↑' : '↓' }} {{ lastLog.phone }} {{ lastLog.msgId }} {{ msgName(lastLog.msgId, lastLog.name) }}
      </span>
      <span class="last" v-else></span>
      <span class="ver">Wusim {{ store.version }}</span>
    </footer>
  </div>
  <div class="toast" :class="{ on: store.toast }">{{ store.toast }}</div>
</template>
