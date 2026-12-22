import { expect, test } from '@playwright/test'
import {
  adminToken,
  centerSystemCode,
  cleanupRealConstraint,
  createRealDsdConstraint,
  createRealRole,
  createRealUserWithRoles,
  getSessionActiveRolesViaApi,
  grantRoleUiCodes,
  readBrowserAccessToken,
  replaceSessionActiveRolesViaApi,
  signIn,
} from '../support/backend'

async function prepareLiveDsdSessionConflict(prefix: string) {
  const admin = await adminToken()
  const reviewRole = await createRealRole(admin, `${prefix}_REVIEW`, '课程审核员')
  const submitRole = await createRealRole(admin, `${prefix}_SUBMIT`, '课程申报员')
  await grantRoleUiCodes(admin, reviewRole.id, centerSystemCode, ['LOGIN', 'MONGO_LOG_VIEW'])
  await grantRoleUiCodes(admin, submitRole.id, centerSystemCode, ['LOGIN', 'MONGO_LOG_VIEW'])
  const user = await createRealUserWithRoles(admin, {
    usernamePrefix: prefix.toLowerCase(),
    roleIds: [reviewRole.id, submitRole.id],
  })
  return { admin, reviewRole, submitRole, user }
}

test('UI-04-E01 收到会话冲突后自动弹窗，保存合法角色后免重登恢复原查询', async ({ page }) => {
  const { admin, reviewRole, submitRole, user } = await prepareLiveDsdSessionConflict('UI04_E01')

  const logins: string[] = []
  const roleChanges: Array<{ roleIds: number[]; version: number }> = []
  page.on('request', req => {
    const pathname = new URL(req.url()).pathname
    if (req.method() === 'POST' && pathname === '/auth/login') {
      logins.push((req.postDataJSON() as { username: string }).username)
    }
    if (req.method() === 'PUT' && pathname === '/auth/session/active-roles') {
      roleChanges.push(req.postDataJSON() as { roleIds: number[]; version: number })
    }
  })

  // 1. 先在无 DSD 冲突状态下真实登录，使会话同时激活 reviewRole + submitRole
  await page.goto('/login')
  await signIn(page, user.username)
  await expect(page.getByRole('navigation', { name: '主导航' })).toBeVisible()

  // 2. 管理员在真实后端新增启用 DSD 动态互斥规则，使该在途会话立即进入动态冲突态
  const dsdRule = await createRealDsdConstraint(
    admin,
    centerSystemCode,
    [reviewRole.id, submitRole.id],
    '测试规则要求只保留一个角色',
  )

  try {
    const denied = page.waitForResponse(
      response => response.url().includes('/api/v1/system-logs') && response.status() === 403,
    )
    const roleRead = page.waitForResponse(
      response =>
        new URL(response.url()).pathname === '/auth/session/active-roles' &&
        response.request().method() === 'GET',
    )

    await page
      .getByRole('navigation', { name: '主导航' })
      .getByRole('link', { name: '运行与安全日志' })
      .click()

    await denied
    const modal = page.getByRole('dialog', { name: '切换当前会话激活角色' })
    await expect(modal).toBeVisible()
    await expect(modal.getByTestId('conflict-reasons-alert')).toBeVisible()

    // 验证高频只读请求由 Vite 双平面代理真实分流到 FullPower WebFlux + R2DBC 平面
    expect((await roleRead).headers()['x-rbac3-plane']).toBe('fullpower-reactive')

    await modal.getByTestId(`activatable-role-${submitRole.code}`).getByRole('checkbox').uncheck()
    await modal.getByTestId('submit-session-recovery').click()
    await expect(modal).not.toBeVisible()

    expect(roleChanges).toHaveLength(1)
    expect(roleChanges[0]?.roleIds).toEqual([reviewRole.id])

    // 免重新登录即可正常读取真实 MongoDB 运行日志列表
    await expect(page.locator('table tbody tr').first()).toBeVisible()
    expect(logins).toEqual([user.username])
  } finally {
    await cleanupRealConstraint(admin, dsdRule.id)
  }
})

test('UI-04-E02 提交仍冲突的角色组合时提示原因并保留勾选', async ({ page }) => {
  const { admin, reviewRole, submitRole, user } = await prepareLiveDsdSessionConflict('UI04_E02')

  const logins: string[] = []
  page.on('request', req => {
    if (req.method() === 'POST' && new URL(req.url()).pathname === '/auth/login') {
      logins.push((req.postDataJSON() as { username: string }).username)
    }
  })

  await page.goto('/login')
  await signIn(page, user.username)
  await expect(page.getByRole('navigation', { name: '主导航' })).toBeVisible()

  const dsdRule = await createRealDsdConstraint(
    admin,
    centerSystemCode,
    [reviewRole.id, submitRole.id],
    '测试规则要求只保留一个角色',
  )

  try {
    await page
      .getByRole('navigation', { name: '主导航' })
      .getByRole('link', { name: '运行与安全日志' })
      .click()

    const modal = page.getByRole('dialog', { name: '切换当前会话激活角色' })
    await expect(modal).toBeVisible()

    const reviewer = modal.getByTestId(`activatable-role-${reviewRole.code}`).getByRole('checkbox')
    const submitter = modal.getByTestId(`activatable-role-${submitRole.code}`).getByRole('checkbox')
    await expect(reviewer).toBeChecked()
    await expect(submitter).toBeChecked()

    const rejectedPut = page.waitForResponse(
      res =>
        new URL(res.url()).pathname === '/auth/session/active-roles' &&
        res.request().method() === 'PUT',
    )
    await modal.getByTestId('submit-session-recovery').click()
    expect((await rejectedPut).status()).toBe(409)

    await expect(modal.getByTestId('recovery-error')).toBeVisible()
    await expect(reviewer).toBeChecked()
    await expect(submitter).toBeChecked()
    expect(logins).toHaveLength(1)
  } finally {
    await cleanupRealConstraint(admin, dsdRule.id)
  }
})

test('UI-04-E03 旧版本保存后重新读取并按最新版本提交原草稿', async ({ page }) => {
  const { admin, reviewRole, submitRole, user } = await prepareLiveDsdSessionConflict('UI04_E03')

  const roleChanges: Array<{ roleIds: number[]; version: number }> = []
  page.on('request', req => {
    if (req.method() === 'PUT' && new URL(req.url()).pathname === '/auth/session/active-roles') {
      roleChanges.push(req.postDataJSON() as { roleIds: number[]; version: number })
    }
  })

  await page.goto('/login')
  await signIn(page, user.username)
  await expect(page.getByRole('navigation', { name: '主导航' })).toBeVisible()

  const dsdRule = await createRealDsdConstraint(
    admin,
    centerSystemCode,
    [reviewRole.id, submitRole.id],
    '测试规则要求只保留一个角色',
  )

  try {
    await page
      .getByRole('navigation', { name: '主导航' })
      .getByRole('link', { name: '运行与安全日志' })
      .click()

    const modal = page.getByRole('dialog', { name: '切换当前会话激活角色' })
    await expect(modal).toBeVisible()

    const submitter = modal.getByTestId(`activatable-role-${submitRole.code}`).getByRole('checkbox')
    await expect(submitter).toBeChecked()
    await submitter.uncheck()

    // 模拟同一会话在另一标签页抢先提交更新，使真实数据库中的会话 version 递增 +1
    const browserToken = await readBrowserAccessToken(page)
    const beforeState = await getSessionActiveRolesViaApi(browserToken)
    const bumpedState = await replaceSessionActiveRolesViaApi(
      browserToken,
      [submitRole.id],
      beforeState.version,
    )
    expect(bumpedState.version).toBe(beforeState.version + 1)

    await modal.getByTestId('submit-session-recovery').click()
    await expect(modal.getByTestId('version-reload-notice')).toBeVisible()
    await expect(submitter).not.toBeChecked()

    await modal.getByTestId('submit-session-recovery').click()
    await expect(modal).not.toBeVisible()

    expect(roleChanges).toEqual([
      { roleIds: [reviewRole.id], version: beforeState.version },
      { roleIds: [reviewRole.id], version: bumpedState.version },
    ])
  } finally {
    await cleanupRealConstraint(admin, dsdRule.id)
  }
})
