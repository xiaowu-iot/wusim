// 全局状态：设备、当前设备、收发日志、统计。WebSocket 推送都在这里合并
import { reactive } from 'vue'
import { api, connectWs, initialPage, type Device, type FleetStats, type LogEntry, type Connection, type Push } from './api'

const MAX_LOGS = 5000

export const store = reactive({
  page: initialPage || (localStorage.getItem('wusim-page') as string) || 'wb',
  devices: [] as Device[],
  byPhone: {} as Record<string, Device>,
  connection: null as Connection | null,
  stats: { total: 0, online: 0, upRate: 0, downRate: 0 } as FleetStats,
  current: localStorage.getItem('wusim-current') || '',
  /** 设备页勾选的 */
  selected: [] as string[],
  logs: [] as LogEntry[],
  logsPaused: false,
  logsSkipped: 0,
  wsOpen: false,
  heap: '',
  version: '',
  toast: '',
  /** 日志页「在工作台打开」交给工作台的报文 */
  openInWorkbench: '' as string,
  /** 定时任务的运行状态推送，场景页订阅 */
  taskPush: null as unknown
})

let toastTimer = 0
export function toast(msg: string): void {
  store.toast = msg
  clearTimeout(toastTimer)
  toastTimer = window.setTimeout(() => (store.toast = ''), 2600)
}

export function go(page: string): void {
  store.page = page
  localStorage.setItem('wusim-page', page)
}

export function setCurrent(phone: string): void {
  store.current = phone
  localStorage.setItem('wusim-current', phone)
}

function upsert(list: Device[]): void {
  for (const d of list) {
    const old = store.byPhone[d.phone]
    if (old) {
      Object.assign(old, d)
    } else {
      store.devices.push(d)
      store.byPhone[d.phone] = store.devices[store.devices.length - 1]
    }
  }
}

export async function loadDevices(): Promise<void> {
  const r = await api<{ connection: Connection; devices: Device[]; stats: FleetStats }>('GET', '/devices')
  store.devices = r.devices
  store.byPhone = {}
  for (const d of store.devices) store.byPhone[d.phone] = d
  store.connection = r.connection
  store.stats = r.stats
  if (!store.byPhone[store.current] && store.devices.length) setCurrent(store.devices[0].phone)
}

export async function loadLogs(): Promise<void> {
  const r = await api<{ items: LogEntry[] }>('GET', '/logs?limit=' + MAX_LOGS)
  store.logs = r.items
}

function onPush(m: Push): void {
  switch (m.type) {
    case 'stats':
      store.heap = `${m.heapUsedMB} / ${m.heapMaxMB} MB`
      break
    case 'devices':
      upsert(m.items as Device[])
      store.stats = m.stats as FleetStats
      if (!store.current && store.devices.length) setCurrent(store.devices[0].phone)
      break
    case 'task':
      store.taskPush = m.task
      break
    case 'devicesRemoved': {
      const gone = new Set(m.phones as string[])
      store.devices = store.devices.filter((d) => !gone.has(d.phone))
      for (const p of gone) delete store.byPhone[p]
      store.selected = store.selected.filter((p) => !gone.has(p))
      if (gone.has(store.current)) setCurrent(store.devices[0]?.phone || '')
      break
    }
    case 'logs': {
      if (store.logsPaused) {
        store.logsSkipped += (m.items as LogEntry[]).length
        break
      }
      const items = m.items as LogEntry[]
      store.logs.push(...items)
      if (store.logs.length > MAX_LOGS) store.logs.splice(0, store.logs.length - MAX_LOGS)
      break
    }
  }
}

let wsStarted = false
export function startPush(onUpdate: (m: Push) => void): void {
  if (wsStarted) return
  wsStarted = true
  connectWs(
    (m) => {
      onPush(m)
      onUpdate(m)
    },
    (open) => {
      store.wsOpen = open
      // 重连后补一次全量，断开期间漏掉的状态变化不要紧
      if (open) loadDevices().catch(() => {})
    }
  )
}
