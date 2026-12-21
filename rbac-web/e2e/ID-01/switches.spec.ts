import { expect, test } from '@playwright/test'
import { mockBackend, scenario, signIn } from '../support/backend'

test('ID-01-E01 连续切换系统开关时读取并提交每一次的最新版本', async ({ page }) => {
  const fixture = scenario('qa-system-editor', { effectiveUiCodes: ['LOGIN', 'SYSTEM_VIEW', 'SYSTEM_EDIT'] })
  fixture.systemSwitch = { version: 7, enabled: true, writes: [] }
  await mockBackend(page, fixture)
  await page.goto('/systems')
  await signIn(page, fixture.profile.username)
  const on = page.getByRole('button', { name: '动态共现：开启' })
  const off = page.getByRole('button', { name: '动态共现：暂停' })
  await on.click()
  await expect(off).toBeEnabled()
  await off.click()
  await expect(on).toBeEnabled()
  expect(fixture.systemSwitch.writes).toEqual([{ enabled: false, version: 7 }, { enabled: true, version: 8 }])
})

test('ID-01-E02 快捷开关遇到旧版本时提示失败，刷新后对齐实际状态', async ({ page }) => {
  const fixture = scenario('qa-stale-switch', { effectiveUiCodes: ['LOGIN', 'SYSTEM_VIEW', 'SYSTEM_EDIT'] })
  const state = { version: 7, enabled: true, writes: [] }
  fixture.systemSwitch = state
  await mockBackend(page, fixture)
  await page.goto('/systems')
  await signIn(page, fixture.profile.username)
  const on = page.getByRole('button', { name: '动态共现：开启' })
  await expect(on).toBeEnabled()
  state.version = 8
  state.enabled = false
  await on.click()
  await expect(page.getByRole('alert')).toContainText('开关版本已变化')
  expect(state.writes).toEqual([{ enabled: false, version: 7 }])
  await page.reload()
  await expect(page.getByRole('button', { name: '动态共现：暂停' })).toBeEnabled()
})
