<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { currentUser, hasRole, type Page } from '../../api/access'
import { rescueApi, type TaskRow } from '../../api/rescue'
import BHeader from './BHeader.vue'
import BPager from './BPager.vue'
import TaskCards from './TaskCards.vue'
import { useBLoad } from './useBLoad'

const volunteer = computed(() => currentUser.value?.volunteerState === 'ACTIVE')
const allowed = computed(() => volunteer.value || hasRole('RESCUE_ADMIN'))
const tab = ref<'available' | 'mine'>('available')
const region = ref('')
let appliedRegion = ''
const { data: listing, busy, issue, load, reset } = useBLoad<Page<TaskRow>>()
const live = computed(() => (listing.value?.items ?? []).filter(t => t.state !== 'COMPLETED' && t.state !== 'CANCELLED'))
const ended = computed(() => (listing.value?.items ?? []).filter(t => t.state === 'COMPLETED' || t.state === 'CANCELLED'))
const owned = computed(() => live.value.filter(t => t.ownerId === currentUser.value?.id))
const collaborations = computed(() => live.value.filter(t => t.ownerId !== currentUser.value?.id))
function fetchPage(page = 1) {
  if (!allowed.value) return
  if (page === 1) appliedRegion = region.value
  return load(async () => (await rescueApi.list({ scope: tab.value, page, pageSize: 18, region: appliedRegion })).data)
}
watch([allowed, () => currentUser.value?.id, tab], () => { reset(); void fetchPage() }, { immediate: true })
</script>

<template>
  <section class="b-shell">
    <BHeader title="救助任务" area="task"><p>查找可参与任务，跟进你负责和协作中的救助。</p></BHeader>
    <div v-if="!allowed" class="b-panel">
      <p>{{ currentUser ? '任务工作台面向有效志愿者与救助管理员。' : '请先登录，再进入任务工作台。' }}</p>
      <RouterLink class="b-link" :to="currentUser ? '/access' : '/login'">{{ currentUser ? '查看志愿者资格' : '前往登录' }}</RouterLink>
    </div>
    <template v-else>
      <div class="b-panel b-controls">
        <div class="b-tabs" aria-label="任务分组">
          <button type="button" :aria-pressed="tab === 'available'" @click="tab = 'available'">待认领与开放协作</button>
          <button type="button" :aria-pressed="tab === 'mine'" @click="tab = 'mine'">我的任务</button>
        </div>
        <form class="b-inline" @submit.prevent="fetchPage(1)">
          <label>任务区域<input v-model.trim="region" maxlength="32" /></label>
          <button class="b-button" :disabled="busy">筛选任务</button>
        </form>
      </div>
      <p v-if="issue" class="error-message" role="alert">{{ issue }}</p>
      <p v-if="busy && !listing" class="b-empty" role="status">正在读取任务…</p>
      <template v-if="listing">
        <template v-if="tab === 'available'">
          <h2 class="b-section">待认领</h2>
          <TaskCards :items="listing.items.filter(t => t.state === 'OPEN')" empty="当前页没有待认领任务。" />
          <h2 class="b-section">开放协作</h2>
          <TaskCards :items="listing.items.filter(t => t.state !== 'OPEN')" empty="当前页没有开放协作的任务。" />
        </template>
        <template v-else>
          <h2 class="b-section">本人负责</h2>
          <TaskCards :items="owned" empty="当前页没有本人负责任务。" />
          <h2 class="b-section">本人协作</h2>
          <TaskCards :items="collaborations" empty="当前页没有本人协作任务。" />
          <template v-if="ended.length">
            <h2 class="b-section">已结束记录</h2>
            <TaskCards :items="ended" empty="暂无已结束记录。" />
          </template>
        </template>
        <BPager :page="listing.page" :page-size="listing.pageSize" :total="listing.total" :busy="busy" @change="fetchPage" />
      </template>
    </template>
  </section>
</template>
