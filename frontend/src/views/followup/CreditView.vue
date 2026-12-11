<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { currentUser, errorText, hasRole, refreshMe } from '../../api/access'
import { creditCommand, creditReviewCommand, creditState, dueText, loadCredit, loadCreditFacts, lookupAccount, type AccountRef, type CreditDecision, type CreditFact } from '../../api/followup'

const busy = ref(false), error = ref(''), notice = ref('')
const mine = ref<CreditDecision[]>([])
const target = ref<AccountRef | null>(null)
const others = ref<CreditDecision[]>([])
const account = ref('')
const facts = ref<CreditFact[]>([])
const factKey = ref('')
const decide = ref({ basis: '', decision: 'LIMITED' as 'LIMITED' | 'CLEARED' })
const review = ref({ id: '', state: 'CLEARED' as 'LIMITED' | 'CLEARED', reason: '' })
const appeal = ref({ id: '', reason: '' })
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
/** 我的信用：编号与资料版本都取自当前登录账户，不需要自己记。 */
const loadMine = () => currentUser.value ? loadCredit(currentUser.value.id) : Promise.resolve([] as CreditDecision[])
async function lookup() {
  await action(async () => {
    const found = await lookupAccount(account.value.trim())
    target.value = found; others.value = await loadCredit(found.id)
    facts.value = await loadCreditFacts(found.id); factKey.value = ''
  })
}
const submit = () => action(async () => {
  if (!target.value) throw new Error('请先按账号查询被登记的用户')
  const fact = facts.value.find(item => `${item.sourceType}:${item.sourceId}` === factKey.value)
  if (!fact && factKey.value !== 'none') throw new Error('请选择关联事实；没有对应事实时选“无”')
  pending ??= fact
    ? creditCommand(Number(target.value.id), fact.animalId, fact.adoptionId, fact.sourceType,
      fact.sourceId, decide.value.basis.trim(), decide.value.decision, target.value.version)
    : creditCommand(Number(target.value.id), 0, 0, 'MANUAL', Date.now(),
      decide.value.basis.trim(), decide.value.decision, target.value.version)
  const result = await pending.submit()
  notice.value = result.data.reviewRequired ? '同一事实已限制过一次，本次只提示人工复核。' : '信用决定已登记。'
  factKey.value = ''
  pending = null; await lookup(); mine.value = await loadMine()
})
const submitReview = () => action(async () => {
  if (!target.value) throw new Error('请先按账号查询该用户')
  const found = others.value.find(item => item.id === review.value.id)
  if (!found) throw new Error('请选择待复核的信用决定')
  pending ??= creditReviewCommand(found.id, review.value.state, review.value.reason.trim(), target.value.version)
  await pending.submit()
  notice.value = review.value.state === 'CLEARED' ? '已解除限制，允许重新申请。' : '限制维持不变。'
  review.value = { id: '', state: 'CLEARED', reason: '' }; pending = null; await lookup(); mine.value = await loadMine()
})
const submitAppeal = () => action(async () => {
  if (!appeal.value.id) throw new Error('请选择要申请复核的决定')
  pending ??= creditReviewCommand(appeal.value.id, 'REVIEW', appeal.value.reason.trim(), currentUser.value?.version ?? 0)
  await pending.submit()
  notice.value = '复核申请已提交，等待领养管理员办理。'
  appeal.value = { id: '', reason: '' }; pending = null; mine.value = await loadMine()
})
onMounted(() => action(async () => { await refreshMe(); mine.value = await loadMine() }))
</script>
<template>
  <section class="page-heading"><div><p class="eyebrow">退养与回访</p><h1>信用跟进与复核</h1><p class="lead">同一事实只登记一次；累计再次限制只提示人工复核，复核记录保留原决定。</p></div></section>
  <ActionFeedback :error="error" :notice="notice" />
  <section class="form-panel"><h2>我的信用</h2>
    <p class="field-help">当前账号：{{ currentUser?.nickname }}（编号 #{{ currentUser?.id }}，资料版本 v{{ currentUser?.version }}）。限制只在领养资格上生效，退养与回访入口始终保留。</p>
    <p v-if="!mine.length" class="field-help">暂无信用决定。</p>
    <article v-for="item in mine" :key="item.id" class="history-item">
      <div><strong>决定 #{{ item.id }} · {{ creditState(item.state) }}</strong><span v-if="item.reviewRequired" class="module-state">需人工复核</span></div>
      <p class="preserve-text">{{ item.reason }}</p>
      <small>依据事件 #{{ item.eventId }} · {{ dueText(item.createdAt) }}{{ item.parentId ? ` · 复核原决定 #${item.parentId}` : '' }}</small>
      <div v-if="item.state === 'LIMITED'"><button class="secondary-button" :disabled="busy" @click="appeal = { id: item.id, reason: '' }">申请复核</button></div>
    </article>
  </section>
  <section v-if="hasRole('ADOPTION_ADMIN')" class="form-panel"><h2>查询他人信用</h2>
    <form class="audit-filters" @submit.prevent="lookup"><label>账号<input v-model="account" required minlength="3" maxlength="50" placeholder="如 user01，不需要自己记编号。" /></label><button class="primary-button" :disabled="busy">查询</button></form>
    <p v-if="target" class="field-help">已选中 {{ target.nickname }}（账号 {{ target.account }}）：用户编号 #{{ target.id }}，资料版本 v{{ target.version }}。</p>
    <p v-if="target && !others.length" class="field-help">该用户暂无信用决定。</p>
    <article v-for="item in others" :key="item.id" class="history-item">
      <div><strong>决定 #{{ item.id }} · {{ creditState(item.state) }}</strong><span v-if="item.reviewRequired" class="module-state">需人工复核</span></div>
      <p class="preserve-text">{{ item.reason }}</p>
      <small>用户 #{{ item.userId }} · 依据事件 #{{ item.eventId }} · 经办人 #{{ item.actorId }} · {{ dueText(item.createdAt) }}{{ item.parentId ? ` · 复核原决定 #${item.parentId}` : '' }}</small>
      <div v-if="item.state === 'REVIEW'"><button class="secondary-button" :disabled="busy" @click="review = { id: item.id, state: 'CLEARED', reason: '' }">办理复核</button></div>
    </article>
  </section>
  <section v-else-if="hasRole('SYSTEM_ADMIN')" class="form-panel"><h2>查询他人信用</h2>
    <p class="field-help">系统管理员只能查看本人信用明细；他人明细仅领养管理员可见（验收用例 TC-21 的越权约束）。</p>
  </section>
  <section v-if="hasRole('ADOPTION_ADMIN')" class="form-panel"><h2>登记信用决定</h2>
    <p class="field-help">限制生效时会终止未结申请、取消预约并释放预留，但退养与回访入口继续保留。用户与版本取自上面的账号查询结果。</p>
    <p v-if="!target" class="field-help">先在上方按账号查询被登记的用户，编号和资料版本会自动带出。</p>
    <form v-else @submit.prevent="submit">
      <label>用户<input :value="`${target.nickname}（#${target.id}，v${target.version}）`" disabled /></label>
      <label>关联事实
        <select v-model="factKey" required>
          <option value="">{{ facts.length ? '选择该用户的退养单或回访' : '该用户没有可关联的事实，可选“无”' }}</option>
          <option value="none">无（不关联具体事实）</option>
          <option v-for="item in facts" :key="`${item.sourceType}:${item.sourceId}`" :value="`${item.sourceType}:${item.sourceId}`">{{ item.label }}</option>
        </select>
      </label>
      <label>判断依据<textarea v-model="decide.basis" required maxlength="500" rows="3" /></label>
      <label>结论<select v-model="decide.decision"><option value="LIMITED">限制领养资格</option><option value="CLEARED">解除限制</option></select></label>
      <button class="primary-button" :disabled="busy">提交决定</button>
    </form>
  </section>
  <section v-if="appeal.id" v-reveal="appeal.id" class="form-panel" aria-label="申请复核">
    <h2>申请复核 · 决定 #{{ appeal.id }}</h2>
    <p class="field-help">复核由领养管理员办理，结果会写回这条决定所在的事件链，不需要重新登记一条解除。</p>
    <form @submit.prevent="submitAppeal">
      <label>复核说明<textarea v-model="appeal.reason" required minlength="2" maxlength="500" rows="3" placeholder="例如：限制已经按要求整改，请复核。" /></label>
      <button class="primary-button" :disabled="busy">提交复核申请</button>
    </form>
  </section>
  <section v-if="review.id" v-reveal="review.id" class="form-panel" aria-label="办理复核">
    <h2>办理复核 · 决定 #{{ review.id }}</h2>
    <form @submit.prevent="submitReview">
      <label>复核结论<select v-model="review.state"><option value="CLEARED">解除限制</option><option value="LIMITED">维持限制</option></select></label>
      <label>复核说明<textarea v-model="review.reason" required maxlength="500" rows="3" /></label>
      <button class="primary-button" :disabled="busy">提交复核</button>
    </form>
  </section>
</template>
