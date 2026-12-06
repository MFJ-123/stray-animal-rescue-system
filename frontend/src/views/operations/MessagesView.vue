<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { errorText, refreshMe } from '../../api/access'
import { loadInbox, markAllRead, markRead, type Inbox } from '../../api/notice'
import { displayTime } from '../../api/operations'

const read = ref(''), page = ref(1), inbox = ref<Inbox | null>(null), busy = ref(false), error = ref(''), notice = ref('')
async function action(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true; error.value = ''; notice.value = ''
  try { await work() } catch (e) { error.value = errorText(e) } finally { busy.value = false }
}
const load = async () => { inbox.value = await loadInbox(read.value, page.value) }
const search = () => action(async () => { page.value = 1; await load() })
const turn = (delta: number) => action(async () => { page.value += delta; await load() })
const one = (id: string) => action(async () => { await markRead(id); await load() })
const all = () => action(async () => { const result = await markAllRead(); notice.value = `已标记 ${result.marked} 条为已读。`; await load() })
onMounted(() => action(async () => { await refreshMe(); await load() }))
</script>
<template>
  <section class="page-heading"><div><p class="eyebrow">消息与运营</p><h1>站内消息</h1><p class="lead">业务事件按收件人与事件键各投递一条；重复投递复用原消息。</p></div></section>
  <p v-if="error" class="error-message" role="alert">{{ error }}</p><p v-if="notice" class="success-message" role="status">{{ notice }}</p>
  <section v-if="inbox" class="form-panel">
    <h2>消息列表 <span class="module-state">未读 {{ inbox.unreadCount }} / 共 {{ inbox.total }}</span></h2>
    <form class="audit-filters" @submit.prevent="search">
      <label>阅读状态<select v-model="read" @change="search"><option value="">全部</option><option value="false">未读</option><option value="true">已读</option></select></label>
      <button class="secondary-button" :disabled="busy" type="button" @click="all">全部标记已读</button>
    </form>
    <p class="field-help">阅读消息不等于完成待办，从消息进入业务页面时会再次校验权限。</p>
    <p v-if="!inbox.items.length" class="field-help">当前没有消息。</p>
    <article v-for="item in inbox.items" :key="item.id" class="history-item">
      <div><strong>{{ item.read ? '已读' : '未读' }}</strong><span class="module-state">{{ displayTime(item.createdAt) }}</span></div>
      <p class="preserve-text">{{ item.summary }}</p>
      <small>消息 #{{ item.id }} · 事件 {{ item.eventKey }}</small>
      <div v-if="!item.read"><button class="secondary-button" :disabled="busy" @click="one(item.id)">标记已读</button></div>
    </article>
    <div class="pagination"><button :disabled="busy || page <= 1" @click="turn(-1)">上一页</button><span>第 {{ page }} 页</span><button :disabled="busy || page * 20 >= inbox.total" @click="turn(1)">下一页</button></div>
  </section>
</template>
