import { ref } from 'vue'
import { currentUser, refreshMe } from '../../api/access'
import { ApiError } from '../../api/client'
import { canRetry, mutationError, type Command } from '../../api/bCommands'
import { label } from './labels'

export function useBAction(refresh?: () => Promise<void>) {
  const busy = ref(false)
  const retryable = ref(false)
  const issue = ref('')
  const notice = ref('')
  const retainedDraft = ref<Readonly<Record<string, unknown>>>()
  let submittedDraft: Readonly<Record<string, unknown>> | undefined
  let submittedBy: string | undefined
  let retryWork: (() => Promise<void>) | undefined

  async function execute(work: () => Promise<void>) {
    if (busy.value) return
    busy.value = true
    issue.value = ''
    notice.value = ''
    retainedDraft.value = undefined
    try {
      await work()
      retryWork = undefined
    } catch (error) {
      retryWork = canRetry(error) ? work : undefined
      issue.value = mutationError(error, label)
      if (retryWork) issue.value += '。可重试原提交，已保留提交内容。'
      if (error instanceof ApiError && error.status === 409 && refresh) {
        retainedDraft.value = submittedDraft
        try {
          await refresh()
          issue.value += ' 已刷新最新记录，输入已保留。'
        } catch {
          issue.value += ' 刷新失败，请手动刷新记录。'
        }
      }
      if (error instanceof ApiError && error.status === 403) {
        await refreshMe().catch(() => undefined)
      }
    } finally {
      retryable.value = Boolean(retryWork)
      busy.value = false
    }
  }

  function submit<T>(make: () => Command<T>, done: (result: T) => void | Promise<void>, message: string) {
    if (busy.value || retryWork) return
    try {
      const command = make()
      submittedDraft = command.draft
      submittedBy = currentUser.value?.id
      return execute(async () => {
        const { data } = await command.submit()
        // Only a failed submission can be retried. Refresh failures must never replay a successful command.
        notice.value = message
        try { await done(data) }
        catch { issue.value = '操作已成功。刷新记录失败，请手动刷新。' }
      })
    } catch (error) {
      notice.value = ''
      issue.value = mutationError(error, label)
    }
  }

  function retry() {
    if (!retryWork) return
    if (currentUser.value?.id !== submittedBy) {
      clear()
      issue.value = '登录账户已变更，请确认身份后重新提交。'
      return
    }
    return execute(retryWork)
  }

  function clear() {
    if (busy.value) return
    issue.value = ''
    notice.value = ''
    retainedDraft.value = undefined
    submittedDraft = undefined
    retryWork = undefined
    retryable.value = false
  }

  return { busy, retryable, issue, notice, retainedDraft, submit, retry, clear }
}
