import { expect, test } from '@playwright/test'
import {
  accountPassword,
  adminToken,
  centerSystemCode,
  createGrantableTestSystemTree,
  createRealRole,
  createRealUserWithRoles,
  grantRoleUiCodes,
  logoutTokenViaApi,
  readBrowserAccessToken,
  signIn,
} from '../support/backend'

test('UI-01-E01 访客的管理深链在登录之后恢复', async ({ page }) => {
  const admin = await adminToken()
  const tree = await createGrantableTestSystemTree(admin)
  const viewerRole = await createRealRole(admin, 'UI01_DEEPLINK', '深链访客角色')
  await grantRoleUiCodes(admin, viewerRole.id, centerSystemCode, ['LOGIN', 'ROLE_HIER_VIEW'])
  await grantRoleUiCodes(admin, viewerRole.id, tree.system.code, ['LOGIN'])
  const user = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_deep_link',
    roleIds: [viewerRole.id],
  })

  const deepLink = `/roles?roleId=${viewerRole.id}&system=${tree.system.code}`
  await page.goto(deepLink)
  await expect(page).toHaveURL(/\/login\?redirect=/)
  expect(new URL(page.url()).searchParams.get('redirect')).toBe(deepLink)

  await signIn(page, user.username)
  await expect(page).toHaveURL(new RegExp(`/roles\\?roleId=${viewerRole.id}&system=${tree.system.code}`))
  await expect(page.getByTestId('tree-row-LOGIN')).toBeVisible()
})

test('UI-01-E02 首次改密前拦截深链，73 字节禁用提交，72 字节保存后可重新登录', async ({ page }) => {
  const admin = await adminToken()
  const viewerRole = await createRealRole(admin, 'UI01_FIRST_PWD', '首登改密角色')
  await grantRoleUiCodes(admin, viewerRole.id, centerSystemCode, ['LOGIN', 'ROLE_HIER_VIEW'])
  const user = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_first_login',
    roleIds: [viewerRole.id],
    mustChangePassword: true,
  })

  const passwordRequests: Array<{ oldPassword: string; newPassword: string }> = []
  page.on('request', req => {
    if (req.method() === 'PUT' && new URL(req.url()).pathname === '/auth/me/password') {
      passwordRequests.push(req.postDataJSON() as { oldPassword: string; newPassword: string })
    }
  })

  const deepLink = `/roles?roleId=${viewerRole.id}`
  await page.goto(deepLink)
  await expect(page).toHaveURL(/\/login\?redirect=/)
  expect(new URL(page.url()).searchParams.get('redirect')).toBe(deepLink)

  await signIn(page, user.username)
  await expect(page.getByRole('heading', { name: '首次登录安全改密' })).toBeVisible()

  await page.goto('/roles')
  await expect(page).toHaveURL(/\/change-password/)

  // 4 + 22*3 + 2 = 72 UTF-8 字节；多加 'c' 为 73 字节
  const allowed = 'Aa1!' + '课'.repeat(22) + 'ab'
  await page.locator('#old-pwd').fill(accountPassword)
  await page.locator('#new-pwd').fill(allowed + 'c')
  await page.locator('#confirm-pwd').fill(allowed + 'c')
  await expect(page.getByRole('button', { name: '确认修改并重新登录' })).toBeDisabled()
  expect(passwordRequests).toHaveLength(0)

  await page.locator('#new-pwd').fill(allowed)
  await page.locator('#confirm-pwd').fill(allowed)
  await page.locator('form button[type=submit]').click()
  await expect(page).toHaveURL(/\/login\?password=updated/)
  expect(passwordRequests).toEqual([{ oldPassword: accountPassword, newPassword: allowed }])

  await signIn(page, user.username, allowed)
  await expect(page.getByRole('navigation', { name: '主导航' })).toBeVisible()
})

test('UI-01-E03 旧会话过期后跳回登录页并显示原因', async ({ page }) => {
  const admin = await adminToken()
  const tree = await createGrantableTestSystemTree(admin)
  const viewerRole = await createRealRole(admin, 'UI01_EXPIRED', '会话失效角色')
  await grantRoleUiCodes(admin, viewerRole.id, centerSystemCode, ['LOGIN', 'ROLE_HIER_VIEW'])
  await grantRoleUiCodes(admin, viewerRole.id, tree.system.code, ['LOGIN'])
  const user = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_expired_session',
    roleIds: [viewerRole.id],
  })

  await page.goto(`/roles?roleId=${viewerRole.id}&system=${tree.system.code}`)
  await signIn(page, user.username)
  await expect(page.getByTestId('tree-row-LOGIN')).toBeVisible()

  // 在真实后端撤销当前浏览器持有的会话与 jti，模拟服务端会话已失效/过期
  const activeToken = await readBrowserAccessToken(page)
  await logoutTokenViaApi(activeToken)

  await page.reload()
  await expect(page).toHaveURL(/\/login\?.*reason=expired/)
  await expect(page.getByText(/会话已过期|登录已失效|登录状态已过期/)).toBeVisible()
  await expect(page.getByTestId('tree-row-LOGIN')).toHaveCount(0)
})
