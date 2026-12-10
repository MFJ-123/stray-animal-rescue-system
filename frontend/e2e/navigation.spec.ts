import { expect, test } from '@playwright/test'

test('signed-out browsing requires login and returns to the original animal for reporting', async ({ page }) => {
  let signedIn = false
  let reported = false
  const user = { id: '7', nickname: '小李', roles: ['USER'] }
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname
    let status = 200
    let data: unknown = { items: [], total: 0 }
    if (path.endsWith('/accounts/me')) {
      status = signedIn ? 200 : 401
      data = signedIn ? user : null
    } else if (path.endsWith('/public/animals/12')) {
      data = { id: '12', code: 'A000012', name: '小花', state: 'AVAILABLE' }
    } else if (path.endsWith('/csrf')) data = { token: 'fixture' }
    else if (path.endsWith('/sessions')) { signedIn = true; data = user }
    else if (path.endsWith('/reports') && route.request().method() === 'POST') {
      expect(route.request().postDataJSON()).toMatchObject({ objectId: 12, objectType: 'ANIMAL' })
      data = { id: '9' }
      reported = true
    }
    await route.fulfill({ status, json: { code: status === 200 ? 'OK' : 'UNAUTHORIZED', message: '', requestId: 'fixture', data } })
  })
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '登录你的账户' })).toBeVisible()
  await expect(page.locator('.sidebar')).toHaveCount(0)
  await expect(page.getByRole('link', { name: /浏览待领养动物|浏览公开线索/ })).toHaveCount(0)
  for (const path of ['/clue', '/animals', '/clue?clueId=4', '/animals/12']) {
    await page.goto('/#' + path)
    await expect(page.getByRole('heading', { name: '登录你的账户' })).toBeVisible()
    await expect.poll(() => new URLSearchParams(new URL(page.url()).hash.slice('#/login?'.length)).get('next')).toBe(path)
  }
  await page.getByLabel('账号', { exact: true }).fill('testuser')
  await page.getByLabel('密码', { exact: true }).fill('Example123')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(/#\/animals\/12$/)
  await page.getByRole('link', { name: '举报此动物档案' }).click()
  await expect(page.locator('.report-target')).toContainText('A000012')
  await page.getByLabel('举报说明').fill('这份公开档案的资料有误，请核实。')
  await page.getByRole('button', { name: '提交举报' }).click()
  await expect(page.locator('.action-toast')).toContainText('举报 #9 已受理')
  expect(reported).toBe(true)
  await page.getByRole('button', { name: '收起提示' }).click()
  await expect(page.locator('.action-toast')).toHaveCount(0)
  await page.goto('/#/followup/credit')
  await page.getByRole('link', { name: '返回退养与回访', exact: false }).click()
  await expect(page).toHaveURL(/#\/followup$/)
})

test('reviewing an application reveals the form and displays a conflict at the current position', async ({ page }) => {
  const items = Array.from({ length: 16 }, (_, i) => ({
    id: String(i + 1), nickname: '申请人' + (i + 1), state: 'PENDING', material: '志愿者申请材料', version: 1,
  }))
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname
    const conflict = path.endsWith('/1/review')
    let data: unknown = { items, total: items.length }
    if (path.endsWith('/accounts/me')) data = { id: '100', nickname: '管理员', roles: ['RESCUE_ADMIN'] }
    if (path.endsWith('/csrf')) data = { token: 'fixture' }
    await route.fulfill({ status: conflict ? 409 : 200, json: {
      code: conflict ? 'CONFLICT' : 'OK', message: conflict ? '申请已被其他管理员处理' : '', requestId: 'review-fixture', data,
    } })
  })
  await page.goto('/#/access/review')
  await page.getByRole('button', { name: '审核申请' }).first().click()
  const form = page.locator('.form-panel').filter({ has: page.getByRole('heading', { name: '审核申请 #1', exact: true }) })
  await expect(form).toBeFocused()
  await expect(form.getByRole('heading')).toBeInViewport()
  await form.getByLabel('审核意见').fill('已核实该申请人提交的志愿服务材料')
  await form.getByRole('button', { name: '提交审核' }).click()
  await expect(page.locator('.action-toast')).toContainText('申请已被其他管理员处理')
  await expect(page.locator('.action-toast')).toBeInViewport()
})
