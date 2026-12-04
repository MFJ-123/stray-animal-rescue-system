<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import { clueApi, type ClueCandidate, type ClueChange, type ClueDecision, type ClueDetail, type Outcome, type Priority, type PublicField } from '../../api/clue'
import { attachmentIds } from '../../api/bAttachments'
import AttachmentPicker from '../rescue/AttachmentPicker.vue'
import AttachmentDownload from '../rescue/AttachmentDownload.vue'
import BFeedback from '../rescue/BFeedback.vue'
import { dateLabel, label, outcomes, priorities } from '../rescue/labels'
import { useBAction } from '../rescue/useBAction'
import { useBLoad } from '../rescue/useBLoad'
import type { Command } from '../../api/bCommands'

const props = defineProps<{ clueId: string; admin: boolean }>()
const emit = defineEmits<{ changed: [] }>()
const loaded = useBLoad<ClueDetail>()
const clue = computed(() => loaded.data.value?.clue)
const found = useBLoad<ClueCandidate[]>()
const candidates = found.data
const action = useBAction(() => reload(true))
const disabled = computed(() => action.busy.value || action.retryable.value || loaded.busy.value)
const mutable = computed(() => clue.value && ['PENDING_REVIEW','NEEDS_INFO','VERIFIED','PROCESSING'].includes(clue.value.state))

const supplement = reactive({ detail: '', photos: '' })
const review = reactive({ decision: 'VERIFIED' as ClueDecision, reason: '', summary: '', fields: [] as PublicField[], priority: 'NORMAL' as Priority })
const merge = reactive({ target: '', reason: '' })
const close = reactive({ result: 'RESCUED' as Outcome, reason: '' })
const reopen = reactive({ task: '', reason: '' })
const withdrawal = reactive({ reason: '' })

const publicOptions: { id: PublicField; title: string }[] = [
  { id: 'publicSummary', title: '公开摘要' }, { id: 'region', title: '发现区域' },
  { id: 'state', title: '当前状态' }, { id: 'typeName', title: '动物类别' },
  { id: 'typeId', title: '动物类别编号' }, { id: 'clueId', title: '线索编号' },
  { id: 'publishedAt', title: '发布时间' }, { id: 'updatedAt', title: '更新时间' },
]

function reload(strict = false) {
  return loaded.load(async () => (await clueApi.detail(props.clueId)).data, strict)
}
watch(() => props.clueId, () => { loaded.reset(); found.reset(); void reload() }, { immediate: true })

function run(make: (v: number) => Command<ClueChange>, message: string, clear?: () => void) {
  const record = clue.value
  if (!record) return
  void action.submit(() => make(record.version), async () => {
    clear?.()
    await reload(true)
    emit('changed')
  }, message)
}
function sendWithdrawal() {
  const record = clue.value
  if (!record) return
  void action.submit(() => clueApi.withdraw(record.clueId, record.version, withdrawal.reason), async result => {
    withdrawal.reason = ''
    if (result.handling === 'TERMINATION_REQUESTED') action.notice.value = '线索已有认领任务，已提交终止申请。'
    await reload(true)
    emit('changed')
  }, '线索已撤回。')
}
function sendReview() {
  run(v => {
    const fields = review.decision === 'VERIFIED' ? [...review.fields] : []
    if (fields.length && !fields.includes('publicSummary')) throw new Error('发布线索时请一并勾选公开摘要')
    return clueApi.review(props.clueId, v, {
      decision: review.decision, reason: review.reason || undefined, publicFields: fields,
      publicSummary: fields.includes('publicSummary') ? review.summary : undefined, priority: review.priority,
    })
  }, '审核决定已保存。')
}
function discover() { void found.load(async () => (await clueApi.candidates(props.clueId)).data) }
</script>

<template>
  <article class="b-panel b-detail">
    <div class="b-row">
      <h2>线索 #{{ clueId }}</h2>
      <button class="b-button" type="button" :disabled="loaded.busy.value || action.busy.value" @click="reload()">刷新记录</button>
    </div>
    <p v-if="loaded.issue.value" class="error-message" role="alert">{{ loaded.issue.value }}</p>
    <p v-else-if="!clue" class="b-help">正在读取线索详情…</p>
    <template v-if="clue">
      <div class="b-row"><h3>{{ clue.region }}</h3><span class="b-state" data-testid="clue-state" :data-state="clue.state">{{ label(clue.state) }}</span></div>
      <dl class="b-facts">
        <div><dt>动物类别编号</dt><dd>{{ clue.typeId }}</dd></div>
        <div v-if="clue.foundAt"><dt>发现时间</dt><dd>{{ dateLabel(clue.foundAt) }}</dd></div>
        <div v-if="clue.detailLocation" class="b-fact-wide"><dt>详细地点</dt><dd class="b-text">{{ clue.detailLocation }}</dd></div>
        <div v-if="clue.masterId"><dt>合并至</dt><dd>#{{ clue.masterId }}</dd></div>
        <div v-if="clue.outcome"><dt>结案结果</dt><dd>{{ label(clue.outcome) }}</dd></div>
      </dl>
      <p v-if="clue.description" class="b-text b-source">{{ clue.description }}</p>
      <BFeedback :action="action" />

      <div v-if="!admin && mutable" class="b-operations">
        <details class="b-operation"><summary>补充线索</summary>
          <form @submit.prevent="run(v => clueApi.supplement(clueId, v, supplement.detail, attachmentIds(supplement.photos, 0)), '补充材料已保存。', () => { supplement.detail = ''; supplement.photos = '' })">
            <fieldset :disabled="disabled">
              <label>补充内容<textarea v-model.trim="supplement.detail" maxlength="500" required rows="3" /></label>
              <AttachmentPicker v-model="supplement.photos" />
              <button class="b-primary">提交补充</button>
            </fieldset>
          </form>
        </details>
        <details class="b-operation"><summary>撤回线索或申请终止</summary>
          <form @submit.prevent="sendWithdrawal">
            <fieldset :disabled="disabled">
              <p class="b-help">有关联任务且已认领时，将提交终止申请。</p>
              <label>撤回原因<textarea v-model.trim="withdrawal.reason" maxlength="500" required rows="2" /></label>
              <button class="b-danger">提交撤回申请</button>
            </fieldset>
          </form>
        </details>
      </div>

      <div v-if="admin" class="b-operations">
        <details v-if="clue.state === 'PENDING_REVIEW'" class="b-operation" open><summary>审核决定</summary>
          <form @submit.prevent="sendReview">
            <fieldset :disabled="disabled">
              <div class="b-form-grid">
                <label>审核结果<select v-model="review.decision">
                  <option value="VERIFIED">核实通过</option><option value="NEEDS_INFO">待补充</option><option value="REJECTED">驳回</option>
                </select></label>
                <label>线索优先级<select v-model="review.priority"><option v-for="(name, value) in priorities" :key="value" :value="value">{{ name }}</option></select></label>
              </div>
              <label>审核意见<textarea v-model.trim="review.reason" :required="review.decision !== 'VERIFIED'" :minlength="review.decision === 'VERIFIED' ? 0 : 10" maxlength="500" rows="2" /></label>
              <div v-if="review.decision === 'VERIFIED'">
                <fieldset class="b-check-fieldset">
                  <legend>允许公开的字段</legend>
                  <div class="b-checks">
                    <label v-for="field in publicOptions" :key="field.id"><input v-model="review.fields" type="checkbox" :value="field.id" />{{ field.title }}</label>
                  </div>
                </fieldset>
                <label v-if="review.fields.includes('publicSummary')">公开摘要内容
                  <textarea v-model.trim="review.summary" maxlength="500" required rows="3" />
                </label>
              </div>
              <button class="b-primary">保存审核决定</button>
            </fieldset>
          </form>
        </details>
        <div v-if="clue.state === 'VERIFIED' && !clue.masterId" class="b-buttons">
          <RouterLink class="b-primary" :to="{ path: '/rescue/manage', query: { clueId } }">为此线索创建任务</RouterLink>
        </div>
        <details v-if="mutable" class="b-operation"><summary>重复候选与合并</summary>
          <button class="b-button" type="button" :disabled="found.busy.value" @click="discover">查询同区域 24 小时内候选</button>
          <p v-if="found.issue.value" class="error-message" role="alert">{{ found.issue.value }}</p>
          <p v-if="candidates?.length === 0" class="b-help">未找到符合条件的候选线索。</p>
          <ul v-if="candidates?.length" class="b-list b-candidates" aria-label="重复候选">
            <li v-for="candidate in candidates" :key="candidate.clueId" class="b-list-row">
              <div class="b-row"><strong>#{{ candidate.clueId }} · {{ candidate.region }}</strong><span class="b-state">{{ label(candidate.state) }}</span></div>
              <p class="b-meta">类别 {{ candidate.typeId }} · {{ dateLabel(candidate.foundAt) }}</p>
              <button class="b-button" type="button" @click="merge.target = candidate.clueId">选为主线索</button>
            </li>
          </ul>
          <form @submit.prevent="run(v => clueApi.merge(clueId, v, merge.target, merge.reason), '已合并到主线索。')">
            <fieldset :disabled="disabled">
              <label>目标主线索编号<input v-model.trim="merge.target" required inputmode="numeric" /></label>
              <label>合并原因<textarea v-model.trim="merge.reason" required maxlength="500" rows="2" /></label>
              <button class="b-danger">确认合并</button>
            </fieldset>
          </form>
        </details>
        <details v-if="['VERIFIED','PROCESSING'].includes(clue.state)" class="b-operation"><summary>关闭主线索</summary>
          <form @submit.prevent="run(v => clueApi.close(clueId, v, close.result, close.reason), '主线索已关闭。')">
            <fieldset :disabled="disabled">
              <label>结案结果<select v-model="close.result"><option v-for="(name, value) in outcomes" :key="value" :value="value">{{ name }}</option></select></label>
              <label>结案原因<textarea v-model.trim="close.reason" required maxlength="500" rows="2" /></label>
              <button class="b-primary">确认关闭线索</button>
            </fieldset>
          </form>
        </details>
        <details v-if="clue.state === 'PROCESSING'" class="b-operation"><summary>重新组织救助</summary>
          <form @submit.prevent="run(v => clueApi.reopen(clueId, v, reopen.task, reopen.reason), '线索已恢复为已核实。')">
            <fieldset :disabled="disabled">
              <label>已取消任务编号<input v-model.trim="reopen.task" required inputmode="numeric" /></label>
              <label>重新组织原因<textarea v-model.trim="reopen.reason" required maxlength="500" rows="2" /></label>
              <button class="b-primary">确认重新组织</button>
            </fieldset>
          </form>
        </details>
      </div>

      <section v-if="loaded.data.value?.history.length" class="b-history">
        <h3>处理记录</h3>
        <ol class="b-timeline">
          <li v-for="event in [...loaded.data.value.history].reverse()" :key="event.reviewId">
            <div class="b-row"><strong>{{ label(event.action) }}</strong><time>{{ dateLabel(event.createdAt) }}</time></div>
            <p v-if="event.reason" class="b-text">{{ event.reason }}</p>
            <p v-if="event.relatedTaskId" class="b-meta">相关任务 #{{ event.relatedTaskId }}</p>
            <AttachmentDownload :authorize="id => clueApi.download(clueId, event.reviewId, id)" />
          </li>
        </ol>
      </section>
    </template>
  </article>
</template>
