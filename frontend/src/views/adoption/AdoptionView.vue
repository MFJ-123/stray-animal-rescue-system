<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { currentUser, errorText, hasRole, refreshMe } from '../../api/access'
import { ApiError } from '../../api/client'
import {
  parseAnimalCode, acknowledgeCondition, applicationStateLabel, confirmHandover, handoverQueue, myApplications,
  reviewApplication, reviewQueue, submitApplication, supplementApplication, withdrawApplication,
  type ApplicationView, type HandoverView,
} from '../../api/adoption'

const router = useRouter()
const busy = ref(false), error = ref(''), notice = ref('')
const isAdmin = computed(() => hasRole('ADOPTION_ADMIN'))
const tab = ref<'mine' | 'review' | 'handover'>('mine')

const initialCode = useRoute().query.animalCode
const form = reactive({ animalId: typeof initialCode === 'string' ? initialCode : '', material: '' })
const supplementing = ref<ApplicationView | null>(null)
const supplementText = ref('')
const reviewNote = ref<Record<string, string>>({})

const mine = ref<ApplicationView[]>([]), mineTotal = ref(0), minePage = ref(1)
const queue = ref<ApplicationView[]>([]), queueTotal = ref(0), queuePage = ref(1)
const handovers = ref<HandoverView[]>([]), handoverTotal = ref(0), handoverPage = ref(1)

async function action(work: () => Promise<void>) {
  busy.value = true; error.value = ''; notice.value = ''
  try { await work() }
  catch (e) {
    // 版本过期通常是因为管理员或另一方刚改过数据，自动重载当前页签，避免用户拿旧版本反复失败。
    if (e instanceof ApiError && ['VERSION_CONFLICT', 'CONDITION_VERSION_CONFLICT'].includes(e.code)) await refreshCurrent()
    error.value = e instanceof Error && !(e instanceof ApiError) ? e.message : errorText(e)
  } finally { busy.value = false }
}

async function refreshCurrent() {
  try {
    if (tab.value === 'mine') await loadMine()
    else if (tab.value === 'review') await loadQueue()
    else await loadHandovers()
  } catch { /* 刷新失败不覆盖原始错误提示 */ }
}

const fmt = (value: string | null) => value ? new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' }) : '—'

async function loadMine() {
  const result = (await myApplications('', minePage.value)).data
  mine.value = result.items; mineTotal.value = result.total
}
async function loadQueue() {
  if (!isAdmin.value) return
  const result = (await reviewQueue('', queuePage.value)).data
  queue.value = result.items; queueTotal.value = result.total
}
async function loadHandovers() {
  if (!isAdmin.value) return
  const result = (await handoverQueue(handoverPage.value)).data
  handovers.value = result.items; handoverTotal.value = result.total
}
async function load() {
  const user = await refreshMe()
  if (!user) {
    await router.push({ path: '/login', query: form.animalId ? { animalCode: form.animalId } : {} })
    return
  }
  if (isAdmin.value && !form.animalId) tab.value = 'review'
  await Promise.all([loadMine(), loadQueue(), loadHandovers()])
}

// 切页签时重新拉取，避免看到的还是上一次操作前的旧状态。
watch(tab, () => action(refreshCurrent))

const submit = () => action(async () => {
  const animalId = parseAnimalCode(form.animalId)
  if (!animalId) throw new Error('请填写动物档案编号，例如 A000001 或 1')
  const enteredCode = form.animalId.trim()
  try {
    await submitApplication(animalId, form.material.trim())
  } catch (failure) {
    if (failure instanceof ApiError && failure.code === 'ANIMAL_NOT_FOUND') {
      throw new ApiError('找不到档案编号 ' + enteredCode + '。请核对编号，或从待领养动物中选择。',
        failure.status, failure.code, failure.requestId, failure.data)
    }
    throw failure
  }
  form.material = ''; form.animalId = ''
  notice.value = '申请已提交，等待领养管理员审核。'
  await loadMine()
})

const startSupplement = (item: ApplicationView) => { supplementing.value = item; supplementText.value = item.material }
const saveSupplement = () => action(async () => {
  if (!supplementing.value) return
  await supplementApplication(supplementing.value.id, supplementText.value.trim(), supplementing.value.version)
  supplementing.value = null
  notice.value = '补充材料已保存。'
  await Promise.all([loadMine(), loadQueue()])
})
const withdraw = (item: ApplicationView) => action(async () => {
  await withdrawApplication(item.id, item.version)
  notice.value = '申请已撤回，预留（如有）已释放。'
  await Promise.all([loadMine(), loadQueue()])
})
const ack = (item: ApplicationView) => action(async () => {
  await acknowledgeCondition(item.id, item.conditionVersion)
  notice.value = '已确认当前版本的领养条件与承诺。'
  await loadMine()
})
const confirm = (item: ApplicationView) => action(async () => {
  if (!item.handoverId) throw new Error('该申请还没有交接记录')
  await confirmHandover(item.handoverId, 0)
  notice.value = '交接确认已记录；双方确认后生成领养记录。'
  await Promise.all([loadMine(), loadHandovers(), loadQueue()])
})
const review = (item: ApplicationView, decision: 'APPROVE' | 'REJECT' | 'NEED_INFO') => action(async () => {
  await reviewApplication(item.id, decision, reviewNote.value[item.id] || '', item.conditionVersion, item.version)
  reviewNote.value[item.id] = ''
  notice.value = decision === 'APPROVE' ? '已通过并创建 7 天预留。' : decision === 'REJECT' ? '已驳回。' : '已要求补充材料。'
  await Promise.all([loadQueue(), loadMine(), loadHandovers()])
})
const staffConfirm = (item: HandoverView) => action(async () => {
  await confirmHandover(item.id, item.version)
  notice.value = '管理员确认已记录；申请人确认后生成领养。'
  await Promise.all([loadHandovers(), loadQueue()])
})

onMounted(() => action(load))
</script>

<template>
  <section class="page-heading"><div><p class="eyebrow">领养申请</p><h1>领养申请与交接</h1>
    <p class="lead">提交申请、补充材料、等待审核与预留；预留 7 个自然日，到期自动释放。申请人和领养管理员分别确认交接后生成领养记录。</p></div></section>
  <ActionFeedback :error="error" :notice="notice" />

  <div class="tab-row">
    <button :class="{ active: tab === 'mine' }" @click="tab = 'mine'">我的申请</button>
    <button v-if="isAdmin" :class="{ active: tab === 'review' }" @click="tab = 'review'">待审核</button>
    <button v-if="isAdmin" :class="{ active: tab === 'handover' }" @click="tab = 'handover'">待交接</button>
  </div>

  <section v-if="tab === 'mine'">
    <div class="form-panel"><h2>提交领养申请</h2>
      <p class="field-help"><RouterLink class="text-link" to="/animals">从待领养动物中选择</RouterLink>，打开详情后可自动带入档案编号。也可以直接填写档案编号。</p>
      <form @submit.prevent="submit">
        <label>动物档案编号<input v-model="form.animalId" required maxlength="24" placeholder="例如 A000001 或 1" /></label>
        <label>申请说明<textarea v-model="form.material" required minlength="10" maxlength="1000" rows="4" placeholder="10 至 1000 字"></textarea></label>
        <button class="primary-button" :disabled="busy">提交申请</button>
      </form>
    </div>

    <div class="form-panel" v-if="supplementing" v-reveal="supplementing.id"><h2>补充材料 · 申请 #{{ supplementing.id }}</h2>
      <form @submit.prevent="saveSupplement">
        <label>申请说明<textarea v-model="supplementText" required minlength="10" maxlength="1000" rows="4"></textarea></label>
        <button class="primary-button" :disabled="busy">保存补充</button>
        <button type="button" :disabled="busy" @click="supplementing = null">取消</button>
      </form>
    </div>

    <h2 class="subheading">我的申请记录</h2>
    <p v-if="!mine.length" class="field-help">还没有提交过申请。</p>
    <article v-for="item in mine" :key="item.id" class="history-item">
      <div><strong>申请 #{{ item.id }} · 动物 {{ item.animalId }}</strong>
        <span class="module-state">{{ applicationStateLabel(item.state) }}</span></div>
      <p class="preserve-text">{{ item.material }}</p>
      <p v-if="item.decisionNote">审核意见：{{ item.decisionNote }}</p>
      <p v-if="item.reservationExpiresAt" class="field-help">预留到期：{{ fmt(item.reservationExpiresAt) }}</p>
      <p v-if="item.state === 'RESERVED'" class="field-help">条件版本 v{{ item.conditionVersion }}：{{ item.conditionAcknowledged ? '已确认' : '未确认' }}</p>
      <p v-if="item.state === 'RESERVED' && item.conditionText" class="preserve-text">{{ item.conditionText }}</p>
      <div class="action-row">
        <button v-if="['SUBMITTED','UNDER_REVIEW'].includes(item.state)" :disabled="busy" @click="startSupplement(item)">补充材料</button>
        <button v-if="['SUBMITTED','UNDER_REVIEW','RESERVED'].includes(item.state)" :disabled="busy" @click="withdraw(item)">撤回申请</button>
        <button v-if="item.state === 'RESERVED' && !item.conditionAcknowledged" :disabled="busy" @click="ack(item)">确认领养条件</button>
        <button v-if="item.state === 'RESERVED' && item.handoverId" :disabled="busy || !item.conditionAcknowledged" @click="confirm(item)">确认交接</button>
      </div>
      <small>提交于 {{ fmt(item.createdAt) }}</small>
    </article>
    <div class="pagination"><button :disabled="busy || minePage <= 1" @click="minePage--; action(loadMine)">上一页</button>
      <span>第 {{ minePage }} 页 · 共 {{ mineTotal }} 条</span>
      <button :disabled="busy || minePage * 20 >= mineTotal" @click="minePage++; action(loadMine)">下一页</button></div>
  </section>

  <section v-if="tab === 'review' && isAdmin">
    <h2 class="subheading">待审核申请</h2>
    <p v-if="!queue.length" class="field-help">当前没有待处理的申请。</p>
    <article v-for="item in queue" :key="item.id" class="history-item">
      <div><strong>申请 #{{ item.id }} · 动物 {{ item.animalId }} · {{ item.nickname }}</strong>
        <span class="module-state">{{ applicationStateLabel(item.state) }}</span></div>
      <p class="preserve-text">{{ item.material }}</p>
      <label>审核意见<input v-model="reviewNote[item.id]" maxlength="500" placeholder="驳回或要求补充时填写原因" /></label>
      <div class="action-row">
        <button class="primary-button" :disabled="busy || !['SUBMITTED','UNDER_REVIEW'].includes(item.state)" @click="review(item, 'APPROVE')">通过并预留</button>
        <button :disabled="busy || !['SUBMITTED','UNDER_REVIEW'].includes(item.state)" @click="review(item, 'NEED_INFO')">要求补充</button>
        <button :disabled="busy || !['SUBMITTED','UNDER_REVIEW'].includes(item.state)" @click="review(item, 'REJECT')">驳回</button>
      </div>
      <small>提交于 {{ fmt(item.createdAt) }}</small>
    </article>
    <div class="pagination"><button :disabled="busy || queuePage <= 1" @click="queuePage--; action(loadQueue)">上一页</button>
      <span>第 {{ queuePage }} 页 · 共 {{ queueTotal }} 条</span>
      <button :disabled="busy || queuePage * 20 >= queueTotal" @click="queuePage++; action(loadQueue)">下一页</button></div>
  </section>

  <section v-if="tab === 'handover' && isAdmin">
    <h2 class="subheading">待交接</h2>
    <p v-if="!handovers.length" class="field-help">当前没有待交接的领养。</p>
    <article v-for="item in handovers" :key="item.id" class="history-item">
      <div><strong>交接 #{{ item.id }} · 动物 {{ item.animalId }} · {{ item.nickname }}</strong>
        <span class="module-state">{{ item.state }}</span></div>
      <p class="field-help">申请人确认：{{ item.adopterConfirmed ? '已确认' : '未确认' }}；管理员确认：{{ item.staffConfirmed ? '已确认' : '未确认' }}</p>
      <p v-if="item.expiresAt" class="field-help">预留到期：{{ fmt(item.expiresAt) }}</p>
      <div class="action-row"><button class="primary-button" :disabled="busy || item.staffConfirmed" @click="staffConfirm(item)">管理员确认交接</button></div>
    </article>
    <div class="pagination"><button :disabled="busy || handoverPage <= 1" @click="handoverPage--; action(loadHandovers)">上一页</button>
      <span>第 {{ handoverPage }} 页 · 共 {{ handoverTotal }} 条</span>
      <button :disabled="busy || handoverPage * 20 >= handoverTotal" @click="handoverPage++; action(loadHandovers)">下一页</button></div>
  </section>
</template>
