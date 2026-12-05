<script setup lang="ts">
import { currentUser, hasRole } from '../../api/access'
defineProps<{ title: string; area: 'clue' | 'task' }>()
</script>

<template>
  <header class="b-heading">
    <div><h1>{{ title }}</h1><slot /></div>
    <nav v-if="area === 'clue'" class="b-tabs" aria-label="线索工作台导航">
      <RouterLink to="/clue">公开线索</RouterLink>
      <RouterLink v-if="currentUser" to="/clue/report">上报线索</RouterLink>
      <RouterLink v-if="currentUser" :to="{ path: '/clue/mine' }">我的上报</RouterLink>
      <RouterLink v-if="hasRole('RESCUE_ADMIN')" :to="{ path: '/clue/review' }">线索审核</RouterLink>
    </nav>
    <nav v-else class="b-tabs" aria-label="任务工作台导航">
      <RouterLink to="/rescue">任务工作台</RouterLink>
      <RouterLink v-if="hasRole('RESCUE_ADMIN')" to="/rescue/manage">任务管理</RouterLink>
      <RouterLink to="/clue">公开线索</RouterLink>
    </nav>
  </header>
</template>
