import { expect, test } from '@playwright/test'
import {
  adminToken,
  centerSystemCode,
  createRealRole,
  createRealSystem,
  createRealUserWithRoles,
  grantRoleUiCodes,
  listRealSystems,
  signIn,
  toggleRealSystemSwitch,
} from '../support/backend'

test('ID-01-E01 连续切换系统开关时读取并提交每一次的最新版本', async ({ page }) => {
  const admin = await adminToken()
  const sys = await createRealSystem(admin, 'e2e-sw-seq')
  const editorRole = await createRealRole(admin, 'SW_EDITOR', '系统开关管理员')
  await grantRoleUiCodes(admin, editorRole.id, centerSystemCode, ['LOGIN', 'SYSTEM_VIEW', 'SYSTEM_EDIT'])
  const editor = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_sw_seq',
    roleIds: [editorRole.id],
  })

  const switchWrites: Array<{ enabled: boolean; version: number }> = []
  const switchPath = `/api/v1/systems/${sys.id}/constraint-switches/USER_ROLE_CO_OCCURRENCE`
  page.on('request', req => {
    if (req.method() === 'PUT' && new URL(req.url()).pathname === switchPath) {
      switchWrites.push(req.postDataJSON() as { enabled: boolean; version: number })
    }
  })

  await page.goto('/systems')
  await signIn(page, editor.username)

  const card = page.locator('.system-item-card').filter({ hasText: sys.code })
  await expect(card).toBeVisible()
  const on = card.getByRole('button', { name: '动态共现：开启' })
  const off = card.getByRole('button', { name: '动态共现：暂停' })

  await on.click()
  await expect(off).toBeEnabled()
  await off.click()
  await expect(on).toBeEnabled()

  expect(switchWrites).toEqual([
    { enabled: false, version: 0 },
    { enabled: true, version: 1 },
  ])
  const persisted = (await listRealSystems(admin)).find(item => item.id === sys.id)
  expect(persisted?.switches.USER_ROLE_CO_OCCURRENCE).toBe(true)
  expect(persisted?.switchVersions?.USER_ROLE_CO_OCCURRENCE).toBe(2)
})

test('ID-01-E02 快捷开关遇到旧版本时提示失败，刷新后对齐实际状态', async ({ page }) => {
  const admin = await adminToken()
  const sys = await createRealSystem(admin, 'e2e-sw-stale')
  const editorRole = await createRealRole(admin, 'SW_STALE', '系统开关并发管理员')
  await grantRoleUiCodes(admin, editorRole.id, centerSystemCode, ['LOGIN', 'SYSTEM_VIEW', 'SYSTEM_EDIT'])
  const editor = await createRealUserWithRoles(admin, {
    usernamePrefix: 'qa_sw_stale',
    roleIds: [editorRole.id],
  })

  const switchWrites: Array<{ enabled: boolean; version: number }> = []
  const switchPath = `/api/v1/systems/${sys.id}/constraint-switches/USER_ROLE_CO_OCCURRENCE`
  page.on('request', req => {
    if (req.method() === 'PUT' && new URL(req.url()).pathname === switchPath) {
      switchWrites.push(req.postDataJSON() as { enabled: boolean; version: number })
    }
  })

  await page.goto('/systems')
  await signIn(page, editor.username)

  const card = page.locator('.system-item-card').filter({ hasText: sys.code })
  const on = card.getByRole('button', { name: '动态共现：开启' })
  await expect(on).toBeEnabled()

  // 另一真实管理员会话抢先将数据库开关推进到 version=1（暂停）
  await toggleRealSystemSwitch(admin, sys.id, 'USER_ROLE_CO_OCCURRENCE', false, 0)

  const conflictResp = page.waitForResponse(
    res => new URL(res.url()).pathname === switchPath && res.request().method() === 'PUT',
  )
  await on.click()
  expect((await conflictResp).status()).toBe(409)
  await expect(page.getByRole('alert')).toContainText(/版本|并发|冲突/)
  expect(switchWrites).toEqual([{ enabled: false, version: 0 }])

  await page.reload()
  const reloadedCard = page.locator('.system-item-card').filter({ hasText: sys.code })
  await expect(reloadedCard.getByRole('button', { name: '动态共现：暂停' })).toBeEnabled()
})
