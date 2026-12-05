<script setup lang="ts">
export type Field = {
  name: string
  offset: number
  length: number
  hex: string
  value: string
  problem: string | null
  children: Field[]
}

defineProps<{ fields: Field[]; depth?: number }>()
</script>

<template>
  <div class="ftree">
    <template v-for="(f, i) in fields" :key="i">
      <div class="frow" :class="{ prob: f.problem }" :style="{ paddingLeft: 8 + (depth || 0) * 16 + 'px' }">
        <span class="off mono">{{ f.offset >= 0 ? f.offset : '' }}</span>
        <span class="nm">{{ f.name }}</span>
        <span class="vl mono" :title="f.problem || f.value">{{ f.problem || f.value }}</span>
      </div>
      <FieldTree v-if="f.children && f.children.length" :fields="f.children" :depth="(depth || 0) + 1" />
    </template>
  </div>
</template>
