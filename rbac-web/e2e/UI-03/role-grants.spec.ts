import { expect, test } from '@playwright/test'
import { mockBackend, scenario, signIn } from '../support/backend'

test('UI-03-E01 授权树目录没有勾选项并展示有效与断开的来源', async ({ page }) => {
  const fixture = scenario('qa-grant-tree')
  await mockBackend(page, fixture)
  await page.goto('/roles?roleId=2')
  await signIn(page, fixture.profile.username)
  const directory = page.getByTestId('tree-row-GROUP')
  await expect(directory).toBeVisible()
  await expect(directory.getByRole('checkbox')).toHaveCount(0)
  await page.getByTestId('tree-row-REPORTS').click()
  const paths = page.getByTestId('provenance-path-card')
  await expect(paths).toHaveCount(2)
  await expect(paths.first()).toContainText('状态：有效')
  await expect(paths.last()).toContainText('状态：已断开')
})

test('UI-03-E02 正常保存授权并在刷新后回读', async ({ page }) => {
  const fixture = scenario('qa-grant-save', { effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW', 'ROLE_GRANT_SAVE'] })
  fixture.grantState = { version: 3, directIds: [10] }
  await mockBackend(page, fixture)
  await page.goto('/roles?roleId=2')
  await signIn(page, fixture.profile.username)
  await page.getByTestId('check-ui-REPORTS').check()
  await page.getByTestId('btn-save-grants').click()
  await expect(page.getByTestId('role-grant-feedback')).toBeVisible()
  await page.reload()
  await expect(page.getByTestId('check-ui-REPORTS')).toBeChecked()
  await expect(page.getByTestId('check-ui-WORK')).not.toBeChecked()
  expect(fixture.grantState).toEqual({ version: 4, directIds: [10, 12] })
})

test('UI-03-E03 两个浏览器会话在同一授权基线编辑，旧版本提示并重载首笔结果', async ({ browser, baseURL }) => {
  const state = { version: 1, directIds: [10] }
  const a = scenario('qa-editor-A', { effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW', 'ROLE_GRANT_SAVE'] })
  const b = scenario('qa-editor-B', { effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW', 'ROLE_GRANT_SAVE'] })
  a.grantState = b.grantState = state
  const first = await browser.newPage({ baseURL })
  const second = await browser.newPage({ baseURL })
  try {
    for (const [page, fixture] of [[first, a], [second, b]] as const) {
      await mockBackend(page, fixture)
      await page.goto('/roles?roleId=2')
      await signIn(page, fixture.profile.username)
      await expect(page.getByTestId('tree-row-GROUP')).toBeVisible()
      await expect(page.getByTestId('tree-row-GROUP').getByRole('checkbox')).toHaveCount(0)
    }
    await first.getByTestId('check-ui-REPORTS').check()
    await second.getByTestId('check-ui-WORK').check()
    await first.getByTestId('btn-save-grants').click()
    await expect(first.getByTestId('role-grant-feedback')).toContainText('已保存角色')
    await second.getByTestId('btn-save-grants').click()
    await expect(second.getByTestId('etag-412-banner')).toBeVisible()
    await second.getByRole('button', { name: '放弃草稿并重载最新授权' }).click()
    await expect(second.getByTestId('check-ui-REPORTS')).toBeChecked()
    await expect(second.getByTestId('check-ui-WORK')).not.toBeChecked()
    expect(a.attemptedGrants).toEqual(['"browser-v1"'])
    expect(b.attemptedGrants).toEqual(['"browser-v1"'])
    expect(state.directIds).toEqual([10, 12])
  } finally {
    await Promise.all([first.close(), second.close()])
  }
})
