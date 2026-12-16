import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import {
  decodeMinimalJwtPayload,
  formatApiError,
  getLastBusinessTrace,
  getRbac3Token,
  onSessionRoleConflict,
  onUnauthenticatedError,
  parseRbac3Error,
  rbac3AdminApi,
  rbac3Chain1Api,
  rbac3Chain2Api,
  rbac3Client,
  Rbac3ApiError,
  setRbac3Token,
  utf8ByteLength,
} from '@/api/rbac3'
import SessionConflictRecoveryModal from '@/components/SessionConflictRecoveryModal.vue'
import {
  FULLPOWER_REACTIVE_BUSINESS_ENDPOINTS,
  isFullPowerReactiveRoute,
  normalizeProxyPath,
  resolveBackendTarget,
} from '@/utils/reactiveProxyRoutes'

function makeFakeJwt(payload: Record<string, unknown>): string {
  const header = btoa(JSON.stringify({ alg: 'RS256', kid: 'rbac3-rs256-v1' }))
  const body = btoa(JSON.stringify(payload)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
  return `${header}.${body}.sig`
}

describe('RBAC3 统一 API 客户端、双平面分流路由与全局会话激活角色恢复弹窗验证', () => {
  const originalAdapter = rbac3Client.defaults.adapter

  beforeEach(() => {
    localStorage.clear()
  })

  afterEach(() => {
    rbac3Client.defaults.adapter = originalAdapter
    vi.restoreAllMocks()
  })

  it('校验最小化 JWT 解码、72 UTF-8 字节边界、管理端/外部双协议封装及全量 API 方法', async () => {
    expect(decodeMinimalJwtPayload(null)).toBeNull()
    expect(decodeMinimalJwtPayload('invalid')).toBeNull()
    expect(decodeMinimalJwtPayload('a.%%%bad%%%.c')).toBeNull()

    const jwt = makeFakeJwt({ sub: 'sso-mock-teacher', sessionId: 9, aud: 'course-project-management', tokenVersion: 1 })
    expect(decodeMinimalJwtPayload(jwt)).toEqual({
      sub: 'sso-mock-teacher',
      sessionId: 9,
      aud: 'course-project-management',
      tokenVersion: 1,
    })

    expect(utf8ByteLength('汉'.repeat(24))).toBe(72)
    expect(utf8ByteLength('汉'.repeat(25))).toBe(75)
    expect(formatApiError(new Rbac3ApiError(409, 'CONFLICT', '名称已存在'))).toBe('名称已存在')
    expect(formatApiError(new Error('网络中断'))).toBe('网络中断')
    expect(formatApiError(null, '默认提示')).toBe('默认提示')

    // 兼容清理旧 token key
    localStorage.setItem('rbac.token', 'legacy-tok')
    expect(getRbac3Token()).toBe('legacy-tok')
    setRbac3Token('unified-tok')
    expect(localStorage.getItem('rbac.token')).toBeNull()
    expect(getRbac3Token()).toBe('unified-tok')

    const conflictEvents: Rbac3ApiError[] = []
    const off = onSessionRoleConflict(e => conflictEvents.push(e))

    rbac3Client.defaults.adapter = vi.fn(async config => {
      const url = config.url ?? ''
      const method = (config.method ?? 'GET').toUpperCase()
      if (url === '/api/v1/systems/course-project-management/constraints' && method === 'GET') {
        return Promise.reject({
          config,
          response: {
            status: 403,
            headers: { 'x-trace-id': 'tr-conflict' },
            data: { error: { code: 'SESSION_ROLE_CONFLICT', message: '违反 DSD 动态互斥' } },
          },
        })
      }
      if (method === 'DELETE') {
        return { status: 204, statusText: 'No Content', headers: { 'x-trace-id': 'tr-204' }, config, data: '' }
      }
      if (url.startsWith('/auth/') || url === '/.well-known/jwks.json') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { ok: true, keys: [] } }
      }
      return {
        status: 200,
        statusText: 'OK',
        headers: { etag: '"e1"' },
        config,
        data: { traceId: 'tr-admin', data: { strongEtag: '"e1"' } },
      }
    })

    await rbac3Chain1Api.createRole({ code: 'R1', name: '角色1' })
    await rbac3Chain1Api.updateRole(1, { name: '角色1改', version: 0 })
    await rbac3Chain1Api.changeRoleStatus(1, 'DISABLED', 1)
    await rbac3Chain1Api.deleteRole(1)
    await rbac3Chain1Api.addRoleInheritanceEdge(1, 2)
    await rbac3Chain1Api.removeRoleInheritanceEdge(1, 2)
    await rbac3Chain1Api.getRoleSystemGrants(1, 'rbac-center')
    await rbac3Chain1Api.replaceRoleSystemGrants(1, 'rbac-center', '"e1"', [1])
    await rbac3Chain1Api.getRoleProvenanceDetails(1, 'rbac-center')
    await rbac3Chain1Api.createConstraintRule('rbac-center', { code: 'C1', name: 'C', dimension: 'USER_ROLE', kind: 'MUTUAL_EXCLUSION', scope: 'DSD' })
    await rbac3Chain1Api.updateConstraintRule(1, { name: 'C2', dimension: 'USER_ROLE', kind: 'MUTUAL_EXCLUSION', scope: 'DSD', version: 0 })
    await rbac3Chain1Api.changeConstraintRuleStatus(1, 'DISABLED', 1)
    await rbac3Chain1Api.deleteDisabledConstraintRule(1)
    await rbac3Chain1Api.toggleSystemConstraintSwitch(1, 'USER_ROLE_MUTUAL_EXCLUSION', true, 0)

    await rbac3Chain2Api.getJwks()
    await rbac3Chain2Api.getCurrentIdentity()
    await rbac3Chain2Api.listCurrentApiPermissions()
    await rbac3Chain2Api.checkCurrentApiPermission('CR')
    await rbac3Chain2Api.checkCurrentUiPermission('MCOR')
    await rbac3Chain2Api.listEnabledDepartments()
    const probeSample = await rbac3Chain2Api.probeEnabledDepartmentsWithTrace(1)
    expect(probeSample.seq).toBe(1)
    expect(getLastBusinessTrace()?.traceId).toBeTruthy()
    await rbac3Chain2Api.listEnabledDepartmentUsers(1)
    await rbac3Chain2Api.lookupUserBySubject('sso-mock-teacher')
    await rbac3Chain2Api.queryMongoSystemLogs({ logCategory: 'OPERATION' })
    await rbac3Chain2Api.evaluateAuthorization({ systemCode: 'rbac-center', userId: 1 })
    await rbac3Chain2Api.explainAuthorization({ systemCode: 'rbac-center', userId: 1 })

    await rbac3AdminApi.listSystems()
    await rbac3AdminApi.createSystem({ code: 's1', name: '系统1' })
    await rbac3AdminApi.updateSystem(1, { name: '系统1改', version: 0 })
    await rbac3AdminApi.changeSystemStatus(1, 'DISABLED', 1)
    await rbac3AdminApi.getSystemResourceCatalog('rbac-center')
    await rbac3AdminApi.createUiResource('rbac-center', { parentId: 1, type: 'MENU', code: 'M1', labelZh: '菜单1' })
    await rbac3AdminApi.updateUiResource(2, { parentId: 1, type: 'MENU', labelZh: '菜单1改', version: 0 })
    await rbac3AdminApi.changeUiResourceStatus(2, 'DISABLED', 1)
    await rbac3AdminApi.deleteUiResource(2)
    await rbac3AdminApi.replaceUiResourceApiMappings(2, [10])
    await rbac3AdminApi.createApiOperation('rbac-center', { operationId: 'op1', method: 'GET', pathTemplate: '/api/op1', accessPolicy: 'PROTECTED', boundUiResourceIds: [2] })
    await rbac3AdminApi.updateApiOperation(10, { method: 'POST', pathTemplate: '/api/op1', accessPolicy: 'PROTECTED', boundUiResourceIds: [2], version: 0 })
    await rbac3AdminApi.changeApiOperationStatus(10, 'DISABLED', 1)
    await rbac3AdminApi.deleteApiOperation(10)
    await rbac3AdminApi.previewSystemManifest('rbac-center', { uiResources: [], apiOperations: [] })
    await rbac3AdminApi.syncSystemManifest('rbac-center', { uiResources: [], apiOperations: [] })
    await rbac3AdminApi.getDepartmentTree()
    await rbac3AdminApi.createDepartment({ parentId: 1, code: 'D2', name: '子部门' })
    await rbac3AdminApi.updateDepartment(2, { name: '子部门改', version: 0 })
    await rbac3AdminApi.changeDepartmentStatus(2, 'DISABLED', 1)
    await rbac3AdminApi.deleteDepartment(2)
    await rbac3AdminApi.previewDepartmentAllowedRoles(2, [1])
    await rbac3AdminApi.replaceDepartmentAllowedRoles(2, [1])
    await rbac3AdminApi.searchUsers({ keyword: '张' })
    await rbac3AdminApi.getUserDetail(1)
    await rbac3AdminApi.createUser({ username: 'u2', initialPassword: 'Rbac3@2026', name: '测试员', departmentId: 1 })
    await rbac3AdminApi.updateUser(2, { name: '测试员改', version: 0 })
    await rbac3AdminApi.changeUserStatus(2, 'DISABLED', 1)
    await rbac3AdminApi.deleteUser(2)
    await rbac3AdminApi.moveUserDepartment(2, 1, 2)
    await rbac3AdminApi.assignUserDirectRole(2, 1)
    await rbac3AdminApi.revokeUserDirectRole(2, 1)
    await rbac3AdminApi.replaceUserDirectRoles(2, [1])
    await rbac3AdminApi.getUserEffectivePermissions(1, 'rbac-center')
    await rbac3AdminApi.queryAuditLogs({ sourceSystemCode: 'rbac-center' })

    await expect(rbac3Chain1Api.listSystemConstraints('course-project-management')).rejects.toMatchObject({
      status: 403,
      code: 'SESSION_ROLE_CONFLICT',
    })
    expect(conflictEvents).toHaveLength(1)
    off()

    const unauthEvents: Rbac3ApiError[] = []
    const offUnauth = onUnauthenticatedError(e => unauthEvents.push(e))
    await rbac3Chain2Api.login({ username: 'admin', password: 'pw', systemCode: 'rbac-center' })
    await rbac3Chain2Api.changeMyPassword('old', 'new')
    await rbac3Chain2Api.getSessionActiveRoles()
    await rbac3Chain2Api.replaceSessionActiveRoles([1], 0)
    await rbac3Chain2Api.logout()
    await rbac3AdminApi.getSessionProfile()

    rbac3Client.defaults.adapter = vi.fn(async config =>
      Promise.reject({
        config,
        response: { status: 401, headers: {}, data: { code: 'UNAUTHORIZED', message: '令牌已过期' } },
      }),
    )
    await expect(rbac3Chain2Api.getCurrentIdentity()).rejects.toMatchObject({ status: 401, code: 'UNAUTHORIZED' })
    expect(unauthEvents).toHaveLength(1)
    offUnauth()

    setRbac3Token(null)
    const preBuilt = new Rbac3ApiError(400, 'BAD_REQ', '预构造异常')
    expect(parseRbac3Error(preBuilt)).toBe(preBuilt)
    expect(parseRbac3Error({})).toMatchObject({ status: 0, code: 'NETWORK_ERROR' })
    expect(parseRbac3Error({ response: { status: 502, headers: {}, data: {} } })).toMatchObject({
      status: 502,
      message: '请求失败（HTTP 502）',
    })
    expect(formatApiError(new Error(''), '空错误兜底')).toBe('空错误兜底')
  })

  it('精确校验 FullPower 双平面 9 个响应式高频只读接口与 MVC 写接口分流', () => {
    expect(FULLPOWER_REACTIVE_BUSINESS_ENDPOINTS).toHaveLength(9)
    expect(normalizeProxyPath(undefined)).toBe('/')
    expect(normalizeProxyPath('?onlyQuery=1')).toBe('/')
    expect(normalizeProxyPath('///auth/me///?a=1')).toBe('/auth/me')
    expect(isFullPowerReactiveRoute(undefined, '/auth/api-permissions')).toBe(true)
    expect(isFullPowerReactiveRoute('GET', '/auth/departments')).toBe(true)
    expect(isFullPowerReactiveRoute('GET', '/auth/unknown-route')).toBe(false)
    expect(isFullPowerReactiveRoute('GET', '/.well-known/jwks.json')).toBe(true)
    expect(isFullPowerReactiveRoute('GET', '/auth/me')).toBe(true)
    expect(isFullPowerReactiveRoute('GET', '/auth/api-permissions/CR')).toBe(true)
    expect(isFullPowerReactiveRoute('GET', '/auth/permissions/MCOR')).toBe(true)
    expect(isFullPowerReactiveRoute('GET', '/auth/session/active-roles')).toBe(true)
    expect(isFullPowerReactiveRoute('PUT', '/auth/session/active-roles')).toBe(false)
    expect(isFullPowerReactiveRoute('GET', '/auth/departments/2/users')).toBe(true)
    expect(isFullPowerReactiveRoute('GET', '/auth/users/sso-mock-teacher')).toBe(true)
    expect(isFullPowerReactiveRoute('POST', '/api/v1/authorization/evaluations')).toBe(true)
    expect(isFullPowerReactiveRoute('POST', '/api/v1/authorization/explanations')).toBe(false)

    const mvc = 'http://localhost:8081'
    const reactive = 'http://localhost:8082'
    expect(resolveBackendTarget('GET', '/auth/me', mvc, reactive)).toBe(reactive)
    expect(resolveBackendTarget('PUT', '/auth/session/active-roles', mvc, reactive)).toBe(mvc)
    expect(resolveBackendTarget('GET', '/auth/me', mvc, '')).toBe(mvc)
  })

  it('全局会话激活角色弹窗：只读展示继承角色、清空全部角色提示、409 版本冲突自动重载并保留用户草稿', async () => {
    let serverVersion = 3
    let failFirstWith409 = true

    rbac3Client.defaults.adapter = vi.fn(async config => {
      const url = config.url ?? ''
      const method = (config.method ?? 'GET').toUpperCase()
      if (url === '/auth/session/active-roles' && method === 'GET') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            sessionId: 77,
            version: serverVersion,
            conflict: true,
            conflictReasons: ['违反动态职责分离 DSD：COURSE_AUDITOR 与 COURSE_SUBMITTER 不可同时激活'],
            activatableRoles: [
              { id: 3, code: 'COURSE_AUDITOR', name: '学院课程审核员' },
              { id: 6, code: 'COURSE_SUBMITTER', name: '课程申报制单员' },
            ],
            activeRoleIds: [3, 6],
            dynamicConstraints: [
              { code: 'CPM_DSD_SUBMIT_AUDIT', name: '申报与终审动态互斥', scope: 'DSD', minCount: null, maxCount: 1, roleIds: [3, 6] },
            ],
            effectivePermissions: [],
          },
        }
      }
      if (url === '/auth/session/active-roles' && method === 'PUT') {
        if (failFirstWith409) {
          failFirstWith409 = false
          serverVersion = 4
          return Promise.reject({
            config,
            response: {
              status: 409,
              headers: {},
              data: { code: 'VERSION_CONFLICT', message: '会话版本已更新' },
            },
          })
        }
        const body = typeof config.data === 'string' ? JSON.parse(config.data) : config.data
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            sessionId: 77,
            version: body.version + 1,
            conflict: false,
            conflictReasons: [],
            activatableRoles: [
              { id: 3, code: 'COURSE_AUDITOR', name: '学院课程审核员' },
              { id: 6, code: 'COURSE_SUBMITTER', name: '课程申报制单员' },
            ],
            activeRoleIds: body.roleIds,
            dynamicConstraints: [],
            effectivePermissions: ['LOGIN', 'MCOR'],
          },
        }
      }
      return { status: 200, statusText: 'OK', headers: {}, config, data: {} }
    })

    const recoveredStates: unknown[] = []
    const wrapper = mount(SessionConflictRecoveryModal, {
      props: {
        show: true,
        inheritedRoles: [{ id: 5, code: 'teacher', name: '任课教师', sourceDirectRoleCodes: ['COURSE_AUDITOR'] }],
        'onUpdate:show': () => undefined,
        onRecovered: st => recoveredStates.push(st),
      },
    })
    await flushPromises()

    // 1. 清晰展示冲突原因与只读继承角色
    expect(wrapper.get('[data-testid="conflict-reasons-alert"]').text()).toContain('DSD')
    expect(wrapper.text()).toContain('任课教师')
    expect(wrapper.text()).toContain('由 COURSE_AUDITOR 继承')

    // 2. 取消全部两个直接角色时显示「仅保留个人自助功能」风险提示
    await wrapper.get('[data-testid="activatable-role-COURSE_SUBMITTER"] input').trigger('change')
    await wrapper.get('[data-testid="activatable-role-COURSE_AUDITOR"] input').trigger('change')
    expect(wrapper.get('[data-testid="empty-roles-warning"]').text()).toContain('仅保留个人档案查看')

    // 3. 重新仅勾选 COURSE_AUDITOR 并保存：首次遇 409 VERSION_CONFLICT 自动重载 v4 且保留仅勾选 COURSE_AUDITOR 的草稿
    await wrapper.get('[data-testid="activatable-role-COURSE_AUDITOR"] input').trigger('change')
    await wrapper.get('[data-testid="submit-session-recovery"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-testid="version-reload-notice"]').text()).toContain('保留你刚才勾选的角色草稿')
    expect(
      (wrapper.get('[data-testid="activatable-role-COURSE_AUDITOR"] input').element as HTMLInputElement).checked,
    ).toBe(true)
    expect(
      (wrapper.get('[data-testid="activatable-role-COURSE_SUBMITTER"] input').element as HTMLInputElement).checked,
    ).toBe(false)

    // 4. 核对草稿后再次点击保存成功恢复
    await wrapper.get('[data-testid="submit-session-recovery"]').trigger('click')
    await flushPromises()
    expect(recoveredStates).toHaveLength(1)
  })
})
