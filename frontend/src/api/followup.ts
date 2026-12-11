import { request } from './client'
import { versionedCommand } from './commands'
import type { Page } from './access'

/** C6 退养与回访（SAR-SYS-0031～0035）：字段与后端记录一一对应。 */
export interface Visit { id: string; adoptionId: string; sequenceNo: number; dueAt: string; reviewerId: string | null; overdue: boolean; supplementAt: string | null; state: string; cancelReason: string | null; version: number }
export interface Feedback { id: string; visitId: string; authorId: string; detail: string; version: number; decision: string; opinion: string; attachmentIds: number[]; replacesId: string | null; submittedAt: string }
export interface VisitSubject { animalId: string | null; animalName: string | null; adopterId: string | null; adopterAccount: string | null; adopterNickname: string | null }
export interface VisitDetail { visit: Visit; feedbacks: Feedback[]; feedbackVersion: number; subject: VisitSubject | null }
/** 列表行带“我与这条回访的关系”，据此显示提交反馈或核验入口。 */
export interface VisitRow { visit: Visit; relation: 'ADOPTER' | 'REVIEWER' | 'ADMIN' | 'OTHER'; subject: VisitSubject | null }
export interface ReturnCase { id: string; adoptionId: string; reason: string; state: string; receiverId: string | null; receivedAt: string | null; version: number }
export interface ReturnReceipt { returnId: string; adoptionId: string; receiverId: string; receivedAt: string; unresolvedVisits: string }
export interface HistoryEntry { adoptionId: string; animalId: string; animalName: string; adopterNickname: string | null; effectiveAt: string; endedAt: string | null; endReason: string | null }
export interface AccountRef { id: string; account: string; nickname: string; volunteerState: string; version: number }
export interface CreditFact { sourceId: number; sourceType: string; animalId: number; adoptionId: number; label: string }
export interface CreditDecision { id: string; eventId: string; userId: string; actorId: string; parentId: string | null; state: string; reason: string; createdAt: string; reviewRequired: boolean }
export interface FollowUpSummary { pendingVisits: number; unreadMessages: number; openReturns: number }

export const visitState = (v: string) => ({ PLANNED: '待反馈', SUBMITTED: '待核验', COMPLETED: '已完成', NEEDS_SUPPLEMENT: '待补充', CANCELLED: '已取消' }[v] || v)
export const returnState = (v: string) => ({ PENDING: '待接回', CANCELLED: '已撤回', RECEIVED: '已接回' }[v] || v)
export const creditState = (v: string) => ({ REVIEW: '待人工复核', LIMITED: '已限制', CLEARED: '已解除' }[v] || v)
export const decisionLabel = (v: string) => ({ COMPLETED: '核验通过', NEEDS_SUPPLEMENT: '要求补充' }[v] || v)
export const relationLabel = (v: string) => ({ ADOPTER: '我是领养人', REVIEWER: '我是核验人', ADMIN: '管理查看', OTHER: '可见' }[v] || v)
export const kindLabel = (v: string) => ({ SPAM: '广告或灌水', ABUSE: '辱骂或骚扰', PRIVACY: '泄露隐私', FALSE: '虚假信息', OTHER: '其他' }[v] || v)
/** 应访日（交接时刻 +7/+30/+90 日）在页面按本地时区显示。 */
export const dueText = (v: string | null) => v ? new Date(v).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' }) : '暂无'

export const loadVisits = async (mine: boolean, state: string, page: number) => {
  const params = new URLSearchParams({ mine: String(mine), page: String(page), pageSize: '20' })
  if (state) params.set('state', state)
  return (await request<Page<VisitRow>>(`/visits?${params}`)).data
}
export const loadVisit = async (id: string) => (await request<VisitDetail>(`/visits/${id}`)).data
export const loadReturns = async (state: string, page: number) => {
  const params = new URLSearchParams({ page: String(page), pageSize: '20' })
  if (state) params.set('state', state)
  return (await request<Page<ReturnCase>>(`/returns?${params}`)).data
}
export const loadHistory = async (animalId: string, page: number) => {
  const params = new URLSearchParams({ page: String(page), pageSize: '20' })
  if (animalId) params.set('animalId', animalId)
  return (await request<Page<HistoryEntry>>(`/adoptions/history?${params}`)).data
}
export const lookupAccount = async (account: string) => (await request<AccountRef>(`/accounts/lookup?account=${encodeURIComponent(account)}`)).data
export const loadCredit = async (userId: string) => (await request<CreditDecision[]>(`/users/${userId}/credit-decisions`)).data
export const loadCreditFacts = async (userId: string) => (await request<CreditFact[]>(`/credit-decisions/candidates?userId=${userId}`)).data
export const loadFollowUpSummary = async () => (await request<FollowUpSummary>('/followup/summary')).data

/** 提交反馈：同一次提交复用 requestKey，网络失败可原样重试。 */
/** 回访照片走统一的附件上传接口，返回附件编号供反馈命令引用。 */
export async function uploadAttachment(file: File): Promise<{ id: string }> {
  const form = new FormData()
  form.append('file', file)
  return (await request<{ id: string }>('/attachments', { method: 'POST', body: form })).data
}

export const feedbackCommand = (id: string, detail: string, attachmentIds: number[], version: number) =>
  versionedCommand<VisitDetail>(`/visits/${id}/feedback`, { detail, attachmentIds }, version)
export const reviewCommand = (id: string, decision: 'COMPLETED' | 'NEEDS_SUPPLEMENT', opinion: string, version: number) =>
  versionedCommand<VisitDetail>(`/visits/${id}/review`, { decision, opinion }, version)
export const returnCommand = (adoptionId: number, reason: string) =>
  versionedCommand<ReturnCase>('/returns', { adoptionId, reason }, 0)
export const receiveCommand = (id: string, receiverId: number, basis: string, version: number) =>
  versionedCommand<ReturnReceipt>(`/returns/${id}/receive`, { receiverId, basis }, version)
/** 撤销退养申请：仅当前领养人、仅在接回之前有效。 */
export const withdrawCommand = (id: string, reason: string, version: number) =>
  versionedCommand<ReturnCase>(`/returns/${id}/withdraw`, { reason }, version)
export const creditCommand = (userId: number, animalId: number, adoptionId: number, sourceType: string, sourceId: number, basis: string, decision: 'LIMITED' | 'CLEARED', version: number) =>
  versionedCommand<CreditDecision>('/credit-decisions', { userId, animalId, adoptionId, sourceType, sourceId, basis, decision }, version)
export const creditReviewCommand = (id: string, state: 'REVIEW' | 'LIMITED' | 'CLEARED', reason: string, version: number) =>
  versionedCommand<CreditDecision>(`/credit-decisions/${id}/reviews`, { state, reason }, version)
