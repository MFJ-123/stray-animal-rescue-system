import { ref, shallowRef } from 'vue'
import { mutationError } from '../../api/bCommands'
import { label } from './labels'

export function useBLoad<T>() {
  const data = shallowRef<T>()
  const busy = ref(false)
  const issue = ref('')
  let generation = 0

  async function load(fetch: () => Promise<T>, strict = false) {
    const attempt = ++generation
    busy.value = true
    issue.value = ''
    try {
      const value = await fetch()
      if (generation === attempt) data.value = value
    } catch (error) {
      if (generation === attempt) issue.value = mutationError(error, label)
      if (strict) throw error
    } finally {
      if (generation === attempt) busy.value = false
    }
  }

  function reset() {
    generation++
    data.value = undefined
    busy.value = false
    issue.value = ''
  }

  return { data, busy, issue, load, reset }
}
