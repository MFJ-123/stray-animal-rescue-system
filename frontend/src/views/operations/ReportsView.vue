<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { errorText, hasRole, refreshMe } from '../../api/access'
import { loadReports, reportState, resolutionLabel, resolveReport, submitReport, type Report } from '../../api/notice'
import { kindLabel } from '../../api/followup'
import { displayTime } from '../../api/operations'

const state = ref(''), page = ref(1), total = ref(0), items = ref<Report[]>([])
const busy = ref(false), error = ref(''), notice = ref('')
const form = ref({ objectType: 'ANIMAL', objectId: '', kind: 'OTHER', detail: '' })
const route = useRoute()
const target = computed(() => {
  const { objectType, objectId } = route.query
  if ((objectType !== 'ANIMAL' && objectType !== 'CLUE') || typeof objectId !== 'string' || !/^[1-9]\d*$/.test(objectId)) return null
  return { objectType, objectId }
})
watch(target, value => {
  form.value = { objectType: value?.objectType || 'ANIMAL', objectId: value?.objectId || '', kind: 'OTHER', detail: '' }
}, { immediate: true })
const resolve = ref({ id: '', resolution: 'KEEP' as 'KEEP' | 'HIDE', reason: '', version: '' })
async function action(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true; error.value = ''; notice.value = ''
  try { await work() } catch (e) { error.value = errorText(e) } finally { busy.value = false }
}
async function load() { const data = await loadReports(state.value, page.value); items.value = data.items; total.value = data.total }
const search = () => action(async () => { page.value = 1; await load() })
const turn = (delta: number) => action(async () => { page.value += delta; await load() })
const submit = () => action(async () => {
  const objectId = Number(form.value.objectId)
  if (!Number.isSafeInteger(objectId) || objectId <= 0) throw new Error('请填写有效的对象编号')
  const result = await submitReport(form.value.objectType.trim().toUpperCase(), objectId, form.value.kind, form.value.detail.trim())
  form.value = { objectType: target.value?.objectType || 'ANIMAL', objectId: target.value?.objectId || '', kind: 'OTHER', detail: '' }
  notice.value = `举报 #${result.id} 已受理，由系统管理员处置。`; await load()
})
const submitResolve = () => action(async () => {
  const target = items.value.find(item => item.id === resolve.value.id)
  if (!target) throw new Error('请选择待处置的举报')
  const version = Number(resolve.value.version)
  if (!Number.isSafeInteger(version) || version < 0) throw new Error('请填写有效的举报版本号')
  const result = await resolveReport(target.id, resolve.value.resolution, resolve.value.reason.trim(), version)
  notice.value = `举报 #${result.id} 已处置：${resolutionLabel(result.resolution)}。`
  resolve.value = { id: '', resolution: 'KEEP', reason: '', version: '' }; await load()
})
onMounted(() => action(async () => { await refreshMe(); await load() }))
</script>
<template>
  <section class="page-heading"><div><p class="eyebrow">消息与运营</p><h1>内容举报</h1><p class="lead">只受理公开内容的举报；处置只改变公开可见性，源任务与处理依据继续保留。</p></div></section>
  <ActionFeedback :error="error" :notice="notice" />
  <section class="form-panel"><h2>提交举报</h2>
    <form @submit.prevent="submit">
      <p v-if="target" class="report-target">举报对象 · {{ target.objectType === 'ANIMAL' ? '动物档案 A' + target.objectId.padStart(6, '0') : '救助线索 #' + target.objectId }} <RouterLink :to="target.objectType === 'ANIMAL' ? '/animals/' + target.objectId : { path: '/clue', query: { clueId: target.objectId } }">查看原内容 →</RouterLink></p>
      <template v-else><label>对象类型<select v-model="form.objectType"><option value="ANIMAL">公开领养页面</option><option value="CLUE">公开救助线索</option></select></label>
      <label>对象编号<input v-model="form.objectId" inputmode="numeric" pattern="[1-9][0-9]*" required /></label></template>
      <label>举报类型<select v-model="form.kind"><option v-for="kind in ['SPAM','ABUSE','PRIVACY','FALSE','OTHER']" :key="kind" :value="kind">{{ kindLabel(kind) }}</option></select></label>
      <label>举报说明<textarea v-model="form.detail" required maxlength="500" rows="3" placeholder="说明问题所在，不超过 500 字；请勿填写联系方式。" /></label>
      <button class="primary-button" :disabled="busy">提交举报</button>
    </form>
  </section>
  <section class="form-panel"><h2>举报记录 <span class="module-state">共 {{ total }} 条</span></h2>
    <form class="audit-filters" @submit.prevent="search"><label>状态<select v-model="state" @change="search"><option value="">全部</option><option value="PENDING">待处置</option><option value="RESOLVED">已处置</option></select></label></form>
    <p v-if="!items.length" class="field-help">当前没有可见的举报。</p>
    <article v-for="item in items" :key="item.id" class="history-item">
      <div><strong>举报 #{{ item.id }} · {{ kindLabel(item.kind) }}</strong><span class="module-state">{{ reportState(item.state) }}</span></div>
      <p class="preserve-text">{{ item.detail }}</p>
      <small>{{ item.objectType }} #{{ item.objectId }} · 提交人 #{{ item.reporterId }} · {{ displayTime(item.createdAt) }} · 处置 {{ resolutionLabel(item.resolution) }}</small>
      <p v-if="item.reason" class="preserve-text">处置说明：{{ item.reason }}</p>
      <div v-if="item.state === 'PENDING' && hasRole('SYSTEM_ADMIN')"><button class="secondary-button" :disabled="busy" @click="resolve = { id: item.id, resolution: 'KEEP', reason: '', version: String(item.version) }">处置举报</button></div>
    </article>
    <div class="pagination"><button :disabled="busy || page <= 1" @click="turn(-1)">上一页</button><span>第 {{ page }} 页</span><button :disabled="busy || page * 20 >= total" @click="turn(1)">下一页</button></div>
  </section>
  <section v-if="resolve.id" v-reveal="resolve.id" class="form-panel" aria-label="处置举报">
    <h2>处置举报 #{{ resolve.id }}</h2>
    <form @submit.prevent="submitResolve">
      <label>处置结论<select v-model="resolve.resolution"><option value="KEEP">保留公开</option><option value="HIDE">隐藏公开</option></select></label>
      <label>处置说明<textarea v-model="resolve.reason" required maxlength="500" rows="3" /></label>
      <label>举报版本号<input v-model="resolve.version" inputmode="numeric" pattern="[0-9]*" required /></label>
      <p class="field-help">隐藏公开需对应内容模块支持可见性回落；未接入时本操作会提示暂不可用，举报保持待处置。</p>
      <button class="primary-button" :disabled="busy">提交处置</button>
    </form>
  </section>
</template>
