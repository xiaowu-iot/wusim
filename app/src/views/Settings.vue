<script setup lang="ts">
// 设置：语言、主题、更新、关于（M0 的内核信息和更新流程搬到这里）
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { api, shell, type Health, type Upd } from '../api'
import { setLang, type Lang } from '../i18n'
import { store } from '../store'

const props = defineProps<{ health: Health | null; uiLoadMs: number; upd: Upd | null; theme: string }>()
const emit = defineEmits<{ theme: [t: string] }>()

type Check = { current: string; latest: string; available: boolean; canAutoInstall: boolean; notes: Record<string, string> }

const { t, locale } = useI18n()
const sec = ref('general')
const check = ref<Check | null>(null)
const checking = ref(false)
const err = ref('')

const edition = computed(() => (props.health ? t('core.editions.' + props.health.edition) : '…'))
const shellName = computed(() => t('core.shells.' + (props.health?.shell === 'none' ? shell : props.health?.shell || shell)))

async function doCheck() {
  checking.value = true
  err.value = ''
  try {
    check.value = await api<Check>('GET', '/update/check')
  } catch (e) {
    err.value = (e as Error).message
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
</script>

<template>
  <div class="setwrap">
    <div class="setnav">
      <a :class="{ on: sec === 'general' }" @click="sec = 'general'">{{ t('set.general') }}</a>
      <a :class="{ on: sec === 'update' }" @click="sec = 'update'">{{ t('set.update') }}</a>
      <a :class="{ on: sec === 'about' }" @click="sec = 'about'">{{ t('set.about') }}</a>
    </div>
    <div class="card">
      <div class="card-b">
        <template v-if="sec === 'general'">
          <div class="setrow">
            <div class="k"><b>{{ t('set.language') }}</b></div>
            <div class="v">
              <div class="seg">
                <button :class="{ on: locale === 'zh-CN' }" @click="setLang('zh-CN' as Lang)">简体中文</button>
                <button :class="{ on: locale === 'en' }" @click="setLang('en' as Lang)">English</button>
              </div>
            </div>
          </div>
          <div class="setrow">
            <div class="k"><b>{{ t('set.theme') }}</b></div>
            <div class="v">
              <div class="seg">
                <button v-for="x in ['light', 'dark', 'system']" :key="x" :class="{ on: theme === x }" @click="emit('theme', x)">{{ t('set.themes.' + x) }}</button>
              </div>
            </div>
          </div>
          <div class="setrow">
            <div class="k"><b>{{ t('set.dataDir') }}</b><small>{{ t('set.dataDirHint') }}</small></div>
            <div class="v mono" style="font-size: 12.5px; word-break: break-all">{{ health?.dataDir }}</div>
          </div>
        </template>

        <template v-if="sec === 'update'">
          <div class="updbox">
            <h4>{{ t('update.title') }}</h4>
            <div class="row" style="flex-wrap: wrap">
              <button class="btn primary" :disabled="checking" @click="doCheck">{{ checking ? t('update.checking') : t('update.check') }}</button>
              <span v-if="check && !check.available" class="ok-text">{{ t('update.latest', { v: check.current }) }}</span>
              <template v-if="check && check.available">
                <b>{{ t('update.found', { v: check.latest }) }}</b>
                <button v-if="check.canAutoInstall && !upd" class="btn" @click="install">{{ t('update.install') }}</button>
                <span v-if="!check.canAutoInstall" class="muted">{{ t('update.manual') }}</span>
              </template>
            </div>
            <p v-if="check && check.available && check.notes" class="muted">{{ check.notes[locale] || check.notes['en'] }}</p>
            <div v-if="upd">
              <div>{{ t('update.stage.' + upd.stage, { c: upd.component || '', m: upd.message || '' }) }}</div>
              <div class="progress" v-if="upd.stage === 'download'"><div :style="{ width: Math.max(0, upd.percent || 0) + '%' }"></div></div>
              <button v-if="upd.stage === 'ready'" class="btn primary" @click="restart">{{ t('update.restart') }}</button>
            </div>
            <p v-if="err" class="err-text">{{ err }}</p>
          </div>
        </template>

        <template v-if="sec === 'about'">
          <div class="about">
            <img src="/logo.svg" alt="Wusim" />
            <div>
              <h3>Wusim <span class="mono muted" style="font-size: 14px">{{ health?.version }}</span></h3>
              <p>{{ t('about.desc') }}</p>
              <p class="muted">Apache-2.0 · {{ t('brandBy') }}</p>
            </div>
          </div>
          <div class="kvlist" style="margin-top: 16px" v-if="health">
            <span>{{ t('core.edition') }}</span><span>{{ edition }}</span>
            <span>{{ t('core.shell') }}</span><span>{{ shellName }}</span>
            <span>{{ t('core.startup') }}</span><span>{{ health.startupMs }} ms</span>
            <span>{{ t('core.uiLoad') }}</span><span>{{ uiLoadMs }} ms</span>
            <span>{{ t('core.heap') }}</span><span>{{ store.heap || health.heapUsedMB + ' / ' + health.heapMaxMB + ' MB' }}</span>
            <span>{{ t('core.java') }}</span><span>{{ health.java }}</span>
            <span>{{ t('core.os') }}</span><span>{{ health.os }}</span>
            <span>{{ t('core.ws') }}</span><span :class="store.wsOpen ? 'ok-text' : 'err-text'">{{ store.wsOpen ? t('core.online') : t('core.offline') }}</span>
          </div>
          <div class="brandline">
            <img src="/logo.svg" alt="" style="width: 18px" />
            <a href="https://wusim.xiaowuiot.com" target="_blank">{{ t('links.site') }}</a> ·
            <a href="https://github.com/xiaowu-iot/wusim" target="_blank">GitHub</a> ·
            <a href="https://learn.xiaowuiot.com" target="_blank">{{ t('links.learn') }}</a>
          </div>
        </template>
      </div>
    </div>
  </div>
</template>
