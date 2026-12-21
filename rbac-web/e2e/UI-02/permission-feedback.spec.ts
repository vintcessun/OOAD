import { expect, test } from '@playwright/test'
import { mockBackend, scenario, signIn } from '../support/backend'

test('UI-02-E01 只读账号看到可访问菜单和禁用说明，不能提交授权', async ({ page }) => {
  const fixture = scenario('qa-reader', {
    effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW', 'USER_VIEW'],
    centerUiTree: [
      { id: 55, parentId: null, type: 'MENU', code: 'USER_VIEW', labelZh: '用户管理', frontendPath: '/users',
        status: 'DISABLED', effective: false },
    ],
  })
  await mockBackend(page, fixture)
  await page.goto('/roles?roleId=2')
  await signIn(page, fixture.profile.username)
  const nav = page.getByRole('navigation', { name: '主导航' })
  await expect(nav.getByRole('link', { name: '角色与系统授权' })).toBeVisible()
  await expect(nav.getByRole('link', { name: '用户管理' })).toHaveCount(0)
  const save = page.getByTestId('btn-save-grants')
  await expect(save).toBeVisible()
  await expect(save).toBeDisabled()
  await expect(save).toHaveAttribute('title', /缺少.*保存角色系统赋权.*操作权限/)
  expect(fixture.attemptedGrants).toHaveLength(0)
})

test('UI-02-E02 具备对应权限的账号可触发保存请求', async ({ page }) => {
  const fixture = scenario('qa-allowed-editor', { effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW', 'ROLE_GRANT_SAVE'] })
  fixture.grantState = { version: 1, directIds: [10] }
  await mockBackend(page, fixture)
  await page.goto('/roles?roleId=2')
  await signIn(page, fixture.profile.username)
  const save = page.getByTestId('btn-save-grants')
  await page.getByTestId('check-ui-WORK').check()
  await expect(save).toBeEnabled()
  await save.click()
  await expect(page.getByTestId('role-grant-feedback')).toContainText('已保存角色')
  expect(fixture.attemptedGrants).toEqual(['"browser-v1"'])
})
