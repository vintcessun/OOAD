import { expect, test } from '@playwright/test'
import {
  adminPassword,
  adminToken,
  adminUsername,
  createRealRole,
  signIn,
} from '../support/backend'

test('ROLE-03-E01 未选起点角色时添加继承弹窗不预填默认角色，选定上下级后真实落库', async ({
  page,
}) => {
  const admin = await adminToken()
  const senior = await createRealRole(admin, 'HIER_SENIOR', '上级验收角色')
  const junior = await createRealRole(admin, 'HIER_JUNIOR', '下级验收角色')

  await page.goto('/hierarchy')
  await signIn(page, adminUsername, adminPassword)

  await expect(page.getByRole('heading', { name: '角色继承' })).toBeVisible()
  await page.getByTestId('btn-open-add-edge').click()

  const dialog = page.getByRole('dialog')
  await expect(dialog).toContainText('添加全局角色继承关系')
  await expect(dialog).toContainText('选择上级角色')
  await expect(dialog).toContainText('选择被继承的下级角色')

  // 直接点击确认添加应提示选择上下级，证明未静默预填列表第 0 项角色
  await dialog.getByRole('button', { name: '确认添加' }).click()
  await expect(dialog.getByRole('alert')).toContainText('请选择上级角色与被继承的下级角色')

  // 在真实 Naive UI 下拉框中检索并选定新建的上下级角色，完成真实加边落库
  const selects = dialog.locator('.n-base-selection')
  await selects.nth(0).click()
  await dialog.locator('.n-base-selection-input').first().fill(senior.code)
  await page.locator('.n-base-select-option').filter({ hasText: senior.code }).first().click()

  await selects.nth(1).click()
  await dialog.locator('.n-base-selection-input').nth(1).fill(junior.code)
  await page.locator('.n-base-select-option').filter({ hasText: junior.code }).first().click()

  await dialog.getByRole('button', { name: '确认添加' }).click()
  await expect(dialog).not.toBeVisible()
  await expect(page.getByText(/已添加继承关系/)).toBeVisible()

  await page.getByLabel('检索继承关系列表').fill(senior.code)
  await expect(page.locator('table tbody tr')).toHaveCount(1)
  await expect(page.locator('table tbody tr').first()).toContainText(junior.code)
})
