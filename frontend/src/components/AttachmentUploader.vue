<script setup lang="ts">
import { ref } from 'vue'
import { photoUrl, publicPhotoUrl, uploadPhoto } from '../api/animalcare'
import { errorText } from '../api/access'

const props = withDefaults(defineProps<{ modelValue: string[]; max?: number; readonly?: boolean; publicMode?: boolean }>(), {
  max: 6, readonly: false, publicMode: false,
})
const emit = defineEmits<{ 'update:modelValue': [value: string[]] }>()
const uploading = ref(false)
const error = ref('')

const preview = (id: string) => (props.publicMode ? publicPhotoUrl(id) : photoUrl(id))

async function choose(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files || [])
  input.value = ''
  if (!files.length) return
  error.value = ''
  const room = props.max - props.modelValue.length
  if (files.length > room) { error.value = `最多还能添加 ${room} 张照片`; return }
  for (const file of files) {
    if (!['image/jpeg', 'image/png'].includes(file.type)) { error.value = '只支持 JPEG 或 PNG 图片'; return }
    if (file.size > 5 * 1024 * 1024) { error.value = `${file.name} 超过 5 MB`; return }
  }
  uploading.value = true
  try {
    const ids = [...props.modelValue]
    for (const file of files) ids.push((await uploadPhoto(file)).id)
    emit('update:modelValue', ids)
  } catch (failure) {
    error.value = errorText(failure)
  } finally {
    uploading.value = false
  }
}

function remove(index: number) {
  const next = [...props.modelValue]
  next.splice(index, 1)
  emit('update:modelValue', next)
}
</script>

<template>
  <div class="attachment-uploader">
    <div class="photo-grid">
      <figure v-for="(id, index) in modelValue" :key="id">
        <img :src="preview(id)" :alt="`照片 ${index + 1}`" loading="lazy" />
        <button v-if="!readonly" type="button" class="photo-remove" @click="remove(index)">移除</button>
      </figure>
      <label v-if="!readonly && modelValue.length < max" class="photo-add">
        <input type="file" accept="image/jpeg,image/png" multiple hidden :disabled="uploading" @change="choose" />
        <span>{{ uploading ? '上传中…' : '＋ 添加照片' }}</span>
      </label>
    </div>
    <p class="photo-hint">JPEG/PNG，单张不超过 5 MB，最多 {{ max }} 张（已选 {{ modelValue.length }} 张）</p>
    <p v-if="error" class="error-message">{{ error }}</p>
  </div>
</template>

<style scoped>
.photo-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(110px,1fr));gap:10px}
figure{margin:0;position:relative;border:1px solid var(--line);border-radius:8px;overflow:hidden;background:#f7faf7;aspect-ratio:1}
figure img{width:100%;height:100%;object-fit:cover;display:block}
.photo-remove{position:absolute;right:6px;bottom:6px;border:0;border-radius:5px;background:rgba(22,77,72,.86);color:#fff;font-size:11px;padding:3px 7px}
.photo-add{display:flex;align-items:center;justify-content:center;border:1px dashed #b9cbbf;border-radius:8px;background:#fafcfa;color:var(--green);font-size:12px;aspect-ratio:1;text-align:center;padding:8px;cursor:pointer}
.photo-add:hover{border-color:#7da58f;background:#f1f7f2}
.photo-hint{color:var(--muted);font-size:11px;margin-top:8px}
@media(max-width:700px){.photo-grid{grid-template-columns:repeat(3,minmax(0,1fr));gap:8px}}
</style>
