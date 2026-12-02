<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { errorText, refreshMe } from '../../api/access'
import { exportUrl, loadSummary, type Summary } from '../../api/notice'
import { displayTime } from '../../api/operations'

const from = ref(''), to = ref(''), dimension = ref('FOLLOWUP'), summary = ref<Summary | null>(null)
const busy = ref(false), error = ref(''), notice = ref('')
async function action(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true; error.value = ''; notice.value = ''
  try { await work() } catch (e) { error.value = errorText(e) } finally { busy.value = false }
}
const load = () => action(async () => { summary.value = await loadSummary(from.value, to.value, dimension.value) })
const download = () => action(async () => {
  const response = await fetch(exportUrl(from.value, to.value, dimension.value), { credentials: 'same-origin' })
  if (!response.ok) throw new Error('导出失败，请确认当前账户有统计权限')
  const blob = await response.blob()
  const link = document.createElement('a')
  link.href = URL.createObjectURL(blob); link.download = 'summary.csv'; link.click(); URL.revokeObjectURL(link.href)
  notice.value = '已生成脱敏汇总文件（UTF-8 带 BOM，可直接用表格软件打开）。'
})
onMounted(() => action(async () => { await refreshMe(); await load() }))
</script>
<template>
  <section class="page-heading"><div><p class="eyebrow">消息与运营</p><h1>业务统计</h1><p class="lead">按线索提交、任务完成、领养交接与回访应访日聚合；只导出汇总，不含个人身份信息。</p></div></section>
  <p v-if="error" class="error-message" role="alert">{{ error }}</p><p v-if="notice" class="success-message" role="status">{{ notice }}</p>
  <section class="form-panel"><h2>统计条件</h2>
    <form class="audit-filters" @submit.prevent="load">
      <label>维度<select v-model="dimension"><option value="FOLLOWUP">退养与回访</option><option value="CLUE">救助线索</option><option value="TASK">救助任务</option><option value="ADOPTION">领养申请</option></select></label>
      <label>开始日期<input v-model="from" type="date" /></label>
      <label>结束日期<input v-model="to" type="date" /></label>
      <button class="primary-button" :disabled="busy">统计</button>
      <button class="secondary-button" :disabled="busy" type="button" @click="download">导出 CSV</button>
    </form>
    <p class="field-help">口径：预留不算领养；任务完成且结果为已救助才计成功救助；退养接回计入 RETURN_RECEIVED。</p>
  </section>
  <section v-if="summary" class="form-panel">
    <h2>统计结果 <span class="module-state">{{ summary.dimension }} · {{ summary.from }} 至 {{ summary.to }}</span></h2>
    <p class="field-help">生成于 {{ displayTime(summary.generatedAt) }}，共 {{ summary.rows.length }} 行。</p>
    <p v-if="!summary.rows.length" class="field-help">该区间没有可统计的数据。</p>
    <table v-else class="summary-table">
      <thead><tr><th>指标</th><th>取值</th></tr></thead>
      <tbody><tr v-for="row in summary.rows" :key="row.key"><td>{{ row.key }}</td><td>{{ row.value }}</td></tr></tbody>
    </table>
  </section>
</template>
<style scoped>
.summary-table { width: 100%; border-collapse: collapse; margin-top: 12px; font-size: 14px }
.summary-table th, .summary-table td { border-bottom: 1px solid #E4EAE5; padding: 8px 10px; text-align: left }
.summary-table th { background: #F2F6F3; font-weight: 600 }
</style>
