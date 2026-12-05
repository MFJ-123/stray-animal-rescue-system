<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { currentUser, hasRole } from '../../api/access'
import { attachmentIds } from '../../api/bAttachments'
import { idList, routeId, type Command } from '../../api/bCommands'
import type { Outcome } from '../../api/clue'
import { rescueApi, type Participant, type TaskDetail } from '../../api/rescue'
import AttachmentDownload from './AttachmentDownload.vue'
import AttachmentPicker from './AttachmentPicker.vue'
import BFeedback from './BFeedback.vue'
import BHeader from './BHeader.vue'
import TaskAdminActions from './TaskAdminActions.vue'
import { dateLabel, label, outcomes } from './labels'
import { useBAction } from './useBAction'
import { useBLoad } from './useBLoad'

const route = useRoute()
const id = computed(() => routeId(route.params.taskId))
const loaded = useBLoad<TaskDetail>()
const data = loaded.data
const task = computed(() => data.value?.task)
const admin = computed(() => hasRole('RESCUE_ADMIN'))
const volunteer = computed(() => currentUser.value?.volunteerState === 'ACTIVE')
const owner = computed(() => volunteer.value && !!currentUser.value && task.value?.ownerId === currentUser.value.id)
const participants = computed(() => data.value?.participants ?? [])
const personal = computed(() => participants.value.find(p => p.userId === currentUser.value?.id && (p.state === 'PENDING' || p.state === 'ACTIVE')))
const collaboration = computed(() => volunteer.value && personal.value?.state === 'ACTIVE')
const canApply = computed(() => volunteer.value && !owner.value && !personal.value && task.value && task.value.collaboratorLimit > 0 &&
  ['CLAIMED','IN_PROGRESS'].includes(task.value.state))
const canProgress = computed(() => !!task.value && ((owner.value && ['CLAIMED','IN_PROGRESS'].includes(task.value.state)) ||
  (collaboration.value && task.value.state === 'IN_PROGRESS')))
const timeline = computed(() => [...(data.value?.progress ?? [])].reverse())
const confirmedReplacement = computed(() => new Set(timeline.value.filter(p => p.kind === 'OBSERVATION' || p.kind === 'PROGRESS').map(p => p.replacesId)))
const action = useBAction(() => reload(true))
const disabled = computed(() => action.busy.value || action.retryable.value || loaded.busy.value)

const progress = reactive({ detail: '', replacesId: '', photos: '' })
const confirm = reactive({ progressId: '', publicNote: '' })
const result = reactive({ kind: 'RESCUED' as Outcome, detail: '', mode: 'missing', animalText: '', missingReason: '' })
const exit = ref('')
const participantReason = reactive<Record<string, string>>({})
const editingProgress = ref(false)

function reload(strict = false) {
  const taskId = id.value
  if (!taskId || !currentUser.value) return Promise.resolve()
  return loaded.load(async () => (await rescueApi.detail(taskId)).data, strict)
}
watch([id, () => currentUser.value?.id], () => {
  loaded.reset()
  action.clear()
  progress.detail = ''; progress.replacesId = ''; progress.photos = ''
  confirm.progressId = ''; confirm.publicNote = ''
  result.detail = ''; result.animalText = ''; result.missingReason = ''; result.mode = 'missing'; result.kind = 'RESCUED'
  exit.value = ''
  for (const key of Object.keys(participantReason)) delete participantReason[key]
  editingProgress.value = false
  void reload()
}, { immediate: true })

function run<T>(make: () => Command<T>, message: string, clear?: () => void) {
  void action.submit(make, async () => {
    clear?.()
    await reload(true)
  }, message)
}
function sendProgress() {
  const current = task.value
  if (!current) return
  run(() => rescueApi.progress(current.taskId, current.version, {
    detail: progress.detail, replacesId: progress.replacesId || null, attachmentIds: attachmentIds(progress.photos, 0),
  }), '救助进展已记录。', () => {
    progress.detail = ''; progress.replacesId = ''; progress.photos = ''
    editingProgress.value = false
  })
}
function sendResult() {
  const current = task.value
  if (!current) return
  run(() => {
    const ids = result.mode === 'animal' ? idList(result.animalText) : []
    if (result.mode === 'animal' && !ids.length) throw new Error('请填写至少一个动物编号')
    return rescueApi.result(current.taskId, current.version, {
      kind: result.kind, detail: result.detail, animalIds: ids,
      missingReason: result.mode === 'missing' ? result.missingReason : null,
    })
  }, '结果已提交，等待管理员验收。', () => {
    result.detail = ''; result.animalText = ''; result.missingReason = ''
  })
}
function participant(action: 'confirm' | 'withdraw' | 'exit' | 'reject', row: Participant) {
  const reason = participantReason[row.participantId] ?? ''
  if (action === 'confirm') run(() => rescueApi.confirm(row.participantId, row.version), '报名已确认。')
  if (action === 'withdraw') run(() => rescueApi.withdraw(row.participantId, row.version), '报名已撤回。')
  if (action === 'exit') run(() => rescueApi.exit(row.participantId, row.version, reason), '已退出协作。')
  if (action === 'reject') run(() => rescueApi.reject(row.participantId, row.version, reason), '已驳回报名。')
}
</script>

<template>
  <section class="b-shell">
    <BHeader title="任务详情" area="task"><p v-if="id">任务 #{{ id }}</p></BHeader>
    <p v-if="!id" class="error-message" role="alert">任务编号无效。</p>
    <div v-else-if="!currentUser" class="b-panel"><p>请登录后查看任务。</p><RouterLink class="b-link" to="/login">前往登录</RouterLink></div>
    <template v-else>
      <p v-if="loaded.issue.value" class="error-message" role="alert">{{ loaded.issue.value }}</p>
      <p v-if="loaded.busy.value && !data" class="b-empty" role="status">正在读取任务…</p>
      <template v-if="task">
        <div class="b-panel b-task-overview">
          <div class="b-row"><h2>{{ task.region }}</h2><span class="b-state" data-testid="task-state" :data-state="task.state">{{ label(task.state) }}</span></div>
          <dl class="b-facts">
            <div><dt>主线索</dt><dd><RouterLink v-if="admin" class="b-link" :to="{ path: '/clue/review', query: { clueId: task.clueId } }">主线索 #{{ task.clueId }}</RouterLink><span v-else>#{{ task.clueId }}</span></dd></div>
            <div><dt>任务优先级</dt><dd>{{ label(task.priority) }}</dd></div>
            <div><dt>协作人数上限</dt><dd>{{ task.collaboratorLimit }}</dd></div>
            <div v-if="task.ownerId"><dt>当前负责人</dt><dd>#{{ task.ownerId }}</dd></div>
            <div v-if="task.area" class="b-fact-wide"><dt>行动区域</dt><dd class="b-text">{{ task.area }}</dd></div>
            <div v-if="task.detailLocation" class="b-fact-wide"><dt>详细地点</dt><dd class="b-text">{{ task.detailLocation }}</dd></div>
          </dl>
          <p v-if="task.detail" class="b-text b-source">{{ task.detail }}</p>
          <BFeedback :action="action" />
          <div class="b-buttons">
            <button v-if="volunteer && task.state === 'OPEN'" class="b-primary" type="button" :disabled="disabled" @click="run(() => rescueApi.claim(task!.taskId, task!.version), '已认领任务。')">认领任务</button>
            <button v-if="canApply" class="b-primary" type="button" :disabled="disabled" @click="run(() => rescueApi.apply(id), '已报名，等待负责人确认。')">报名协作</button>
            <button v-if="owner && task.state === 'CLAIMED'" class="b-primary" type="button" :disabled="disabled" @click="run(() => rescueApi.start(task!.taskId, task!.version), '任务已开始执行。')">开始执行</button>
            <button class="b-button" type="button" :disabled="loaded.busy.value || action.busy.value" @click="reload()">刷新任务</button>
          </div>
        </div>

        <div class="b-workbench b-task-columns">
          <section class="b-panel b-detail" aria-label="任务操作">
            <h2>{{ admin ? '管理操作' : '执行与协作' }}</h2>
            <TaskAdminActions v-if="admin" :key="task.taskId" :task="task" :disabled="disabled" @run="run" />

            <div v-if="canProgress || (owner && ['CLAIMED','IN_PROGRESS'].includes(task.state))" class="b-operations">
              <details v-if="canProgress" class="b-operation" :open="editingProgress" @toggle="editingProgress = ($event.target as HTMLDetailsElement).open">
                <summary>追加或更正进度</summary>
                <form @submit.prevent="sendProgress">
                  <fieldset :disabled="disabled">
                    <label>进度说明<textarea v-model.trim="progress.detail" maxlength="500" rows="3" required /></label>
                    <label>更正原进度编号（选填）<input v-model.trim="progress.replacesId" inputmode="numeric" /></label>
                    <AttachmentPicker v-model="progress.photos" />
                    <button class="b-primary">保存执行进度</button>
                  </fieldset>
                </form>
              </details>
              <details v-if="owner && task.state === 'IN_PROGRESS'" class="b-operation"><summary>确认协作进度</summary>
                <form @submit.prevent="run(() => rescueApi.confirmProgress(id, task!.version, confirm.progressId, confirm.publicNote || undefined), '协作进度已确认。')">
                  <fieldset :disabled="disabled">
                    <label>待确认进度<select v-model="confirm.progressId" required>
                      <option value="">请选择</option>
                      <option v-for="event in timeline.filter(p => p.kind === 'OBSERVATION' && !p.confirmed && !confirmedReplacement.has(p.progressId))"
                        :key="event.progressId" :value="event.progressId">#{{ event.progressId }} · {{ event.detail.slice(0, 42) }}</option>
                    </select></label>
                    <label>批准公开的摘要（选填）<textarea v-model.trim="confirm.publicNote" maxlength="500" rows="2" /></label>
                    <button class="b-primary">确认进度</button>
                  </fieldset>
                </form>
              </details>
              <details v-if="owner && task.state === 'IN_PROGRESS'" class="b-operation"><summary>提交救助结果</summary>
                <form @submit.prevent="sendResult">
                  <fieldset :disabled="disabled">
                    <label>结果类别<select v-model="result.kind"><option v-for="(name, value) in outcomes" :key="value" :value="value">{{ name }}</option></select></label>
                    <label>结果说明<textarea v-model.trim="result.detail" minlength="20" maxlength="500" required rows="4" /></label>
                    <label>动物档案<select v-model="result.mode"><option value="missing">未建立档案</option><option value="animal">关联已有档案</option></select></label>
                    <label v-if="result.mode === 'animal'">动物编号<input v-model.trim="result.animalText" required placeholder="多个编号用逗号隔开" /></label>
                    <label v-else>未建档原因<textarea v-model.trim="result.missingReason" maxlength="500" required rows="2" /></label>
                    <button class="b-primary">提交结果</button>
                  </fieldset>
                </form>
              </details>
              <details v-if="owner" class="b-operation"><summary>申请退出负责人</summary>
                <form @submit.prevent="run(() => rescueApi.ownerExit(id, task!.version, exit), '退出申请已提交。')">
                  <fieldset :disabled="disabled">
                    <label>负责人退出原因<textarea v-model.trim="exit" maxlength="500" required rows="2" /></label>
                    <button class="b-danger">提交退出申请</button>
                  </fieldset>
                </form>
              </details>
            </div>
            <p v-if="!admin && !canProgress && !canApply && !personal && !(volunteer && task.state === 'OPEN')" class="b-empty">当前没有可执行操作。</p>
            <section v-if="participants.length" class="b-participation">
              <h3>{{ owner || admin ? '协作报名记录' : '我的协作记录' }}</h3>
              <div v-for="entry in participants" :key="entry.participantId" class="b-list-row b-person">
                <div class="b-row"><strong>报名 #{{ entry.participantId }}</strong><span class="b-state" :data-state="entry.state">{{ label(entry.state) }}</span></div>
                <p v-if="owner || admin" class="b-meta">账户 #{{ entry.userId }}</p>
                <p v-if="entry.reason" class="b-text">{{ entry.reason }}</p>
                <div v-if="entry.state === 'PENDING'" class="b-buttons">
                  <button v-if="entry.userId === currentUser?.id" class="b-button" type="button" :disabled="disabled" @click="participant('withdraw', entry)">撤回报名</button>
                  <button v-if="owner && ['CLAIMED','IN_PROGRESS'].includes(task.state)" class="b-primary" type="button" :disabled="disabled" @click="participant('confirm', entry)">确认报名</button>
                </div>
                <form v-if="(owner && entry.state === 'PENDING' && ['CLAIMED','IN_PROGRESS'].includes(task.state)) || (entry.state === 'ACTIVE' && entry.userId === currentUser?.id)"
                  class="b-inline" @submit.prevent="participant(entry.state === 'PENDING' ? 'reject' : 'exit', entry)">
                  <label>{{ entry.state === 'PENDING' ? '驳回原因' : '退出原因' }}
                    <input v-model.trim="participantReason[entry.participantId]" maxlength="500" required />
                  </label>
                  <button class="b-button" :disabled="disabled">{{ entry.state === 'PENDING' ? '驳回报名' : '退出协作' }}</button>
                </form>
              </div>
            </section>
          </section>

          <section class="b-panel b-detail b-history" aria-label="任务执行时间线">
            <h2>执行时间线</h2>
            <p v-if="!timeline.length" class="b-empty">暂无可查看的执行记录。</p>
            <ol v-else class="b-timeline">
              <li v-for="entry in timeline" :key="entry.progressId">
                <div class="b-row"><strong>{{ label(entry.kind) }}</strong><time>{{ dateLabel(entry.createdAt) }}</time></div>
                <p class="b-meta">进度 #{{ entry.progressId }}<span v-if="entry.replacesId"> · 更正 #{{ entry.replacesId }}</span><span v-if="entry.resultId"> · 对应结果 #{{ entry.resultId }}</span></p>
                <p v-if="entry.detail" class="b-text">{{ entry.detail }}</p>
                <p v-if="entry.publicNote" class="b-text">{{ entry.publicNote }}</p>
                <p v-if="entry.missingReason" class="b-text">未建档原因 {{ entry.missingReason }}</p>
                <p v-if="entry.animalIds?.length" class="b-text">关联动物 {{ entry.animalIds.join('、') }}</p>
                <AttachmentDownload v-if="['PROGRESS','OBSERVATION'].includes(entry.kind)" :authorize="attachment => rescueApi.download(id, entry.progressId, attachment)" />
              </li>
            </ol>
          </section>
        </div>
      </template>
    </template>
  </section>
</template>
