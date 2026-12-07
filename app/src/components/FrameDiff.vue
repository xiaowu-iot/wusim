<script setup lang="ts">
// 两帧逐字节对比（反转义后）：不同的字节标红；下面列出值不一样的字段
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { Field, Frame } from '../api'
import { hexBytes } from './packet'
import { treeName } from '../proto'

const props = defineProps<{ a: Frame; b: Frame }>()
const { t } = useI18n()

const A = computed(() => hexBytes(props.a.hex))
const B = computed(() => hexBytes(props.b.hex))
const n = computed(() => Math.max(A.value.length, B.value.length))
const diffCount = computed(() => {
  let c = 0
  for (let i = 0; i < n.value; i++) if (A.value[i] !== B.value[i]) c++
  return c
})

function flatten(fs: Field[], prefix: string, out: Map<string, string>) {
  for (const f of fs) {
    const key = prefix + f.name
    if (f.children?.length) flatten(f.children, key + ' / ', out)
    else out.set(key, f.value)
  }
}
const fields = computed(() => {
  const ma = new Map<string, string>()
  const mb = new Map<string, string>()
  flatten(props.a.fields, '', ma)
  flatten(props.b.fields, '', mb)
  const keys = new Set([...ma.keys(), ...mb.keys()])
  const out: { name: string; a: string; b: string }[] = []
  for (const k of keys) if (ma.get(k) !== mb.get(k)) out.push({ name: k, a: ma.get(k) ?? '—', b: mb.get(k) ?? '—' })
  return out
})
</script>

<template>
  <div class="framecard">
    <div class="fh">
      <b>{{ t('wb.compareTitle') }}</b>
      <span class="tag" :class="diffCount ? 'warn' : 'ok'">{{ diffCount ? t('wb.diffBytes', { n: diffCount }) : t('wb.same') }}</span>
    </div>
    <div class="hexview" style="max-height: none">
      <div><span class="muted">#1 </span><template v-for="i in n" :key="'a' + i"><span :class="{ bad: A[i - 1] !== B[i - 1] }">{{ A[i - 1] || '··' }}</span>{{ ' ' }}</template></div>
      <div><span class="muted">#2 </span><template v-for="i in n" :key="'b' + i"><span :class="{ bad: A[i - 1] !== B[i - 1] }">{{ B[i - 1] || '··' }}</span>{{ ' ' }}</template></div>
    </div>
    <div class="probs" v-if="fields.length">
      <div v-for="(f, i) in fields" :key="i" class="note" style="color: var(--ink-2)">
        <b>{{ treeName(f.name) }}</b>：<span class="mono">{{ f.a }}</span> → <span class="mono" style="color: var(--err)">{{ f.b }}</span>
      </div>
    </div>
  </div>
</template>
