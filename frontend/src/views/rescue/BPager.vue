<script setup lang="ts">
defineProps<{ page: number; pageSize: number; total: number; busy?: boolean }>()
const emit = defineEmits<{ change: [page: number] }>()
</script>

<template>
  <div class="b-pagination" v-if="total > pageSize">
    <button class="b-button" type="button" :disabled="busy || page <= 1" @click="emit('change', page - 1)">上一页</button>
    <span>第 {{ page }} / {{ Math.ceil(total / pageSize) }} 页</span>
    <button class="b-button" type="button" :disabled="busy || page * pageSize >= total" @click="emit('change', page + 1)">下一页</button>
  </div>
</template>
