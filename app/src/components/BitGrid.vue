<script setup lang="ts">
// 位开关网格：每格一位，悬停看名字；auto 的位（南纬、西经）由别的字段决定，不能点；不属于当前版本的位显示成灰色
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { Bit } from '../api'
import { pt } from '../proto'

const props = defineProps<{ modelValue: number; bits: Bit[]; size: number; version: string; alarm?: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [v: number] }>()
const { t } = useI18n()

const value = computed(() => Number(props.modelValue) || 0)
const isOn = (b: number) => Math.floor(value.value / 2 ** b) % 2 === 1
const applies = (b: Bit) => !b.versions || b.versions.includes(props.version)

function toggle(b: Bit) {
  if (b.auto) return
  const v = value.value
  emit('update:modelValue', isOn(b.bit) ? v - 2 ** b.bit : v + 2 ** b.bit)
}
const hex = computed(() => '0x' + value.value.toString(16).toUpperCase().padStart(props.size / 4, '0'))
const names = computed(() =>
  props.bits
    .filter((b) => isOn(b.bit))
    .map((b) => pt(b.i18n, b.name))
    .join('、')
)
</script>

<template>
  <div>
    <div class="bits">
      <div
        v-for="b in bits"
        :key="b.bit"
        class="bit"
        :class="{ on: isOn(b.bit), alarm, auto: b.auto, na: !applies(b) }"
        :title="pt(b.i18n, b.name) + (b.auto ? ' · ' + t('form.autoBit') : '') + (!applies(b) ? ' · ' + t('form.notInVersion') : '')"
        @click="toggle(b)"
      >
        <b>{{ b.bit }}</b><span>{{ applies(b) ? pt(b.i18n, b.name) : t('form.reserved') }}</span>
      </div>
    </div>
    <div class="bitsum">
      {{ t('form.hex') }} <code>{{ hex }}</code> · {{ t('form.setBits') }}: {{ names || '—' }}
    </div>
  </div>
</template>
