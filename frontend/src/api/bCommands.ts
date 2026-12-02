import { errorText } from './access'
import { ApiError, createRequestKey, request, type ApiEnvelope } from './client'
import { versionedCommand } from './commands'

export interface Command<T> {
  submit(): Promise<ApiEnvelope<T>>
  readonly draft?: Readonly<Record<string, unknown>>
}

export function objectId(value: string) {
  const id = value.trim()
  if (!/^[1-9][0-9]{0,18}$/.test(id) || (id.length === 19 && id > '9223372036854775807')) {
    throw new Error('编号须为有效的正整数')
  }
  return id
}

export function idList(value: string) {
  return [...new Set(value.split(/[\s,，]+/u).filter(Boolean).map(objectId))]
}

export function routeId(value: unknown) {
  if (typeof value !== 'string') return ''
  try { return objectId(value) } catch { return '' }
}

export function requestPath(path: string, filter: object) {
  const params = new URLSearchParams()
  for (const [name, value] of Object.entries(filter)) {
    if (value !== undefined && value !== null && value !== '') params.set(name, String(value))
  }
  const query = params.toString()
  return query ? path + '?' + query : path
}

export function write<T>(path: string, payload?: object, method: 'POST' | 'DELETE' = 'POST'): Command<T> {
  const body = payload === undefined ? undefined : JSON.stringify(payload)
  const draft: Record<string, unknown> | undefined = body ? JSON.parse(body) : undefined
  if (draft) {
    delete draft.requestKey
    delete draft.expectedVersion
  }
  return { draft, submit: () => request<T>(path, { method, body }) }
}

export function keyed<T>(path: string, payload: object = {}): Command<T> {
  return write<T>(path, { ...payload, requestKey: createRequestKey() })
}

export function versioned<T>(path: string, expectedVersion: number, payload: object = {}): Command<T> {
  return write<T>(path, { ...payload, expectedVersion })
}

export function keyedVersion<T>(path: string, expectedVersion: number, payload: Record<string, unknown> = {}): Command<T> {
  const command = versionedCommand<T>(path, payload, expectedVersion)
  return { draft: JSON.parse(JSON.stringify(payload)), submit: command.submit }
}

export function canRetry(error: unknown) {
  return error instanceof ApiError && (error.status === 503 || error.status === 0)
}

export function mutationError(error: unknown, label: (state: string) => string) {
  if (!(error instanceof ApiError)) return error instanceof Error ? error.message : '操作失败，请稍后重试'
  if (error.status !== 409) return errorText(error)
  const data = typeof error.data === 'object' && error.data !== null ? error.data as Record<string, unknown> : {}
  const parts = [error.message]
  if (typeof data.currentState === 'string') parts.push('当前状态 ' + label(data.currentState))
  if (typeof data.currentVersion === 'number') parts.push('当前版本 ' + data.currentVersion)
  if (Array.isArray(data.blockedTaskIds) && data.blockedTaskIds.every(id => typeof id === 'string')) {
    parts.push('未结任务 #' + data.blockedTaskIds.join('、#'))
  }
  return parts.join('。') + '。'
}
