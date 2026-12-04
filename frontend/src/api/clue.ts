import { request } from './client'
import type { Page } from './access'
import { keyed, objectId, requestPath, versioned, write } from './bCommands'

export type ClueState = 'PENDING_REVIEW' | 'NEEDS_INFO' | 'VERIFIED' | 'PROCESSING' | 'CLOSED' | 'MERGED' | 'WITHDRAWN' | 'REJECTED'
export type ClueDecision = 'VERIFIED' | 'NEEDS_INFO' | 'REJECTED'
export type Outcome = 'RESCUED' | 'NOT_FOUND' | 'OTHER'
export type Priority = 'NORMAL' | 'HIGH'
export type PublicField = 'clueId' | 'typeId' | 'typeName' | 'region' | 'state' | 'publicSummary' | 'publishedAt' | 'updatedAt'

export interface PublicClue {
  clueId?: string; typeId?: string; typeName?: string; region?: string; state?: ClueState
  publicSummary: string; publishedAt?: string; updatedAt?: string
}
export interface ClueSummary {
  clueId: string; typeId: string; region: string; state: ClueState; version: number; updatedAt: string
}
export interface ClueDetail {
  clue: ClueSummary & {
    detailLocation?: string; foundAt?: string; description?: string; masterId?: string | null
    outcome?: Outcome | null; priority?: Priority; createdAt?: string
  }
  history: { reviewId: string; action: string; reason: string; createdAt: string; relatedTaskId: string | null }[]
}
export interface ClueChange {
  clueId: string; state: ClueState; version: number; reviewId: string | null; masterId: string | null
  handling: 'WITHDRAWN' | 'TERMINATION_REQUESTED' | null; taskId: string | null; outcome: Outcome | null
}
export interface Classification {
  typeId: string
}
export interface ClueCandidate extends Classification {
  clueId: string; region: string; foundAt: string; state: ClueState; version: number
}
export interface ReportInput extends Classification {
  region: string; detailLocation: string; foundAt: string; description: string; attachmentIds: string[]
}
export interface ReviewInput {
  decision: ClueDecision; reason?: string; publicSummary?: string; publicFields: PublicField[]; priority: Priority
}
export interface AttachmentReference { attachmentId: string; downloadPath: string }
export interface FollowResult { clueId: string; following: boolean; publicSummary: string | null }

const cluePath = (id: string) => '/clues/' + objectId(id)
const publicPath = '/public/clues'

export const clueApi = {
  publicList(filter: { region?: string; typeId?: string; state?: ClueState | ''; keyword?: string; sort?: 'published' | 'updated'; page: number; pageSize: number }) {
    return request<Page<PublicClue>>(requestPath(publicPath, { ...filter, typeId: filter.typeId ? objectId(filter.typeId) : '' }))
  },
  publicDetail: (id: string) => request<PublicClue>(publicPath + '/' + objectId(id)),
  mine: (page: number) => request<Page<ClueSummary>>(requestPath('/me/clues', { page, pageSize: 12 })),
  queue: (page: number, state: ClueState) => request<Page<ClueSummary>>(requestPath('/admin/clues', { state, page, pageSize: 12 })),
  detail: (id: string) => request<ClueDetail>(cluePath(id)),
  report: (body: ReportInput) => keyed<ClueChange>('/clues', {
    ...body, typeId: objectId(body.typeId), attachmentIds: body.attachmentIds.map(objectId),
  }),
  supplement: (id: string, v: number, detail: string, attachmentIds: string[]) =>
    versioned<ClueChange>(cluePath(id) + '/supplements', v, { detail, attachmentIds: attachmentIds.map(objectId) }),
  withdraw: (id: string, v: number, reason: string) => versioned<ClueChange>(cluePath(id) + '/withdraw', v, { reason }),
  review: (id: string, v: number, body: ReviewInput) => versioned<ClueChange>(cluePath(id) + '/review', v, body),
  candidates: (id: string) => request<ClueCandidate[]>(cluePath(id) + '/candidates'),
  merge: (id: string, v: number, targetId: string, reason: string) =>
    versioned<ClueChange>(cluePath(id) + '/merge', v, { targetId: objectId(targetId), reason }),
  follow: (id: string) => keyed<FollowResult>(cluePath(id) + '/follows'),
  unfollow: (id: string) => write<FollowResult>(cluePath(id) + '/follows/current', undefined, 'DELETE'),
  close: (id: string, v: number, outcome: Outcome, reason: string) =>
    versioned<ClueChange>(cluePath(id) + '/close', v, { outcome, reason }),
  reopen: (id: string, v: number, cancelledTaskId: string, reason: string) =>
    versioned<ClueChange>(cluePath(id) + '/reopen', v, { cancelledTaskId: objectId(cancelledTaskId), reason }),
  download: (id: string, reviewId: string, attachmentId: string) =>
    request<AttachmentReference>(cluePath(id) + '/reviews/' + objectId(reviewId) + '/attachments/' + objectId(attachmentId)),
}
