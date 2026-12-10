<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { currentUser } from '../../api/access'
import type { Page } from '../../api/access'
import { routeId } from '../../api/bCommands'
import { clueApi, type ClueState, type PublicClue } from '../../api/clue'
import BHeader from '../rescue/BHeader.vue'
import BFeedback from '../rescue/BFeedback.vue'
import BPager from '../rescue/BPager.vue'
import { dateLabel, label } from '../rescue/labels'
import { useBAction } from '../rescue/useBAction'
import { useBLoad } from '../rescue/useBLoad'

const route = useRoute()
const router = useRouter()
const filter = reactive({ region: '', typeId: '', state: '' as ClueState | '', keyword: '', sort: 'published' as 'published' | 'updated' })
let submitted = { ...filter }
const { data: listing, issue: listIssue, busy: loading, load } = useBLoad<Page<PublicClue>>()
const selected = computed(() => routeId(route.query.clueId))
const detail = useBLoad<PublicClue>()
const result = detail.data
const followState = reactive<Record<string, boolean>>({})
const action = useBAction(() => loadDetail(true))

async function loadPage(page = 1) {
  if (page === 1) submitted = { ...filter }
  await load(async () => (await clueApi.publicList({ ...submitted, page, pageSize: 12 })).data)
}
async function loadDetail(strict = false) {
  if (selected.value) await detail.load(async () => (await clueApi.publicDetail(selected.value)).data, strict)
}
function toggleFollow(following: boolean) {
  const id = selected.value
  if (!id) return
  void action.submit(() => following ? clueApi.follow(id) : clueApi.unfollow(id), data => {
    followState[data.clueId] = data.following
  }, following ? '已关注这条线索。' : '已取消关注。')
}
watch(selected, () => { detail.reset(); action.clear(); void loadDetail() }, { immediate: true })
watch(currentUser, () => { for (const id of Object.keys(followState)) delete followState[id]; action.clear() })
onMounted(() => { void loadPage() })
</script>

<template>
  <section class="b-shell">
    <BHeader title="救助线索" area="clue">
      <p>浏览公开的校园救助线索与处理进展。</p>
    </BHeader>
    <form class="b-panel b-filter" aria-label="筛选公开线索" @submit.prevent="loadPage(1)">
      <label>区域<input v-model.trim="filter.region" maxlength="32" placeholder="例如 东校区" /></label>
      <label>动物类别编号<input v-model.trim="filter.typeId" inputmode="numeric" placeholder="类别编号" /></label>
      <label>状态<select v-model="filter.state"><option value="">全部公开状态</option>
        <option v-for="state in ['VERIFIED','PROCESSING','CLOSED']" :key="state" :value="state">{{ label(state) }}</option>
      </select></label>
      <label>摘要关键词<input v-model.trim="filter.keyword" maxlength="100" /></label>
      <label>排序<select v-model="filter.sort"><option value="published">最新发布</option><option value="updated">最近更新</option></select></label>
      <button class="b-primary" :disabled="loading">筛选线索</button>
    </form>

    <div v-if="selected" v-reveal="selected" class="b-panel b-selected">
      <div class="b-row"><h2>公开线索详情</h2><button type="button" class="b-button" @click="router.replace('/clue')">关闭详情</button></div>
      <p v-if="detail.issue.value" class="error-message" role="alert">{{ detail.issue.value }}</p>
      <p v-else-if="detail.busy.value" class="b-help">正在读取线索…</p>
      <template v-if="result">
        <div v-if="result.typeName || result.typeId || result.region || result.state" class="b-row">
          <h3 v-if="result.typeName || result.typeId || result.region">{{ [result.typeName || result.typeId, result.region].filter(Boolean).join(' · ') }}</h3>
          <span v-if="result.state" class="b-state" :data-state="result.state">{{ label(result.state) }}</span>
        </div>
        <p class="b-text">{{ result.publicSummary }}</p>
        <RouterLink class="b-link" :to="{ path: '/operations/reports', query: { objectType: 'CLUE', objectId: selected } }">举报此线索</RouterLink>
        <p v-if="result.publishedAt" class="b-help">发布于 {{ dateLabel(result.publishedAt) }}</p>
        <p v-if="result.updatedAt" class="b-help">更新于 {{ dateLabel(result.updatedAt) }}</p>
        <BFeedback :action="action" />
        <div v-if="currentUser" class="b-buttons">
          <button v-if="followState[selected || ''] !== true" class="b-primary" :disabled="action.busy.value || action.retryable.value" @click="toggleFollow(true)">关注线索</button>
          <button v-if="followState[selected || ''] !== false" class="b-button" :disabled="action.busy.value || action.retryable.value" @click="toggleFollow(false)">取消关注</button>
        </div>
        <RouterLink v-else class="b-link" :to="{ path: '/login', query: { next: route.fullPath } }">登录后关注线索</RouterLink>
      </template>
    </div>

    <p v-if="listIssue" class="error-message" role="alert">{{ listIssue }}</p>
    <p v-if="loading && !listing" class="b-empty" role="status">正在读取公开线索…</p>
    <p v-else-if="listing && !listing.items.length" class="b-empty">暂无符合条件的公开线索。</p>
    <div v-if="listing?.items.length" class="b-card-grid" aria-label="公开线索结果">
      <article v-for="(item, index) in listing.items" :key="item.clueId ?? index" class="b-panel b-list-card">
        <div v-if="item.typeName || item.typeId || item.state" class="b-row">
          <h2 v-if="item.typeName || item.typeId">{{ item.typeName || item.typeId }}</h2>
          <span v-if="item.state" class="b-state" :data-state="item.state">{{ label(item.state) }}</span>
        </div>
        <p v-if="item.region || item.publishedAt || item.updatedAt" class="b-meta">
          {{ [item.region, item.publishedAt && dateLabel(item.publishedAt), item.updatedAt && '更新于 ' + dateLabel(item.updatedAt)].filter(Boolean).join(' · ') }}
        </p>
        <p class="b-text b-preview">{{ item.publicSummary }}</p>
        <RouterLink v-if="item.clueId" class="b-link" :to="{ path: '/clue', query: { clueId: item.clueId } }" :aria-label="'查看线索 ' + item.clueId">查看详情</RouterLink>
      </article>
    </div>
    <BPager v-if="listing" :page="listing.page" :page-size="listing.pageSize" :total="listing.total" :busy="loading" @change="loadPage" />
    <RouterLink class="b-link b-back" to="/">返回项目工作台</RouterLink>
  </section>
</template>
