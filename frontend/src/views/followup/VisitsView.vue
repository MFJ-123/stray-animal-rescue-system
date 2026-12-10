<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { currentUser, errorText, hasRole, refreshMe } from '../../api/access'
import {
  decisionLabel, dueText, feedbackCommand, loadFollowUpSummary, loadVisit, loadVisits, relationLabel, reviewCommand,
  visitState, type FollowUpSummary, type VisitDetail, type VisitRow,
} from '../../api/followup'

const mine = ref(true), state = ref(''), page = ref(1), total = ref(0), rows = ref<VisitRow[]>([]), summary = ref<FollowUpSummary | null>(null)
const detail = ref<VisitDetail | null>(null), busy = ref(false), error = ref(''), notice = ref('')
const form = ref({ detail: '', attachmentIds: '', decision: 'COMPLETED' as 'COMPLETED' | 'NEEDS_SUPPLEMENT', opinion: '' })
let pending: ReturnType<typeof feedbackCommand> | ReturnType<typeof reviewCommand> | null = null

async function action(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true; error.value = ''; notice.value = ''
  try { await work() } catch (e) { error.value = errorText(e) } finally { busy.value = false }
}
async function load() {
  const data = await loadVisits(mine.value, state.value, page.value)
  rows.value = data.items; total.value = data.total; summary.value = await loadFollowUpSummary()
}
const search = () => action(async () => { page.value = 1; detail.value = null; await load() })
const open = (id: string) => action(async () => { detail.value = await loadVisit(id); form.value = { detail: '', attachmentIds: '', decision: 'COMPLETED', opinion: '' }; pending = null })
const turn = (delta: number) => action(async () => { page.value += delta; await load() })

const submitFeedback = () => action(async () => {
  const visit = detail.value!.visit
  pending ??= feedbackCommand(visit.id, form.value.detail.trim(), ids(), visit.version)
  const result = await pending.submit()
  detail.value = result.data; notice.value = '反馈已提交，等待领养管理员核验。'; await load()
})
const submitReview = () => action(async () => {
  const visit = detail.value!.visit
  pending ??= reviewCommand(visit.id, form.value.decision, form.value.opinion.trim(), visit.version)
  const result = await pending.submit()
  detail.value = result.data; notice.value = form.value.decision === 'COMPLETED' ? '已核验通过。' : '已退回领养人补充。'; await load()
})
function ids(): number[] {
  return form.value.attachmentIds.split(/[,，\s]+/).filter(Boolean).map(value => Number(value)).filter(value => Number.isSafeInteger(value) && value > 0)
}
const relation = () => rows.value.find(row => row.visit.id === detail.value?.visit.id)?.relation
const canFeedback = () => !!detail.value && ['PLANNED', 'NEEDS_SUPPLEMENT'].includes(detail.value.visit.state)
  && relation() !== 'ADMIN' && relation() !== 'OTHER'
const canReview = () => !!detail.value && detail.value.visit.state === 'SUBMITTED'
  && (hasRole('ADOPTION_ADMIN') || detail.value.visit.reviewerId === currentUser.value?.id)
onMounted(() => action(async () => { await refreshMe(); await load() }))
</script>
<template>
  <section class="page-heading"><div><p class="eyebrow">退养与回访</p><h1>回访计划</h1><p class="lead">交接后第 7、30、90 日各一次回访；当前领养人提交反馈，领养管理员或被指定的志愿者核验。</p></div></section>
  <p v-if="error" class="error-message" role="alert">{{ error }}</p><p v-if="notice" class="success-message" role="status">{{ notice }}</p>
  <section class="form-panel"><h2>相关入口</h2><p class="field-help"><RouterLink to="/followup/returns" class="text-link">退养与接回、领养历史 →</RouterLink></p><p class="field-help"><RouterLink to="/followup/credit" class="text-link">{{ hasRole('ADOPTION_ADMIN') ? '信用跟进与复核 →' : '我的信用记录 →' }}</RouterLink></p></section>
  <section v-if="summary" class="form-panel"><h2>待办概况</h2><p class="field-help">待反馈 {{ summary.pendingVisits }} 次 · 待接回退养 {{ summary.openReturns }} 件。逾期只提醒，不改变回访状态。</p></section>
  <section class="form-panel"><h2>筛选</h2>
    <form class="audit-filters" @submit.prevent="search">
      <label>负责范围<select v-model="mine" @change="search"><option :value="true">我的回访（领养中或由我核验）</option><option :value="false">全部可见回访</option></select></label>
      <label>状态<select v-model="state" @change="search"><option value="">全部</option><option v-for="s in ['PLANNED','SUBMITTED','COMPLETED','NEEDS_SUPPLEMENT','CANCELLED']" :key="s" :value="s">{{ visitState(s) }}</option></select></label>
    </form>
  </section>
  <section class="form-panel"><h2>回访列表 <span class="module-state">共 {{ total }} 条</span></h2>
    <p v-if="!rows.length" class="field-help">当前条件下没有回访计划。</p>
    <article v-for="row in rows" :key="row.visit.id" class="history-item">
      <div><strong>第 {{ row.visit.sequenceNo }} 次回访 · 领养 #{{ row.visit.adoptionId }}</strong><span class="module-state">{{ visitState(row.visit.state) }}</span><span class="module-state">{{ relationLabel(row.relation) }}</span><span v-if="row.visit.overdue" class="module-state">已逾期</span></div>
      <p v-if="row.subject" class="field-help">动物 {{ row.subject.animalName || '—' }}（档案 #{{ row.subject.animalId }}） · 领养人 {{ row.subject.adopterNickname || '—' }}（{{ row.subject.adopterAccount }} · #{{ row.subject.adopterId }}）</p>
      <p>应访日：{{ dueText(row.visit.dueAt) }}</p>
      <div><button class="secondary-button" :disabled="busy" @click="open(row.visit.id)">查看回访 #{{ row.visit.id }}</button></div>
    </article>
    <div class="pagination"><button :disabled="busy || page <= 1" @click="turn(-1)">上一页</button><span>第 {{ page }} 页</span><button :disabled="busy || page * 20 >= total" @click="turn(1)">下一页</button></div>
  </section>
  <section v-if="detail" class="form-panel" aria-label="回访详情">
    <h2>回访 #{{ detail.visit.id }} · {{ visitState(detail.visit.state) }}</h2>
    <p class="field-help">领养 #{{ detail.visit.adoptionId }}<template v-if="detail.subject"> · 动物 {{ detail.subject.animalName || '—' }}（档案 #{{ detail.subject.animalId }}） · 领养人 {{ detail.subject.adopterNickname || '—' }}（{{ detail.subject.adopterAccount }} · #{{ detail.subject.adopterId }}）</template> · 应访日 {{ dueText(detail.visit.dueAt) }} · 回访人 #{{ detail.visit.reviewerId ?? '待指派' }} · 计划版本 {{ detail.visit.version }}</p>
    <p v-if="detail.visit.cancelReason" class="preserve-text">取消原因：{{ detail.visit.cancelReason }}</p>
    <h3>历史反馈（{{ detail.feedbacks.length }}）<small v-if="detail.feedbackVersion"> · 当前版本 Ver{{ detail.feedbackVersion }}</small></h3>
    <article v-for="note in detail.feedbacks" :key="note.id" class="history-item">
      <p class="preserve-text">{{ note.detail }}</p>
      <small>#{{ note.id }} · 第 {{ note.version }} 版 · 提交人 #{{ note.authorId }} · {{ dueText(note.submittedAt) }} · {{ note.decision ? decisionLabel(note.decision) : '待核验' }}{{ note.replacesId ? ` · 替代 #${note.replacesId}` : '' }}</small>
      <p v-if="note.opinion" class="preserve-text">核验意见：{{ note.opinion }}</p>
    </article>
    <p v-if="!detail.feedbacks.length" class="field-help">还没有提交过反馈。</p>
    <form v-if="canFeedback()" @submit.prevent="submitFeedback">
      <label>回访反馈<textarea v-model="form.detail" required minlength="20" maxlength="500" rows="4" placeholder="动物的健康、居住与照护情况，20 至 500 字。" /></label>
      <label>附件编号<input v-model="form.attachmentIds" maxlength="200" placeholder="必填，1 至 6 个编号，用逗号分隔。" /></label>
      <p class="field-help">逾期不影响提交，只会在列表中标出，供领养管理员跟进。</p>
      <button class="primary-button" :disabled="busy">提交反馈</button>
    </form>
    <form v-if="canReview()" @submit.prevent="submitReview">
      <label>核验结论<select v-model="form.decision"><option value="COMPLETED">通过</option><option value="NEEDS_SUPPLEMENT">要求补充</option></select></label>
      <label>核验意见<textarea v-model="form.opinion" maxlength="500" rows="3" placeholder="说明判断依据，不超过 500 字。" /></label>
      <button class="primary-button" :disabled="busy">提交核验</button>
    </form>
    <p v-if="detail.visit.state === 'SUBMITTED' && !canReview()" class="field-help">核验由领养管理员或被指定的志愿者办理。</p>
  </section>
</template>
