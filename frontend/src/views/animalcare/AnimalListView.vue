<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { RouterLink } from 'vue-router'
import AttachmentUploader from '../../components/AttachmentUploader.vue'
import {
  animalStateLabel, animalTypes, createAnimal, keeperLabel, listAnimals, listEligibleKeepers, newRequestKey, sexLabel,
  type AnimalSummary, type AnimalType, type KeeperOption,
} from '../../api/animalcare'
import { errorText, hasRole, type Page } from '../../api/access'

const types = ref<AnimalType[]>([])
const data = ref<Page<AnimalSummary>>({ items: [], total: 0, page: 1, pageSize: 12 })
const filters = reactive({ state: '', typeId: '', keyword: '', includeArchived: false })
const page = ref(1)
const pageSize = 12
const loading = ref(false)
const error = ref('')
const success = ref('')

const showForm = ref(false)
const keepers = ref<KeeperOption[]>([])
const loadingKeepers = ref(false)
const saving = ref(false)
const formKey = ref('')
const form = reactive({ typeId: '', name: '', sex: 'UNKNOWN', birthDate: '', ageEstimate: '', traits: '', source: '', region: '', keeperId: '' })
const photoIds = ref<string[]>([])

const canManage = computed(() => hasRole('RESCUE_ADMIN'))
const totalPages = computed(() => Math.max(1, Math.ceil(data.value.total / pageSize)))

async function load() {
  loading.value = true; error.value = ''
  try {
    data.value = (await listAnimals({
      state: filters.state, typeId: filters.typeId, keyword: filters.keyword,
      includeArchived: filters.includeArchived, page: page.value, pageSize,
    })).data
  } catch (failure) { error.value = errorText(failure) } finally { loading.value = false }
}

function search() { page.value = 1; load() }

async function openForm() {
  error.value = ''; success.value = ''
  showForm.value = true
  formKey.value = newRequestKey()
  if (!types.value.length) {
    try { types.value = (await animalTypes()).data } catch (failure) { error.value = errorText(failure) }
  }
  await loadKeepers()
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
    if (!keepers.value.some(keeper => keeper.id === form.keeperId)) form.keeperId = ''
    loadingKeepers.value = false
  }
}

async function submit() {
  if (!form.typeId) { error.value = '请选择动物类型'; return }
  if (!form.name.trim()) { error.value = '请填写档案称呼'; return }
  if (form.traits.trim().length < 2) { error.value = '请填写外观与观察'; return }
  if (!form.source.trim()) { error.value = '请填写来源'; return }
  if (!form.keeperId) { error.value = '请选择照护责任人'; return }
  if (!photoIds.value.length) { error.value = '请至少上传 1 张照片'; return }
  saving.value = true; error.value = ''
  try {
    const result = await createAnimal({
      typeId: form.typeId, name: form.name, sex: form.sex, birthDate: form.birthDate || null,
      ageEstimate: form.ageEstimate, traits: form.traits, source: form.source, keeperId: form.keeperId,
      region: form.region,
      attachmentIds: photoIds.value,
    }, formKey.value)
    success.value = `档案 ${result.data.code} 已建立，当前状态：照护中`
    showForm.value = false
    form.typeId = ''; form.name = ''; form.sex = 'UNKNOWN'; form.birthDate = ''; form.ageEstimate = ''
    form.traits = ''; form.source = ''; form.region = ''; form.keeperId = ''; photoIds.value = []
    page.value = 1; await load()
  } catch (failure) { error.value = errorText(failure) } finally { saving.value = false }
}

onMounted(async () => {
  try { types.value = (await animalTypes()).data } catch { types.value = [] }
  await load()
})
</script>

<template>
  <section class="page-heading">
    <div>
      <p class="eyebrow">业务模块 04 · C</p>
      <h1>动物档案与照护</h1>
      <p v-if="canManage" class="lead">建立动物档案、记录照护与就诊、办理双方确认的照护交接，并维护领养信息与归档。</p>
      <p v-else-if="hasRole('ADOPTION_ADMIN')" class="lead">查看动物档案与领养发布信息。</p>
      <p v-else class="lead">这里列出当前由你负责照护的动物，点击档案可查看照护记录。</p>
    </div>
    <button v-if="canManage" class="primary-button" type="button" @click="openForm">建立动物档案 <span>＋</span></button>
  </section>

  <ActionFeedback :error="error" :notice="success" />

  <section v-if="showForm" v-reveal="showForm" class="form-panel">
    <h2>新建动物档案</h2>
    <div class="form-grid">
      <label>动物类型
        <select v-model="form.typeId"><option value="">请选择</option><option v-for="type in types" :key="type.id" :value="type.id">{{ type.name }}</option></select>
      </label>
      <label>档案称呼<input v-model="form.name" maxlength="80" placeholder="例如：小黑" /></label>
      <label>性别<select v-model="form.sex"><option value="UNKNOWN">未知</option><option value="MALE">公</option><option value="FEMALE">母</option></select></label>
      <label>出生日期（可选）<input v-model="form.birthDate" type="date" /></label>
      <label>估计年龄<input v-model="form.ageEstimate" maxlength="80" placeholder="例如：约 2 岁" /></label>
      <label>当前照护人
        <select v-model="form.keeperId" @focus="loadKeepers">
          <option value="">{{ loadingKeepers && !keepers.length ? '正在读取照护人…' : '请选择' }}</option>
          <option v-for="keeper in keepers" :key="keeper.id" :value="keeper.id">{{ keeperLabel(keeper) }}</option>
        </select>
      </label>
    </div>
    <label>来源<input v-model="form.source" maxlength="200" placeholder="发现地点、救助人或移交方式" /></label>
    <label>公开区域（可选）<input v-model="form.region" maxlength="32" placeholder="填写区或街道名称" /></label>
    <label>外观与观察<textarea v-model="form.traits" rows="3" maxlength="500" placeholder="毛色、体型、性格等可见特征"></textarea></label>
    <div class="field-block">
      <span class="field-title">档案照片</span>
      <AttachmentUploader v-model="photoIds" :max="6" />
    </div>
    <div class="form-actions">
      <button class="primary-button" type="button" :disabled="saving || loadingKeepers" @click="submit">{{ saving ? '提交中…' : '保存档案' }}</button>
      <button class="secondary-button" type="button" @click="showForm = false">取消</button>
    </div>
  </section>

  <section class="form-panel">
    <div class="toolbar">
      <label>状态<select v-model="filters.state"><option value="">全部</option><option value="CARE">照护中</option><option value="AVAILABLE">待领养</option><option value="RESERVED">已预留</option><option value="ADOPTED">已领养</option><option value="PAUSED">已暂停</option><option value="ARCHIVED">已归档</option></select></label>
      <label>类型<select v-model="filters.typeId"><option value="">全部</option><option v-for="type in types" :key="type.id" :value="type.id">{{ type.name }}</option></select></label>
      <label class="grow">关键词<input v-model="filters.keyword" maxlength="50" placeholder="称呼或外观特征" @keyup.enter="search" /></label>
      <label class="check"><input v-model="filters.includeArchived" type="checkbox" /> 含已归档</label>
      <button class="primary-button" type="button" @click="search">查询</button>
    </div>
  </section>

  <p v-if="loading" class="muted">正在加载档案…</p>
  <p v-else-if="!data.items.length" class="empty-state">还没有符合条件的动物档案。</p>
  <div v-else class="animal-grid">
    <RouterLink v-for="animal in data.items" :key="animal.id" :to="`/animalcare/${animal.id}`" class="animal-card">
      <div class="card-head"><span class="code">{{ animal.code }}</span><span class="state-badge" :data-state="animal.state">{{ animalStateLabel(animal.state) }}</span></div>
      <h2>{{ animal.name }}</h2>
      <p class="meta">{{ animal.typeName }} · {{ sexLabel(animal.sex) }}<template v-if="animal.ageEstimate"> · {{ animal.ageEstimate }}</template></p>
      <p class="keeper">照护人：{{ animal.keeperName || '未指定' }}</p>
      <p v-if="animal.deathConfirmed" class="death-flag">已确认死亡</p>
    </RouterLink>
  </div>

  <div class="pagination">
    <button class="secondary-button" type="button" :disabled="page <= 1 || loading" @click="page--; load()">上一页</button>
    <span>第 {{ page }} / {{ totalPages }} 页 · 共 {{ data.total }} 条</span>
    <button class="secondary-button" type="button" :disabled="page >= totalPages || loading" @click="page++; load()">下一页</button>
  </div>
</template>

<style scoped>
.form-grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:0 18px}
.field-block{margin:18px 0}
.field-title{display:block;font-size:13px;color:#405a4d;margin-bottom:8px}
.form-actions{display:flex;gap:12px;align-items:center;margin-top:10px}
.toolbar{display:flex;gap:14px;align-items:flex-end;flex-wrap:wrap}
.toolbar label{display:flex;flex-direction:column;gap:6px;font-size:12px;color:#405a4d;margin:0}
.toolbar .grow{flex:1;min-width:180px}
.toolbar .check{flex-direction:row;align-items:center;gap:8px;padding-bottom:10px}
.toolbar .check input{width:auto}
.toolbar .primary-button{margin-bottom:1px}
.animal-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(260px,1fr));gap:16px}
.animal-card{display:block;background:#fff;border:1px solid var(--line);border-radius:12px;padding:20px;transition:border-color .15s,transform .15s}
.animal-card:hover{border-color:#94b4a2;transform:translateY(-2px)}
.card-head{display:flex;justify-content:space-between;align-items:center;gap:10px;margin-bottom:12px}
.code{font-size:11px;letter-spacing:1px;color:#8a9891}
.animal-card h2{font-size:19px;margin-bottom:6px}
.meta{color:var(--muted);font-size:12px}
.keeper{color:#5d7268;font-size:12px;margin-top:10px}
.death-flag{display:inline-block;margin-top:10px;font-size:11px;color:#8e3f2c;background:#fff1ec;border:1px solid #f1cbbb;border-radius:5px;padding:2px 7px}
.state-badge{font-size:11px;border-radius:999px;padding:3px 10px;background:#eef4ef;color:#315b47;white-space:nowrap}
.state-badge[data-state="AVAILABLE"]{background:#e8f3ea;color:#1f6b3f}
.state-badge[data-state="RESERVED"]{background:#fdf3df;color:#8a5a12}
.state-badge[data-state="ADOPTED"]{background:#e8eef7;color:#2c4a77}
.state-badge[data-state="PAUSED"]{background:#f5f1e6;color:#7d6a3a}
.state-badge[data-state="ARCHIVED"]{background:#f0f0ef;color:#6b6b66}
.empty-state{background:#fff;border:1px dashed #cfdcd3;border-radius:12px;padding:36px;text-align:center;color:var(--muted)}
@media(max-width:1100px){.form-grid{grid-template-columns:repeat(2,minmax(0,1fr))}}
@media(max-width:700px){.form-grid{grid-template-columns:minmax(0,1fr)}.animal-grid{grid-template-columns:minmax(0,1fr)}.page-heading .primary-button{width:100%;justify-content:space-between}.toolbar label{width:100%}.toolbar .primary-button{width:100%;justify-content:space-between}}
</style>
