<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import AttachmentUploader from '../../components/AttachmentUploader.vue'
import {
  addAnimalPhotos, addCareLog, animalStateLabel, archiveAnimal, cancelTransfer, careKindLabel, changePublication, conclusionLabel,
  confirmTransfer, createTransfer, getAnimal, keeperLabel, listBlockers, listCareLogs, listDeathReports, listEligibleKeepers, listTransfers,
  newRequestKey, photoUrl, publishAnimal, reportDeath, reviewDeath, sexLabel, transferStateLabel,
  type AnimalDetail, type Blocker, type CareLogItem, type DeathReportItem, type KeeperOption, type TransferItem,
} from '../../api/animalcare'
import { currentUser, errorText, hasRole } from '../../api/access'
import { ApiError } from '../../api/client'

const route = useRoute()
const router = useRouter()
const id = String(route.params.id)
const animal = ref<AnimalDetail | null>(null)
const logs = ref<CareLogItem[]>([])
const transfers = ref<TransferItem[]>([])
const reports = ref<DeathReportItem[]>([])
const blockers = ref<Blocker[] | null>(null)
const keepers = ref<KeeperOption[]>([])
const loadingKeepers = ref(false)
const loading = ref(true)
const busy = ref('')
const error = ref('')
const success = ref('')

const keys = reactive({
  photos: newRequestKey(), care: newRequestKey(), transfer: newRequestKey(), publish: newRequestKey(),
  death: newRequestKey(), review: newRequestKey(), archive: newRequestKey(),
})

const canManage = computed(() => hasRole('RESCUE_ADMIN'))
const canPublish = computed(() => hasRole('ADOPTION_ADMIN'))
const canReview = computed(() => hasRole('RESCUE_ADMIN') || hasRole('ADOPTION_ADMIN'))
const myId = computed(() => currentUser.value?.id || '')
const isArchived = computed(() => animal.value?.state === 'ARCHIVED')
const isDead = computed(() => animal.value?.deathConfirmed === true)
const pendingReports = computed(() => reports.value.filter(item => item.conclusion === 'PENDING'))
const myTransfers = computed(() => transfers.value.filter(item => item.state === 'PENDING'
  && (item.fromId === myId.value && !item.fromAt || item.toId === myId.value && !item.toAt)))

const careForm = reactive({ date: today(), kind: 'CARE', detail: '', source: '', replacesId: '' })
const carePhotos = ref<string[]>([])
const transferForm = reactive({ toId: '' })
const cancelReason = ref('')
const publishForm = reactive({ terms: '', traits: '', careNotes: '', publicPhotoIds: [] as string[] })
const statusForm = reactive({ reason: '' })
const deathForm = reactive({ occurredAt: nowLocal(), fact: '' })
const deathPhotos = ref<string[]>([])
const reviewForm = reactive({ reportId: '', decision: 'CONFIRMED', basis: '' })
const reviewPhotos = ref<string[]>([])
const archiveForm = reactive({ reason: '' })
const newPhotos = ref<string[]>([])
const addingPhotos = ref(false)

function today() {
  const now = new Date()
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
}
function nowLocal() {
  const now = new Date()
  now.setMinutes(now.getMinutes() - now.getTimezoneOffset())
  return now.toISOString().slice(0, 16)
}

async function load() {
  loading.value = true; error.value = ''
  try {
    animal.value = (await getAnimal(id)).data
    logs.value = (await listCareLogs(id)).data
    transfers.value = (await listTransfers(id)).data
    reports.value = (await listDeathReports(id)).data
    blockers.value = null
    if (canManage.value || canPublish.value) {
      try { blockers.value = (await listBlockers(id)).data.blockers } catch { blockers.value = null }
    }
    publishForm.terms = animal.value.terms || ''
    publishForm.traits = animal.value.publicTraits || ''
    publishForm.careNotes = animal.value.careNotes || ''
    publishForm.publicPhotoIds = [...(animal.value.publicPhotoIds || [])]
    reviewForm.reportId = pendingReports.value[0]?.id || ''
  } catch (failure) { error.value = errorText(failure) } finally { loading.value = false }
}

async function loadKeepers() {
  if (loadingKeepers.value || !canManage.value) return
  loadingKeepers.value = true
  try {
    keepers.value = (await listEligibleKeepers()).data
  } catch (failure) {
    keepers.value = []
    error.value = errorText(failure)
  } finally {
    if (!keepers.value.some(keeper => keeper.id === transferForm.toId)) transferForm.toId = ''
    loadingKeepers.value = false
  }
}

async function run(label: string, action: () => Promise<string>) {
  busy.value = label; error.value = ''; success.value = ''
  try { success.value = await action(); await load() }
  catch (failure) { error.value = failure instanceof ApiError ? errorText(failure) : (failure instanceof Error ? failure.message : '操作失败，请稍后重试') }
  finally { busy.value = '' }
}

const savePhotos = () => run('photos', async () => {
  if (!newPhotos.value.length) throw new Error('请先选择要补充的照片')
  await addAnimalPhotos(id, newPhotos.value, keys.photos)
  keys.photos = newRequestKey(); newPhotos.value = []; addingPhotos.value = false
  return '照片已补充'
})

const saveCare = () => run('care', async () => {
  if (careForm.detail.trim().length < 5) throw new Error('记录内容至少 5 个字')
  if (careForm.kind === 'VISIT' && careForm.source.trim().length < 2) throw new Error('就诊摘要必须注明资料来源')
  await addCareLog(id, {
    date: careForm.date, kind: careForm.kind, detail: careForm.detail, source: careForm.source,
    replacesId: careForm.replacesId || '', attachmentIds: carePhotos.value,
  }, keys.care)
  keys.care = newRequestKey(); careForm.detail = ''; careForm.source = ''; careForm.replacesId = ''; carePhotos.value = []
  return '照护记录已保存'
})

const saveTransfer = () => run('transfer', async () => {
  if (!transferForm.toId) throw new Error('请选择接收照护人')
  await createTransfer({ animalId: id, toId: transferForm.toId }, keys.transfer)
  keys.transfer = newRequestKey(); transferForm.toId = ''
  return '已发起照护交接，需双方分别确认后才转移责任'
})

const sign = (transfer: TransferItem) => run(`sign-${transfer.id}`, async () => {
  const result = await confirmTransfer(transfer.id, transfer.version, newRequestKey())
  return result.data.blocker || '交接已生效，照护责任已转给接收人'
})

const cancel = (transfer: TransferItem) => run(`cancel-${transfer.id}`, async () => {
  if (cancelReason.value.trim().length < 2) throw new Error('请填写取消原因')
  const result = await cancelTransfer(transfer.id, cancelReason.value.trim(), transfer.version, newRequestKey())
  cancelReason.value = ''
  return result.data.blocker || '交接已取消，当前照护人不变'
})

const savePublish = () => run('publish', async () => {
  if (publishForm.terms.trim().length < 20) throw new Error('领养条件至少 20 个字')
  if (publishForm.traits.trim().length < 5) throw new Error('性格观察至少 5 个字')
  if (publishForm.careNotes.trim().length < 5) throw new Error('照护说明至少 5 个字')
  if (!publishForm.publicPhotoIds.length) throw new Error('请选择至少 1 张公开照片（没有照片请先上传档案照片）')
  await publishAnimal(id, {
    terms: publishForm.terms, traits: publishForm.traits, careNotes: publishForm.careNotes,
    publicPhotoIds: publishForm.publicPhotoIds,
  }, animal.value!.version, keys.publish)
  keys.publish = newRequestKey()
  return '领养信息已发布，动物进入待领养'
})

const changeStatus = (action: 'PAUSE' | 'RESUME') => run(`status-${action}`, async () => {
  if (statusForm.reason.trim().length < 5) throw new Error('请填写至少 5 个字的操作原因')
  const result = await changePublication(id, { action, reason: statusForm.reason }, animal.value!.version, newRequestKey())
  statusForm.reason = ''
  return result.data.releasedReservation ? '已暂停展示，并通知领养模块释放预留' : (action === 'PAUSE' ? '已暂停展示' : '已恢复展示')
})

const saveDeath = () => run('death', async () => {
  if (deathForm.fact.trim().length < 10) throw new Error('事实说明至少 10 个字')
  await reportDeath(id, {
    occurredAt: new Date(deathForm.occurredAt).toISOString(), fact: deathForm.fact, attachmentIds: deathPhotos.value,
  }, keys.death)
  keys.death = newRequestKey(); deathForm.fact = ''; deathPhotos.value = []
  return '死亡报告已登记，等待核实；核实前不会阻止新的申请，但会标记待核实'
})

const saveReview = () => run('review', async () => {
  if (!reviewForm.reportId) throw new Error('请选择待核实的死亡报告')
  if (reviewForm.basis.trim().length < 10) throw new Error('核实依据至少 10 个字')
  const result = await reviewDeath(id, {
    reportId: reviewForm.reportId, decision: reviewForm.decision, basis: reviewForm.basis,
    attachmentIds: reviewPhotos.value,
  }, animal.value!.version, keys.review)
  keys.review = newRequestKey(); reviewForm.basis = ''; reviewPhotos.value = []
  if (!result.data.deathConfirmed) return '已核实为不成立，动物恢复正常流程'
  const blocked = result.data.blockers.map(item => item.description).join('；')
  return blocked ? `死亡已确认；仍有未结事项：${blocked}` : '死亡已确认，已立即停止新的发布、申请与交接'
})

const saveArchive = () => run('archive', async () => {
  if (archiveForm.reason.trim().length < 5) throw new Error('归档原因至少 5 个字')
  await archiveAnimal(id, archiveForm.reason, animal.value!.version, keys.archive)
  keys.archive = newRequestKey(); archiveForm.reason = ''
  return '动物档案已归档，历史记录仍可查询'
})

onMounted(async () => { await load(); await loadKeepers() })
</script>

<template>
  <section class="page-heading">
    <div>
      <RouterLink to="/animalcare" class="back-link">← 返回动物列表</RouterLink>
      <p class="eyebrow">{{ animal?.code || '动物档案' }}</p>
      <h1>{{ animal?.name || '加载中…' }}</h1>
      <p class="lead" v-if="animal">{{ animal.typeName }} · {{ sexLabel(animal.sex) }}<template v-if="animal.ageEstimate"> · {{ animal.ageEstimate }}</template> · 照护人 {{ animal.keeperName || '未指定' }}</p>
    </div>
    <div class="heading-side" v-if="animal">
      <RouterLink v-if="animal.state === 'AVAILABLE'" class="text-link" :to="{ path: '/animals/' + animal.id }">查看公开档案</RouterLink>
      <RouterLink v-if="animal.state === 'AVAILABLE'" class="text-link" :to="{ path: '/operations/reports', query: { objectType: 'ANIMAL', objectId: animal.id } }">举报公开档案</RouterLink>
      <span class="state-badge" :data-state="animal.state">{{ animalStateLabel(animal.state) }}</span>
      <span v-if="animal.deathPending" class="flag warn">死亡待核实</span>
      <span v-if="animal.deathConfirmed" class="flag danger">已确认死亡</span>
      <span class="version-label">资料版本 {{ animal.version }}</span>
    </div>
  </section>

  <ActionFeedback :error="error" :notice="success" />
  <p v-if="loading" class="muted">正在加载档案…</p>

  <template v-if="animal">
    <div class="detail-layout">
      <div class="main-column">
        <section class="form-panel">
          <div class="section-title-row"><h2>档案照片</h2><button v-if="canManage && !isArchived" class="link-button" type="button" @click="addingPhotos = !addingPhotos">{{ addingPhotos ? '收起' : '补充照片' }}</button></div>
          <div class="photo-grid">
            <figure v-for="photo in animal.photoIds" :key="photo"><img :src="photoUrl(photo)" alt="档案照片" loading="lazy" /></figure>
          </div>
          <p v-if="!animal.photoIds.length" class="empty-inline">暂无档案照片。</p>
          <div v-if="addingPhotos" class="inline-form">
            <AttachmentUploader v-model="newPhotos" :max="6" />
            <button class="primary-button" type="button" :disabled="busy === 'photos'" @click="savePhotos">{{ busy === 'photos' ? '保存中…' : '保存补充照片' }}</button>
          </div>
        </section>

        <section class="form-panel">
          <h2>基本信息</h2>
          <dl class="info-grid">
            <div><dt>档案编号</dt><dd>{{ animal.code }}</dd></div>
            <div><dt>类型</dt><dd>{{ animal.typeName }}</dd></div>
            <div><dt>性别</dt><dd>{{ sexLabel(animal.sex) }}</dd></div>
            <div><dt>出生日期</dt><dd>{{ animal.birthDate || '未知' }}</dd></div>
            <div><dt>估计年龄</dt><dd>{{ animal.ageEstimate || '未知' }}</dd></div>
            <div><dt>来源</dt><dd>{{ animal.source || '—' }}</dd></div>
          </dl>
          <p class="preserve-text traits">{{ animal.traits || '暂无外观与观察记录' }}</p>
          <p v-if="animal.archivedAt" class="archive-note">归档于 {{ animal.archivedAt }}，原因：{{ animal.archiveReason }}</p>
        </section>

        <section class="form-panel">
          <div class="section-title-row"><h2>照护与就诊记录</h2><span class="muted">共 {{ logs.length }} 条</span></div>
          <p v-if="!logs.length" class="empty-inline">还没有记录。</p>
          <ul class="timeline">
            <li v-for="log in logs" :key="log.id">
              <div class="timeline-head"><span class="kind">{{ careKindLabel(log.kind) }}</span><time>{{ log.date }}</time><span class="muted">{{ log.authorName }}</span></div>
              <p class="preserve-text">{{ log.detail }}</p>
              <p v-if="log.source" class="source">资料来源：{{ log.source }}</p>
              <p v-if="log.replacesId" class="source">更正了记录 #{{ log.replacesId }}</p>
              <p v-for="(attachmentId, index) in log.attachmentIds" :key="attachmentId">
                <a :href="photoUrl(attachmentId)" target="_blank" rel="noopener">查看附件 {{ index + 1 }}</a>
              </p>
            </li>
          </ul>
          <form v-if="!isDead && !isArchived" class="sub-form" @submit.prevent="saveCare">
            <h3>追加记录</h3>
            <div class="form-grid">
              <label>日期<input v-model="careForm.date" type="date" :max="today()" /></label>
              <label>类型<select v-model="careForm.kind"><option value="CARE">照护观察</option><option value="VISIT">就诊摘要</option></select></label>
              <label>更正记录（可选）<select v-model="careForm.replacesId"><option value="">不更正</option><option v-for="log in logs" :key="log.id" :value="log.id">#{{ log.id }} {{ log.date }}</option></select></label>
            </div>
            <label>记录内容<textarea v-model="careForm.detail" rows="3" maxlength="500" placeholder="进食、精神、用药、就诊结论等"></textarea></label>
            <label>资料来源<input v-model="careForm.source" maxlength="500" :placeholder="careForm.kind === 'VISIT' ? '必填：医院、单据编号或经手人' : '可选'" /></label>
            <div class="field-block"><span class="field-title">附加图片（可选）</span><AttachmentUploader v-model="carePhotos" :max="6" /></div>
            <button class="primary-button" type="submit" :disabled="busy === 'care'">{{ busy === 'care' ? '保存中…' : '保存记录' }}</button>
          </form>
        </section>

        <section class="form-panel">
          <div class="section-title-row"><h2>照护交接</h2><span class="muted">双方分别确认后责任才转移</span></div>
          <p v-if="!transfers.length" class="empty-inline">暂无交接记录，当前照护人：{{ animal.keeperName || '未指定' }}。</p>
          <ul class="record-list">
            <li v-for="item in transfers" :key="item.id">
              <div class="record-head">
                <span>{{ item.fromName }} → {{ item.toName }}</span>
                <span class="state-badge" :data-state="item.state">{{ transferStateLabel(item.state) }}</span>
              </div>
              <p class="muted">发起 {{ item.createdAt }}<template v-if="item.overdue"> · 已超过 48 小时未完成</template></p>
              <p>发起方确认：{{ item.fromAt || '未确认' }} · 接收方确认：{{ item.toAt || '未确认' }}</p>
              <button v-if="myTransfers.some(t => t.id === item.id)" class="secondary-button" type="button" :disabled="busy === `sign-${item.id}`" @click="sign(item)">
                {{ busy === `sign-${item.id}` ? '确认中…' : '我确认这次交接' }}
              </button>
              <form v-if="canManage && item.state === 'PENDING'" class="inline-form" @submit.prevent="cancel(item)">
                <label>取消原因<input v-model="cancelReason" maxlength="200" placeholder="必填，说明取消原因" /></label>
                <button class="secondary-button" type="submit" :disabled="busy === `cancel-${item.id}`">
                  {{ busy === `cancel-${item.id}` ? '取消中…' : '取消这次交接' }}
                </button>
              </form>
            </li>
          </ul>
          <form v-if="canManage && !isDead && !isArchived && ['CARE', 'PAUSED', 'AVAILABLE'].includes(animal.state) && !transfers.some(t => t.state === 'PENDING')" class="sub-form" @submit.prevent="saveTransfer">
            <h3>发起交接</h3>
            <div class="form-grid">
              <label>接收照护人
                <select v-model="transferForm.toId" @focus="loadKeepers">
                  <option value="">{{ loadingKeepers && !keepers.length ? '正在读取照护人…' : '请选择' }}</option>
                  <option v-for="keeper in keepers" :key="keeper.id" :value="keeper.id">{{ keeperLabel(keeper) }}</option>
                </select>
              </label>
            </div>
            <p class="field-help">发起后需原照护人与接收人分别确认；只有一方确认不会改变照护责任。</p>
            <button class="primary-button" type="submit" :disabled="busy === 'transfer' || loadingKeepers">{{ busy === 'transfer' ? '提交中…' : '发起交接' }}</button>
          </form>
        </section>

        <section class="form-panel">
          <div class="section-title-row"><h2>领养信息发布</h2><span class="muted" v-if="animal.termsVersion">当前条件版本 R{{ animal.termsVersion }}</span></div>
          <div v-if="animal.termsVersion" class="publication">
            <p class="preserve-text">{{ animal.terms }}</p>
            <p class="muted">性格观察：{{ animal.publicTraits }}</p>
            <p class="muted">照护说明：{{ animal.careNotes }}</p>
            <p class="muted">发布于 {{ animal.publishedAt }}</p>
          </div>
          <p v-else class="empty-inline">尚未发布领养信息。</p>
          <div v-if="canPublish && !isDead && !isArchived && ['CARE', 'PAUSED'].includes(animal.state)" class="sub-form">
            <h3>{{ animal.state === 'PAUSED' ? '恢复展示' : '发布或更新领养信息' }}</h3>
            <label>领养条件<textarea v-model="publishForm.terms" rows="4" maxlength="2000" placeholder="住房、绝育、疫苗、回访等要求，至少 20 字"></textarea></label>
            <div class="form-grid">
              <label>性格观察<input v-model="publishForm.traits" maxlength="500" placeholder="至少 5 个字" /></label>
              <label>照护说明<input v-model="publishForm.careNotes" maxlength="500" placeholder="至少 5 个字" /></label>
            </div>
            <div class="field-block">
              <span class="field-title">公开照片（从档案照片选择）</span>
              <div class="photo-picker">
                <label v-for="photo in animal.photoIds" :key="photo" class="photo-choice">
                  <input v-model="publishForm.publicPhotoIds" type="checkbox" :value="photo" />
                  <img :src="photoUrl(photo)" alt="档案照片" loading="lazy" />
                </label>
              </div>
            </div>
            <button class="primary-button" type="button" :disabled="busy === 'publish'" @click="savePublish">{{ busy === 'publish' ? '提交中…' : '保存并发布' }}</button>
          </div>
          <div v-if="canPublish && !isDead && !isArchived && ['AVAILABLE', 'RESERVED', 'PAUSED'].includes(animal.state)" class="sub-form">
            <h3>暂停展示</h3>
            <label>操作原因<input v-model="statusForm.reason" maxlength="200" placeholder="至少 5 个字；若已预留会通知领养模块释放" /></label>
            <div class="button-row">
              <button class="secondary-button" type="button" :disabled="busy === 'status-PAUSE'" @click="changeStatus('PAUSE')">暂停展示</button>
              <button v-if="animal.state === 'PAUSED'" class="secondary-button" type="button" :disabled="busy === 'status-RESUME'" @click="changeStatus('RESUME')">恢复展示</button>
            </div>
          </div>
        </section>

        <section class="form-panel">
          <div class="section-title-row"><h2>死亡报告与核实</h2><span class="muted">确认死亡后立即阻止新的发布、申请与交接</span></div>
          <p v-if="!reports.length" class="empty-inline">暂无死亡报告。</p>
          <ul class="record-list">
            <li v-for="report in reports" :key="report.id">
              <div class="record-head"><span>{{ report.reporterName }} · {{ report.occurredAt }}</span><span class="state-badge" :data-state="report.conclusion">{{ conclusionLabel(report.conclusion) }}</span></div>
              <p class="preserve-text">{{ report.fact }}</p>
              <p v-if="report.basis" class="muted">核实依据：{{ report.basis }}（{{ report.reviewerName }}，{{ report.reviewedAt }}）</p>
            </li>
          </ul>
          <form v-if="!isDead && !isArchived" class="sub-form" @submit.prevent="saveDeath">
            <h3>登记死亡报告</h3>
            <div class="form-grid">
              <label>死亡发生时间<input v-model="deathForm.occurredAt" type="datetime-local" /></label>
            </div>
            <label>事实说明<textarea v-model="deathForm.fact" rows="3" maxlength="500" placeholder="发现时间、地点、经过与见证人，至少 10 字"></textarea></label>
            <div class="field-block"><span class="field-title">依据附件（可选）</span><AttachmentUploader v-model="deathPhotos" :max="4" /></div>
            <button class="primary-button" type="submit" :disabled="busy === 'death'">{{ busy === 'death' ? '提交中…' : '提交死亡报告' }}</button>
          </form>
          <form v-if="canReview && pendingReports.length" class="sub-form" @submit.prevent="saveReview">
            <h3>核实死亡报告</h3>
            <div class="form-grid">
              <label>待核实报告<select v-model="reviewForm.reportId"><option v-for="report in pendingReports" :key="report.id" :value="report.id">#{{ report.id }} {{ report.occurredAt }}</option></select></label>
              <label>核实结论<select v-model="reviewForm.decision"><option value="CONFIRMED">死亡成立</option><option value="REJECTED">不成立</option></select></label>
            </div>
            <label>核实依据<textarea v-model="reviewForm.basis" rows="3" maxlength="500" placeholder="走访、照片、兽医证明等，至少 10 字"></textarea></label>
            <div class="field-block"><span class="field-title">核实附件（可选）</span><AttachmentUploader v-model="reviewPhotos" :max="4" /></div>
            <button class="primary-button" type="submit" :disabled="busy === 'review'">{{ busy === 'review' ? '提交中…' : '提交核实结论' }}</button>
          </form>
        </section>

        <section class="form-panel">
          <div class="section-title-row"><h2>归档</h2><span class="muted">归档前先处理未结业务</span></div>
          <div v-if="isArchived" class="success-message">该档案已于 {{ animal.archivedAt }} 归档，原因：{{ animal.archiveReason }}</div>
          <template v-else>
            <div class="blocker-box">
              <p class="field-title">未结业务检查</p>
              <p v-if="blockers === null" class="muted">当前账号无权查看或检查尚未完成。</p>
              <p v-else-if="!blockers.length" class="ok-text">没有未结业务，可以归档。</p>
              <ul v-else><li v-for="blocker in blockers" :key="`${blocker.type}-${blocker.objectId}`">{{ blocker.description }}（{{ blocker.type }} #{{ blocker.objectId }}）</li></ul>
            </div>
            <form v-if="canManage || canPublish" class="sub-form" @submit.prevent="saveArchive">
              <label>归档原因<input v-model="archiveForm.reason" maxlength="200" placeholder="至少 5 个字" /></label>
              <button class="primary-button" type="submit" :disabled="busy === 'archive' || (blockers !== null && blockers.length > 0)">{{ busy === 'archive' ? '归档中…' : '确认归档' }}</button>
            </form>
          </template>
        </section>
      </div>

      <aside class="side-column">
        <section class="form-panel">
          <h2>当前状态</h2>
          <p class="side-state">{{ animalStateLabel(animal.state) }}</p>
          <p class="muted">照护人：{{ animal.keeperName || '未指定' }}</p>
          <p class="muted">资料版本：{{ animal.version }}</p>
          <p class="muted">建档：{{ animal.createdAt }}</p>
          <p class="muted">更新：{{ animal.updatedAt }}</p>
        </section>
        <section class="form-panel">
          <h2>公开预览</h2>
          <p class="muted">公众只能看到已发布且未确认死亡的动物。</p>
          <RouterLink v-if="animal.state === 'AVAILABLE'" :to="`/animals/${animal.id}`" class="text-link">查看公开页面 →</RouterLink>
          <p v-else class="muted">当前不在公开列表。</p>
        </section>
      </aside>
    </div>
  </template>
</template>

<style scoped>
.back-link{display:inline-block;margin-bottom:14px;color:var(--green);font-size:12px}
.heading-side{display:flex;align-items:center;gap:10px;flex-wrap:wrap}
.flag{font-size:11px;border-radius:5px;padding:3px 8px;border:1px solid}
.flag.warn{color:#8a5a12;background:#fdf3df;border-color:#ecd7ad}
.flag.danger{color:#8e3f2c;background:#fff1ec;border-color:#f1cbbb}
.state-badge{font-size:11px;border-radius:999px;padding:3px 10px;background:#eef4ef;color:#315b47}
.state-badge[data-state="AVAILABLE"]{background:#e8f3ea;color:#1f6b3f}
.state-badge[data-state="RESERVED"]{background:#fdf3df;color:#8a5a12}
.state-badge[data-state="ADOPTED"]{background:#e8eef7;color:#2c4a77}
.state-badge[data-state="PAUSED"]{background:#f5f1e6;color:#7d6a3a}
.state-badge[data-state="ARCHIVED"]{background:#f0f0ef;color:#6b6b66}
.state-badge[data-state="CONFIRMED"]{background:#fff1ec;color:#8e3f2c}
.state-badge[data-state="REJECTED"]{background:#f0f0ef;color:#6b6b66}
.detail-layout{display:grid;grid-template-columns:minmax(0,1fr) 260px;gap:20px;align-items:start}
.main-column{min-width:0}
.side-column{position:sticky;top:20px}
.side-state{font-size:20px;color:var(--green);margin:6px 0 10px}
.info-grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:14px;margin:0}
.info-grid div{background:#f7faf7;border:1px solid #e6eee8;border-radius:8px;padding:10px 12px}
dt{font-size:11px;color:var(--muted)}
dd{margin:4px 0 0;font-size:13px;overflow-wrap:anywhere}
.traits{margin-top:16px;color:#405a4d;font-size:13px}
.archive-note{margin-top:14px;background:#f0f0ef;border-radius:8px;padding:12px;font-size:12px;color:#5f5f5a}
.timeline{list-style:none;margin:14px 0 0;padding:0}
.timeline li{border-left:2px solid #d9e6dd;padding:0 0 18px 16px;position:relative}
.timeline li::before{content:"";position:absolute;left:-6px;top:4px;width:10px;height:10px;border-radius:50%;background:#7da58f;border:2px solid #fff}
.timeline-head{display:flex;gap:12px;align-items:center;font-size:12px;color:var(--muted);flex-wrap:wrap}
.kind{background:#eaf2ed;color:#315b47;border-radius:5px;padding:1px 7px;font-size:11px}
.timeline p{margin:8px 0 0;font-size:13px}
.source{color:var(--muted);font-size:11px}
.record-list{list-style:none;margin:14px 0 0;padding:0}
.record-list li{border-bottom:1px solid var(--line);padding:12px 0;font-size:13px}
.record-head{display:flex;justify-content:space-between;gap:12px;align-items:center;flex-wrap:wrap}
.record-list p{margin:6px 0 0}
.sub-form{margin-top:22px;border-top:1px dashed #dbe5de;padding-top:18px}
.sub-form h3{margin-bottom:10px}
.form-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 18px}
.field-block{margin:16px 0}
.field-title{display:block;font-size:12px;color:#405a4d;margin-bottom:8px}
.empty-inline{color:var(--muted);font-size:12px;margin-top:12px}
.photo-picker{display:flex;gap:8px;flex-wrap:wrap}
.photo-choice{position:relative;width:86px;height:86px;border:1px solid var(--line);border-radius:8px;overflow:hidden;display:block}
.photo-choice input{position:absolute;top:5px;left:5px;z-index:2;width:auto}
.photo-choice img{width:100%;height:100%;object-fit:cover;display:block}
.blocker-box{background:#fafcfa;border:1px solid #e1e8e3;border-radius:8px;padding:14px;margin-top:10px}
.blocker-box ul{margin:8px 0 0;padding-left:18px;color:#8e3f2c;font-size:12px}
.ok-text{color:#225942;font-size:12px}
.photo-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(96px,1fr));gap:8px;margin-top:12px}
.photo-grid figure{margin:0;aspect-ratio:1;border-radius:8px;overflow:hidden;border:1px solid var(--line);background:#f7faf7}
.photo-grid img{width:100%;height:100%;object-fit:cover;display:block}
.publication p{margin:6px 0;font-size:13px}
.button-row{display:flex;gap:10px;flex-wrap:wrap;margin-top:6px}
.inline-form{margin-top:14px;border-top:1px dashed #dbe5de;padding-top:14px}
@media(max-width:1100px){.detail-layout{grid-template-columns:minmax(0,1fr)}.side-column{position:static}.info-grid{grid-template-columns:repeat(2,minmax(0,1fr))}}
@media(max-width:700px){.info-grid{grid-template-columns:minmax(0,1fr)}.form-grid{grid-template-columns:minmax(0,1fr)}.page-heading{display:block}.heading-side{margin-top:12px}.photo-picker .photo-choice{width:72px;height:72px}}
</style>
