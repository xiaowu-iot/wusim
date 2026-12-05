// 和内核通信：令牌从地址栏 ?token= 拿到后存进 sessionStorage，再从地址栏去掉

const params = new URLSearchParams(location.search)
const fromUrl = params.get('token')
if (fromUrl) {
  sessionStorage.setItem('wusim-token', fromUrl)
}
if (params.get('shell')) {
  sessionStorage.setItem('wusim-shell', params.get('shell') as string)
}
if (fromUrl || params.get('shell')) {
  history.replaceState(null, '', location.pathname)
}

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
