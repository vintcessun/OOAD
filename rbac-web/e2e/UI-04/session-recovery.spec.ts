import { expect, test } from '@playwright/test'
import { conflictScenario, mockBackend, role, signIn } from '../support/backend'

test('UI-04-E01 收到会话冲突后自动弹窗，保存合法角色后免重登恢复原查询', async ({ page }) => {
  const fixture = conflictScenario('qa-conflict')
  await mockBackend(page, fixture)
  await page.goto('/system-logs')
  const denied = page.waitForResponse(response => response.url().includes('/api/v1/system-logs') && response.status() === 403)
  const roleRead = page.waitForResponse(response =>
    new URL(response.url()).pathname === '/auth/session/active-roles' && response.request().method() === 'GET')
  await signIn(page, fixture.profile.username)
  await denied
  const modal = page.getByRole('dialog', { name: '切换当前会话激活角色' })
  await expect(modal).toBeVisible()
  await expect(modal.getByTestId('conflict-reasons-alert')).toContainText('测试规则要求只保留一个角色')
  expect((await roleRead).headers()['x-rbac3-plane']).toBe('fullpower-reactive')
  await modal.getByTestId('activatable-role-SUBMIT').getByRole('checkbox').uncheck()
  await modal.getByTestId('submit-session-recovery').click()
  await expect(modal).not.toBeVisible()
  expect(fixture.roleChanges).toEqual([{ roleIds: [role.id], version: 4 }])
  await page.getByRole('navigation', { name: '主导航' }).getByRole('link', { name: '运行与安全日志' }).click()
  await expect(page.getByRole('table').getByText('qa-restored')).toBeVisible()
  expect(fixture.logins).toEqual([fixture.profile.username])
})

test('UI-04-E02 提交仍冲突的角色组合时提示原因并保留勾选', async ({ page }) => {
  const fixture = conflictScenario('qa-conflict-invalid')
  await mockBackend(page, fixture)
  await page.goto('/system-logs')
  await signIn(page, fixture.profile.username)
  const modal = page.getByRole('dialog', { name: '切换当前会话激活角色' })
  const reviewer = modal.getByTestId('activatable-role-REVIEW').getByRole('checkbox')
  const submitter = modal.getByTestId('activatable-role-SUBMIT').getByRole('checkbox')
  await expect(reviewer).toBeChecked()
  await expect(submitter).toBeChecked()
  await modal.getByTestId('submit-session-recovery').click()
  await expect(modal.getByTestId('recovery-error')).toContainText('测试规则要求只保留一个角色')
  await expect(reviewer).toBeChecked()
  await expect(submitter).toBeChecked()
  expect(fixture.logins).toHaveLength(1)
})

test('UI-04-E03 旧版本保存后重新读取并按最新版本提交原草稿', async ({ page }) => {
  const fixture = conflictScenario('qa-conflict-stale')
  await mockBackend(page, fixture)
  await page.goto('/system-logs')
  await signIn(page, fixture.profile.username)
  const modal = page.getByRole('dialog', { name: '切换当前会话激活角色' })
  const submitter = modal.getByTestId('activatable-role-SUBMIT').getByRole('checkbox')
  await submitter.uncheck()
  fixture.activeRoles!.version = 5
  await modal.getByTestId('submit-session-recovery').click()
  await expect(modal.getByTestId('version-reload-notice')).toBeVisible()
  await expect(submitter).not.toBeChecked()
  await modal.getByTestId('submit-session-recovery').click()
  await expect(modal).not.toBeVisible()
  expect(fixture.roleChanges).toEqual([{ roleIds: [role.id], version: 4 }, { roleIds: [role.id], version: 5 }])
})
