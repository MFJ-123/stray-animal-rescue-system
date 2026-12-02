<script setup lang="ts">
import { reactive } from 'vue'
import type { Priority } from '../../api/clue'
import { rescueApi, type TaskRow } from '../../api/rescue'
import type { Command } from '../../api/bCommands'
import { priorities } from './labels'

const props = defineProps<{ task: TaskRow; disabled: boolean }>()
const emit = defineEmits<{ run: [make: () => Command<unknown>, message: string] }>()
const transfer = reactive({ mode: 'assign', owner: '', reason: '' })
const acceptance = reactive({ decision: 'APPROVE' as 'APPROVE' | 'RETURN', reason: '' })
const priority = reactive({ value: props.task.priority as Priority, reason: '' })
const cancellation = reactive({ reason: '' })
</script>
<template>
  <section class="b-operations" aria-label="管理任务">
    <details v-if="['OPEN','CLAIMED','IN_PROGRESS'].includes(task.state)" class="b-operation"><summary>指派与转派</summary>
      <form @submit.prevent="emit('run', () => rescueApi.transfer(task.taskId, task.version, transfer.mode === 'assign' ? transfer.owner : null, transfer.reason), '负责人已更新。')">
        <fieldset :disabled="disabled">
          <label>处理方式<select v-model="transfer.mode">
            <option value="assign">指派或转派</option><option v-if="task.state !== 'OPEN'" value="reopen">退回待认领</option>
          </select></label>
          <label v-if="transfer.mode === 'assign'">新负责人编号<input v-model.trim="transfer.owner" inputmode="numeric" required /></label>
          <label>转派原因<textarea v-model.trim="transfer.reason" maxlength="500" required rows="2" /></label>
          <button class="b-primary">保存转派</button>
        </fieldset>
      </form>
    </details>
    <details v-if="task.state === 'PENDING_ACCEPTANCE'" class="b-operation" open><summary>验收任务</summary>
      <form @submit.prevent="emit('run', () => rescueApi.acceptance(task.taskId, task.version, acceptance.decision, acceptance.reason || undefined), '验收决定已保存。')">
        <fieldset :disabled="disabled">
          <label>验收决定<select v-model="acceptance.decision"><option value="APPROVE">验收通过</option><option value="RETURN">退回补充</option></select></label>
          <label>验收意见<textarea v-model.trim="acceptance.reason" maxlength="500" :required="acceptance.decision === 'RETURN'" rows="2" /></label>
          <button class="b-primary">提交验收决定</button>
        </fieldset>
      </form>
    </details>
    <template v-if="!['COMPLETED','CANCELLED'].includes(task.state)">
      <details class="b-operation"><summary>调整优先级</summary>
        <form @submit.prevent="emit('run', () => rescueApi.priority(task.taskId, task.version, priority.value, priority.reason), '优先级已更新。')">
          <fieldset :disabled="disabled">
            <label>任务优先级<select v-model="priority.value"><option v-for="(label, value) in priorities" :key="value" :value="value">{{ label }}</option></select></label>
            <label>调整原因<textarea v-model.trim="priority.reason" maxlength="500" required rows="2" /></label>
            <button class="b-primary">保存优先级</button>
          </fieldset>
        </form>
      </details>
      <details class="b-operation"><summary>取消任务</summary>
        <form @submit.prevent="emit('run', () => rescueApi.cancel(task.taskId, task.version, cancellation.reason), '任务已取消。')">
          <fieldset :disabled="disabled">
            <label>取消原因<textarea v-model.trim="cancellation.reason" maxlength="500" required rows="2" /></label>
            <button class="b-danger">确认取消任务</button>
          </fieldset>
        </form>
      </details>
    </template>
  </section>
</template>
