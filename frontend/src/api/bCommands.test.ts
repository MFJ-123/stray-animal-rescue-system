import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from './client'
import { idList, objectId, mutationError } from './bCommands'
import { attachmentIds, downloadUrl, photoFiles } from './bAttachments'
import { rescueApi } from './rescue'
import { clueApi } from './clue'
import { useBAction } from '../views/rescue/useBAction'

afterEach(() => vi.unstubAllGlobals())

function envelope(data: unknown, status = 200, code = 'OK') {
  return new Response(JSON.stringify({ code, message: code === 'OK' ? '' : '记录已更新', requestId: 'unit-b', data }), { status })
}

describe('B module transport', () => {
  it('keeps signed BIGINT ids as text and validates attachment quantities', () => {
    expect(objectId('9223372036854775807')).toBe('9223372036854775807')
    expect(() => objectId('9223372036854775808')).toThrow()
    expect(() => objectId('1e10')).toThrow()
    expect(idList('9007199254740999，63 63')).toEqual(['9007199254740999', '63'])
    expect(() => attachmentIds('1，1', 2)).toThrow()
    expect(() => attachmentIds('1,2,3,4,5,6,7', 1)).toThrow()
    const photo = new File(['image'], 'animal.png', { type: 'image/png' })
    expect(photoFiles([photo])).toEqual([photo])
    expect(() => photoFiles(Array(7).fill(photo))).toThrow()
    expect(() => photoFiles([new File(['test'], 'file.txt', { type: 'text/plain' })])).toThrow()
  })

  it('uses different requests for claim, apply, and confirm', async () => {
    const sent: { url: string; body: Record<string, unknown> }[] = []
    vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit) => {
      if (url.endsWith('/csrf')) return envelope({ token: 'unit-csrf' })
      sent.push({ url, body: JSON.parse(init.body as string) })
      return envelope({})
    }))
    await rescueApi.claim('9007199254740999', 5).submit()
    await rescueApi.apply('9007199254740999').submit()
    await rescueApi.confirm('321', 1).submit()
    expect(sent).toEqual([
      { url: '/api/v1/tasks/9007199254740999/claim', body: { expectedVersion: 5, requestKey: expect.any(String) } },
      { url: '/api/v1/tasks/9007199254740999/participants', body: { requestKey: expect.any(String) } },
      { url: '/api/v1/participants/321/confirm', body: { expectedVersion: 1 } },
    ])
  })

  it('does not duplicate an in-flight submission and retries an unchanged body after 503', async () => {
    const sent: string[] = []
    vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit) => {
      if (url.endsWith('/csrf')) return envelope({ token: 'unit-csrf' })
      sent.push(init.body as string)
      return sent.length === 1 ? envelope(null, 503, 'SERVICE_UNAVAILABLE') : envelope({ clueId: '34' })
    }))
    const form = { typeId: '1', region: '东校区', detailLocation: '测试地点', foundAt: '2026-01-01T02:00:00Z', description: '原始草稿', attachmentIds: ['71'] }
    const action = useBAction()
    const callback = vi.fn()
    const pending = action.submit(() => clueApi.report(form), callback, '已提交')
    action.submit(() => clueApi.report(form), callback, '已提交')
    await pending
    expect(sent).toHaveLength(1)
    expect(action.retryable.value).toBe(true)
    form.description = '用户更新输入'
    await action.retry()
    expect(sent).toEqual([sent[0], sent[0]])
    expect(JSON.parse(sent[1]).description).toBe('原始草稿')
    expect(callback).toHaveBeenCalledTimes(1)
  })

  it('refreshes a stale object without replacing the draft', async () => {
    const draft = { reason: '尚未保存的说明' }
    const reload = vi.fn(async () => {})
    const error = new ApiError('资料已更新', 409, 'VERSION_CONFLICT', 'unit-b',
      { currentVersion: 9, currentState: 'IN_PROGRESS', blockedTaskIds: ['33'] })
    const action = useBAction(reload)
    await action.submit(() => ({ submit: async () => { throw error } }), () => {}, '提交')
    expect(reload).toHaveBeenCalledOnce()
    expect(action.issue.value).toContain('当前状态 执行中')
    expect(action.issue.value).toContain('已刷新最新记录')
    expect(action.issue.value).toContain('当前版本 9')
    expect(draft.reason).toBe('尚未保存的说明')
    expect(action.retryable.value).toBe(false)
    expect(mutationError(error, String)).toContain('未结任务 #33')
  })

  it('rejects unsigned external paths from the download adapter', () => {
    const origin = 'https://rescue.test'
    expect(downloadUrl({ attachmentId: '71', downloadPath: '/api/v1/files/71' }, origin))
      .toBe(origin + '/api/v1/files/71')
    for (const path of ['//elsewhere.test/files', 'javascript:alert(1)', '/\\elsewhere.test/']) {
      expect(() => downloadUrl({ attachmentId: '71', downloadPath: path }, origin)).toThrow()
    }
  })
})
