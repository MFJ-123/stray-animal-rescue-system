<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { animalStateLabel, getPublicAnimal, publicPhotoUrl, sexLabel, type AnimalDetail } from '../../api/animalcare'
import { errorText } from '../../api/access'

const route = useRoute()
const animal = ref<AnimalDetail | null>(null)
const loading = ref(true)
const error = ref('')

onMounted(async () => {
  try { animal.value = (await getPublicAnimal(String(route.params.id))).data }
  catch (failure) { error.value = errorText(failure) } finally { loading.value = false }
})
</script>

<template>
  <section class="page-heading">
    <div>
      <RouterLink to="/animals" class="back-link">← 返回待领养列表</RouterLink>
      <p class="eyebrow">{{ animal?.code || '待领养动物' }}</p>
      <h1>{{ animal?.name || '加载中…' }}</h1>
      <p v-if="animal" class="lead">{{ animal.typeName }} · {{ sexLabel(animal.sex) }}<template v-if="animal.ageEstimate"> · {{ animal.ageEstimate }}</template> · {{ animalStateLabel(animal.state) }}</p>
    </div>
  </section>

  <p v-if="error" class="error-message">{{ error }}</p>
  <p v-if="loading" class="muted">正在加载…</p>

  <template v-if="animal">
    <section v-if="animal.publicPhotoIds?.length" class="gallery">
      <figure v-for="photo in animal.publicPhotoIds" :key="photo"><img :src="publicPhotoUrl(photo)" :alt="animal.name" loading="lazy" /></figure>
    </section>
    <p v-else class="empty-state">该动物暂时没有公开照片。</p>

    <div class="public-layout">
      <section class="form-panel">
        <h2>领养条件</h2>
        <p class="terms preserve-text">{{ animal.terms || '发布信息尚未同步，请稍后再试。' }}</p>
        <p class="muted" v-if="animal.publishedAt">条件版本 R{{ animal.termsVersion }} · 发布于 {{ animal.publishedAt }}</p>
      </section>
      <section class="form-panel">
        <h2>性格与照护</h2>
        <h3>性格观察</h3>
        <p class="preserve-text">{{ animal.publicTraits || '暂无描述' }}</p>
        <h3 class="subheading">照护说明</h3>
        <p class="preserve-text">{{ animal.careNotes || '暂无说明' }}</p>
      </section>
    </div>

    <section class="form-panel callout">
      <div>
        <h2>想给它一个家？</h2>
        <p class="muted">领养申请由领养管理员审核；提交申请前请确认已阅读当前领养条件。</p>
      </div>
      <RouterLink class="text-link" :to="{ path: '/operations/reports', query: { objectType: 'ANIMAL', objectId: animal.id } }">举报此动物档案</RouterLink>
      <RouterLink :to="{ path: '/adoption', query: { animalCode: animal.code } }" class="primary-button">前往领养申请 <span>→</span></RouterLink>
    </section>
  </template>
</template>

<style scoped>
.back-link{display:inline-block;margin-bottom:14px;color:var(--green);font-size:12px}
.gallery{display:grid;grid-template-columns:repeat(auto-fit,minmax(220px,1fr));gap:12px;margin-bottom:22px}
.gallery figure{margin:0;border-radius:14px;overflow:hidden;border:1px solid var(--line);background:#eef4ef;aspect-ratio:4/3}
.gallery img{width:100%;height:100%;object-fit:cover;display:block}
.public-layout{display:grid;grid-template-columns:1fr 1fr;gap:20px}
.terms{font-size:14px;color:#334d40;margin-top:12px}
.subheading{margin-top:20px}
.callout{display:flex;justify-content:space-between;align-items:center;gap:20px}
.empty-state{background:#fff;border:1px dashed #cfdcd3;border-radius:12px;padding:40px;text-align:center;color:var(--muted);margin-bottom:20px}
@media(max-width:900px){.public-layout{grid-template-columns:minmax(0,1fr)}.gallery{grid-template-columns:repeat(2,minmax(0,1fr))}}
@media(max-width:700px){.callout{display:block}.callout .primary-button{margin-top:16px;justify-content:space-between}.gallery{grid-template-columns:minmax(0,1fr)}}
</style>
