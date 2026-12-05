export const clueStates = {
  PENDING_REVIEW: '待审核', NEEDS_INFO: '待补充', VERIFIED: '已核实', PROCESSING: '处理中',
  CLOSED: '已关闭', MERGED: '已合并', WITHDRAWN: '已撤回', REJECTED: '已驳回',
}
export const taskStates = {
  OPEN: '待认领', CLAIMED: '已认领', IN_PROGRESS: '执行中', PENDING_ACCEPTANCE: '待验收',
  COMPLETED: '已完成', CANCELLED: '已取消',
}
export const priorities = { NORMAL: '普通', HIGH: '优先' }
export const outcomes = { RESCUED: '已救助', NOT_FOUND: '未找到', OTHER: '其他' }
const extra: Record<string, string> = {
  ...clueStates, ...taskStates, ...priorities, ...outcomes, PENDING: '待确认', ACTIVE: '协作中', EXITED: '已退出', ENDED: '已结束',
  CREATED: '创建任务', STARTED: '开始执行', TRANSFERRED: '任务转派', PROGRESS: '救助进展', OBSERVATION: '协作观察',
  OBSERVATION_CONFIRMED: '已确认观察', RESULT_SUBMITTED: '提交结果', ACCEPTED: '验收通过', RESULT_RETURNED: '验收退回',
  OWNER_EXIT_REQUESTED: '申请退出负责人', PRIORITY_CHANGED: '调整优先级',
  CLUE_SUBMITTED: '上报线索', CLUE_RESUBMITTED: '补充重提', CLUE_SUPPLEMENTED: '追加补充', CLUE_REVIEWED: '审核线索',
  CLUE_WITHDRAWN: '撤回线索', CLUE_TERMINATION_REQUESTED: '申请终止任务', CLUE_MERGED: '合并线索',
  CLUE_PROCESSING: '启动救助', CLUE_CLOSED: '关闭线索', CLUE_REOPENED: '重新组织',
}
export const label = (value: string) => extra[value] ?? value

const shanghai = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
})
const shanghaiInput = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
})
export function dateLabel(value: string) {
  const date = new Date(value)
  return Number.isNaN(date.valueOf()) ? value : shanghai.format(date)
}
export function localDateInput(date = new Date()) {
  return shanghaiInput.format(date).replace(' ', 'T')
}
export function toIsoTime(local: string) {
  const date = new Date(local + ':00+08:00')
  if (Number.isNaN(date.valueOf())) throw new Error('请填写有效的发现时间')
  if (date.valueOf() > Date.now() + 300_000) throw new Error('发现时间不能超过当前时间五分钟')
  return date.toISOString()
}
