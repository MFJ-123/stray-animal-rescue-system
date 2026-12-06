import { test, expect, type APIRequestContext, type Page } from '@playwright/test'

const password = 'BrowserFixture123'
const unique = () => Date.now().toString(36) + Math.random().toString(36).slice(2, 8)
const photo = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAIAAAD8GO2jAAAAKklEQVR4nGMQSemhKWIYtWDUglELRi0YtWDUglELRi0YtWDUglELhooFAJ2AED27AFLAAAAAAElFTkSuQmCC', 'base64')

async function mutate(api: APIRequestContext, path: string, data: unknown) {
  const csrf = await (await api.get('/api/v1/csrf')).json()
  const response = await api.post('/api/v1' + path, { data, headers: { 'X-XSRF-TOKEN': csrf.data.token } })
  const envelope = await response.json()
  expect(response.status(), JSON.stringify(envelope)).toBe(200)
  return envelope.data
}

async function testAccount(api: APIRequestContext, nickname: string) {
  const account = 'b' + unique()
  await mutate(api, '/accounts', { account, password, nickname })
  await mutate(api, '/sessions', { account, password })
}

async function noOverflow(page: Page) {
  const offenders = await page.locator('main .b-shell').evaluate(root => {
    const width = document.documentElement.clientWidth
    return [...root.querySelectorAll('button, input, select, textarea, article, .b-panel')].flatMap(el => {
      const box = el.getBoundingClientRect()
      return box.width > 0 && (box.left < -1 || box.right > width + 1) ? [el.tagName + ' ' + el.textContent?.trim().slice(0, 30)] : []
    }).concat(document.documentElement.scrollWidth > width + 1 ? ['document scroll width'] : [])
  })
  expect(offenders).toEqual([])
}

async function evidence(page: Page, path: string) {
  await page.evaluate(() => window.scrollTo(0, 0))
  await page.screenshot({ path, fullPage: true })
}

test('B rescues from report to closure and recovers 503 and a real stale version', async ({ page, browser, baseURL }, testInfo) => {
  const adminName = process.env.SAR_E2E_ADMIN_ACCOUNT
  const adminPassword = process.env.SAR_E2E_ADMIN_PASSWORD
  test.skip(!adminName || !adminPassword, '通过真实 MySQL 与启用 C4 的应用执行')
  test.setTimeout(100_000)

  const options = { baseURL, viewport: testInfo.project.use.viewport }
  const adminContext = await browser.newContext(options)
  const volunteerContext = await browser.newContext(options)
  try {
    const admin = await adminContext.newPage()
    const volunteer = await volunteerContext.newPage()
    await mutate(admin.request, '/sessions', { account: adminName, password: adminPassword })
    const supervisor = (await (await admin.request.get('/api/v1/accounts/me')).json()).data
    if (!supervisor.roles.includes('RESCUE_ADMIN')) {
      const roles = [...supervisor.roles.filter((role: string) => ['SYSTEM_ADMIN','ADOPTION_ADMIN'].includes(role)), 'RESCUE_ADMIN']
      await mutate(admin.request, '/accounts/' + supervisor.id + '/roles', {
        roles, expectedVersion: supervisor.version, reason: '仅在独立浏览器测试库验证救助管理权限',
      })
    }
    await testAccount(page.request, '测试线索上报者')
    await testAccount(volunteer.request, '测试救助志愿者')
    const application = await mutate(volunteer.request, '/volunteer-requests', {
      material: '我愿意参加校园救助并遵守现场安全工作要求。', requestKey: 'b-apply-' + unique(),
    })
    await mutate(admin.request, '/volunteer-requests/' + application.id + '/review', {
      decision: 'APPROVED', reason: '材料完整，批准独立测试志愿者资格', expectedVersion: application.version,
    })

    await page.addInitScript(() => {
      Object.defineProperty(navigator, 'geolocation', {
        configurable: true,
        value: { getCurrentPosition: (_ok: unknown, err: (reason: { code: number }) => unknown) => err({ code: 1 }) },
      })
    })
    await page.goto('/#/clue/report')
    await page.getByRole('button', { name: '尝试定位' }).click()
    await expect(page.getByLabel('文字地点')).toBeFocused()
    await expect(page.getByText('定位失败，请填写文字地点。')).toBeVisible()
    const tag = '区域' + unique()
    const exactLocation = '仅执行人员可见-' + 'A'.repeat(160)
    const description = '发现一只需要救助的动物，位置仅通过线索提交给执行人员。' + 'A'.repeat(390)
    const types = (await (await page.request.get('/api/v1/animals/types')).json()).data as { code: string; id: string }[]
    const typeId = types.find(type => type.code === 'CAT')!.id
    await page.getByRole('combobox', { name: /动物类别/ }).selectOption(typeId, { timeout: 7000 })
    await page.getByLabel('发现区域').fill(tag)
    await page.getByLabel('文字地点').fill(exactLocation)
    await page.getByLabel('现场描述').fill(description)
    // Current browser clock is read by the UI in Beijing time. Keep the test inside the allowed range.
    const picker = page.getByLabel('选择照片（最多 6 张）')
    await picker.setInputFiles(Array.from({ length: 7 }, (_, i) => ({ name: 'photo-' + i + '.png', mimeType: 'image/png', buffer: photo })))
    await expect(page.getByRole('alert')).toContainText('最多选择 6 张照片')
    await picker.setInputFiles({ name: '现场测试照片.png', mimeType: 'image/png', buffer: photo })
    await page.getByRole('button', { name: '上传已选照片' }).click()
    const uploaded = page.getByLabel('已上传照片编号（必填）')
    await expect(uploaded).toHaveValue(/^[1-9]\d*$/)
    const attachmentId = await uploaded.inputValue()
    await noOverflow(page)

    // Commit the first request on the actual backend, then simulate a lost response.
    const bodies: string[] = []
    await page.route('**/api/v1/clues', async route => {
      if (route.request().method() !== 'POST') { await route.continue(); return }
      const body = route.request().postData()!
      bodies.push(body)
      if (bodies.length === 1) {
        const result = await route.fetch()
        expect(result.status(), await result.text()).toBe(200)
        await route.fulfill({ status: 503, json: { code: 'DEPENDENCY_UNAVAILABLE', message: '暂时无法收到回执', requestId: 'b-e2e-retry', data: null } })
      } else await route.continue()
    })
    await page.getByRole('button', { name: '提交线索' }).click()
    await expect(page.getByRole('alert')).toContainText('可重试原提交')
    await expect(page.getByLabel('现场描述')).toHaveValue(description)
    await expect(page.getByRole('button', { name: '提交线索' })).toBeDisabled()
    await noOverflow(page)
    await evidence(page, testInfo.outputPath('report-retry.png'))
    await page.getByRole('button', { name: '重试原提交' }).click()
    const mineLink = page.getByRole('link', { name: /查看我的线索 #/ })
    await expect(mineLink).toBeVisible()
    expect(bodies).toHaveLength(2)
    expect(bodies[1]).toBe(bodies[0])
    expect(JSON.parse(bodies[0])).toMatchObject({ typeId, attachmentIds: [attachmentId] })
    const clueId = (await mineLink.getAttribute('href'))!.split('clueId=')[1]
    await mineLink.click()
    await expect(page.getByTestId('clue-state')).toHaveText('待审核')
    expect((await (await page.request.get('/api/v1/me/clues')).json()).data.total).toBe(1)

    await admin.goto('/#/clue/review?clueId=' + clueId)
    await expect(admin.getByTestId('clue-state')).toHaveText('待审核')
    const detail = await (await admin.request.get('/api/v1/clues/' + clueId)).json()
    const reviewId = detail.data.history[0].reviewId
    const attachment = await admin.request.get('/api/v1/clues/' + clueId + '/reviews/' + reviewId + '/attachments/' + attachmentId)
    expect(attachment.status()).toBe(200)
    const reference = (await attachment.json()).data
    expect(reference.attachmentId).toBe(attachmentId)
    const original = await admin.request.get(reference.downloadPath)
    expect(original.headers()['content-type']).toBe('image/png')
    expect(await original.body()).toEqual(photo)
    expect((await volunteer.request.get(reference.downloadPath)).status()).toBe(403)
    await admin.getByLabel('公开摘要', { exact: true }).check()
    await admin.getByLabel('公开摘要内容').fill('已对现场情况进行核实。' + 'LONGSUMMARY'.repeat(28))
    await admin.getByRole('button', { name: '保存审核决定' }).click()
    await expect(admin.getByTestId('clue-state')).toHaveText('已核实')
    await noOverflow(admin)
    const detailResponse = await page.request.get('/api/v1/public/clues/' + clueId)
    expect(detailResponse.status()).toBe(200)
    const projection = (await detailResponse.json()).data
    expect(Object.keys(projection)).toEqual(['publicSummary'])
    const listResponse = await page.request.get('/api/v1/public/clues', { params: { keyword: projection.publicSummary.slice(0, 40) } })
    expect(listResponse.status()).toBe(200)
    const listing = (await listResponse.json()).data
    expect(listing.items).toContainEqual(projection)
    for (const item of listing.items) expect(Object.keys(item)).toEqual(['publicSummary'])

    await page.goto('/#/clue?clueId=' + clueId)
    await expect(page.getByRole('heading', { name: '公开线索详情' })).toBeVisible()
    await page.getByRole('button', { name: '关注线索' }).click()
    await expect(page.getByText('已关注这条线索。')).toBeVisible()
    await expect(page.getByText(exactLocation, { exact: true })).toHaveCount(0)
    await noOverflow(page)

    await admin.getByRole('link', { name: '为此线索创建任务' }).click()
    await expect(admin.getByLabel('已核实主线索编号')).toHaveValue(clueId)
    await admin.getByLabel('行动区域').fill('测试行动区域')
    await admin.getByLabel('行动说明').fill('联系现场负责人。' + 'LONGTASK'.repeat(46))
    await admin.getByLabel('协作人数上限').fill('2')
    await admin.getByRole('button', { name: '创建救助任务' }).click()
    await expect(admin.getByTestId('task-state')).toHaveText('待认领')
    const taskId = admin.url().split('/rescue/')[1]
    await noOverflow(admin)

    await volunteer.goto('/#/rescue')
    await volunteer.getByRole('link', { name: '打开任务 ' + taskId, exact: true }).click()
    await expect(volunteer.getByTestId('task-state')).toHaveText('待认领')
    await expect(volunteer.getByText(exactLocation, { exact: true })).toHaveCount(0)
    await volunteer.getByRole('button', { name: '认领任务' }).click()
    await expect(volunteer.getByTestId('task-state')).toHaveText('已认领')
    await volunteer.getByRole('button', { name: '开始执行' }).click()
    await expect(volunteer.getByTestId('task-state')).toHaveText('执行中')
    await volunteer.getByText('提交救助结果', { exact: true }).click()
    const draft = '已完成现场救助，动物转至安全位置并已由志愿者复核。' + 'RESULT'.repeat(57)
    await volunteer.getByLabel('结果说明').fill(draft)
    await volunteer.getByLabel('未建档原因').fill('本次现场记录暂未建立正式档案')
    const before = (await (await volunteer.request.get('/api/v1/tasks/' + taskId)).json()).data.task
    await mutate(volunteer.request, '/tasks/' + taskId + '/progress', {
      expectedVersion: before.version, detail: '另一会话已经记录的现场进度',
    })
    const conflict = volunteer.waitForResponse(response => response.url().endsWith('/result') && response.status() === 409)
    await volunteer.getByRole('button', { name: '提交结果', exact: true }).click()
    await conflict
    await expect(volunteer.getByRole('alert')).toContainText('已刷新最新记录')
    await expect(volunteer.getByRole('alert')).toContainText('当前状态 执行中')
    await expect(volunteer.getByLabel('结果说明')).toHaveValue(draft)
    await expect(volunteer.getByLabel('未建档原因')).toHaveValue('本次现场记录暂未建立正式档案')
    await expect(volunteer.getByText('另一会话已经记录的现场进度', { exact: true })).toBeVisible()
    await noOverflow(volunteer)
    await evidence(volunteer, testInfo.outputPath('result-conflict.png'))
    await volunteer.getByRole('button', { name: '提交结果', exact: true }).click()
    await expect(volunteer.getByTestId('task-state')).toHaveText('待验收')

    await admin.getByRole('button', { name: '刷新任务' }).click()
    await expect(admin.getByTestId('task-state')).toHaveText('待验收')
    await admin.getByLabel('验收决定').selectOption('APPROVE')
    await admin.getByRole('button', { name: '提交验收决定' }).click()
    await expect(admin.getByTestId('task-state')).toHaveText('已完成')
    await noOverflow(admin)
    await admin.getByRole('link', { name: '主线索 #' + clueId }).click()
    await expect(admin.getByTestId('clue-state')).toHaveText('处理中')
    await admin.getByText('关闭主线索', { exact: true }).click()
    await admin.getByLabel('结案原因').fill('已验收救助任务，核对后结案')
    await admin.getByRole('button', { name: '确认关闭线索' }).click()
    await expect(admin.getByTestId('clue-state')).toHaveText('已关闭')
    await noOverflow(admin)
    await evidence(admin, testInfo.outputPath('clue-closed.png'))
  } finally {
    await Promise.all([adminContext.close(), volunteerContext.close()])
  }
})
