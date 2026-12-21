import { expect, test } from '@playwright/test'
import { accountPassword, mockBackend, scenario, signIn } from '../support/backend'

test('UI-01-E01 访客的管理深链在登录之后恢复', async ({ page }) => {
  const fixture = scenario('qa-deep-link')
  await mockBackend(page, fixture)
  await page.goto('/roles?roleId=2')
  await expect(page).toHaveURL(/\/login\?redirect=/)
  expect(new URL(page.url()).searchParams.get('redirect')).toBe('/roles?roleId=2')
  await signIn(page, fixture.profile.username)
  await expect(page).toHaveURL(/\/roles\?roleId=2/)
  await expect(page.getByTestId('tree-row-LOGIN')).toBeVisible()
})

test('UI-01-E02 首次改密前拦截深链，73 字节禁用提交，72 字节保存后可重新登录', async ({ page }) => {
  const fixture = scenario('qa-first-login', { mustChangePassword: true })
  await mockBackend(page, fixture)
  await page.goto('/roles?roleId=2')
  await expect(page).toHaveURL(/\/login\?redirect=/)
  expect(new URL(page.url()).searchParams.get('redirect')).toBe('/roles?roleId=2')
  await signIn(page, fixture.profile.username)
  await expect(page.getByRole('heading', { name: '首次登录安全改密' })).toBeVisible()
  await page.goto('/roles')
  await expect(page).toHaveURL(/\/change-password/)
  const allowed = 'Aa1!' + '课'.repeat(22) + 'ab'
  await page.locator('#old-pwd').fill(accountPassword)
  await page.locator('#new-pwd').fill(allowed + 'c')
  await page.locator('#confirm-pwd').fill(allowed + 'c')
  await expect(page.getByRole('button', { name: '确认修改并重新登录' })).toBeDisabled()
  expect(fixture.passwordChanges).toHaveLength(0)
  await page.locator('#new-pwd').fill(allowed)
  await page.locator('#confirm-pwd').fill(allowed)
  await page.locator('form button[type=submit]').click()
  await expect(page).toHaveURL(/\/login\?password=updated/)
  expect(fixture.passwordChanges).toEqual([{ oldPassword: accountPassword, newPassword: allowed }])
  await signIn(page, fixture.profile.username, allowed)
  await expect(page.getByRole('navigation', { name: '主导航' })).toBeVisible()
  expect(fixture.logins).toHaveLength(2)
})

test('UI-01-E03 旧会话过期后跳回登录页并显示原因', async ({ page }) => {
  const fixture = scenario('qa-expired-session')
  await mockBackend(page, fixture)
  await page.goto('/roles?roleId=2')
  await signIn(page, fixture.profile.username)
  await expect(page.getByTestId('tree-row-LOGIN')).toBeVisible()
  fixture.sessionExpired = true
  await page.reload()
  await expect(page).toHaveURL(/\/login\?.*reason=expired/)
  await expect(page.getByText(/会话已过期|登录已失效|登录状态已过期/)).toBeVisible()
  await expect(page.getByTestId('tree-row-LOGIN')).toHaveCount(0)
})
