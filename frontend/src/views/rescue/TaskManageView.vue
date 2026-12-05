<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { currentUser, hasRole, type Page } from '../../api/access'
import { routeId } from '../../api/bCommands'
import type { Priority } from '../../api/clue'
import { rescueApi, type TaskRow, type TaskState } from '../../api/rescue'
import BHeader from './BHeader.vue'
import BFeedback from './BFeedback.vue'
import BPager from './BPager.vue'
import TaskCards from './TaskCards.vue'
import { priorities, taskStates } from './labels'
import { useBAction } from './useBAction'
import { useBLoad } from './useBLoad'

const route = useRoute()
const router = useRouter()
const allowed = computed(() => hasRole('RESCUE_ADMIN'))
const create = reactive({ clueId: '', area: '', detail: '', ownerId: '', collaboratorLimit: 0, priority: 'NORMAL' as Priority })
const filters = reactive({ region: '', state: '' as TaskState | '' })
let applied = { ...filters }
const { data: listing, busy, issue, load, reset } = useBLoad<Page<TaskRow>>()
const action = useBAction(() => fetchPage(listing.value?.page ?? 1, true))
function fetchPage(page = 1, strict = false) {
  if (!allowed.value) return Promise.resolve()
  if (page === 1) applied = { ...filters }
  return load(async () => (await rescueApi.list({ scope: 'admin', page, pageSize: 18, ...applied })).data, strict)
}
watch([allowed, () => currentUser.value?.id], () => { reset(); void fetchPage() }, { immediate: true })
watch(() => route.query.clueId, value => { create.clueId = routeId(value) }, { immediate: true })
function createTask() {
  void action.submit(() => rescueApi.create({ ...create, ownerId: create.ownerId || null }),
    async data => { await router.push('/rescue/' + data.taskId) }, '任务已建立。')
}
</script>

<template>
  <section class="b-shell">
    <BHeader title="任务管理" area="task"><p>创建、指派和处理执行中的救助任务。</p></BHeader>
    <div v-if="!allowed" class="b-panel">
      <p>{{ currentUser ? '此入口需要救助管理员权限。' : '请登录后查看。' }}</p>
      <RouterLink v-if="!currentUser" class="b-link" to="/login">前往登录</RouterLink>
    </div>
    <template v-else>
      <div class="b-panel b-edit-panel">
        <h2>创建任务</h2>
        <BFeedback :action="action" />
        <form @submit.prevent="createTask">
          <fieldset class="b-form-grid" :disabled="action.busy.value || action.retryable.value">
            <label>已核实主线索编号<input v-model.trim="create.clueId" inputmode="numeric" required /></label>
            <label>负责人编号（选填）<input v-model.trim="create.ownerId" inputmode="numeric" /></label>
            <label>行动区域<input v-model.trim="create.area" maxlength="500" required /></label>
            <label>协作人数上限<input v-model.number="create.collaboratorLimit" type="number" min="0" max="5" required /></label>
            <label>优先级<select v-model="create.priority"><option v-for="(name, value) in priorities" :key="value" :value="value">{{ name }}</option></select></label>
            <label class="b-span">行动说明<textarea v-model.trim="create.detail" maxlength="500" required rows="3" /></label>
            <div class="b-buttons b-span"><button class="b-primary">创建救助任务</button>
              <RouterLink class="b-button" :to="{ path: '/clue/review', query: create.clueId ? { clueId: create.clueId } : {} }">查看线索审核</RouterLink>
            </div>
          </fieldset>
        </form>
      </div>
      <form class="b-panel b-filter" aria-label="筛选管理任务" @submit.prevent="fetchPage(1)">
        <label>任务区域<input v-model.trim="filters.region" maxlength="32" /></label>
        <label>任务状态<select v-model="filters.state"><option value="">全部状态</option>
          <option v-for="(name, value) in taskStates" :key="value" :value="value">{{ name }}</option>
        </select></label>
        <button class="b-button" :disabled="busy">查询任务</button>
      </form>
      <p v-if="issue" class="error-message" role="alert">{{ issue }}</p>
      <p v-if="busy && !listing" class="b-empty" role="status">正在读取任务…</p>
      <TaskCards v-if="listing" :items="listing.items" empty="暂无符合条件的任务。" />
      <BPager v-if="listing" :page="listing.page" :page-size="listing.pageSize" :total="listing.total" :busy="busy" @change="fetchPage" />
    </template>
  </section>
</template>
