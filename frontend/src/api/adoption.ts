import { createRequestKey, request } from './client'
import { post } from './access'

export interface Page<T> { items: T[]; total: number; page: number; pageSize: number }

export interface ApplicationView {
  id: string; animalId: string; applicantId: string; nickname: string; material: string
  state: string; decisionNote: string; conditionVersion: number; conditionText: string | null; conditionAcknowledged: boolean
  reservationId: string | null; reservationExpiresAt: string | null; handoverId: string | null
  version: number; createdAt: string; updatedAt: string
}

export interface HandoverView {
  id: string; applicationId: string; animalId: string; applicantId: string; nickname: string
  state: string; adopterConfirmed: boolean; staffConfirmed: boolean
  expiresAt: string | null; version: number; createdAt: string
}

export const applicationStateLabel = (value: string) => ({
  SUBMITTED: '待审核', UNDER_REVIEW: '审核中', RESERVED: '已预留', REJECTED: '已驳回',
  CANCELLED: '已撤回', TERMINATED: '已终止', COMPLETED: '已领养',
}[value] || value)

export const myApplications = (state = '', page = 1) =>
  request<Page<ApplicationView>>(`/adoptions/applications/mine?state=${encodeURIComponent(state)}&page=${page}`)

export const reviewQueue = (state = '', page = 1) =>
  request<Page<ApplicationView>>(`/adoptions/applications?state=${encodeURIComponent(state)}&page=${page}`)

export const handoverQueue = (page = 1) =>
  request<Page<HandoverView>>(`/adoptions/handovers?page=${page}`)

export function parseAnimalCode(value: string): string | null {
  const match = /^A?0*([1-9]\d*)$/i.exec(value.trim())
  if (!match || BigInt(match[1]) > 9223372036854775807n) return null
  return match[1]
}

export const submitApplication = (animalId: string, material: string) =>
  post<ApplicationView>('/adoptions/applications', { animalId, material, requestKey: createRequestKey() })

export const supplementApplication = (id: string, material: string, expectedVersion: number) =>
  request<ApplicationView>(`/adoptions/applications/${id}`, {
    method: 'PATCH', body: JSON.stringify({ material, expectedVersion, requestKey: createRequestKey() }),
  })

export const withdrawApplication = (id: string, expectedVersion: number) =>
  post<ApplicationView>(`/adoptions/applications/${id}/withdraw`, { expectedVersion, requestKey: createRequestKey() })

export const reviewApplication = (id: string, action: 'APPROVE' | 'REJECT' | 'NEED_INFO',
  note: string, conditionVersion: number, expectedVersion: number) =>
  post<ApplicationView>(`/adoptions/applications/${id}/review`, {
    action, note, conditionVersion, expectedVersion, requestKey: createRequestKey(),
  })

export const acknowledgeCondition = (id: string, conditionVersion: number) =>
  post<{ acknowledged: boolean }>(`/adoptions/applications/${id}/condition-ack`, {
    conditionVersion, requestKey: createRequestKey(),
  })

export const confirmHandover = (id: string, expectedVersion: number) =>
  post<HandoverView>(`/adoptions/handovers/${id}/confirm`, { expectedVersion, requestKey: createRequestKey() })
