<script setup lang="ts">
import type { Field } from '../api'
import { treeName, treeValue } from '../proto'

defineProps<{
  fields: Field[]
  depth?: number
  colors?: Map<Field, number>
  hl?: { offset: number; length: number } | null
}>()
const emit = defineEmits<{ hover: [f: Field | null] }>()
</script>

<template>
  <div :class="{ ftree: !depth }">
    <template v-for="(f, i) in fields" :key="i">
      <div
        class="frow"
        :class="{ prob: f.problem, on: hl && hl.offset === f.offset && hl.length === f.length }"
        :style="{ paddingLeft: 8 + (depth || 0) * 14 + 'px' }"
        @mouseenter="emit('hover', f)"
        @mouseleave="emit('hover', null)"
      >
        <i :class="colors && colors.has(f) ? 'd' + colors.get(f) : ''"></i>
        <span class="off">{{ f.length > 0 ? f.offset + (f.length > 1 ? '–' + (f.offset + f.length - 1) : '') : '' }}</span>
        <span class="nm" :title="f.name">{{ treeName(f.name) }}</span>
        <span class="vl" :title="f.problem || f.value">{{ f.problem || treeValue(f.value) }}</span>
      </div>
      <FieldTree
        v-if="f.children && f.children.length"
        :fields="f.children"
        :depth="(depth || 0) + 1"
        :colors="colors"
        :hl="hl"
        @hover="(x) => emit('hover', x)"
      />
    </template>
  </div>
</template>
