<script setup lang="ts">
import { ref } from 'vue'
import { uploadPhoto } from '../../api/animalcare'
import { attachmentIds, photoFiles } from '../../api/bAttachments'
import { errorText } from '../../api/access'
import { ApiError } from '../../api/client'

const props = withDefaults(defineProps<{ minimum?: number; disabled?: boolean }>(), { minimum: 0 })
const model = defineModel<string>({ required: true })
const files = ref<File[]>([])
const message = ref('')
const uploading = ref(false)

function choose(event: Event) {
  const input = event.target as HTMLInputElement
  message.value = ''
  try { files.value = photoFiles(Array.from(input.files ?? [])) }
  catch (error) {
    input.value = ''
    files.value = []
    message.value = error instanceof Error ? error.message : '照片选择失败'
  }
}

async function uploadSelected() {
  if (props.disabled || uploading.value) return
  message.value = ''
  uploading.value = true
  try {
    const existing = attachmentIds(model.value, 0)
    if (files.value.length + existing.length > 6) throw new Error('最多关联 6 张照片')
    while (files.value.length) {
      const result = await uploadPhoto(files.value[0])
      model.value = attachmentIds([...attachmentIds(model.value, 0), result.id].join(' '), 0).join('，')
      files.value.shift()
    }
  } catch (error) {
    message.value = error instanceof ApiError ? errorText(error) : error instanceof Error ? error.message : '照片上传失败'
  } finally {
    uploading.value = false
  }
}
</script>

<template>
  <div class="b-attachments">
    <label>选择照片（最多 6 张）
      <input type="file" accept="image/jpeg,image/png" multiple :disabled="disabled || uploading" @change="choose" />
    </label>
    <ul v-if="files.length" class="b-file-list" aria-label="已选择照片">
      <li v-for="(file, i) in files" :key="i">{{ file.name }}</li>
    </ul>
    <button v-if="files.length" class="b-button" type="button" :disabled="disabled || uploading" @click="uploadSelected">上传已选照片</button>

    <label>{{ minimum ? '已上传照片编号（必填）' : '已上传照片编号（选填）' }}
      <input v-model="model" inputmode="text" :disabled="disabled || uploading" :required="minimum > 0" placeholder="多个编号用逗号隔开" />
    </label>
    <p v-if="message" class="error-message" role="alert">{{ message }}</p>
  </div>
</template>
