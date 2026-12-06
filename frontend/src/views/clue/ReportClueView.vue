<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { animalTypes, type AnimalType } from '../../api/animalcare'
import { currentUser } from '../../api/access'
import { attachmentIds } from '../../api/bAttachments'
import { clueApi, type ClueChange } from '../../api/clue'
import { useBAction } from '../rescue/useBAction'
import { localDateInput, toIsoTime } from '../rescue/labels'
import BHeader from '../rescue/BHeader.vue'
import BFeedback from '../rescue/BFeedback.vue'
import AttachmentPicker from '../rescue/AttachmentPicker.vue'

const form = reactive({ typeId: '', region: '', detailLocation: '', foundAt: localDateInput(), description: '', photos: '' })
const locationInput = ref<HTMLInputElement>()
const locationIssue = ref('')
const locating = ref(false)
const saved = ref<ClueChange>()
const action = useBAction()
const types = ref<AnimalType[]>([])
const typeError = ref(false)

async function loadTypes() {
  typeError.value = false
  try {
    types.value = (await animalTypes()).data
  } catch {
    typeError.value = true
  }
}

onMounted(loadTypes)

function locate() {
  locating.value = true
  locationIssue.value = ''
  const failed = () => {
    locating.value = false
    locationIssue.value = '定位失败，请填写文字地点。'
    locationInput.value?.focus()
  }
  if (!navigator.geolocation) { failed(); return }
  navigator.geolocation.getCurrentPosition(position => {
    locating.value = false
    const { latitude, longitude } = position.coords
    form.detailLocation = form.detailLocation || '定位坐标 ' + latitude.toFixed(5) + ', ' + longitude.toFixed(5)
    locationInput.value?.focus()
  }, failed, { timeout: 6000 })
}

function submit() {
  void action.submit(() => clueApi.report({
    typeId: form.typeId, region: form.region, detailLocation: form.detailLocation, foundAt: toIsoTime(form.foundAt),
    description: form.description, attachmentIds: attachmentIds(form.photos, 1),
  }), data => { saved.value = data }, '线索已上报，等待管理员审核。')
}
</script>

<template>
  <section class="b-shell">
    <BHeader title="上报救助线索" area="clue"><p>精确地点仅用于救助处理。</p></BHeader>
    <div v-if="!currentUser" class="b-panel">
      <p>登录后可上报线索。</p><RouterLink class="b-link" to="/login">前往登录</RouterLink>
    </div>
    <div v-else class="b-panel b-edit-panel">
      <h2>发现情况</h2>
      <BFeedback :action="action" />
      <div v-if="saved" class="b-buttons">
        <RouterLink class="b-primary" :to="{ path: '/clue/mine', query: { clueId: saved.clueId } }">查看我的线索 #{{ saved.clueId }}</RouterLink>
      </div>
      <form v-else @submit.prevent="submit">
        <fieldset class="b-form-grid" :disabled="action.busy.value">
          <label>动物类别
            <select v-model="form.typeId" required>
              <option value="" disabled>请选择动物类别</option>
              <option v-for="type in types" :key="type.id" :value="type.id">{{ type.name }}</option>
            </select>
          </label>
          <div v-if="typeError" class="b-span">
            <p role="alert">动物类别暂时无法加载。</p>
            <button type="button" class="b-button" @click="loadTypes">重新加载类别</button>
          </div>
          <label>发现区域<input v-model.trim="form.region" maxlength="32" required /></label>
          <label class="b-span">文字地点<input ref="locationInput" v-model.trim="form.detailLocation" maxlength="500" required /></label>
          <div class="b-location b-span"><button type="button" class="b-button" :disabled="locating" @click="locate">{{ locating ? '正在定位…' : '尝试定位' }}</button>
            <p v-if="locationIssue" class="b-help" role="status">{{ locationIssue }}</p>
          </div>
          <label>发现时间（北京时间）<input v-model="form.foundAt" type="datetime-local" required /></label>
          <label class="b-span">现场描述<textarea v-model.trim="form.description" rows="4" minlength="20" maxlength="500" required /></label>
          <div class="b-span"><AttachmentPicker v-model="form.photos" :minimum="1" /></div>
          <div class="b-span b-buttons">
            <button class="b-primary" :disabled="action.retryable.value">{{ action.busy.value ? '正在提交…' : '提交线索' }}</button>
            <RouterLink class="b-button" to="/clue">返回公开线索</RouterLink>
          </div>
        </fieldset>
      </form>
    </div>
  </section>
</template>
