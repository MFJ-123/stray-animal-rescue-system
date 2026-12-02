import { request } from './client'
import type { Page } from './access'
import type { AttachmentReference, Outcome, Priority } from './clue'
import { keyed, keyedVersion, objectId, requestPath, versioned } from './bCommands'

export type TaskState = 'OPEN' | 'CLAIMED' | 'IN_PROGRESS' | 'PENDING_ACCEPTANCE' | 'COMPLETED' | 'CANCELLED'
export type TaskScope = 'available' | 'mine' | 'admin'
export type ParticipationState = 'PENDING' | 'ACTIVE' | 'WITHDRAWN' | 'EXITED' | 'CLOSED' | 'ENDED'
export interface TaskRow {
  taskId: string; clueId: string; region: string; state: TaskState; version: number
  priority: Priority; collaboratorLimit: number; createdAt: string
  ownerId?: string | null; area?: string; detail?: string; detailLocation?: string; resultKind?: Outcome | null
}
export interface Participant {
  participantId: string; taskId: string; userId: string; state: ParticipationState; version: number
  reason: string | null; createdAt: string; endedAt: string | null
}
export interface Progress {
  progressId: string; kind: string; detail: string; confirmed: boolean; publicNote: string | null
  resultKind: Outcome | null; missingReason: string | null; animalIds: string[] | null
  replacesId: string | null; resultId: string | null; createdAt: string
}
export interface TaskDetail { task: TaskRow; participants: Participant[]; progress: Progress[] }
export interface TaskChange {
  taskId: string; clueId: string; ownerId: string | null; state: TaskState; version: number
  clueState: string | null; progressId: string | null
}
export interface ParticipantChange { participantId: string; taskId: string; state: ParticipationState; version: number }
export interface ResultChange { taskId: string; state: TaskState; version: number; resultId: string }
export interface AcceptanceChange {
  taskId: string; state: TaskState; version: number; acceptanceId: string; decision: 'APPROVE' | 'RETURN'
  resultId: string; reason: string | null
}
export interface CreateInput { clueId: string; area: string; detail: string; collaboratorLimit: number; ownerId: string | null; priority: Priority }
export interface ProgressInput { detail: string; replacesId: string | null; attachmentIds: string[] }
export interface ResultInput { kind: Outcome; detail: string; animalIds: string[]; missingReason: string | null }

const taskPath = (id: string) => '/tasks/' + objectId(id)
const participantPath = (id: string) => '/participants/' + objectId(id)
const optionalId = (id: string | null) => id ? objectId(id) : null

export const rescueApi = {
  list: (filter: { scope: TaskScope; region?: string; state?: TaskState | ''; priority?: Priority | ''; page: number; pageSize: number }) =>
    request<Page<TaskRow>>(requestPath('/tasks', filter)),
  detail: (id: string) => request<TaskDetail>(taskPath(id)),
  create: (body: CreateInput) => keyed<TaskChange>('/tasks', { ...body, clueId: objectId(body.clueId), ownerId: optionalId(body.ownerId) }),
  claim: (id: string, v: number) => keyedVersion<TaskChange>(taskPath(id) + '/claim', v),
  apply: (id: string) => keyed<ParticipantChange>(taskPath(id) + '/participants'),
  participant: (id: string) => request<Participant>(participantPath(id)),
  confirm: (id: string, v: number) => versioned<ParticipantChange>(participantPath(id) + '/confirm', v),
  withdraw: (id: string, v: number) => versioned<ParticipantChange>(participantPath(id) + '/withdraw', v),
  exit: (id: string, v: number, reason: string) => versioned<ParticipantChange>(participantPath(id) + '/exit', v, { reason }),
  reject: (id: string, v: number, reason: string) => versioned<ParticipantChange>(participantPath(id) + '/reject', v, { reason }),
  start: (id: string, v: number) => versioned<TaskChange>(taskPath(id) + '/start', v),
  progress: (id: string, v: number, body: ProgressInput) => versioned<TaskChange>(taskPath(id) + '/progress', v, {
    ...body, replacesId: optionalId(body.replacesId), attachmentIds: body.attachmentIds.map(objectId),
  }),
  confirmProgress: (id: string, v: number, progressId: string, publicNote?: string) =>
    versioned<TaskChange>(taskPath(id) + '/confirm-progress', v, { progressId: objectId(progressId), publicNote }),
  ownerExit: (id: string, v: number, reason: string) => versioned<TaskChange>(taskPath(id) + '/owner-exit', v, { reason }),
  transfer: (id: string, v: number, newOwnerId: string | null, reason: string) =>
    versioned<TaskChange>(taskPath(id) + '/transfer', v, { newOwnerId: optionalId(newOwnerId), reason }),
  result: (id: string, v: number, body: ResultInput) =>
    versioned<ResultChange>(taskPath(id) + '/result', v, { ...body, animalIds: body.animalIds.map(objectId) }),
  acceptance: (id: string, v: number, decision: 'APPROVE' | 'RETURN', reason?: string) =>
    versioned<AcceptanceChange>(taskPath(id) + '/acceptance', v, { decision, reason }),
  cancel: (id: string, v: number, reason: string) => keyedVersion<TaskChange>(taskPath(id) + '/cancel', v, { reason }),
  priority: (id: string, v: number, priority: Priority, reason: string) =>
    versioned<TaskChange>(taskPath(id) + '/priority', v, { priority, reason }),
  download: (id: string, progressId: string, attachmentId: string) =>
    request<AttachmentReference>(taskPath(id) + '/progress/' + objectId(progressId) + '/attachments/' + objectId(attachmentId)),
}
