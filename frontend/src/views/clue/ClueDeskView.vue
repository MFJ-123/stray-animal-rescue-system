<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { currentUser, hasRole, type Page } from '../../api/access'
import { routeId } from '../../api/bCommands'
import { clueApi, type ClueState, type ClueSummary } from '../../api/clue'
import BHeader from '../rescue/BHeader.vue'
import BPager from '../rescue/BPager.vue'
import { clueStates, dateLabel, label } from '../rescue/labels'
import { useBLoad } from '../rescue/useBLoad'
import ClueRecord from './ClueRecord.vue'

const props = defineProps<{ admin?: boolean }>()
const route = useRoute()
const selected = computed(() => routeId(route.query.clueId))
const allowed = computed(() => !!currentUser.value && (!props.admin || hasRole('RESCUE_ADMIN')))
const state = ref<ClueState>('PENDING_REVIEW')
const { data: listing, issue, busy, load, reset } = useBLoad<Page<ClueSummary>>()
const path = computed(() => props.admin ? '/clue/review' : '/clue/mine')

function loadPage(page = 1) {
  if (!allowed.value) return
  return load(async () => (await (props.admin ? clueApi.queue(page, state.value) : clueApi.mine(page))).data)
}

watch([allowed, () => currentUser.value?.id, () => props.admin], () => {
  reset()
  void loadPage()
}, { immediate: true })
</script>

<template>
  <section class="b-shell">
    <BHeader :title="admin ? '线索审核' : '我的上报'" area="clue">
      <p>{{ admin ? '核查上报材料、筛查重复线索和处理结案。' : '查看处理进度并补充现场信息。' }}</p>
    </BHeader>
    <div v-if="!allowed" class="b-panel">
      <p>{{ currentUser ? '此入口需要救助管理员权限。' : '请登录后查看。' }}</p>
      <RouterLink v-if="!currentUser" class="b-link" to="/login">前往登录</RouterLink>
    </div>
    <div v-else class="b-workbench" :class="{ 'b-one-column': !selected }">
      <section class="b-panel b-list-panel">
        <h2>{{ admin ? '审核队列' : '上报记录' }}</h2>
        <label v-if="admin" class="b-control">筛选线索状态
          <select v-model="state" @change="loadPage(1)">
            <option v-for="(name, value) in clueStates" :key="value" :value="value">{{ name }}</option>
          </select>
        </label>
        <p v-if="issue" class="error-message" role="alert">{{ issue }}</p>
        <p v-if="busy" class="b-help" role="status">正在读取记录…</p>
        <p v-else-if="!listing?.items.length" class="b-empty">当前没有符合条件的线索。</p>
        <div v-if="listing?.items.length" class="b-list">
          <RouterLink v-for="clue in listing.items" :key="clue.clueId" class="b-list-row"
            :class="{ 'b-current': selected === clue.clueId }" :to="{ path, query: { clueId: clue.clueId } }"
            :aria-label="'打开线索 ' + clue.clueId">
            <div class="b-row"><strong>{{ clue.region }}</strong><span class="b-state" :data-state="clue.state">{{ label(clue.state) }}</span></div>
            <span class="b-meta">#{{ clue.clueId }} · {{ dateLabel(clue.updatedAt) }}</span>
          </RouterLink>
        </div>
        <BPager v-if="listing" :page="listing.page" :page-size="listing.pageSize" :total="listing.total" :busy="busy" @change="loadPage" />
      </section>
      <ClueRecord v-if="selected" :key="selected + ':' + (currentUser?.id ?? '')" :clue-id="selected" :admin="Boolean(admin)"
        @changed="loadPage(listing?.page ?? 1)" />
    </div>
  </section>
</template>
