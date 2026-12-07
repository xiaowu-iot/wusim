// 和内核通信：令牌从地址栏 ?token= 拿到后存进 sessionStorage，再从地址栏去掉

const params = new URLSearchParams(location.search)
const fromUrl = params.get('token')
if (fromUrl) {
  sessionStorage.setItem('wusim-token', fromUrl)
}
if (params.get('shell')) {
  sessionStorage.setItem('wusim-shell', params.get('shell') as string)
}
if (fromUrl || params.get('shell') || params.get('page')) {
  history.replaceState(null, '', location.pathname)
}

/** 地址栏 ?page=dev 直接打开某一页（文档截图、外部链接用） */
export const initialPage = params.get('page')
export const token = sessionStorage.getItem('wusim-token') || 'dev'
export const shell = sessionStorage.getItem('wusim-shell') || 'browser'

export class ApiError extends Error {
  constructor(
    public status: number,
    message: string
  ) {
    super(message)
  }
}

export async function api<T>(method: 'GET' | 'POST', path: string, body?: unknown): Promise<T> {
  const res = await fetch('/api' + path, {
    method,
    headers: { 'X-Wusim-Token': token, 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const data = await res.json().catch(() => ({}))
  if (!res.ok) {
    throw new ApiError(res.status, (data as { error?: string }).error || res.statusText)
  }
  return data as T
}

export type Push = { type: string; [k: string]: unknown }

/** WebSocket：断了自动重连 */
export function connectWs(onMessage: (m: Push) => void, onState: (open: boolean) => void): void {
  const url = (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws?token=' + encodeURIComponent(token)
  let retry = 500
  const open = () => {
    const ws = new WebSocket(url)
    ws.onopen = () => {
      retry = 500
      onState(true)
    }
    ws.onmessage = (e) => {
      try {
        onMessage(JSON.parse(e.data))
      } catch {
        // 忽略不是 JSON 的消息
      }
    }
    ws.onclose = () => {
      onState(false)
      setTimeout(open, retry)
      retry = Math.min(retry * 2, 5000)
    }
  }
  open()
}

// ---------------------------------------------------------------- 接口里的数据类型

export type Field = {
  name: string
  offset: number
  length: number
  hex: string
  value: string
  problem: string | null
  children: Field[]
}

export type Frame = {
  messageId: string
  messageName: string
  direction: string
  hex: string
  rawHex: string
  fields: Field[]
  problems: string[]
  notes: string[]
}

export type Device = {
  phone: string
  plate: string
  version: string
  host: string
  port: number
  reportInterval: number
  heartbeatInterval: number
  activeSafety: boolean
  video: boolean
  protocol: 'jt808' | 'gb32960' | 'gb28181'
  faults: string[]
  faultScale: number
  status: 'idle' | 'connecting' | 'registering' | 'authenticating' | 'online' | 'offline'
  detail: string | null
  since: number
  onlineSince: number
  up: number
  down: number
  lastMsgId: string | null
  lastMsgName: string | null
  lastAt: number
  gb?: GbSettings
}

/** 国标设备参数（protocol = gb28181 时有） */
export type GbSettings = {
  platformId: string
  domain: string
  password: string
  transport: 'UDP' | 'TCP'
  expires: number
  heartbeatTimeouts: number
  algorithm: 'auto' | 'MD5' | 'SHA-256'
  gbVersion: '2016' | '2022'
  versionHeader: string
  versionValue: string
  catalogPerPacket: number
  charset: 'GB2312' | 'UTF-8' | 'GB2312-UTF8'
  localIp: string
  videoFile: string
  positionByChannel: boolean
  channels: { id: string; name: string; ptzType: number; online: boolean }[]
  faults: string[]
}

export const GB_FAULTS = ['wrong-password', 'no-refresh', 'no-keepalive', 'catalog-drop', 'no-stream', 'stream-break', 'wrong-ssrc', 'reject-invite']

export function defaultGb(): GbSettings {
  return {
    platformId: '34020000002000000001', domain: '3402000000', password: '12345678', transport: 'UDP', expires: 3600,
    heartbeatTimeouts: 3, algorithm: 'auto', gbVersion: '2016', versionHeader: 'X-GB-Ver', versionValue: '3.0',
    catalogPerPacket: 1, charset: 'GB2312', localIp: '', videoFile: '', positionByChannel: false, channels: [], faults: []
  }
}

export type FleetStats = { total: number; online: number; upRate: number; downRate: number }

export type Connection = { name: string; host: string; port: number; reportInterval: number; heartbeatInterval: number }

export type LogEntry = {
  id: number
  time: number
  phone: string
  dir: 'up' | 'down'
  protocol?: string
  msgId: string
  name: string
  serial: number
  length: number
  state: 'ok' | 'checksum' | 'short'
  sum: Record<string, unknown>
}

export type Option = { value: string; i18n: string; name: string }
export type Bit = { bit: number; i18n: string; name: string; auto?: boolean; versions?: string[] }
export type Variant = { value: string; i18n: string; name: string; fields: FieldDef[] }
export type FieldDef = {
  key: string
  i18n: string
  name: string
  type: 'number' | 'decimal' | 'text' | 'hex' | 'time' | 'select' | 'bits' | 'list' | 'variants'
  def?: unknown
  min?: number
  max?: number
  scale?: number
  unit?: string
  len?: number
  lenByVersion?: Record<string, number>
  versions?: string[]
  help?: string
  helpI18n?: string
  options?: Option[]
  size?: number
  bits?: Bit[]
  item?: FieldDef[]
  variants?: Variant[]
  readonly?: boolean
}
export type MessageDef = {
  id: string
  i18n: string
  name: string
  group: string
  direction: string
  versions: string[]
  buildable: boolean
  fields?: FieldDef[]
}
export type Catalog = {
  protocol: string
  versions: string[]
  groups: { key: string; i18n: string; name: string }[]
  messages: MessageDef[]
}
export type Values = Record<string, unknown>
export type Parsed = {
  messageId: string
  realId: string
  head: { version: string; phone: string; serial: number }
  values: Values
  problem: string | null
}

export type Health = {
  version: string
  edition: string
  shell: string
  java: string
  os: string
  startupMs: number
  heapUsedMB: number
  heapMaxMB: number
  dataDir: string
}
export type Upd = { stage: string; component?: string; percent?: number; message?: string }

/** 字段取值方式：固定（不记）、变量（值写成 ${...}）、随机、自增 */
export type Mode = { mode: 'var' | 'random' | 'inc'; min?: number; max?: number; scale?: number; start?: number; step?: number }
export type Modes = Record<string, Mode>
export type Favorite = { id: string; name: string; msg: string; head: { version: string; phone?: string; follow?: boolean }; values: Values; modes: Modes }
export type Settings = { timeZone: string; logToDisk: boolean; logRetentionDays: number; autoCheckUpdate: boolean; ffmpegPath?: string }

export type Task = {
  id: string
  name: string
  favoriteId: string
  favoriteName: string | null
  msg: string | null
  phones: string[]
  intervalSec: number
  maxRuns: number
  running: boolean
  runs: number
  lastAt: number
  lastError: string | null
}
export type ReplyRow = {
  msgId: string
  name: string
  defaultBehavior: string
  behavior: string
  delayMs: number
  customId: string
  customBody: string
  hits: number
}
