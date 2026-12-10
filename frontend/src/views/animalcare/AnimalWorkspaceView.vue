<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { currentUser, hasRole } from '../../api/access'
import { myPendingTransfers } from '../../api/animalcare'
import AnimalListView from './AnimalListView.vue'
import PublicAnimalsView from './PublicAnimalsView.vue'

import MyCareTransfers from './MyCareTransfers.vue'

const canBrowseAll = computed(() => hasRole('RESCUE_ADMIN') || hasRole('ADOPTION_ADMIN'))
const selected = ref<'public' | 'care' | 'transfers' | null>(null)
const showCare = computed(() => currentUser.value && (selected.value === 'care' || (!selected.value && canBrowseAll.value)))
const pendingCount = ref(0)
async function loadPending() {
  try { pendingCount.value = (await myPendingTransfers()).data.length } catch { pendingCount.value = 0 }
}
onMounted(loadPending)
watch(selected, (value) => { if (value === 'transfers') loadPending() })
</script>

<template>
  <nav v-if="currentUser" class="tab-row" aria-label="动物档案范围">
    <button :aria-pressed="!showCare && selected !== 'transfers'" :class="{ active: !showCare && selected !== 'transfers' }" @click="selected = 'public'">公开动物档案</button>
    <button :aria-pressed="!!showCare" :class="{ active: showCare }" @click="selected = 'care'">{{ canBrowseAll ? '档案管理' : '我照护的动物' }}</button>
    <button :aria-pressed="selected === 'transfers'" :class="{ active: selected === 'transfers' }" @click="selected = 'transfers'">我的照护交接<span v-if="pendingCount">（{{ pendingCount }}）</span></button>
  </nav>
  <MyCareTransfers v-if="currentUser && selected === 'transfers'" :key="currentUser.id" />
  <AnimalListView v-else-if="showCare" :key="currentUser?.id" />
  <PublicAnimalsView v-else />
</template>
