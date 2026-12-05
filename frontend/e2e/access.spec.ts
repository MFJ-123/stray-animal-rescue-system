import { test, expect, type APIRequestContext, type Page } from '@playwright/test'

const password = 'BrowserFixture123'
const unique = () => Date.now().toString(36) + Math.random().toString(36).slice(2, 7)
async function mutate(api: APIRequestContext, path: string, data?: unknown, method = 'POST') {
  const csrf = await (await api.get('/api/v1/csrf')).json()
  return api.fetch(`/api/v1${path}`, { method, data, headers: { 'X-XSRF-TOKEN': csrf.data.token } })
}
async function login(page: Page, account: string, secret: string) {
  await page.goto('/#/login')
  await page.getByLabel('账号', { exact: true }).fill(account)
  await page.getByLabel('密码', { exact: true }).fill(secret)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page.getByRole('heading', { name: '个人账户', exact: true })).toBeVisible()
}

test('register, login, profile, volunteer application and password change', async ({ page }) => {
  const account = 'ui' + unique()
  await page.goto('/#/login')
  await page.getByRole('button', { name: '还没有账户？立即注册' }).click()
  await page.getByLabel('账号', { exact: true }).fill(account)
  await page.getByLabel('昵称', { exact: true }).fill('页面测试用户')
  await page.getByLabel('密码', { exact: true }).fill('12345678')
  await page.getByRole('button', { name: '注册', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('密码')
  await page.getByLabel('密码', { exact: true }).fill(password)
  await page.getByRole('button', { name: '注册', exact: true }).click()
  await expect(page.getByRole('status')).toContainText('注册成功')
  await page.getByLabel('密码', { exact: true }).fill(password)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page.getByRole('heading', { name: '个人账户', exact: true })).toBeVisible()
  await page.getByLabel('昵称', { exact: true }).fill('修改后的昵称')
  await page.getByLabel('联系方式', { exact: true }).fill('test@example.invalid')
  await page.getByRole('button', { name: '保存资料' }).click()
  await expect(page.getByRole('status')).toContainText('个人资料已保存')
  await page.getByLabel('申请说明').fill('我希望参加校园流浪动物救助志愿服务')
  await page.getByRole('button', { name: '提交志愿者申请' }).click()
  await expect(page.locator('.history-item')).toHaveCount(1)
  await expect(page.locator('.history-item')).toContainText('待审核')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.getByLabel('原密码', { exact: true }).fill(password)
  await page.getByLabel('新密码', { exact: true }).fill('UpdatedBrowser123')
  await page.getByRole('button', { name: '修改密码并退出' }).click()
  await expect(page.getByRole('heading', { name: '登录你的账户' })).toBeVisible()
  await login(page, account, 'UpdatedBrowser123')
  await page.getByRole('button', { name: '退出登录', exact: true }).click()
  await expect(page.getByRole('heading', { name: '登录你的账户' })).toBeVisible()
})

test('admin can configure roles, review qualification and see suspension dependencies', async ({ page, browser }) => {
  const admin = process.env.SAR_E2E_ADMIN_ACCOUNT, secret = process.env.SAR_E2E_ADMIN_PASSWORD
  test.skip(!admin || !secret, '管理流程需通过环境变量提供独立测试管理员，不使用内置默认密码')
  const applicant = await browser.newContext({ baseURL: process.env.SAR_E2E_URL || 'http://127.0.0.1:5173' })
  const account = 'app' + unique(), nickname = '申请人' + unique().slice(-5)
  expect((await mutate(applicant.request, '/accounts', { account, password, nickname })).ok()).toBe(true)
  expect((await mutate(applicant.request, '/sessions', { account, password })).ok()).toBe(true)
  expect((await mutate(applicant.request, '/volunteer-requests', { material: '本人自愿参与校园救助并服从工作安排', requestKey: 'ui-' + unique() })).ok()).toBe(true)
  await login(page, admin!, secret!)
  await page.goto('/#/access/roles')
  await page.getByLabel('账号或昵称').fill(admin!)
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await page.getByRole('button', { name: '配置角色' }).first().click()
  await page.getByLabel('救助管理员', { exact: true }).check()
  await page.getByLabel('变更原因').fill('增加救助管理角色以完成审核流程验证')
  await page.getByRole('button', { name: '保存管理角色' }).click()
  await expect(page.getByRole('status')).toContainText('管理角色已保存')
  await page.goto('/#/access/review')
  const record = page.locator('.history-item').filter({ hasText: nickname })
  await record.getByRole('button', { name: '审核申请' }).click()
  await page.getByLabel('审核意见').fill('申请材料完整且符合志愿者资格要求')
  await page.getByRole('button', { name: '提交审核' }).click()
  await expect(record).toContainText('已通过')
  const me = await (await applicant.request.get('/api/v1/accounts/me')).json()
  expect(me.data.volunteerState).toBe('ACTIVE')

  // 造一条真实未结责任：申请人上传附件、上报线索，管理员核实后建一条由他负责的任务。
  // 责任汇总原本靠“模块缺失”才显示不可暂停，三个模块都注册后必须换成真实责任。
  const photo = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAIAAAD8GO2jAAAAKklEQVR4nGMQSemhKWIYtWDUglELRi0YtWDUglELRi0YtWDUglELhooFAJ2AED27AFLAAAAAAElFTkSuQmCC', 'base64')
  const csrf = await (await applicant.request.get('/api/v1/csrf')).json()
  const upload = await applicant.request.post('/api/v1/attachments', {
    headers: { 'X-XSRF-TOKEN': csrf.data.token },
    multipart: { file: { name: 'responsibility.png', mimeType: 'image/png', buffer: photo } },
  })
  expect(upload.status(), await upload.text()).toBe(200)
  const attachmentId = (await upload.json()).data.id as string
  const types = (await (await applicant.request.get('/api/v1/animals/types')).json()).data as { code: string; id: string }[]
  const clue = await (await mutate(applicant.request, '/clues', {
    typeId: types.find(type => type.code === 'CAT')!.id,
    region: '责任核查区域',
    detailLocation: '责任核查地点-' + unique(),
    foundAt: new Date().toISOString(),
    description: '为资格暂停前的责任核查准备的真实线索，核实后交给申请人负责执行。',
    attachmentIds: [attachmentId],
    requestKey: 'ui-clue-' + unique(),
  })).json()
  const clueId = clue.data.clueId as string
  expect((await mutate(page.request, '/clues/' + clueId + '/review', {
    expectedVersion: clue.data.version, decision: 'VERIFIED', reason: '现场情况已核实，可以进入任务执行',
  })).ok()).toBe(true)
  expect((await mutate(page.request, '/tasks', {
    clueId: clueId, area: '责任核查区域', detail: '按线索就近安排申请人执行现场救助',
    collaboratorLimit: 0, ownerId: me.data.id, requestKey: 'ui-task-' + unique(),
  })).ok()).toBe(true)
  await page.goto('/#/access/volunteers')
  await page.getByLabel('账号或昵称').fill(account)
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await page.getByRole('button', { name: '管理资格' }).first().click()
  await page.getByRole('button', { name: '查询未结责任' }).click()
  await expect(page.locator('.responsibility-report')).toContainText('负责的未结救助任务')
  await expect(page.getByRole('button', { name: '核查并暂停资格' })).toBeDisabled()
  const state = await (await applicant.request.get('/api/v1/accounts/me')).json()
  expect(state.data.volunteerState).toBe('ACTIVE')
  await applicant.close()
})

test('ordinary user cannot access management data', async ({ page }) => {
  const account = 'deny' + unique()
  expect((await mutate(page.request, '/accounts', { account, password, nickname: '权限测试' })).ok()).toBe(true)
  await login(page, account, password)
  await page.goto('/#/access/roles')
  await expect(page.getByRole('alert')).toContainText('没有此管理权限')
  expect((await page.request.get('/api/v1/accounts')).status()).toBe(403)
})

test('lost profile response can be retried with the same key and only one version change', async ({ page }) => {
  const account = 'retry' + unique()
  expect((await mutate(page.request, '/accounts', { account, password, nickname: '重试测试' })).ok()).toBe(true)
  await login(page, account, password)
  const before = (await (await page.request.get('/api/v1/accounts/me')).json()).data
  const bodies: string[] = []
  await page.route('**/api/v1/accounts/me', async route => {
    if (route.request().method() !== 'PATCH') { await route.continue(); return }
    bodies.push(route.request().postData()!)
    if (bodies.length === 1) {
      const committed = await route.fetch()
      expect(committed.status()).toBe(200)
      await route.abort('failed') // The server committed; the browser never receives that success.
    } else await route.continue()
  })
  await page.getByLabel('昵称', { exact: true }).fill('网络重试后昵称')
  await page.getByRole('button', { name: '保存资料' }).click()
  await expect(page.getByRole('alert')).toContainText('无法连接服务')
  expect(bodies).toHaveLength(1)
  await page.getByRole('button', { name: '保存资料' }).click()
  await expect(page.getByRole('status')).toContainText('个人资料已保存')
  expect(bodies).toHaveLength(2)
  expect(bodies[1]).toBe(bodies[0])
  const after = (await (await page.request.get('/api/v1/accounts/me')).json()).data
  expect(after.version).toBe(before.version + 1)
  expect(after.nickname).toBe('网络重试后昵称')
})
