<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { animalStateLabel, animalTypes, listPublicAnimals, publicPhotoUrl, sexLabel, type AnimalSummary, type AnimalType } from '../../api/animalcare'
import { errorText, type Page } from '../../api/access'

const types = ref<AnimalType[]>([])
const data = ref<Page<AnimalSummary>>({ items: [], total: 0, page: 1, pageSize: 20 })
const filters = reactive({ typeId: '', keyword: '', region: '', sort: 'PUBLISHED' })
const page = ref(1)
const pageSize = 20
const loading = ref(false)
const error = ref('')

async function load() {
  loading.value = true; error.value = ''
  try { data.value = (await listPublicAnimals({ ...filters, page: page.value, pageSize })).data }
  catch (failure) { error.value = errorText(failure) } finally { loading.value = false }
}
function search() { page.value = 1; load() }

onMounted(async () => {
  try { types.value = (await animalTypes()).data } catch { types.value = [] }
  await load()
})
</script>

<template>
  <section class="page-heading">
    <div>
      <p class="eyebrow">等待领养</p>
      <h1>待领养动物</h1>
      <p class="lead">这里只展示已发布、未确认死亡的动物；每只动物的领养条件以当前版本为准。</p>
    </div>
  </section>

  <p v-if="error" class="error-message">{{ error }}</p>

  <section class="form-panel">
    <div class="toolbar">
      <label>类型<select v-model="filters.typeId"><option value="">全部</option><option v-for="type in types" :key="type.id" :value="type.id">{{ type.name }}</option></select></label>
      <label class="grow">关键词<input v-model="filters.keyword" maxlength="50" placeholder="称呼或性格描述" @keyup.enter="search" /></label>
      <label>区域<input v-model="filters.region" maxlength="32" @keyup.enter="search" /></label>
      <label>排序<select v-model="filters.sort"><option value="PUBLISHED">最新发布</option><option value="UPDATED">最近更新</option></select></label>
      <button class="primary-button" type="button" @click="search">查询</button>
    </div>
  </section>

  <p v-if="loading" class="muted">正在加载…</p>
  <p v-else-if="!data.items.length" class="empty-state">暂时没有符合条件的待领养动物。</p>
  <div v-else class="public-grid">
    <RouterLink v-for="animal in data.items" :key="animal.id" :to="`/animals/${animal.id}`" class="public-card">
      <div class="cover">
        <img v-if="animal.publicPhotoIds?.length" :src="publicPhotoUrl(animal.publicPhotoIds[0])" :alt="animal.name" loading="lazy" />
        <span v-else class="no-photo">暂无照片</span>
      </div>
      <div class="body">
        <div class="card-head"><h2>{{ animal.name }}</h2><span class="state-badge">{{ animalStateLabel(animal.state) }}</span></div>
        <p class="meta">{{ animal.code }} · {{ animal.typeName }} · {{ sexLabel(animal.sex) }}<template v-if="animal.ageEstimate"> · {{ animal.ageEstimate }}</template></p>
        <p class="traits">{{ animal.publicTraits || '等待补充性格描述' }}</p>
      </div>
    </RouterLink>
  </div>

  <div class="pagination">
    <button class="secondary-button" type="button" :disabled="page <= 1 || loading" @click="page--; load()">上一页</button>
    <span>第 {{ page }} / {{ Math.max(1, Math.ceil(data.total / pageSize)) }} 页 · 共 {{ data.total }} 只</span>
    <button class="secondary-button" type="button" :disabled="page >= Math.ceil(data.total / pageSize) || loading" @click="page++; load()">下一页</button>
  </div>
</template>

<style scoped>
.toolbar{display:flex;gap:14px;align-items:flex-end;flex-wrap:wrap}
.toolbar label{display:flex;flex-direction:column;gap:6px;font-size:12px;color:#405a4d;margin:0}
.toolbar .grow{flex:1;min-width:180px}
.public-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(250px,1fr));gap:18px}
.public-card{background:#fff;border:1px solid var(--line);border-radius:14px;overflow:hidden;transition:border-color .15s,transform .15s}
.public-card:hover{border-color:#94b4a2;transform:translateY(-2px)}
.cover{aspect-ratio:4/3;background:#eef4ef;display:flex;align-items:center;justify-content:center}
.cover img{width:100%;height:100%;object-fit:cover;display:block}
.no-photo{color:var(--muted);font-size:12px}
.body{padding:16px 18px 20px}
.card-head{display:flex;justify-content:space-between;align-items:center;gap:10px}
.card-head h2{font-size:19px}
.state-badge{font-size:11px;border-radius:999px;padding:3px 10px;background:#e8f3ea;color:#1f6b3f;white-space:nowrap}
.meta{color:var(--muted);font-size:12px;margin-top:6px}
.traits{font-size:13px;color:#405a4d;margin-top:10px;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.empty-state{background:#fff;border:1px dashed #cfdcd3;border-radius:12px;padding:40px;text-align:center;color:var(--muted)}
@media(max-width:700px){.public-grid{grid-template-columns:minmax(0,1fr)}.toolbar label{width:100%}.toolbar .primary-button{width:100%;justify-content:space-between}}
</style>
