<script setup lang="ts">
import { ref } from 'vue'
import { errorText } from '../../api/access'
import { downloadUrl } from '../../api/bAttachments'
import { objectId } from '../../api/bCommands'
import { ApiError, type ApiEnvelope } from '../../api/client'
import type { AttachmentReference } from '../../api/clue'

const props = defineProps<{ authorize: (id: string) => Promise<ApiEnvelope<AttachmentReference>> }>()
const id = ref('')
const issue = ref('')
const busy = ref(false)
async function download() {
  if (busy.value) return
  issue.value = ''
  busy.value = true
  try {
    const input = objectId(id.value)
    const { data } = await props.authorize(input)
    if (data.attachmentId !== input) throw new Error('附件服务返回了不匹配的编号')
    window.location.assign(downloadUrl(data, window.location.origin))
  } catch (error) {
    issue.value = error instanceof ApiError ? errorText(error) : error instanceof Error ? error.message : '无法打开附件'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <details class="b-download">
    <summary>按编号下载附件</summary>
    <form class="b-inline" @submit.prevent="download">
      <label>附件编号<input v-model="id" inputmode="numeric" required /></label>
      <button class="b-button" :disabled="busy">下载附件</button>
    </form>
    <p v-if="issue" class="error-message" role="alert">{{ issue }}</p>
  </details>
</template>
