<script setup lang="ts">
// 自动应答：每条平台指令一行——默认行为、当前处理方式（默认 / 回失败 / 回消息有误 / 回不支持 / 不回 / 延迟 / 自定义 / 断开）、命中次数
import { onActivated, onDeactivated, onMounted, onUnmounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { api, type ReplyRow } from '../api'
import { msgName, pt } from '../proto'
import { toast } from '../store'

const { t } = useI18n()
const BEHAVIORS = ['normal', 'fail', 'error', 'unsupported', 'ignore', 'delay', 'custom', 'disconnect']
const rows = ref<ReplyRow[]>([])
const upgradeResult = ref(0)
let timer = 0

async function load() {
  const r = await api<{ commands: ReplyRow[]; upgradeResult: number }>('GET', '/replies')
  // 只刷新命中次数，别把正在编辑的输入框冲掉
  if (rows.value.length === r.commands.length) {
    r.commands.forEach((c, i) => (rows.value[i].hits = c.hits))
  } else {
    rows.value = r.commands
  }
  upgradeResult.value = r.upgradeResult
}

async function save(row: ReplyRow) {
  try {
    const r = await api<{ commands: ReplyRow[] }>('POST', '/replies', row)
    rows.value = r.commands
    toast(t('rp.saved', { id: row.msgId }))
  } catch (e) {
    toast((e as Error).message)
    await load()
  }
}
async function setUpgrade(v: number) {
  try {
    await api('POST', '/replies/upgrade', { result: v })
    upgradeResult.value = v
    toast(t('rp.saved', { id: '0x8108' }))
  } catch (e) {
    toast((e as Error).message)
  }
}
async function reset() {
  if (!confirm(t('rp.confirmReset'))) return
  const r = await api<{ commands: ReplyRow[]; upgradeResult: number }>('POST', '/replies/reset')
  rows.value = r.commands
  upgradeResult.value = r.upgradeResult
}

function poll(on: boolean) {
  clearInterval(timer)
  if (on) timer = window.setInterval(() => load().catch(() => {}), 3000)
}
onMounted(() => {
  load().catch((e) => toast((e as Error).message))
  poll(true)
})
onActivated(() => poll(true))
onDeactivated(() => poll(false))
onUnmounted(() => poll(false))
</script>

<template>
  <div class="replybox">
    <div class="toolbar">
      <span class="muted" style="font-size: 13px">{{ t('rp.desc') }}</span>
      <div class="r">
        <span class="muted" style="font-size: 13px">{{ t('rp.upgrade') }}</span>
        <select class="in" :value="upgradeResult" @change="setUpgrade(Number(($event.target as HTMLSelectElement).value))">
          <option :value="0">{{ t('rp.up.0') }}</option>
          <option :value="1">{{ t('rp.up.1') }}</option>
          <option :value="2">{{ t('rp.up.2') }}</option>
        </select>
        <button class="btn" @click="reset">{{ t('rp.reset') }}</button>
      </div>
    </div>
    <div class="card">
      <div class="tablebox" style="max-height: calc(100vh - 54px - 34px - 110px)">
        <table class="t">
          <thead>
            <tr>
              <th>{{ t('rp.command') }}</th>
              <th>{{ t('rp.default') }}</th>
              <th>{{ t('rp.behavior') }}</th>
              <th>{{ t('rp.param') }}</th>
              <th>{{ t('rp.hits') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in rows" :key="r.msgId" :class="{ sel: r.behavior !== 'normal' }">
              <td class="cmd"><code>{{ r.msgId }}</code>{{ msgName(r.msgId, r.name) }}</td>
              <td class="muted" style="white-space: normal; max-width: 320px; font-size: 12px">{{ pt('jt808.def.' + r.msgId.slice(2), r.defaultBehavior) }}</td>
              <td>
                <select class="in" v-model="r.behavior" @change="save(r)">
                  <option v-for="b in BEHAVIORS" :key="b" :value="b">{{ t('rp.b.' + b) }}</option>
                </select>
              </td>
              <td>
                <div v-if="r.behavior === 'delay'" class="row">
                  <input class="in mono" type="number" min="0" step="500" v-model.number="r.delayMs" style="width: 110px" @change="save(r)" />
                  <span class="muted">ms</span>
                </div>
                <div v-else-if="r.behavior === 'custom'" class="row">
                  <input class="in mono" v-model="r.customId" style="width: 70px" :title="t('rp.customId')" @change="save(r)" />
                  <input class="in mono" v-model="r.customBody" style="width: 260px" :title="t('rp.customBodyTip')" @change="save(r)" />
                </div>
                <span v-else class="muted">—</span>
              </td>
              <td class="mono">{{ r.hits }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
    <p class="muted" style="font-size: 12px">{{ t('rp.note') }}</p>
  </div>
</template>
