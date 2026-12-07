<script setup lang="ts">
// 按表单描述画表单（递归：列表、附加信息里每一项又是一组字段）。值直接改在 model 对象上。
// 标量字段右上角可切换取值方式：固定 / 变量 / 随机 / 自增，记在 modes[字段路径] 里
import { useI18n } from 'vue-i18n'
import type { FieldDef, Modes, Values } from '../api'
import { pt } from '../proto'
import BitGrid from './BitGrid.vue'

const props = defineProps<{ fields: FieldDef[]; model: Values; version: string; modes?: Modes; path?: string }>()
const { t } = useI18n()

const VARS = ['phone', 'plate', 'authCode', 'imei', 'terminalId', 'lat', 'lng', 'speed', 'direction', 'mileage', 'now', 'seq']
const visible = (f: FieldDef) => !f.versions || f.versions.includes(props.version)
const wide = (f: FieldDef) => ['bits', 'list', 'variants'].includes(f.type) || (f.type === 'hex' && !f.len)
const p = (k: string) => (props.path ? props.path + '.' : '') + k
const numeric = (f: FieldDef) => f.type === 'number' || f.type === 'decimal'
const modal = (f: FieldDef) => !!props.modes && ['number', 'decimal', 'text', 'hex', 'time'].includes(f.type)

function modeOf(f: FieldDef): string {
  const m = props.modes?.[p(f.key)]
  if (m) return m.mode
  const v = props.model[f.key]
  return typeof v === 'string' && /^\$\{\w+}$/.test(v) ? 'var' : 'fixed'
}
function cycle(f: FieldDef) {
  const order = numeric(f) ? ['fixed', 'var', 'random', 'inc'] : ['fixed', 'var']
  const next = order[(order.indexOf(modeOf(f)) + 1) % order.length]
  const key = p(f.key)
  const modes = props.modes!
  delete modes[key]
  if (next === 'fixed') props.model[f.key] = clone(f.def)
  if (next === 'var') props.model[f.key] = '${' + (f.key === 'time' ? 'now' : VARS.includes(f.key) ? f.key : 'phone') + '}'
  if (next === 'random') {
    props.model[f.key] = clone(f.def)
    modes[key] = { mode: 'random', min: f.min ?? 0, max: f.max ?? 100, scale: f.scale || 0 }
  }
  if (next === 'inc') {
    props.model[f.key] = clone(f.def)
    modes[key] = { mode: 'inc', start: Number(f.def) || 0, step: 1 }
  }
}

function defaults(fields: FieldDef[]): Values {
  const v: Values = {}
  for (const f of fields) v[f.key] = clone(f.def)
  return v
}
function clone<T>(x: T): T {
  return x === undefined ? x : JSON.parse(JSON.stringify(x))
}
function listOf(key: string): Values[] {
  if (!Array.isArray(props.model[key])) props.model[key] = []
  return props.model[key] as Values[]
}
function addItem(f: FieldDef) {
  listOf(f.key).push(defaults(f.item || []))
}
function addVariant(f: FieldDef) {
  const list = listOf(f.key)
  const used = new Set(list.map((x) => x.id))
  const v = (f.variants || []).find((x) => !used.has(x.value) || x.value === 'raw') || f.variants![0]
  list.push({ id: v.value, ...defaults(v.fields) })
}
function removeAt(f: FieldDef, i: number) {
  listOf(f.key).splice(i, 1)
  // 删掉这一项及后面各项的取值方式，避免路径错位
  if (props.modes) for (const k of Object.keys(props.modes)) if (k.startsWith(p(f.key) + '.')) delete props.modes[k]
}
function changeVariant(f: FieldDef, item: Values, id: string) {
  const v = (f.variants || []).find((x) => x.value === id)
  if (!v) return
  for (const k of Object.keys(item)) delete item[k]
  Object.assign(item, { id, ...defaults(v.fields) })
}
function variantOf(f: FieldDef, item: Values) {
  return (f.variants || []).find((x) => x.value === item.id)
}
function lenHint(f: FieldDef): string {
  const n = f.lenByVersion?.[props.version] ?? f.len
  if (n == null) return ''
  return f.type === 'text' ? t('form.lenText', { n }) : t('form.lenBytes', { n })
}
function step(f: FieldDef): string {
  return f.type === 'decimal' ? String(1 / 10 ** (f.scale || 0)) : '1'
}
function varOf(f: FieldDef): string {
  const m = String(props.model[f.key] || '').match(/^\$\{(\w+)}$/)
  return m ? m[1] : 'phone'
}
</script>

<template>
  <div class="fgrid">
    <template v-for="f in fields" :key="f.key">
      <div v-if="visible(f)" class="fitem" :class="{ wide: wide(f) }">
        <label>
          {{ pt(f.i18n, f.name) }}
          <span v-if="f.unit" class="hint">{{ f.unit }}</span>
          <span v-if="lenHint(f)" class="hint">{{ lenHint(f) }}</span>
          <span v-if="f.versions" class="hint">{{ f.versions.join('/') }}</span>
          <span v-if="modal(f)" class="mode" :class="{ var: modeOf(f) !== 'fixed' }" :title="t('form.modeTip')" @click="cycle(f)">{{ t('form.mode.' + modeOf(f)) }}</span>
        </label>

        <select v-if="modal(f) && modeOf(f) === 'var'" class="in mono" :value="varOf(f)" @change="model[f.key] = '${' + ($event.target as HTMLSelectElement).value + '}'">
          <option v-for="x in VARS" :key="x" :value="x">${{ '{' + x + '}' }} · {{ t('form.vars.' + x) }}</option>
        </select>
        <div v-else-if="modal(f) && modeOf(f) === 'random'" class="row">
          <input class="in mono" type="number" :step="step(f)" v-model.number="modes![p(f.key)].min" :title="t('form.min')" />
          <span class="muted">~</span>
          <input class="in mono" type="number" :step="step(f)" v-model.number="modes![p(f.key)].max" :title="t('form.max')" />
        </div>
        <div v-else-if="modal(f) && modeOf(f) === 'inc'" class="row">
          <input class="in mono" type="number" :step="step(f)" v-model.number="modes![p(f.key)].start" :title="t('form.start')" />
          <span class="muted">+</span>
          <input class="in mono" type="number" :step="step(f)" v-model.number="modes![p(f.key)].step" :title="t('form.step')" style="width: 80px" />
        </div>

        <input v-else-if="numeric(f)" class="in mono" type="number" :min="f.min" :max="f.max" :step="step(f)" v-model.number="model[f.key]" />
        <input v-else-if="f.type === 'text'" class="in" v-model="model[f.key]" />
        <input v-else-if="f.type === 'hex'" class="in mono" v-model="model[f.key]" :placeholder="t('form.hexPlaceholder')" />
        <input v-else-if="f.type === 'time'" class="in mono" v-model="model[f.key]" :placeholder="t('form.timeNow')" />
        <select v-else-if="f.type === 'select'" class="in" v-model="model[f.key]">
          <option v-for="o in f.options" :key="o.value" :value="o.value">{{ o.value }} · {{ pt(o.i18n, o.name) }}</option>
        </select>
        <BitGrid
          v-else-if="f.type === 'bits'"
          :model-value="Number(model[f.key]) || 0"
          @update:model-value="(v) => (model[f.key] = v)"
          :bits="f.bits || []"
          :size="f.size || 32"
          :version="version"
          :alarm="f.key === 'alarm'"
        />

        <div v-else-if="f.type === 'list'" class="listbox">
          <div v-for="(item, i) in listOf(f.key)" :key="i" class="listitem">
            <div class="lh">
              #{{ i + 1 }}
              <button class="x" :title="t('form.remove')" @click="removeAt(f, i)">×</button>
            </div>
            <FieldForm :fields="f.item || []" :model="item" :version="version" :modes="modes" :path="p(f.key) + '.' + i" />
          </div>
          <button class="addrow" @click="addItem(f)">+ {{ t('form.addItem') }}</button>
        </div>

        <div v-else-if="f.type === 'variants'" class="listbox">
          <div v-for="(item, i) in listOf(f.key)" :key="i" class="vrow">
            <select class="in" :value="item.id" @change="changeVariant(f, item, ($event.target as HTMLSelectElement).value)">
              <option v-for="v in f.variants" :key="v.value" :value="v.value">{{ v.value === 'raw' ? '' : v.value + ' ' }}{{ pt(v.i18n, v.name) }}</option>
            </select>
            <div class="vfields">
              <FieldForm v-if="variantOf(f, item)" :fields="variantOf(f, item)!.fields" :model="item" :version="version" :modes="modes" :path="p(f.key) + '.' + i" />
            </div>
            <button class="x" :title="t('form.remove')" @click="removeAt(f, i)">×</button>
          </div>
          <button class="addrow" @click="addVariant(f)">+ {{ t('form.addExtra') }}</button>
        </div>

        <span v-if="f.help" class="help">{{ pt(f.helpI18n, f.help) }}</span>
      </div>
    </template>
  </div>
</template>
