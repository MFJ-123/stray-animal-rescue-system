<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { errorText, hasRole, refreshMe } from '../../api/access'
import {
  dueText, loadHistory, loadReturns, receiveCommand, returnCommand, returnState, withdrawCommand,
  type HistoryEntry, type ReturnCase,
} from '../../api/followup'

const state = ref(''), page = ref(1), total = ref(0), items = ref<ReturnCase[]>([])
const history = ref<HistoryEntry[]>([]), historyPage = ref(1), historyTotal = ref(0), animalId = ref('')
const busy = ref(false), error = ref(''), notice = ref('')
const form = ref({ adoptionId: '', reason: '' })
const receive = ref({ id: '', receiverId: '', basis: '' })
const withdraw = ref({ id: '', reason: '' })
let pending: ReturnType<typeof returnCommand> | ReturnType<typeof receiveCommand> | ReturnType<typeof withdrawCommand> | null = null

async function action(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true; error.value = ''; notice.value = ''
  try { await work() } catch (e) { error.value = errorText(e) } finally { busy.value = false }
}
async function load() {
  const data = await loadReturns(state.value, page.value)
  items.value = data.items; total.value = data.total
}
const search = () => action(async () => { page.value = 1; await load() })
const turn = (delta: number) => action(async () => { page.value += delta; await load() })
const lookup = () => action(async () => { historyPage.value = 1; await loadHistoryPage() })
async function loadHistoryPage() {
  const data = await loadHistory(animalId.value.trim(), historyPage.value)
  history.value = data.items; historyTotal.value = data.total
}
const historyTurn = (delta: number) => action(async () => { historyPage.value += delta; await loadHistoryPage() })

const submit = () => action(async () => {
  const id = Number(form.value.adoptionId)
  if (!Number.isSafeInteger(id) || id <= 0) throw new Error('请填写有效的领养编号')
  pending ??= returnCommand(id, form.value.reason.trim())
  await pending.submit()
  form.value = { adoptionId: '', reason: '' }; pending = null; notice.value = '退养申请已提交，等待管理员接回。'; await load()
})
const doReceive = () => action(async () => {
  const target = items.value.find(item => item.id === receive.value.id)
  if (!target) throw new Error('请选择待接回的退养记录')
  const receiver = Number(receive.value.receiverId)
  if (!Number.isSafeInteger(receiver) || receiver <= 0) throw new Error('请填写有效的新照护人编号')
  pending ??= receiveCommand(target.id, receiver, receive.value.basis.trim(), target.version)
  const result = await pending.submit()
  notice.value = `已完成接回：领养 #${result.data.adoptionId} 于接回时刻结束，动物转入照护中。`
  receive.value = { id: '', receiverId: '', basis: '' }; pending = null; await load()
})
const doWithdraw = () => action(async () => {
  const target = items.value.find(item => item.id === withdraw.value.id)
  if (!target) throw new Error('请选择待撤销的退养申请')
  pending ??= withdrawCommand(target.id, withdraw.value.reason.trim(), target.version)
  await pending.submit()
  withdraw.value = { id: '', reason: '' }; pending = null
  notice.value = '退养申请已撤销，领养关系继续有效。'
  await load()
})
onMounted(() => action(async () => { await refreshMe(); await load() }))
</script>
<template>
  <section class="page-heading"><div><p class="eyebrow">退养与回访</p><h1>退养与接回</h1><p class="lead">领养人提交退养申请；接回时同一事务内结束领养、转移照护并取消未结回访。</p></div></section>
  <p v-if="error" class="error-message" role="alert">{{ error }}</p><p v-if="notice" class="success-message" role="status">{{ notice }}</p>
  <section class="form-panel"><h2>提交退养申请</h2>
    <p class="field-help">待接回期间由原领养人继续负责；同一只动物同时只能有一份待处理申请。</p>
    <form @submit.prevent="submit">
      <label>领养编号<input v-model="form.adoptionId" inputmode="numeric" pattern="[1-9][0-9]*" required /></label>
      <label>退养原因<textarea v-model="form.reason" required maxlength="500" rows="3" placeholder="说明无法继续照护的原因，不超过 500 字。" /></label>
      <button class="primary-button" :disabled="busy">提交退养申请</button>
    </form>
  </section>
  <section class="form-panel"><h2>退养记录 <span class="module-state">共 {{ total }} 条</span></h2>
    <form class="audit-filters" @submit.prevent="search"><label>状态<select v-model="state" @change="search"><option value="">全部</option><option v-for="s in ['PENDING','RECEIVED','CANCELLED']" :key="s" :value="s">{{ returnState(s) }}</option></select></label></form>
    <p v-if="!items.length" class="field-help">当前没有可见的退养记录。</p>
    <article v-for="item in items" :key="item.id" class="history-item">
      <div><strong>退养 #{{ item.id }} · 领养 #{{ item.adoptionId }}</strong><span class="module-state">{{ returnState(item.state) }}</span></div>
      <p class="preserve-text">{{ item.reason }}</p>
      <small v-if="item.receivedAt">接回时间 {{ dueText(item.receivedAt) }} · 新照护人 #{{ item.receiverId }}</small>
      <div v-if="item.state === 'PENDING' && hasRole('ADOPTION_ADMIN')"><button class="secondary-button" :disabled="busy" @click="receive = { id: item.id, receiverId: '', basis: '' }">办理接回</button></div>
      <div v-if="item.state === 'PENDING'"><button class="secondary-button" :disabled="busy" @click="withdraw = { id: item.id, reason: '' }">撤销申请</button></div>
    </article>
    <div class="pagination"><button :disabled="busy || page <= 1" @click="turn(-1)">上一页</button><span>第 {{ page }} 页</span><button :disabled="busy || page * 20 >= total" @click="turn(1)">下一页</button></div>
  </section>
  <section v-if="hasRole('ADOPTION_ADMIN') && receive.id" class="form-panel" aria-label="办理接回">
    <h2>办理接回 · 退养 #{{ receive.id }}</h2>
    <p class="field-help">接回会结束当前领养、把动物转为照护中、取消该领养下未结回访；已完成回访保留。失败时整体回滚。</p>
    <form @submit.prevent="doReceive">
      <label>新照护人编号<input v-model="receive.receiverId" inputmode="numeric" pattern="[1-9][0-9]*" required /></label>
      <label>接回依据<textarea v-model="receive.basis" required maxlength="500" rows="3" placeholder="交接时间、地点与接收情况，不超过 500 字。" /></label>
      <button class="primary-button" :disabled="busy">确认接回</button>
    </form>
  </section>
  <section v-if="withdraw.id" class="form-panel" aria-label="撤销退养申请">
    <h2>撤销退养申请 · 退养 #{{ withdraw.id }}</h2>
    <p class="field-help">只有当前领养人能在实际接回之前撤销；撤销后申请保留为“已撤回”，领养关系继续有效。</p>
    <form @submit.prevent="doWithdraw">
      <label>撤销原因<textarea v-model="withdraw.reason" maxlength="500" rows="3" placeholder="例如已与救助站沟通继续照护，不超过 500 字。" /></label>
      <button class="secondary-button" :disabled="busy">确认撤销</button>
    </form>
  </section>
  <section class="form-panel"><h2>领养历史</h2>
    <p class="field-help">按动物编号查询全部领养轮次；未提供条件时返回当前账户可见的历史。公开页面隐去领养人昵称。</p>
    <form class="audit-filters" @submit.prevent="lookup"><label>动物编号<input v-model="animalId" inputmode="numeric" pattern="[1-9][0-9]*" /></label><button class="primary-button" :disabled="busy">查询历史</button></form>
    <p v-if="history.length" class="field-help">共 {{ historyTotal }} 条</p>
    <article v-for="entry in history" :key="entry.adoptionId" class="history-item">
      <div><strong>领养 #{{ entry.adoptionId }} · 动物 #{{ entry.animalId }} {{ entry.animalName }}</strong><span v-if="!entry.endedAt" class="module-state">进行中</span></div>
      <p>生效 {{ dueText(entry.effectiveAt) }} · 结束 {{ dueText(entry.endedAt) }}{{ entry.endReason ? ` · ${entry.endReason}` : '' }}{{ entry.adopterNickname ? ` · 领养人 ${entry.adopterNickname}` : '' }}</p>
    </article>
    <div v-if="history.length" class="pagination"><button :disabled="busy || historyPage <= 1" @click="historyTurn(-1)">上一页</button><span>第 {{ historyPage }} 页</span><button :disabled="busy || historyPage * 20 >= historyTotal" @click="historyTurn(1)">下一页</button></div>
  </section>
</template>
