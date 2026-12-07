<script setup lang="ts">
// 报文工作台的 GB/T 28181 模式：左边编辑 SIP 文本（模板 + 变量），右边是解析结果（起始行、头、MANSCDP 字段树 / SDP）
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { api } from '../api'
import { store, toast } from '../store'

type Node = { name: string; value?: string; attrs?: Record<string, string>; children?: Node[] }
type Parsed = { startLine: string; kind: string; headers: [string, string][]; bodyType?: string; body?: string; tree?: Node; treeError?: string }

const props = defineProps<{ text: string; name: string }>()
const { t } = useI18n()
const text = ref(props.text)
const parsed = ref<Parsed | null>(null)
const error = ref('')

watch(
  () => props.text,
  (v) => {
    text.value = v
    parse()
  },
  { immediate: true }
)

// 只发给选中的国标设备（没选就用当前设备）
const targets = computed(() => {
  const list = store.selected.length ? store.selected : store.current ? [store.current] : []
  return list.filter((p) => store.byPhone[p]?.protocol === 'gb28181')
})

async function parse() {
  error.value = ''
  if (!text.value.trim()) {
    parsed.value = null
    return
  }
  try {
    parsed.value = await api<Parsed>('POST', '/gb/parse', { text: text.value })
  } catch (e) {
    parsed.value = null
    error.value = (e as Error).message
  }
}

async function send() {
  if (!targets.value.length) {
    toast(t('gb.wb.needGb'))
    return
  }
  try {
    const r = await api<{ devices: number; offline: string[] }>('POST', '/gb/send', { phones: targets.value, text: text.value })
    if (r.devices === 0) toast(t('wb.allOffline'))
    else toast(t('gb.wb.sent', { n: r.devices }) + (r.offline.length ? ' · ' + t('wb.someOffline', { n: r.offline.length }) : ''))
  } catch (e) {
    toast((e as Error).message)
  }
}

async function copy() {
  try {
    await navigator.clipboard.writeText(text.value)
    toast(t('common.copied'))
  } catch {
    toast(t('wb.copyFailed'))
  }
}

function flat(n: Node, depth = 0, out: { depth: number; n: Node }[] = []) {
  out.push({ depth, n })
  for (const c of n.children || []) flat(c, depth + 1, out)
  return out
}
const rows = computed(() => (parsed.value?.tree ? flat(parsed.value.tree) : []))
</script>

<template>
  <div class="card gbwb-edit">
    <div class="card-h">{{ t('gb.wb.title') }} <span class="sub">{{ name }}</span></div>
    <div class="scroll" style="padding: 12px">
      <textarea class="in mono" v-model="text" spellcheck="false" style="width: 100%; min-height: 360px" :placeholder="t('gb.wb.pasteHint')"></textarea>
      <div class="muted" style="font-size: 12px; margin-top: 6px">{{ t('gb.wb.hint') }}</div>
      <div v-if="error" class="notice err">{{ error }}</div>
      <div class="row" style="margin-top: 10px; flex-wrap: wrap">
        <button class="btn primary" @click="send">{{ t('gb.wb.send') }} → {{ targets.length > 1 ? t('wb.toDevices', { n: targets.length }) : targets[0] || t('gb.wb.needGb') }}</button>
        <button class="btn" @click="parse">{{ t('gb.wb.parse') }}</button>
        <button class="btn" @click="copy">{{ t('common.copy') }}</button>
      </div>
    </div>
  </div>
  <div class="card">
    <div class="card-h">{{ t('gb.wb.parse') }}</div>
    <div class="scroll" style="padding: 12px">
      <template v-if="parsed">
        <div class="gh">{{ t('gb.wb.startLine') }}</div>
        <div class="mono" style="font-size: 13px; margin-bottom: 10px"><b>{{ parsed.startLine }}</b></div>
        <div class="gh">{{ t('gb.wb.headers') }}</div>
        <table class="t" style="margin-bottom: 10px">
          <tbody>
            <tr v-for="(h, i) in parsed.headers" :key="i"><td class="mono" style="width: 140px; color: var(--ink-3)">{{ h[0] }}</td><td class="mono" style="word-break: break-all">{{ h[1] }}</td></tr>
          </tbody>
        </table>
        <template v-if="parsed.body">
          <div class="gh">{{ t('gb.wb.body') }} · {{ parsed.bodyType === 'manscdp' ? 'MANSCDP' : parsed.bodyType?.toUpperCase() }}</div>
          <table class="t" v-if="rows.length" style="margin-bottom: 10px">
            <tbody>
              <tr v-for="(r, i) in rows" :key="i">
                <td class="mono" :style="{ paddingLeft: 8 + r.depth * 16 + 'px', color: r.n.children ? 'var(--ink-2)' : '' }">
                  {{ r.n.name }}<span v-if="r.n.attrs" class="muted" style="margin-left: 6px">{{ Object.entries(r.n.attrs).map(([k, v]) => k + '=' + v).join(' ') }}</span>
                </td>
                <td class="mono">{{ r.n.value ?? '' }}</td>
              </tr>
            </tbody>
          </table>
          <div v-if="parsed.treeError" class="notice err">{{ parsed.treeError }}</div>
          <pre class="sippre">{{ parsed.body }}</pre>
        </template>
      </template>
      <div v-else class="empty">{{ t('gb.wb.pasteHint') }}</div>
    </div>
  </div>
</template>
