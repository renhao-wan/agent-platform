import router from '../router'
import { auth, clearAuth } from '../stores/auth'

/**
 * 统一请求封装：自动带 Bearer JWT，401 清登录态回登录页，403/业务 code 非 0 抛 Error。
 * 管理端返回 {"code":0,"message":"ok","data":...}，这里统一解包 data；
 * /api/v1/* 直接返回对象/数组，原样返回。
 */
export async function request(path, options = {}) {
  const { method = 'GET', body, headers = {}, signal } = options
  const finalHeaders = { ...headers }
  const init = { method, headers: finalHeaders, signal }
  if (auth.token) {
    finalHeaders.Authorization = `Bearer ${auth.token}`
  }
  if (body !== undefined && body !== null) {
    if (typeof body === 'string') {
      if (!finalHeaders['Content-Type']) finalHeaders['Content-Type'] = 'text/plain'
      init.body = body
    } else {
      finalHeaders['Content-Type'] = 'application/json'
      init.body = JSON.stringify(body)
    }
  }

  const resp = await fetch(path, init)
  if (resp.status === 401) {
    clearAuth()
    if (router.currentRoute.value.path !== '/login') {
      router.replace({ path: '/login', query: { redirect: router.currentRoute.value.fullPath } })
    }
    throw new Error('登录已过期，请重新登录')
  }

  const contentType = resp.headers.get('content-type') || ''
  let payload = null
  if (resp.status !== 204) {
    if (contentType.includes('application/json')) {
      payload = await resp.json().catch(() => null)
    } else {
      payload = await resp.text().catch(() => '')
    }
  }

  if (!resp.ok) {
    const message = (payload && payload.message) || `请求失败（HTTP ${resp.status}）`
    const error = new Error(message)
    error.status = resp.status
    error.payload = payload
    throw error
  }
  if (payload && typeof payload === 'object' && 'code' in payload && 'message' in payload) {
    if (payload.code !== 0) {
      throw new Error(payload.message || '请求失败')
    }
    return payload.data
  }
  return payload
}

export function formatWhen(iso) {
  if (!iso) return '—'
  const s = String(iso)
  // 后端返回 LocalDateTime（无时区，容器 TZ=Asia/Shanghai）；带 Z/偏移量时按时间点解析，否则按本地时间
  const d = /([zZ]|[+-]\d{2}:?\d{2})$/.test(s) ? new Date(s) : new Date(s.replace(' ', 'T'))
  if (Number.isNaN(d.getTime())) return s.replace('T', ' ').slice(0, 16)
  const p = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}
