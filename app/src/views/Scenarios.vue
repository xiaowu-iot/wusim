<script setup lang="ts">
// 场景：左边场景卡片（沿路行驶、主动安全、10 种故障场景），右边详情：哪些设备开着、套用到设备、节奏；下面是定时任务
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { api, type Favorite, type Task } from '../api'
import { fmtTime } from '../proto'
import { go, store, toast } from '../store'

const { t } = useI18n()
const FAULTS = ['backfill', 'overspeed', 'fatigue', 'emergency', 'auth-fail', 'invalid-fix', 'drift', 'bad-frame', 'clock-skew', 'offline']
const CARDS = ['drive', 'active-safety', ...FAULTS]
const ICONS: Record<string, string> = {
  drive: 'M4 18c3-8 6 2 9-6s5-4 7-6',
  'active-safety': 'M12 3l8 4v5c0 5-3.5 8-8 9-4.5-1-8-4-8-9V7z',
  backfill: 'M4 12h10M10 6l6 6-6 6 M20 5v14',
  overspeed: 'M12 14l4-6 M4 16a8 8 0 1 1 16 0',
  fatigue: 'M12 3a9 9 0 1 0 9 9 7 7 0 0 1-9-9z',
  emergency: 'M12 4l9 16H3z M12 10v4 M12 17v.5',
  'auth-fail': 'M6 11h12v9H6z M9 11V8a3 3 0 0 1 6 0v3',
  'invalid-fix': 'M12 21s-7-6-7-11a7 7 0 0 1 14 0c0 5-7 11-7 11z M9 8l6 6M15 8l-6 6',
  drift: 'M5 19l4-4 M15 9l4-4 M9 15c2-2 4-4 6-6',
  'bad-frame': 'M4 6h16v12H4z M8 10l8 4M16 10l-8 4',
  'clock-skew': 'M12 7v5l3 3 M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z',
  offline: 'M3 3l18 18 M8.5 16.5a5 5 0 0 1 7 0 M5 12.5a10 10 0 0 1 4-2.4 M12 20h.01'
}
const sel = ref('backfill')
const scope = ref<'selected' | 'current' | 'all'>(store.selected.length ? 'selected' : 'current')
const scale = ref(1)

const jt = computed(() => store.devices.filter((d) => d.protocol !== 'gb32960'))
const targets = computed(() =>
  scope.value === 'all' ? jt.value.map((d) => d.phone) : scope.value === 'selected' ? store.selected.filter((p) => store.byPhone[p]?.protocol !== 'gb32960') : store.current ? [store.current] : []
)
function using(id: string) {
  if (id === 'drive') return jt.value.length
  if (id === 'active-safety') return jt.value.filter((d) => d.activeSafety).length
  return jt.value.filter((d) => d.faults?.includes(id)).length
}
const holders = computed(() =>
  sel.value === 'drive' ? [] : jt.value.filter((d) => (sel.value === 'active-safety' ? d.activeSafety : d.faults?.includes(sel.value)))
)

async function apply(on: boolean) {
  if (!targets.value.length) {
    toast(t('sc.noTarget'))
    return
  }
  const body: Record<string, unknown> = { phones: targets.value, faultScale: scale.value }
  if (sel.value === 'active-safety') body.activeSafety = on
  else body[on ? 'add' : 'remove'] = [sel.value]
  try {
    const r = await api<{ changed: number; restarted: number }>('POST', '/devices/faults', body)
    toast(t(on ? 'sc.applied' : 'sc.removed', { n: r.changed }) + (r.restarted ? ' · ' + t('sc.restarted', { n: r.restarted }) : ''))
  } catch (e) {
    toast((e as Error).message)
  }
}

// ---------------------------------------------------------------- 定时任务
const tasks = ref<Task[]>([])
const favorites = ref<Favorite[]>([])
const editing = ref<Partial<Task> | null>(null)
const taskScope = ref<'keep' | 'selected' | 'current' | 'all'>('current')
const editError = ref('')

async function loadTasks() {
  tasks.value = await api<Task[]>('GET', '/tasks')
}
watch(
  () => store.taskPush,
  (x) => {
    const tk = x as Task | null
    if (!tk) return
    const i = tasks.value.findIndex((y) => y.id === tk.id)
    if (i >= 0) tasks.value[i] = tk
  }
)
async function openTask(tk?: Task) {
  favorites.value = await api<Favorite[]>('GET', '/favorites')
  editError.value = ''
  editing.value = tk ? { ...tk } : { name: '', favoriteId: favorites.value[0]?.id || '', intervalSec: 10, maxRuns: 0 }
  taskScope.value = tk ? 'keep' : store.selected.length ? 'selected' : 'current'
}
async function saveTask() {
  const e = editing.value!
  const phones =
    taskScope.value === 'keep'
      ? e.phones || []
      : taskScope.value === 'all'
      ? jt.value.map((d) => d.phone)
      : taskScope.value === 'selected'
        ? [...store.selected]
        : store.current
          ? [store.current]
          : []
  try {
    await api('POST', '/tasks/save', { ...e, phones })
    editing.value = null
    await loadTasks()
  } catch (err) {
    editError.value = (err as Error).message
  }
}
async function taskAct(tk: Task, act: 'start' | 'stop' | 'delete') {
  if (act === 'delete' && !confirm(t('sc.taskDelete', { name: tk.name }))) return
  try {
    await api('POST', '/tasks/' + act, { id: tk.id })
    await loadTasks()
  } catch (e) {
    toast((e as Error).message)
  }
}

onMounted(() => loadTasks().catch(() => {}))
</script>

<template>
  <div>
    <div class="scwrap">
      <div class="sclist">
        <div v-for="c in CARDS" :key="c" class="sccard" :class="{ on: sel === c }" @click="sel = c">
          <div class="ic"><svg viewBox="0 0 24 24"><path :d="ICONS[c]" /></svg></div>
          <div><b>{{ t('sc.f.' + c + '.name') }}</b><small>{{ t('sc.f.' + c + '.short') }}</small></div>
          <span class="tag" :class="using(c) ? 'ok' : ''">{{ using(c) }}</span>
        </div>
      </div>
      <div class="card">
        <div class="card-h">{{ t('sc.f.' + sel + '.name') }}</div>
        <div class="card-b">
          <p style="margin-top: 0; color: var(--ink-2)">{{ t('sc.f.' + sel + '.desc') }}</p>
          <template v-if="sel === 'drive'">
            <div class="notice info">{{ t('sc.driveNote') }}</div>
          </template>
          <template v-else>
            <div class="params">
              <div class="fitem">
                <label>{{ t('sc.scope') }}</label>
                <select class="in" v-model="scope">
                  <option value="selected">{{ t('sc.scopeSelected', { n: store.selected.length }) }}</option>
                  <option value="current">{{ t('sc.scopeCurrent', { p: store.current || '—' }) }}</option>
                  <option value="all">{{ t('sc.scopeAll', { n: jt.length }) }}</option>
                </select>
              </div>
              <div class="fitem" v-if="sel !== 'active-safety'">
                <label>{{ t('sc.pace') }}</label>
                <select class="in" v-model.number="scale">
                  <option :value="1">{{ t('sc.pace1') }}</option>
                  <option :value="0.1">{{ t('sc.pace10') }}</option>
                  <option :value="0.01">{{ t('sc.pace100') }}</option>
                </select>
              </div>
            </div>
            <div class="row" style="margin-top: 14px">
              <button class="btn primary" @click="apply(true)">{{ t('sc.apply', { n: targets.length }) }}</button>
              <button class="btn" @click="apply(false)">{{ t('sc.remove', { n: targets.length }) }}</button>
            </div>
            <div style="margin-top: 16px; font-weight: 600; font-size: 13px">{{ t('sc.holders', { n: holders.length }) }}</div>
            <div class="preview-list" v-if="holders.length">
              <span v-for="d in holders.slice(0, 40)" :key="d.phone" style="margin-right: 12px">{{ d.phone }}<span class="muted" v-if="d.faultScale !== 1"> ×{{ Math.round(1 / d.faultScale) }}</span></span>
              <span v-if="holders.length > 40">…</span>
            </div>
            <p class="muted" style="font-size: 12px">{{ t('sc.restartNote') }}</p>
          </template>
        </div>
      </div>
    </div>

    <div class="card" style="margin-top: 14px">
      <div class="card-h">
        {{ t('sc.tasks') }} <span class="sub">{{ t('sc.tasksSub') }}</span>
        <div class="r"><button class="btn primary sm" @click="openTask()">+ {{ t('sc.newTask') }}</button></div>
      </div>
      <table class="t" v-if="tasks.length">
        <thead>
          <tr>
            <th>{{ t('sc.taskName') }}</th><th>{{ t('sc.taskPacket') }}</th><th>{{ t('sc.taskDevices') }}</th><th>{{ t('sc.taskInterval') }}</th>
            <th>{{ t('sc.taskRuns') }}</th><th>{{ t('sc.taskLast') }}</th><th></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="tk in tasks" :key="tk.id">
            <td><span class="tag" :class="tk.running ? 'ok' : ''"><i></i>{{ tk.running ? t('sc.running') : t('sc.stopped') }}</span> <b>{{ tk.name }}</b></td>
            <td><span class="mono">{{ tk.msg }}</span> {{ tk.favoriteName || t('sc.favGone') }}</td>
            <td class="mono">{{ tk.phones.length === 1 ? tk.phones[0] : t('wb.toDevices', { n: tk.phones.length }) }}</td>
            <td class="mono">{{ tk.intervalSec }}s</td>
            <td class="mono">{{ tk.runs }}{{ tk.maxRuns ? ' / ' + tk.maxRuns : '' }}</td>
            <td>
              <span class="mono muted">{{ tk.lastAt ? fmtTime(tk.lastAt, false) : '—' }}</span>
              <span v-if="tk.lastError" class="err-text"> {{ tk.lastError }}</span>
            </td>
            <td class="row" style="justify-content: flex-end">
              <button class="btn sm" v-if="!tk.running" @click="taskAct(tk, 'start')">▶ {{ t('sc.start') }}</button>
              <button class="btn sm" v-else @click="taskAct(tk, 'stop')">■ {{ t('sc.stop') }}</button>
              <button class="btn sm" @click="openTask(tk)">{{ t('common.edit') }}</button>
              <button class="btn sm danger" @click="taskAct(tk, 'delete')">{{ t('common.delete') }}</button>
            </td>
          </tr>
        </tbody>
      </table>
      <div v-else class="empty">{{ t('sc.noTasks') }}</div>
    </div>

    <div class="mask on" v-if="editing" @click.self="editing = null">
      <div class="dialog">
        <div class="dh">{{ editing.id ? t('common.edit') : t('sc.newTask') }}<button @click="editing = null">×</button></div>
        <div class="db">
          <div v-if="!favorites.length" class="notice">
            {{ t('sc.needFavorite') }} <a href="#" @click.prevent="editing = null; go('wb')">{{ t('nav.wb') }}</a>
          </div>
          <div class="fgrid">
            <div class="fitem wide"><label>{{ t('sc.taskName') }}</label><input class="in" v-model="editing.name" /></div>
            <div class="fitem wide">
              <label>{{ t('sc.taskPacket') }}</label>
              <select class="in" v-model="editing.favoriteId">
                <option v-for="f in favorites" :key="f.id" :value="f.id">{{ f.msg }} · {{ f.name }}</option>
              </select>
            </div>
            <div class="fitem wide">
              <label>{{ t('sc.taskDevices') }}</label>
              <select class="in" v-model="taskScope">
                <option v-if="editing.id" value="keep">{{ t('sc.scopeKeep', { n: editing.phones?.length || 0 }) }}</option>
                <option value="selected">{{ t('sc.scopeSelected', { n: store.selected.length }) }}</option>
                <option value="current">{{ t('sc.scopeCurrent', { p: store.current || '—' }) }}</option>
                <option value="all">{{ t('sc.scopeAll', { n: jt.length }) }}</option>
              </select>
            </div>
            <div class="fitem"><label>{{ t('sc.taskInterval') }}（s）</label><input class="in mono" type="number" min="1" v-model.number="editing.intervalSec" /></div>
            <div class="fitem"><label>{{ t('sc.taskMax') }}</label><input class="in mono" type="number" min="0" v-model.number="editing.maxRuns" /></div>
          </div>
          <div v-if="editError" class="notice err">{{ editError }}</div>
        </div>
        <div class="df">
          <button class="btn" @click="editing = null">{{ t('common.cancel') }}</button>
          <button class="btn primary" @click="saveTask">{{ t('common.ok') }}</button>
        </div>
      </div>
    </div>
  </div>
</template>
