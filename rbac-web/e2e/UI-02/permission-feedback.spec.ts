import { expect, test } from '@playwright/test'
import {
  adminToken,
  centerSystemCode,
  createGrantableTestSystemTree,
  createRealRole,
  createRealUserWithRoles,
  getRealRoleGrants,
  getSystemCatalog,
  grantRoleUiCodes,
  setRealUiNodeStatus,
  signIn,
} from '../support/backend'

test('UI-02-E01 只读账号看到可访问菜单和禁用说明，不能提交授权', async ({ page }) => {
  const admin = await adminToken()
  const tree = await createGrantableTestSystemTree(admin)
  const targetRole = await createRealRole(admin, 'UI02_TARGET_RO', '被查看目标角色')
  await grantRoleUiCodes(admin, targetRole.id, tree.system.code, ['LOGIN'])

  const readerRole = await createRealRole(admin, 'UI02_READER', '只读审阅角色')
  await grantRoleUiCodes(admin, readerRole.id, centerSystemCode, [
    'LOGIN',
    'ROLE_HIER_VIEW',
    'USER_VIEW',
  ])
  const reader = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_reader',
    roleIds: [readerRole.id],
  })

  // 在真实后端将 USER_VIEW 菜单临时停用，验证停用菜单自动从侧边导航隐藏且结束后完整恢复
  const centerCatalog = await getSystemCatalog(admin, centerSystemCode)
  const userMenu = centerCatalog.uiNodes.find(n => n.code === 'USER_VIEW')!
  const disabledMenu = await setRealUiNodeStatus(admin, userMenu.id, 'DISABLED', userMenu.version)

  const attemptedGrantWrites: string[] = []
  page.on('request', req => {
    if (req.method() === 'PUT' && req.url().includes(`/api/v1/roles/${targetRole.id}/grants/`)) {
      attemptedGrantWrites.push(req.headers()['if-match'] ?? '')
    }
  })

  try {
    await page.goto(`/roles?roleId=${targetRole.id}&system=${tree.system.code}`)
    await signIn(page, reader.username)

    const nav = page.getByRole('navigation', { name: '主导航' })
    await expect(nav.getByRole('link', { name: '角色与系统授权' })).toBeVisible()
    await expect(nav.getByRole('link', { name: '用户管理' })).toHaveCount(0)

    const save = page.getByTestId('btn-save-grants')
    await expect(save).toBeVisible()
    await expect(save).toBeDisabled()
    await expect(save).toHaveAttribute('title', /缺少.*保存角色系统赋权.*操作权限/)
    expect(attemptedGrantWrites).toHaveLength(0)
  } finally {
    await setRealUiNodeStatus(admin, userMenu.id, 'ENABLED', disabledMenu.version)
  }
})

test('UI-02-E02 具备对应权限的账号可触发保存请求', async ({ page }) => {
  const admin = await adminToken()
  const tree = await createGrantableTestSystemTree(admin)
  const targetRole = await createRealRole(admin, 'UI02_TARGET_RW', '被授权目标角色')
  const baseline = await grantRoleUiCodes(admin, targetRole.id, tree.system.code, ['LOGIN'])

  const editorRole = await createRealRole(admin, 'UI02_EDITOR', '授权编辑管理员')
  await grantRoleUiCodes(admin, editorRole.id, centerSystemCode, [
    'LOGIN',
    'ROLE_HIER_VIEW',
    'ROLE_GRANT_SAVE',
  ])
  // 真实后端强制校验操作者当前会话授权委派上界（OperatorPrivilegeCeilingPolicy）
  await grantRoleUiCodes(admin, editorRole.id, tree.system.code, ['LOGIN', 'REPORTS', 'WORK'])
  const editor = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_allowed_editor',
    roleIds: [editorRole.id],
  })

  const sentIfMatches: string[] = []
  page.on('request', req => {
    if (req.method() === 'PUT' && req.url().includes(`/api/v1/roles/${targetRole.id}/grants/${tree.system.code}`)) {
      sentIfMatches.push(req.headers()['if-match'] ?? '')
    }
  })

  await page.goto(`/roles?roleId=${targetRole.id}&system=${tree.system.code}`)
  await signIn(page, editor.username)

  const save = page.getByTestId('btn-save-grants')
  await page.getByTestId('check-ui-WORK').check()
  await expect(save).toBeEnabled()
  await save.click()
  await expect(page.getByTestId('role-grant-feedback')).toContainText('已保存角色')

  expect(sentIfMatches).toEqual([baseline.etag])
  const after = await getRealRoleGrants(admin, targetRole.id, tree.system.code)
  expect(after.etag).not.toBe(baseline.etag)
  expect(after.view.directUiResourceIds).toEqual(
    [tree.loginNode.id, tree.workNode.id].sort((a, b) => a - b),
  )
})
