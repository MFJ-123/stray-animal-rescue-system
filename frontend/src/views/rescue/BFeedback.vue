<script setup lang="ts">
import type { useBAction } from './useBAction'
import { label } from './labels'
defineProps<{ action: ReturnType<typeof useBAction> }>()

const fieldNames: Record<string, string> = {
  region: '区域', typeId: '动物类别编号', detailLocation: '文字地点', foundAt: '发现时间', description: '现场描述',
  attachmentIds: '附件编号', detail: '说明', area: '行动区域', reason: '原因或意见', decision: '决定',
  publicSummary: '公开摘要', priority: '优先级', targetId: '目标主线索', outcome: '结案结果', cancelledTaskId: '已取消任务编号',
  clueId: '主线索编号', ownerId: '负责人编号', newOwnerId: '新负责人编号', collaboratorLimit: '协作人数上限',
  replacesId: '更正原记录', progressId: '进度编号', publicNote: '公开说明', kind: '结果类别', missingReason: '未建档原因',
  animalIds: '关联动物编号',
}

function draftText(value: unknown) {
  return Array.isArray(value) ? value.join('、') : typeof value === 'string' ? label(value) : String(value)
}
</script>

<template>
  <div v-if="action.issue.value || action.notice.value" class="b-feedback">
    <p v-if="action.issue.value" class="error-message" role="alert">{{ action.issue.value }}</p>
    <p v-if="action.notice.value" class="success-message" role="status">{{ action.notice.value }}</p>
    <details v-if="action.retainedDraft.value && Object.keys(action.retainedDraft.value).length" class="b-download">
      <summary>查看保留的提交内容</summary>
      <dl class="b-facts">
        <template v-for="(value, key) in action.retainedDraft.value" :key="key">
          <div v-if="value !== null && value !== undefined && (Array.isArray(value) ? value.length : value !== '')">
            <dt>{{ fieldNames[key] ?? key }}</dt><dd class="b-text">{{ draftText(value) }}</dd>
          </div>
        </template>
      </dl>
    </details>
    <div v-if="action.retryable.value" class="b-buttons">
      <button class="b-primary" type="button" :disabled="action.busy.value" @click="action.retry()">重试原提交</button>
      <button class="b-button" type="button" :disabled="action.busy.value" @click="action.clear()">停止重试</button>
    </div>
  </div>
</template>
