<script setup lang="ts">
import type { TaskRow } from '../../api/rescue'
import { dateLabel, label } from './labels'
defineProps<{ items: TaskRow[]; empty: string }>()
</script>

<template>
  <p v-if="!items.length" class="b-empty">{{ empty }}</p>
  <div v-else class="b-card-grid">
    <article v-for="task in items" :key="task.taskId" class="b-panel b-list-card">
      <div class="b-row"><h3>任务 #{{ task.taskId }}</h3><span class="b-state" :data-state="task.state">{{ label(task.state) }}</span></div>
      <p class="b-meta">{{ task.region }} · {{ dateLabel(task.createdAt) }}</p>
      <p class="b-meta">{{ label(task.priority) }}优先级 · 协作上限 {{ task.collaboratorLimit }} 人</p>
      <p v-if="task.area" class="b-text b-preview">{{ task.area }}</p>
      <RouterLink class="b-link" :to="'/rescue/' + task.taskId" :aria-label="'打开任务 ' + task.taskId">查看任务</RouterLink>
    </article>
  </div>
</template>
