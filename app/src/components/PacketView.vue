<script setup lang="ts">
// 报文区：按字段着色的十六进制（转义前 / 转义后）、长度和校验、字段树，字节 ↔ 字段双向高亮
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { Field, Frame } from '../api'
import FieldTree from './FieldTree.vue'
import { byteSegs, hexBytes, segments } from './packet'

const props = defineProps<{ frame: Frame | null; wire?: string; title?: string }>()
const { t } = useI18n()

const escaped = ref(false)
const hlSeg = ref(-1)
const hlField = ref<{ offset: number; length: number } | null>(null)
const changed = ref<Set<number>>(new Set())

const segs = computed(() => segments(props.frame))
const owner = computed(() => byteSegs(props.frame, segs.value))
const colors = computed(() => {
  const m = new Map<Field, number>()
  segs.value.forEach((s) => m.set(s.field, s.color))
  return m
})
const bytes = computed(() => (props.frame ? hexBytes(props.frame.hex) : []))
const rawBytes = computed(() => hexBytes(props.wire || props.frame?.rawHex || ''))
const escapes = computed(() => Math.max(0, rawBytes.value.length - 2 - bytes.value.length))
const checksumOk = computed(() => !!props.frame && !props.frame.problems.some((p) => p.includes('校验')))
const bodyLen = computed(() => {
  const b = props.frame?.fields.find((f) => f.name === '消息体')
  return b ? b.length : 0
})

// 和上一帧比，变化的字节闪一下
let last: string[] = []
watch(bytes, (now) => {
  const s = new Set<number>()
  if (last.length === now.length) now.forEach((b, i) => b !== last[i] && s.add(i))
  last = now
  changed.value = s
  setTimeout(() => (changed.value = new Set()), 1000)
})

function hoverByte(i: number) {
  hlSeg.value = owner.value[i] ?? -1
  const s = segs.value[hlSeg.value]
  hlField.value = s ? { offset: s.field.offset, length: s.field.length } : null
}
function hoverField(f: Field | null) {
  hlField.value = f && f.length > 0 ? { offset: f.offset, length: f.length } : null
  hlSeg.value = -1
}
function byteOn(i: number): boolean {
  const h = hlField.value
  return !!h && i >= h.offset && i < h.offset + h.length
}
function byteBad(i: number): boolean {
  const s = segs.value[owner.value[i]]
  return !!s && !!s.field.problem
}
</script>

<template>
  <div class="card" style="display: flex; flex-direction: column; min-height: 0">
    <div class="pkt-h">
      <span class="title">{{ title || t('wb.packet') }}</span>
      <span v-if="frame" class="muted mono" style="font-size: 12px">{{ frame.messageId }}</span>
      <div class="r">
        <div class="seg">
          <button :class="{ on: !escaped }" @click="escaped = false">{{ t('wb.unescaped') }}</button>
          <button :class="{ on: escaped }" @click="escaped = true">{{ t('wb.escaped') }}</button>
        </div>
      </div>
    </div>
    <template v-if="frame">
      <div class="hexview" v-if="!escaped">
        <span class="dl">7E</span>{{ ' ' }}
        <template v-for="(b, i) in bytes" :key="i">
          <span
            :class="[
              owner[i] >= 0 ? 'c' + segs[owner[i]].color : '',
              { on: byteOn(i), bad: byteBad(i), changed: changed.has(i) }
            ]"
            @mouseenter="hoverByte(i)"
            @mouseleave="hoverField(null)"
            >{{ b }}</span
          >{{ ' ' }}
        </template>
        <span class="dl">7E</span>
      </div>
      <div class="hexview" v-else>
        <template v-for="(b, i) in rawBytes" :key="i"
          ><span :class="{ dl: i === 0 || i === rawBytes.length - 1, esc: b === '7D' }">{{ b }}</span>{{ ' ' }}</template
        >
      </div>
      <div class="pkt-meta">
        <span>{{ t('wb.frameLen') }} <b>{{ rawBytes.length }}</b> {{ t('wb.bytes') }}</span>
        <span>{{ t('wb.bodyLen') }} <b>{{ bodyLen }}</b></span>
        <span>{{ t('wb.escapes') }} <b>{{ escapes }}</b></span>
        <span :class="checksumOk ? 'ok' : 'bad'">{{ checksumOk ? '✓ ' + t('wb.checksumOk') : '✗ ' + t('wb.checksumBad') }}</span>
      </div>
      <div v-if="frame.problems.length" class="notice err" style="margin: 8px 14px 0">
        <div>
          <div v-for="(p, i) in frame.problems" :key="i">{{ p }}</div>
        </div>
      </div>
      <div class="scroll">
        <FieldTree :fields="frame.fields" :colors="colors" :hl="hlField" @hover="hoverField" />
      </div>
    </template>
    <div v-else class="empty scroll">{{ t('wb.noPacket') }}</div>
    <slot name="actions"></slot>
  </div>
</template>
