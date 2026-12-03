<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { errorText, hasRole, refreshMe } from '../../api/access'
import { creditCommand, creditReviewCommand, creditState, dueText, loadCredit, type CreditDecision } from '../../api/followup'

const busy = ref(false), error = ref(''), notice = ref(''), userId = ref('')
const items = ref<CreditDecision[]>([])
const decide = ref({ userId: '', animalId: '', adoptionId: '', sourceType: 'RETURN_CASE', sourceId: '', basis: '', decision: 'LIMITED' as 'LIMITED' | 'CLEARED', version: '' })
const review = ref({ id: '', state: 'CLEARED' as 'LIMITED' | 'CLEARED', reason: '', version: '' })
let pending: ReturnType<typeof creditCommand> | ReturnType<typeof creditReviewCommand> | null = null

async function action(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true; error.value = ''; notice.value = ''
  try { await work() } catch (e) { error.value = errorText(e) } finally { busy.value = false }
}
const num = (value: string, label: string, allowZero = false) => {
  const parsed = Number(value)
  if (!Number.isSafeInteger(parsed) || parsed < 0 || (!allowZero && parsed === 0)) throw new Error(`请填写有效的${label}`)
  return parsed
}
const lookup = () => action(async () => { items.value = await loadCredit(String(num(userId.value, '用户编号'))) })
const submit = () => action(async () => {
  pending ??= creditCommand(num(decide.value.userId, '用户编号'), num(decide.value.animalId, '动物编号'),
    num(decide.value.adoptionId, '领养编号', true), decide.value.sourceType.trim().toUpperCase(),
    num(decide.value.sourceId, '来源事实编号'), decide.value.basis.trim(), decide.value.decision,
    num(decide.value.version, '账户资料版本', true))
  const result = await pending.submit()
  notice.value = result.data.reviewRequired ? '同一事实已限制过一次，本次只提示人工复核。' : '信用决定已登记。'
  pending = null; await lookup()
})
const submitReview = () => action(async () => {
  const target = items.value.find(item => item.id === review.value.id)
  if (!target) throw new Error('请选择待复核的信用决定')
  pending ??= creditReviewCommand(target.id, review.value.state, review.value.reason.trim(),
    num(review.value.version, '账户资料版本', true))
  await pending.submit()
  notice.value = review.value.state === 'CLEARED' ? '已解除限制，允许重新申请。' : '限制维持不变。'
  review.value = { id: '', state: 'CLEARED', reason: '', version: '' }; pending = null; await lookup()
})
onMounted(() => action(async () => { await refreshMe() }))
</script>
<template>
  <section class="page-heading"><div><p class="eyebrow">退养与回访</p><h1>信用跟进与复核</h1><p class="lead">同一事实只登记一次；累计再次限制只提示人工复核，复核记录保留原决定。</p></div></section>
  <p v-if="error" class="error-message" role="alert">{{ error }}</p><p v-if="notice" class="success-message" role="status">{{ notice }}</p>
  <section class="form-panel"><h2>按用户查询</h2>
    <form class="audit-filters" @submit.prevent="lookup"><label>用户编号<input v-model="userId" inputmode="numeric" pattern="[1-9][0-9]*" required /></label><button class="primary-button" :disabled="busy">查询信用记录</button></form>
    <p v-if="!items.length" class="field-help">本人可查询自己的信用记录，管理员可查询他人。</p>
    <article v-for="item in items" :key="item.id" class="history-item">
      <div><strong>决定 #{{ item.id }} · {{ creditState(item.state) }}</strong><span v-if="item.reviewRequired" class="module-state">需人工复核</span></div>
      <p class="preserve-text">{{ item.reason }}</p>
      <small>用户 #{{ item.userId }} · 依据事件 #{{ item.eventId }} · 经办人 #{{ item.actorId }} · {{ dueText(item.createdAt) }}{{ item.parentId ? ` · 复核原决定 #${item.parentId}` : '' }}</small>
      <div v-if="item.state === 'REVIEW' && hasRole('ADOPTION_ADMIN')"><button class="secondary-button" :disabled="busy" @click="review = { id: item.id, state: 'CLEARED', reason: '', version: '' }">办理复核</button></div>
    </article>
  </section>
  <section v-if="hasRole('ADOPTION_ADMIN')" class="form-panel"><h2>登记信用决定</h2>
    <p class="field-help">限制生效时会终止未结申请、取消预约并释放预留，但退养与回访入口继续保留。</p>
    <form @submit.prevent="submit">
      <label>用户编号<input v-model="decide.userId" inputmode="numeric" pattern="[1-9][0-9]*" required /></label>
      <label>动物编号<input v-model="decide.animalId" inputmode="numeric" pattern="[1-9][0-9]*" required /></label>
      <label>领养编号<input v-model="decide.adoptionId" inputmode="numeric" pattern="[0-9]*" placeholder="没有关联领养时留空。" /></label>
      <label>来源事实类型<input v-model="decide.sourceType" maxlength="32" required placeholder="如 RETURN_CASE、VISIT" /></label>
      <label>来源事实编号<input v-model="decide.sourceId" inputmode="numeric" pattern="[1-9][0-9]*" required /></label>
      <label>判断依据<textarea v-model="decide.basis" required maxlength="500" rows="3" /></label>
      <label>结论<select v-model="decide.decision"><option value="LIMITED">限制领养资格</option><option value="CLEARED">解除限制</option></select></label>
      <label>账户资料版本<input v-model="decide.version" inputmode="numeric" pattern="[0-9]*" required placeholder="取自账户当前版本号。" /></label>
      <button class="primary-button" :disabled="busy">提交决定</button>
    </form>
  </section>
  <section v-if="review.id" class="form-panel" aria-label="办理复核">
    <h2>办理复核 · 决定 #{{ review.id }}</h2>
    <form @submit.prevent="submitReview">
      <label>复核结论<select v-model="review.state"><option value="CLEARED">解除限制</option><option value="LIMITED">维持限制</option></select></label>
      <label>复核说明<textarea v-model="review.reason" required maxlength="500" rows="3" /></label>
      <label>账户资料版本<input v-model="review.version" inputmode="numeric" pattern="[0-9]*" required /></label>
      <button class="primary-button" :disabled="busy">提交复核</button>
    </form>
  </section>
</template>
