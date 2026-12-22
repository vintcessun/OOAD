import { expect, test } from '@playwright/test'
import {
  addRealInheritanceEdge,
  adminToken,
  centerSystemCode,
  createGrantableTestSystemTree,
  createRealRole,
  createRealUserWithRoles,
  getRealRoleGrants,
  grantRoleUiCodes,
  setRealRoleStatus,
  signIn,
} from '../support/backend'

test('UI-03-E01 授权树目录没有勾选项并展示有效与断开的来源', async ({ page }) => {
  const admin = await adminToken()
  const tree = await createGrantableTestSystemTree(admin)

  // 在真实后端构建菱形继承：senior -> { branchA(启用), branchB(停用) } -> leaf
  const senior = await createRealRole(admin, 'UI03_REVIEW', '课程审核角色')
  const branchA = await createRealRole(admin, 'UI03_TRACK_A', '启用支路角色')
  const branchB = await createRealRole(admin, 'UI03_TRACK_B', '停用支路角色')
  const leaf = await createRealRole(admin, 'UI03_READER', '底层权限角色')

  await grantRoleUiCodes(admin, leaf.id, tree.system.code, ['LOGIN', 'REPORTS'])
  await grantRoleUiCodes(admin, senior.id, tree.system.code, ['LOGIN'])
  await addRealInheritanceEdge(admin, senior.id, branchA.id)
  await addRealInheritanceEdge(admin, branchA.id, leaf.id)
  await addRealInheritanceEdge(admin, senior.id, branchB.id)
  await addRealInheritanceEdge(admin, branchB.id, leaf.id)
  await setRealRoleStatus(admin, branchB.id, 'DISABLED', branchB.version)

  const viewerRole = await createRealRole(admin, 'UI03_VIEWER', '溯源审阅员')
  await grantRoleUiCodes(admin, viewerRole.id, centerSystemCode, ['LOGIN', 'ROLE_HIER_VIEW'])
  const viewer = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_grant_tree',
    roleIds: [viewerRole.id],
  })

  await page.goto(`/roles?roleId=${senior.id}&system=${tree.system.code}`)
  await signIn(page, viewer.username)

  const directory = page.getByTestId('tree-row-GROUP')
  await expect(directory).toBeVisible()
  await expect(directory.getByRole('checkbox')).toHaveCount(0)

  await page.getByTestId('tree-row-REPORTS').click()
  const paths = page.getByTestId('provenance-path-card')
  await expect(paths).toHaveCount(2)
  await expect(page.locator('[data-testid="provenance-path-card"]').filter({ hasText: '状态：有效' })).toHaveCount(1)
  await expect(page.locator('[data-testid="provenance-path-card"]').filter({ hasText: '状态：已断开' })).toHaveCount(1)
})

test('UI-03-E02 正常保存授权并在刷新后回读', async ({ page }) => {
  const admin = await adminToken()
  const tree = await createGrantableTestSystemTree(admin)
  const targetRole = await createRealRole(admin, 'UI03_SAVE_ROLE', '保存回读角色')
  const baseline = await grantRoleUiCodes(admin, targetRole.id, tree.system.code, ['LOGIN'])

  const editorRole = await createRealRole(admin, 'UI03_SAVE_EDITOR', '授权保存管理员')
  await grantRoleUiCodes(admin, editorRole.id, centerSystemCode, [
    'LOGIN',
    'ROLE_HIER_VIEW',
    'ROLE_GRANT_SAVE',
  ])
  await grantRoleUiCodes(admin, editorRole.id, tree.system.code, ['LOGIN', 'REPORTS', 'WORK'])
  const editor = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_grant_save',
    roleIds: [editorRole.id],
  })

  await page.goto(`/roles?roleId=${targetRole.id}&system=${tree.system.code}`)
  await signIn(page, editor.username)

  await page.getByTestId('check-ui-REPORTS').check()
  await page.getByTestId('btn-save-grants').click()
  await expect(page.getByTestId('role-grant-feedback')).toBeVisible()

  await page.reload()
  await expect(page.getByTestId('check-ui-REPORTS')).toBeChecked()
  await expect(page.getByTestId('check-ui-WORK')).not.toBeChecked()

  const persisted = await getRealRoleGrants(admin, targetRole.id, tree.system.code)
  expect(persisted.etag).not.toBe(baseline.etag)
  expect(persisted.view.directUiResourceIds).toEqual(
    [tree.loginNode.id, tree.reportsNode.id].sort((a, b) => a - b),
  )
})

test('UI-03-E03 两个浏览器会话在同一授权基线编辑，旧版本提示并重载首笔结果', async ({
  browser,
  baseURL,
}) => {
  const admin = await adminToken()
  const tree = await createGrantableTestSystemTree(admin)
  const targetRole = await createRealRole(admin, 'UI03_CONCURRENT', '并发编辑目标角色')
  const baseline = await grantRoleUiCodes(admin, targetRole.id, tree.system.code, ['LOGIN'])

  const editorRole = await createRealRole(admin, 'UI03_CONC_EDITOR', '并发授权管理员')
  await grantRoleUiCodes(admin, editorRole.id, centerSystemCode, [
    'LOGIN',
    'ROLE_HIER_VIEW',
    'ROLE_GRANT_SAVE',
  ])
  await grantRoleUiCodes(admin, editorRole.id, tree.system.code, ['LOGIN', 'REPORTS', 'WORK'])

  const editorA = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_editor_a',
    roleIds: [editorRole.id],
  })
  const editorB = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_editor_b',
    roleIds: [editorRole.id],
  })

  const ctxA = await browser.newContext({ baseURL })
  const ctxB = await browser.newContext({ baseURL })
  const first = await ctxA.newPage()
  const second = await ctxB.newPage()

  const tagsA: string[] = []
  const tagsB: string[] = []
  const grantPath = `/api/v1/roles/${targetRole.id}/grants/${tree.system.code}`
  first.on('request', req => {
    if (req.method() === 'PUT' && new URL(req.url()).pathname === grantPath) {
      tagsA.push(req.headers()['if-match'] ?? '')
    }
  })
  second.on('request', req => {
    if (req.method() === 'PUT' && new URL(req.url()).pathname === grantPath) {
      tagsB.push(req.headers()['if-match'] ?? '')
    }
  })

  try {
    const targetUrl = `/roles?roleId=${targetRole.id}&system=${tree.system.code}`
    for (const [page, user] of [
      [first, editorA],
      [second, editorB],
    ] as const) {
      await page.goto(targetUrl)
      await signIn(page, user.username)
      await expect(page.getByTestId('tree-row-GROUP')).toBeVisible()
      await expect(page.getByTestId('tree-row-GROUP').getByRole('checkbox')).toHaveCount(0)
    }

    await first.getByTestId('check-ui-REPORTS').check()
    await second.getByTestId('check-ui-WORK').check()

    await first.getByTestId('btn-save-grants').click()
    await expect(first.getByTestId('role-grant-feedback')).toContainText('已保存角色')

    const secondPut = second.waitForResponse(
      res => new URL(res.url()).pathname === grantPath && res.request().method() === 'PUT',
    )
    await second.getByTestId('btn-save-grants').click()
    expect((await secondPut).status()).toBe(412)
    await expect(second.getByTestId('etag-412-banner')).toBeVisible()

    await second.getByRole('button', { name: '放弃草稿并重载最新授权' }).click()
    await expect(second.getByTestId('check-ui-REPORTS')).toBeChecked()
    await expect(second.getByTestId('check-ui-WORK')).not.toBeChecked()

    expect(tagsA).toEqual([baseline.etag])
    expect(tagsB).toEqual([baseline.etag])
    const finalGrants = await getRealRoleGrants(admin, targetRole.id, tree.system.code)
    expect(finalGrants.view.directUiResourceIds).toEqual(
      [tree.loginNode.id, tree.reportsNode.id].sort((a, b) => a - b),
    )
  } finally {
    await Promise.all([ctxA.close(), ctxB.close()])
  }
})
