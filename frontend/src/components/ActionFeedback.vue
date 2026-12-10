<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
const props = defineProps<{ error?: string; notice?: string }>()
const text = computed(() => props.error || props.notice)
const floating = ref(false)
let timer: ReturnType<typeof setTimeout> | undefined
watch(text, value => {
  clearTimeout(timer)
  floating.value = Boolean(value)
  if (value && !props.error) timer = setTimeout(() => { floating.value = false }, 5000)
}, { immediate: true })
onBeforeUnmount(() => clearTimeout(timer))
</script>

<template>
  <Teleport to="body" :disabled="!floating">
    <div v-if="text" :class="[error ? 'error-message' : 'success-message', { 'action-toast': floating }]">
      <span :role="error ? 'alert' : 'status'">{{ text }}</span>
      <button v-if="floating" type="button" aria-label="收起提示" @click="floating = false">×</button>
    </div>
  </Teleport>
</template>
