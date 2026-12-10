export type Role = 'CUSTOMER' | 'CLAIMS_OFFICER' | 'FRAUD_ANALYST' | 'ADMIN'
export type Session = { accessToken: string; role: Role; name: string; id: string }
let session: Session | null = null
let refreshing: Promise<Session | null> | null = null
export function setSession(value: Session | null) { session = value }
const base = '/api/v1'

async function send(path: string, init: RequestInit = {}) {
  const headers = new Headers(init.headers)
  if (init.body && !(init.body instanceof FormData)) headers.set('Content-Type', 'application/json')
  if (path.startsWith('/auth/') && init.method === 'POST') {
    const csrf = await fetch(base + '/auth/csrf').then(response => response.json())
    headers.set('X-XSRF-TOKEN', csrf.token)
  }
  if (session && !path.startsWith('/auth/refresh')) headers.set('Authorization', 'Bearer ' + session.accessToken)
  return fetch(base + path, { ...init, headers, credentials: 'same-origin' })
}

export function refresh() {
  refreshing ??= send('/auth/refresh', { method: 'POST' })
    .then(async response => response.ok ? await response.json() as Session : null)
    .then(value => (setSession(value), value))
    .catch(() => null)
    .finally(() => { refreshing = null })
  return refreshing
}

export async function request(path: string, init: RequestInit = {}) {
  let response = await send(path, init)
  if (response.status === 401 && !path.startsWith('/auth/login') && session && await refresh()) response = await send(path, init)
  if (!response.ok) {
    const body = await response.json().catch(() => ({}))
    throw new Error(body.detail || body.message || (response.status === 401 ? 'Your session expired. Sign in again.' : 'Request failed (' + response.status + ')'))
  }
  return response
}
export async function api<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await request(path, init)
  const body = await response.text()
  return (body ? JSON.parse(body) : undefined) as T
}
export function write<T = void>(path: string, value?: unknown, method = 'POST') {
  return api<T>(path,{method,body:value instanceof FormData ? value : JSON.stringify(value)})
}
export async function download(path: string, name: string) {
  const result = await request(path)
  const url = URL.createObjectURL(await result.blob())
  const anchor = Object.assign(document.createElement('a'), { href: url, download: name })
  anchor.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
