import { createRequestKey, request } from './client'
import type { Page } from './access'

export interface AnimalType { id: string; code: string; name: string }
export interface AnimalSummary {
  id: string; code: string; name: string; typeName: string; sex: string; ageEstimate: string
  state: string; keeperName?: string | null; deathConfirmed?: boolean; version?: number; updatedAt?: string
  publicTraits?: string; termsVersion?: number; publicPhotoIds?: string[]
}
export interface AnimalDetail extends AnimalSummary {
  typeId: string; typeCode: string; keeperId: string; keeperName: string; birthDate: string; traits: string
  source: string; deathPending: boolean; deathConfirmed: boolean; version: number; createdAt: string; updatedAt: string
  archivedAt: string; archiveReason: string; termsVersion: number; terms: string; publicTraits: string
  careNotes: string; publicPhotoIds: string[]; publishedAt: string; photoIds: string[]
}
export interface CareLogItem {
  id: string; animalId: string; authorId: string; authorName: string; date: string; kind: string
  detail: string; source: string; replacesId: string | null; createdAt: string; attachmentIds: string[]
}
export interface TransferItem {
  id: string; animalId: string; fromId: string; fromName: string; toId: string; toName: string
  state: string; fromAt: string | null; toAt: string | null; reason: string | null; version: number
  createdAt: string; overdue: boolean
}
export interface DeathReportItem {
  id: string; animalId: string; reporterId: string; reporterName: string; occurredAt: string
  fact: string; conclusion: string; basis: string; reviewerId: string | null; reviewerName: string | null
  reviewedAt: string | null
}
export interface Blocker { type: string; objectId: string; description: string }
export interface UploadedAttachment { id: string; mediaType: string; sizeBytes: number; createdAt: string }

export const animalStateLabel = (value: string) => ({
  CARE: '照护中', AVAILABLE: '待领养', RESERVED: '已预留', ADOPTED: '已领养', PAUSED: '已暂停', ARCHIVED: '已归档',
}[value] || value)
export const sexLabel = (value: string) => ({ MALE: '公', FEMALE: '母', UNKNOWN: '未知' }[value] || value)
export const conclusionLabel = (value: string) => ({ PENDING: '待核实', CONFIRMED: '死亡成立', REJECTED: '不成立' }[value] || value)
export const transferStateLabel = (value: string) => ({ PENDING: '待双方确认', CONFIRMED: '已生效', CANCELLED: '已取消' }[value] || value)
export const careKindLabel = (value: string) => ({ CARE: '照护观察', VISIT: '就诊摘要' }[value] || value)
export const photoUrl = (id: string) => `/api/v1/attachments/${id}`
export const publicPhotoUrl = (id: string) => `/api/v1/public/attachments/${id}`

const query = (params: Record<string, string | number | boolean | undefined>) => {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) if (value !== undefined && value !== '') search.set(key, String(value))
  const text = search.toString()
  return text ? `?${text}` : ''
}

export interface KeeperOption { id: string; nickname: string; volunteer: boolean }
export const keeperLabel = (keeper: KeeperOption) => keeper.nickname + (keeper.volunteer ? '（志愿者）' : '（救助管理员）')
export const listEligibleKeepers = () => request<KeeperOption[]>('/animals/eligible-keepers', { cache: 'no-store' })
export const animalTypes = () => request<AnimalType[]>('/animals/types')
export const listAnimals = (params: { state?: string; typeId?: string; keyword?: string; includeArchived?: boolean; page?: number; pageSize?: number }) =>
  request<Page<AnimalSummary>>(`/animals${query(params)}`)
export const getAnimal = (id: string) => request<AnimalDetail>(`/animals/${id}`)
export const listCareLogs = (id: string) => request<CareLogItem[]>(`/animals/${id}/care-logs`)
export const myPendingTransfers = () => request<TransferItem[]>('/care-transfers/mine')
export const listTransfers = (id: string) => request<TransferItem[]>(`/animals/${id}/transfers`)
export const listDeathReports = (id: string) => request<DeathReportItem[]>(`/animals/${id}/death-reports`)
export const listBlockers = (id: string) => request<{ blockers: Blocker[] }>(`/animals/${id}/blockers`)
export const listPhotos = (id: string) => request<{ id: string }[]>(`/animals/${id}/photos`)
export const listPublicAnimals = (params: { typeId?: string; keyword?: string; region?: string; sort?: string; page?: number; pageSize?: number }) =>
  request<Page<AnimalSummary>>(`/public/animals${query(params)}`)
export const getPublicAnimal = (id: string) => request<AnimalDetail>(`/public/animals/${id}`)

export async function uploadPhoto(file: File): Promise<UploadedAttachment> {
  const form = new FormData()
  form.append('file', file)
  return (await request<UploadedAttachment>('/attachments', { method: 'POST', body: form })).data
}

export const newRequestKey = () => createRequestKey()

export const createAnimal = (input: Record<string, unknown>, requestKey: string) =>
  request<{ animalId: string; code: string; state: string; version: number; taskId?: string }>('/animals', {
    method: 'POST', body: JSON.stringify({ ...input, requestKey }),
  })

export const addAnimalPhotos = (id: string, attachmentIds: string[], requestKey: string) =>
  request<{ photos: { id: string }[] }>(`/animals/${id}/photos`, {
    method: 'POST', body: JSON.stringify({ attachmentIds, requestKey }),
  })

export const addCareLog = (id: string, input: Record<string, unknown>, requestKey: string) =>
  request<{ logId: string; createdAt: string }>(`/animals/${id}/care-logs`, {
    method: 'POST', body: JSON.stringify({ ...input, requestKey }),
  })

export const createTransfer = (input: Record<string, unknown>, requestKey: string) =>
  request<{ transferId: string; state: string; version: number }>('/care-transfers', {
    method: 'POST', body: JSON.stringify({ ...input, requestKey }),
  })

export const confirmTransfer = (id: string, expectedVersion: number, requestKey: string) =>
  request<{ transferId: string; state: string; version: number; keeperId: string; blocker: string | null }>(
    `/care-transfers/${id}/confirm`, { method: 'POST', body: JSON.stringify({ expectedVersion, requestKey }) })

export const cancelTransfer = (id: string, reason: string, expectedVersion: number, requestKey: string) =>
  request<{ transferId: string; state: string; version: number; keeperId: string; blocker: string | null }>(
    `/care-transfers/${id}/cancel`, { method: 'POST', body: JSON.stringify({ reason, expectedVersion, requestKey }) })

export const publishAnimal = (id: string, input: Record<string, unknown>, expectedVersion: number, requestKey: string) =>
  request<{ termsVersion: number; state: string; version: number }>(`/animals/${id}/publish`, {
    method: 'POST', body: JSON.stringify({ ...input, expectedVersion, requestKey }),
  })

export const changePublication = (id: string, input: Record<string, unknown>, expectedVersion: number, requestKey: string) =>
  request<{ state: string; releasedReservation: boolean; version: number }>(`/animals/${id}/publication-status`, {
    method: 'POST', body: JSON.stringify({ ...input, expectedVersion, requestKey }),
  })

export const reportDeath = (id: string, input: Record<string, unknown>, requestKey: string) =>
  request<{ reportId: string; conclusion: string; version: number }>(`/animals/${id}/death-reports`, {
    method: 'POST', body: JSON.stringify({ ...input, requestKey }),
  })

export const reviewDeath = (id: string, input: Record<string, unknown>, expectedVersion: number, requestKey: string) =>
  request<{ deathConfirmed: boolean; blockers: Blocker[]; version: number }>(`/animals/${id}/death-review`, {
    method: 'POST', body: JSON.stringify({ ...input, expectedVersion, requestKey }),
  })

export const archiveAnimal = (id: string, reason: string, expectedVersion: number, requestKey: string) =>
  request<{ state: string; archivedAt: string; reason: string }>(`/animals/${id}/archive`, {
    method: 'POST', body: JSON.stringify({ reason, expectedVersion, requestKey }),
  })
