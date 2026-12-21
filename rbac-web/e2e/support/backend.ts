import type { Page } from '@playwright/test'
import type { CurrentSessionProfileVO, SessionActiveRolesVO, UiGrantNodeVO } from '../../src/api/rbac3'

export const accountPassword = 'QaBrowserFixture!1'
const systemCode = 'course-project-management'
export const role = { id: 2, code: 'REVIEW', name: '课程审核员' }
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
  sessionExpired?: boolean
  conflictOnLogs?: boolean
  activeRoles?: SessionActiveRolesVO
  roleChanges: unknown[]
}

export function scenario(username: string, overrides: Partial<CurrentSessionProfileVO> = {}): BackendFixture {
  return { profile: profile(username, overrides), logins: [], passwordChanges: [], attemptedGrants: [], roleChanges: [] }
}

export function conflictScenario(username: string): BackendFixture {
  const reasons = ['测试规则要求只保留一个角色']
  const roles = [role, otherRole]
  const roleIds = roles.map(item => item.id)
  const fixture = scenario(username, {
    effectiveUiCodes: ['LOGIN', 'MONGO_LOG_VIEW'], activatableRoles: roles, activeRoleIds: roleIds, conflictReasons: reasons,
  })
  fixture.conflictOnLogs = true
  fixture.activeRoles = {
    sessionId: 3, version: 4, conflict: true, conflictReasons: reasons,
    activatableRoles: roles, activeRoleIds: roleIds, effectivePermissions: [],
    dynamicConstraints: [{ code: 'QA_DSD', name: '测试动态互斥', scope: 'DSD', minCount: null, maxCount: 1, roleIds }],
  }
  return fixture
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

export async function mockBackend(page: Page, fixture: BackendFixture) {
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
    if (fixture.sessionExpired || request.headers().authorization !== `Bearer ${token}`) {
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
        if (body.version !== fixture.activeRoles.version) {
          return route.fulfill({ status: 409, json: { code: 'VERSION_CONFLICT', message: '会话版本已经变化' } })
        }
        if (fixture.activeRoles.conflict && body.roleIds.length > 1) {
          return route.fulfill({
            status: 409,
            json: { code: 'SESSION_CONSTRAINT_VIOLATION', message: '测试规则要求只保留一个角色', traceId: 'qa-rejected' },
          })
        }
        fixture.conflictOnLogs = false
        fixture.profile = { ...fixture.profile, conflict: false, activeRoleIds: body.roleIds, sessionVersion: body.version + 1 }
        fixture.activeRoles = { ...fixture.activeRoles, conflict: false, activeRoleIds: body.roleIds, version: body.version + 1 }
      }
      return route.fulfill({ json: fixture.activeRoles, headers: { 'x-rbac3-plane': 'fullpower-reactive' } })
    }
    throw new Error(`浏览器用例缺少 API 样本 ${method} ${path}`)
  })
}

export async function signIn(page: Page, username: string, password = accountPassword) {
  await page.locator('#login-username').fill(username)
  await page.locator('#login-password').fill(password)
  await page.getByTestId('login-submit').click()
}
