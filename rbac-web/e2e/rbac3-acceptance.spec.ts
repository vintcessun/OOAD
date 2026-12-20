import { expect, test, type Page } from '@playwright/test'
import type { CurrentSessionProfileVO, SessionActiveRolesVO, UiGrantNodeVO } from '../src/api/rbac3'

const base = 'http://127.0.0.1:4179'
const accountPassword = 'QaBrowserFixture!1'
const systemCode = 'course-project-management'
const role = { id: 2, code: 'REVIEW', name: '课程审核员' }
const otherRole = { id: 3, code: 'SUBMIT', name: '课程申报员' }
const rbacSystem = {
  id: 2, code: systemCode, name: '课程项目管理系统', status: 'ENABLED', systemGrantVersion: 0, version: 0,
  uiResourceCount: 4, apiOperationCount: 0, constraintRuleCount: 0, switches: {},
}

function profile(username: string, overrides: Partial<CurrentSessionProfileVO> = {}): CurrentSessionProfileVO {
  return {
    userId: 10, subject: `qa-${username}`, username, name: username, no: 'QA100',
    maskedPhone: '', departmentId: 1, departmentCode: 'QA', departmentName: '测试单位', departmentPath: '/1/',
    mustChangePassword: false, systemCode: 'rbac-center', sessionId: 3, sessionVersion: 0,
    conflict: false, conflictReasons: [], activatableRoles: [role], activeRoleIds: [role.id],
    inheritedRoles: [], effectiveRoleCodes: [role.code], dynamicConstraints: [],
    effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW'], effectiveApiOperationIds: [], centerUiTree: [],
    ...overrides,
  }
}

function fixtureToken(username: string) {
  const claims = { sub: `qa-${username}`, aud: 'rbac-center', sid: 3, tv: 1, exp: 2_000_000_000 }
  const header = Buffer.from(JSON.stringify({ alg: 'fixture' })).toString('base64url')
  return `${header}.${Buffer.from(JSON.stringify(claims)).toString('base64url')}.local-browser-fixture`
}

const node = (id: number, code: string, labelZh: string, parentId: number | null,
  type: UiGrantNodeVO['type'] = 'MENU'): UiGrantNodeVO => ({
  id, code, labelZh, parentId, type, status: 'ENABLED', protectedCore: false,
  directlyGranted: false, effectivelyGranted: false, provenanceRolePaths: [],
})
const nodes = [
  node(10, 'LOGIN', '登录入口', null),
  node(11, 'GROUP', '测试权限分组', 10, 'DIRECTORY'),
  node(12, 'REPORTS', '报表菜单', 11),
  node(13, 'WORK', '工作菜单', 11),
]

type BackendFixture = {
  profile: CurrentSessionProfileVO
  logins: string[]
  passwordChanges: unknown[]
  attemptedGrants: string[]
  grantState?: { version: number; directIds: number[] }
  systemSwitch?: { version: number; enabled: boolean; writes: unknown[] }
  conflictOnLogs?: boolean
  activeRoles?: SessionActiveRolesVO
  roleChanges: unknown[]
}

function scenario(username: string, overrides: Partial<CurrentSessionProfileVO> = {}): BackendFixture {
  return { profile: profile(username, overrides), logins: [], passwordChanges: [], attemptedGrants: [], roleChanges: [] }
}

function grantsView(fixture: BackendFixture) {
  const state = fixture.grantState ?? { version: 1, directIds: [10] }
  const etag = `"browser-v${state.version}"`
  const uiTreeNodes = nodes.map(item => ({
    ...item,
    directlyGranted: state.directIds.includes(item.id),
    effectivelyGranted: state.directIds.includes(item.id) || item.id === 12,
  }))
  return {
    etag,
    data: {
      roleId: role.id, roleCode: role.code, roleName: role.name, systemCode, strongEtag: etag,
      directUiResourceIds: state.directIds,
      effectiveUiResourceIds: uiTreeNodes.filter(item => item.effectivelyGranted).map(item => item.id),
      derivedApiOperationIds: [], uiTreeNodes,
    },
  }
}

async function mockBackend(page: Page, fixture: BackendFixture) {
  await page.route(/\/(api\/v1|auth)\//, async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const method = request.method()
    const reply = (data: unknown, headers: Record<string, string> = {}) =>
      route.fulfill({ json: { traceId: 'browser-fixture', data }, headers })
    const token = fixtureToken(fixture.profile.username)
    if (path === '/auth/login' && method === 'POST') {
      fixture.logins.push(request.postDataJSON().username)
      return route.fulfill({ json: { accessToken: token, tokenType: 'Bearer', expiresIn: 7200 } })
    }
    if (request.headers().authorization !== `Bearer ${token}`) {
      return route.fulfill({ status: 401, json: { code: 'UNAUTHENTICATED', message: '测试会话无效' } })
    }
    if (path === '/api/v1/session/profile') return reply(fixture.profile)
    if (path === '/auth/me/password' && method === 'PUT') {
      fixture.passwordChanges.push(request.postDataJSON())
      fixture.profile.mustChangePassword = false
      return route.fulfill({ status: 204 })
    }
    if (path === '/api/v1/role-hierarchy') {
      return reply({ roles: [{ ...role, description: null, status: 'ENABLED', builtin: false, closureVersion: 0, version: 0 }], edges: [] })
    }
    if (path === '/api/v1/systems') {
      const current = fixture.systemSwitch
      return reply([current ? {
        ...rbacSystem, switches: { USER_ROLE_CO_OCCURRENCE: current.enabled },
        switchVersions: { USER_ROLE_CO_OCCURRENCE: current.version },
      } : rbacSystem])
    }
    if (path === '/api/v1/systems/2/constraint-switches/USER_ROLE_CO_OCCURRENCE' && fixture.systemSwitch) {
      const body = request.postDataJSON()
      fixture.systemSwitch.writes.push(body)
      if (body.version !== fixture.systemSwitch.version) {
        return route.fulfill({ status: 409, json: { error: { code: 'VERSION_CONFLICT', message: '开关版本已变化' } } })
      }
      fixture.systemSwitch.enabled = body.enabled
      fixture.systemSwitch.version += 1
      return reply({ USER_ROLE_CO_OCCURRENCE: fixture.systemSwitch.enabled })
    }
    if (path === `/api/v1/roles/${role.id}/grants/${systemCode}`) {
      if (method === 'PUT') {
        const tag = request.headers()['if-match'] ?? ''
        fixture.attemptedGrants.push(tag)
        if (!fixture.grantState || tag !== grantsView(fixture).etag) {
          return route.fulfill({
            status: 412,
            json: { error: { code: 'PRECONDITION_FAILED', message: '测试基线已经变化' } },
          })
        }
        fixture.grantState.directIds = request.postDataJSON().uiResourceIds
        fixture.grantState.version += 1
      }
      const grants = grantsView(fixture)
      return reply(grants.data, { etag: grants.etag })
    }
    if (path === `/api/v1/roles/${role.id}/provenance/${systemCode}`) {
      return reply({
        roleId: role.id, roleCode: role.code, roleName: role.name, systemCode,
        nodes: grantsView(fixture).data.uiTreeNodes.map(item => ({
          ...item, uiResourceId: item.id, ancestorDisabled: false, boundApis: [],
          paths: item.id === 12 ? [
            { roleCodes: ['REVIEW', 'TRACK_A', 'READER'], effective: true, brokenReasonZh: null },
            { roleCodes: ['REVIEW', 'TRACK_B', 'READER'], effective: false, brokenReasonZh: '支路 TRACK_B 已停用' },
          ] : [],
        })),
      })
    }
    if (path === '/api/v1/system-logs') {
      if (fixture.conflictOnLogs) {
        fixture.profile.conflict = true
        return route.fulfill({
          status: 403, json: { error: { code: 'SESSION_ROLE_CONFLICT', message: '测试规则要求只保留一个角色' } },
        })
      }
      return reply({ items: [{ traceId: 'qa-restored', outcome: 'OK', durationMs: 12 }], page: 1, pageSize: 25, total: 1 })
    }
    if (path === '/auth/session/active-roles' && fixture.activeRoles) {
      if (method === 'PUT') {
        const body = request.postDataJSON()
        fixture.roleChanges.push(body)
        fixture.conflictOnLogs = false
        fixture.profile = { ...fixture.profile, conflict: false, activeRoleIds: body.roleIds, sessionVersion: body.version + 1 }
        fixture.activeRoles = { ...fixture.activeRoles, conflict: false, activeRoleIds: body.roleIds, version: body.version + 1 }
      }
      return route.fulfill({ json: fixture.activeRoles, headers: { 'x-rbac3-plane': 'fullpower-reactive' } })
    }
    throw new Error(`浏览器用例缺少 API 样本 ${method} ${path}`)
  })
}

async function signIn(page: Page, username: string, password = accountPassword) {
  await page.locator('#login-username').fill(username)
  await page.locator('#login-password').fill(password)
  await page.getByTestId('login-submit').click()
}

test('ID-01 连续切换系统开关时读取并提交每一次的最新版本', async ({ page }) => {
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

test('UI-01 首次改密前拦截深链，73 字节禁用提交，72 字节保存后可重新登录', async ({ page }) => {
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

test('UI-02 只读账号看到可访问菜单和禁用说明，不能提交授权', async ({ page }) => {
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

test('UI-03 两个浏览器会话在同一授权基线编辑，旧版本提示并重载首笔结果', async ({ browser }) => {
  const state = { version: 1, directIds: [10] }
  const a = scenario('qa-editor-A', { effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW', 'ROLE_GRANT_SAVE'] })
  const b = scenario('qa-editor-B', { effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW', 'ROLE_GRANT_SAVE'] })
  a.grantState = b.grantState = state
  const first = await browser.newPage({ baseURL: base })
  const second = await browser.newPage({ baseURL: base })
  try {
    for (const [page, fixture] of [[first, a], [second, b]] as const) {
      await mockBackend(page, fixture)
      await page.goto('/roles?roleId=2')
      await signIn(page, fixture.profile.username)
      await expect(page.getByTestId('tree-row-GROUP')).toBeVisible()
      await expect(page.getByTestId('tree-row-GROUP').getByRole('checkbox')).toHaveCount(0)
    }
    await first.getByTestId('tree-row-REPORTS').click()
    const provenance = first.getByRole('complementary', { name: '权限来源与自动推导接口' })
    await expect(provenance.getByText('REVIEW → TRACK_A → READER', { exact: true })).toBeVisible()
    await expect(provenance.getByText('支路 TRACK_B 已停用')).toBeVisible()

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

test('UI-04 收到会话冲突后自动弹窗，保存合法角色后免重登恢复原查询', async ({ page }) => {
  const fixture = scenario('qa-conflict', {
    effectiveUiCodes: ['LOGIN', 'MONGO_LOG_VIEW'], activatableRoles: [role, otherRole],
    activeRoleIds: [role.id, otherRole.id], conflictReasons: ['测试规则要求只保留一个角色'],
  })
  fixture.conflictOnLogs = true
  fixture.activeRoles = {
    sessionId: 3, version: 4, conflict: true, conflictReasons: fixture.profile.conflictReasons,
    activatableRoles: [role, otherRole], activeRoleIds: [role.id, otherRole.id], effectivePermissions: [],
    dynamicConstraints: [{ code: 'QA_DSD', name: '测试动态互斥', scope: 'DSD', minCount: null, maxCount: 1, roleIds: [role.id, otherRole.id] }],
  }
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
