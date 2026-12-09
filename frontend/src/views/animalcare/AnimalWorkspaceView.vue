<script setup lang="ts">
import { computed, ref } from 'vue'
import { currentUser, hasRole } from '../../api/access'
import AnimalListView from './AnimalListView.vue'
import PublicAnimalsView from './PublicAnimalsView.vue'

const canBrowseAll = computed(() => hasRole('RESCUE_ADMIN') || hasRole('ADOPTION_ADMIN'))
const selected = ref<'public' | 'care' | null>(null)
const showCare = computed(() => currentUser.value && (selected.value === 'care' || (!selected.value && canBrowseAll.value)))
</script>

<template>
  <nav v-if="currentUser" class="tab-row" aria-label="动物档案范围">
    <button :aria-pressed="!showCare" :class="{ active: !showCare }" @click="selected = 'public'">公开动物档案</button>
    <button :aria-pressed="!!showCare" :class="{ active: showCare }" @click="selected = 'care'">{{ canBrowseAll ? '档案管理' : '我照护的动物' }}</button>
  </nav>
  <AnimalListView v-if="showCare" :key="currentUser?.id" />
  <PublicAnimalsView v-else />
</template>
