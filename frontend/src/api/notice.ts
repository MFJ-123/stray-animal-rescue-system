import { createRequestKey, request } from './client'
import { post } from './access'

/** C7 消息、举报与统计（SAR-SYS-0036～0038）。 */
export interface Notice { id: string; eventKey: string; summary: string; read: boolean; createdAt: string }
export interface Inbox { items: Notice[]; total: number; unreadCount: number; page: number; pageSize: number }
export interface Report { id: string; reporterId: string; objectType: string; objectId: string; kind: string; detail: string; handlerId: string | null; resolution: string; reason: string; state: string; version: number; createdAt: string; resolvedAt: string | null }
export interface Row { dimension: string; key: string; value: number }
export interface Summary { from: string; to: string; dimension: string; region: string; rows: Row[]; generatedAt: string }

export const reportState = (v: string) => ({ PENDING: '待处置', RESOLVED: '已处置' }[v] || v)
export const resolutionLabel = (v: string) => ({ '': '未处置', KEEP: '保留公开', HIDE: '隐藏公开' }[v] || v)

export const loadInbox = async (read: string, page: number) => {
  const params = new URLSearchParams({ page: String(page), pageSize: '20' })
  if (read) params.set('read', read)
  return (await request<Inbox>(`/messages?${params}`)).data
}
export const markRead = async (id: string) => { await post(`/messages/${id}/read`, {}) }
export const markAllRead = async () => (await post<{ marked: number }>('/messages/read-all', {})).data
export const submitReport = async (objectType: string, objectId: number, kind: string, detail: string) =>
  (await post<Report>('/reports', { objectType, objectId, kind, detail, requestKey: createRequestKey() })).data
export const loadReports = async (state: string, page: number) => {
  const params = new URLSearchParams({ page: String(page), pageSize: '20' })
  if (state) params.set('state', state)
  return (await request<{ items: Report[]; total: number; page: number; pageSize: number }>(`/reports?${params}`)).data
}
export const resolveReport = async (id: string, decision: 'KEEP' | 'HIDE', reason: string, version: number) =>
  (await post<Report>(`/reports/${id}/resolve`, { decision, reason, expectedVersion: version, requestKey: createRequestKey() })).data
export const loadSummary = async (from: string, to: string, dimension: string) => {
  const params = new URLSearchParams({ dimension })
  if (from) params.set('from', from)
  if (to) params.set('to', to)
  return (await request<Summary>(`/reports/summary?${params}`)).data
}
export const exportUrl = (from: string, to: string, dimension: string) => {
  const params = new URLSearchParams({ dimension })
  if (from) params.set('from', from)
  if (to) params.set('to', to)
  return `/api/v1/reports/export?${params}`
}
