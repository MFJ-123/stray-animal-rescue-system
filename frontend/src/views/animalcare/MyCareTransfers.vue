<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { currentUser, errorText } from '../../api/access'
import { confirmTransfer, myPendingTransfers, newRequestKey, type TransferItem } from '../../api/animalcare'

const items = ref<TransferItem[]>([])
const busy = ref(false)
const error = ref('')
const notice = ref('')
async function refresh() {
  busy.value = true
  error.value = ''
  try { items.value = (await myPendingTransfers()).data }
  catch (failure) { error.value = errorText(failure) }
  finally { busy.value = false }
}
async function sign(item: TransferItem) {
  busy.value = true
  notice.value = ''
  try {
    const result = await confirmTransfer(item.id, item.version, newRequestKey())
    notice.value = result.data.blocker || '双方已确认，照护责任已转给接收人。'
  } catch (failure) {
    await refresh()
    error.value = errorText(failure)
    return
  }
  await refresh()
}
onMounted(refresh)
</script>

<template>
  <section class="form-panel">
    <h2>我的照护交接</h2>
    <p>救助管理员发起交接后，原照护人和接收人分别在这里确认。双方确认后才变更照护人。</p>
    <button type="button" :disabled="busy" @click="refresh">刷新交接单</button>
    <p v-if="notice" role="status">{{ notice }}</p>
    <p v-if="error" class="error-message" role="alert">{{ error }}</p>
    <p v-if="!error && !busy && !items.length">当前没有需要你确认的照护交接。只有管理员已发起、状态为 PENDING、且你在“原照护人”或“接收人”一栏时才会出现在这里。</p>
    <article v-for="item in items" :key="item.id" class="history-item">
      <strong>动物档案 A{{ item.animalId.padStart(6, '0') }} · 交接单 #{{ item.id }}</strong>
      <p>原照护人 {{ item.fromName }}（{{ item.fromAt ? '已确认' : '待确认' }}） → 接收人 {{ item.toName }}（{{ item.toAt ? '已确认' : '待确认' }}）</p>
      <button v-if="!(item.fromId === currentUser?.id ? item.fromAt : item.toAt)" class="primary-button" :disabled="busy" @click="sign(item)">我确认这次交接</button>
    </article>
  </section>
</template>
