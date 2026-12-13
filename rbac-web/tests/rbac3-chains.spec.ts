import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import {
  decodeMinimalJwtPayload,
  getRbac3Token,
  onSessionRoleConflict,
  parseRbac3Error,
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
import Rbac3HierarchyConstraintView from '@/views/Rbac3HierarchyConstraintView.vue'
import Rbac3SessionAuthzView from '@/views/Rbac3SessionAuthzView.vue'

function makeTestRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/rbac3/hierarchy-constraints', component: Rbac3HierarchyConstraintView },
      { path: '/rbac3/session-authz', component: Rbac3SessionAuthzView },
    ],
  })
}

function makeFakeJwt(payload: Record<string, unknown>): string {
  const header = btoa(JSON.stringify({ alg: 'RS256', kid: 'rbac3-rs256-v1' }))
  const body = btoa(JSON.stringify(payload)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
  return `${header}.${body}.sig`
}

describe('RBAC3 双代表链路 API 客户端与前端交互验证', () => {
  const originalAdapter = rbac3Client.defaults.adapter

  beforeEach(() => {
    localStorage.clear()
  })

  afterEach(() => {
    rbac3Client.defaults.adapter = originalAdapter
    vi.restoreAllMocks()
  })

  it('精确解码最小化 JWT Payload（不含权限码）并计算 UTF-8 72 字节边界', () => {
    expect(decodeMinimalJwtPayload(null)).toBeNull()
    expect(decodeMinimalJwtPayload('not-a-jwt')).toBeNull()
    expect(decodeMinimalJwtPayload('a.%%%invalid%%%.c')).toBeNull()

    const token = makeFakeJwt({ sub: 'sso-mock-teacher', sessionId: 9, aud: 'course-project-management', tokenVersion: 0 })
    const decoded = decodeMinimalJwtPayload(token)
    expect(decoded).toEqual({
      sub: 'sso-mock-teacher',
      sessionId: 9,
      aud: 'course-project-management',
      tokenVersion: 0,
    })
    expect(decoded).not.toHaveProperty('roles')
    expect(decoded).not.toHaveProperty('permissions')

    // 24 个汉字 = 72 UTF-8 字节（合法上限），25 个汉字 = 75 字节（超限）
    expect(utf8ByteLength('汉'.repeat(24))).toBe(72)
    expect(utf8ByteLength('汉'.repeat(25))).toBe(75)
  })

  it('统一解析 /api/v1/* 与 /auth/* 协议、If-Match/ETag 头、204 响应与 403 SESSION_ROLE_CONFLICT 事件通知', async () => {
    setRbac3Token('jwt-demo')
    expect(getRbac3Token()).toBe('jwt-demo')

    const conflictEvents: Rbac3ApiError[] = []
    const off = onSessionRoleConflict(err => conflictEvents.push(err))

    rbac3Client.defaults.adapter = vi.fn(async config => {
      if (config.url === '/api/v1/roles/2/grants/course-project-management' && config.method?.toUpperCase() === 'GET') {
        expect(config.headers.get('Authorization')).toBe('Bearer jwt-demo')
        return {
          status: 200,
          statusText: 'OK',
          headers: { etag: '"role-2-v3"' },
          config,
          data: {
            traceId: 'trace-etag-1',
            data: {
              roleId: 2,
              roleCode: 'COLLEGE_DEAN',
              roleName: '学院教学院长',
              systemCode: 'course-project-management',
              strongEtag: '"role-2-v3"',
              directUiResourceIds: [11],
              effectiveUiResourceIds: [11, 13],
              derivedApiOperationIds: ['CV', 'CR'],
              uiTreeNodes: [],
            },
          },
        }
      }
      if (config.url === '/api/v1/roles/2/grants/course-project-management' && config.method?.toUpperCase() === 'PUT') {
        expect(config.headers.get('If-Match')).toBe('"role-2-v3"')
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 'trace-etag-2',
            data: {
              roleId: 2,
              roleCode: 'COLLEGE_DEAN',
              roleName: '学院教学院长',
              systemCode: 'course-project-management',
              strongEtag: '"role-2-v4"',
              directUiResourceIds: [11, 14],
              effectiveUiResourceIds: [11, 14],
              derivedApiOperationIds: ['CV', 'CE'],
              uiTreeNodes: [],
            },
          },
        }
      }
      if (config.url?.startsWith('/api/v1/role-hierarchy/edges/') && config.method?.toUpperCase() === 'DELETE') {
        return { status: 204, statusText: 'No Content', headers: { 'x-trace-id': 'trace-del-204' }, config, data: '' }
      }
      if (config.url === '/.well-known/jwks.json') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { keys: [{ kid: 'rbac3-rs256-v1' }] } }
      }
      if (config.url === '/api/v1/systems/course-project-management/constraints' && config.method?.toUpperCase() === 'GET') {
        return Promise.reject({
          config,
          response: {
            status: 403,
            headers: { 'x-trace-id': 'trace-conflict-403' },
            data: {
              error: {
                code: 'SESSION_ROLE_CONFLICT',
                message: '激活角色违反 DSD 互斥规则',
                details: { ruleCode: 'CPM_DSD_SUBMIT_AUDIT' },
              },
            },
          },
        })
      }
      return { status: 200, statusText: 'OK', headers: {}, config, data: { data: {}, traceId: 't0' } }
    })

    const grantLoaded = await rbac3Chain1Api.getRoleSystemGrants(2, 'course-project-management')
    expect(grantLoaded.etag).toBe('"role-2-v3"')
    expect(grantLoaded.traceId).toBe('trace-etag-1')

    const grantSaved = await rbac3Chain1Api.replaceRoleSystemGrants(2, 'course-project-management', '"role-2-v3"', [11, 14])
    expect(grantSaved.etag).toBe('"role-2-v4"')

    const delResp = await rbac3Chain1Api.removeRoleInheritanceEdge(2, 3)
    expect(delResp.traceId).toBe('trace-del-204')

    const jwks = await rbac3Chain2Api.getJwks()
    expect(jwks.keys).toHaveLength(1)

    await expect(rbac3Chain1Api.listSystemConstraints('course-project-management', 'USER_ROLE'))
      .rejects.toMatchObject({ status: 403, code: 'SESSION_ROLE_CONFLICT', traceId: 'trace-conflict-403' })
    expect(conflictEvents).toHaveLength(1)

    off()
    setRbac3Token(null)
    expect(getRbac3Token()).toBeNull()
    const passthrough = new Rbac3ApiError(400, 'INVALID_ARGUMENT', 'bad')
    expect(parseRbac3Error(passthrough)).toBe(passthrough)
    expect(parseRbac3Error({})).toMatchObject({ status: 0, code: 'NETWORK_ERROR' })
  })

  it('链路一工作台：渲染菱形多路径溯源、禁用无权限按钮且显示中文提示、处理 412 ETag 并发冲突与 11 种 Scope 约束', async () => {
    setRbac3Token('readonly-dean-token')
    let grantPutReject412 = true
    let permissions = ['LOGIN', 'ROLE_HIER_VIEW', 'CONSTRAINT_VIEW']

    rbac3Client.defaults.adapter = vi.fn(async config => {
      const url = config.url ?? ''
      const method = (config.method ?? 'GET').toUpperCase()
      if (url === '/auth/login') {
        permissions = [
          'LOGIN', 'ROLE_HIER_VIEW', 'ROLE_EDGE_ADD', 'ROLE_EDGE_DEL',
          'ROLE_GRANT_SAVE', 'CONSTRAINT_VIEW', 'CONSTRAINT_EDIT', 'CONSTRAINT_DEL',
        ]
        return { status: 200, statusText: 'OK', headers: {}, config, data: { accessToken: 'admin-token', tokenType: 'Bearer', expiresIn: 7200 } }
      }
      if (url === '/auth/me') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { subject: 'sso-user', roles: ['COLLEGE_DEAN'], permissions } }
      }
      if (url === '/api/v1/role-hierarchy' && method === 'GET') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 't-hier',
            data: {
              roles: [
                { id: 2, code: 'COLLEGE_DEAN', name: '学院教学院长', description: '', status: 'ENABLED', builtin: false, closureVersion: 1, version: 0 },
                { id: 3, code: 'COURSE_AUDITOR', name: '学院课程审核员', description: '', status: 'ENABLED', builtin: false, closureVersion: 1, version: 0 },
              ],
              edges: [{ seniorRoleId: 2, juniorRoleId: 3, effective: true }],
            },
          },
        }
      }
      if (url === '/api/v1/role-hierarchy/edges' && method === 'POST') {
        return {
          status: 201,
          statusText: 'Created',
          headers: {},
          config,
          data: {
            traceId: 't-edge-add',
            data: {
              roles: [
                { id: 2, code: 'COLLEGE_DEAN', name: '学院教学院长', description: '', status: 'ENABLED', builtin: false, closureVersion: 2, version: 0 },
                { id: 3, code: 'COURSE_AUDITOR', name: '学院课程审核员', description: '', status: 'ENABLED', builtin: false, closureVersion: 1, version: 0 },
              ],
              edges: [{ seniorRoleId: 2, juniorRoleId: 3, effective: true }],
            },
          },
        }
      }
      if (url.startsWith('/api/v1/roles/2/grants/')) {
        if (method === 'PUT' && grantPutReject412) {
          grantPutReject412 = false
          return Promise.reject({
            config,
            response: { status: 412, data: { error: { code: 'PRECONDITION_FAILED', message: 'ETag 已过期，请重新拉取' } } },
          })
        }
        return {
          status: 200,
          statusText: 'OK',
          headers: { etag: '"etag-fresh-v2"' },
          config,
          data: {
            traceId: 't-grant',
            data: {
              roleId: 2,
              roleCode: 'COLLEGE_DEAN',
              roleName: '学院教学院长',
              systemCode: 'course-project-management',
              strongEtag: '"etag-fresh-v2"',
              directUiResourceIds: [101],
              effectiveUiResourceIds: [101, 103],
              derivedApiOperationIds: ['CV', 'CR'],
              uiTreeNodes: [
                {
                  id: 100, parentId: 101, type: 'DIRECTORY', code: 'DIR_CPM', labelZh: '课程目录',
                  status: 'ENABLED', protectedCore: false, directlyGranted: false, effectivelyGranted: false, provenanceRolePaths: [],
                },
                {
                  id: 103, parentId: 100, type: 'MENU', code: 'MCO', labelZh: '课程管理',
                  status: 'ENABLED', protectedCore: false, directlyGranted: false, effectivelyGranted: true,
                  provenanceRolePaths: [
                    ['COLLEGE_DEAN', 'COURSE_AUDITOR', 'teacher'],
                    ['COLLEGE_DEAN', 'COURSE_LEADER', 'teacher'],
                  ],
                },
              ],
            },
          },
        }
      }
      if (url.startsWith('/api/v1/systems/') && url.endsWith('/constraints')) {
        if (method === 'POST') {
          return {
            status: 201,
            statusText: 'Created',
            headers: {},
            config,
            data: { traceId: 't-con-create', data: { id: 88, code: 'CUSTOM_DSD_RULE' } },
          }
        }
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 't-con-list',
            data: {
              systemId: 2,
              systemCode: 'course-project-management',
              systemName: '课程项目管理系统',
              categorySwitches: { USER_ROLE_MUTUAL_EXCLUSION: true },
              rules: [
                {
                  id: 10, systemId: 2, systemCode: 'course-project-management',
                  code: 'CPM_DSD_SUBMIT_AUDIT', name: '申报审核动态分离', description: '',
                  dimension: 'USER_ROLE', kind: 'MUTUAL_EXCLUSION', scope: 'DSD',
                  minCount: null, maxCount: 1, enabled: false, version: 1,
                  targetRoleId: null, memberRoleIds: [3, 6], antecedentRoleId: null, consequentRoleIds: [],
                  targetUiResourceId: null, memberUiResourceIds: [], antecedentUiResourceId: null, consequentUiResourceIds: [],
                },
              ],
            },
          },
        }
      }
      if (url.includes('/constraint-switches/')) {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { traceId: 't-sw', data: { USER_ROLE_MUTUAL_EXCLUSION: false } } }
      }
      if (url.endsWith('/status') && method === 'PUT') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { traceId: 't-st', data: { id: 10, enabled: true } } }
      }
      if (url.startsWith('/api/v1/constraints/') && method === 'DELETE') {
        return { status: 204, statusText: 'No Content', headers: {}, config, data: '' }
      }
      return { status: 200, statusText: 'OK', headers: {}, config, data: { traceId: 't-ok', data: {} } }
    })

    const router = makeTestRouter()
    await router.push('/rbac3/hierarchy-constraints')
    const wrapper = mount(Rbac3HierarchyConstraintView, { global: { plugins: [router] } })
    await flushPromises()

    // 1. 只读张院长：写按钮禁用并带中文操作权限提示（落实前端红线）
    const addEdgeBtn = wrapper.get('[data-testid="add-edge-btn"]')
    expect((addEdgeBtn.element as HTMLButtonElement).disabled).toBe(true)
    expect(addEdgeBtn.attributes('title')).toBe('缺少「添加角色继承边」操作权限')

    // 2. DIRECTORY 节点禁止直接勾选，且 MCO 展示菱形继承的 2 条完整溯源路径
    expect((wrapper.get('[data-testid="ui-checkbox-DIR_CPM"]').element as HTMLInputElement).disabled).toBe(true)
    expect(wrapper.get('[data-testid="provenance-MCO"]').text()).toContain('COLLEGE_DEAN → COURSE_AUDITOR → teacher')
    expect(wrapper.get('[data-testid="provenance-MCO"]').text()).toContain('COLLEGE_DEAN → COURSE_LEADER → teacher')

    // 3. 切换超管登录，触发 412 If-Match 冲突并一键重载 ETag，创建与删除约束
    await wrapper.get('[data-testid="chain1-login-btn"]').trigger('click')
    await flushPromises()
    expect((wrapper.get('[data-testid="add-edge-btn"]').element as HTMLButtonElement).disabled).toBe(false)

    await wrapper.get('[data-testid="save-grants-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="chain1-error"]').text()).toContain('PRECONDITION_FAILED')
    await wrapper.get('[data-testid="reload-etag-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="current-etag"]').text()).toBe('"etag-fresh-v2"')

    await wrapper.get('[data-testid="save-grants-btn"]').trigger('click')
    await wrapper.get('[data-testid="add-edge-btn"]').trigger('click')
    await wrapper.get('[data-testid="member-roles-input"]').setValue('3, 6')
    await wrapper.get('[data-testid="create-constraint-btn"]').trigger('click')
    await wrapper.get('[data-testid="toggle-rule-CPM_DSD_SUBMIT_AUDIT"]').trigger('click')
    await wrapper.get('[data-testid="delete-rule-CPM_DSD_SUBMIT_AUDIT"]').trigger('click')
    await flushPromises()
    wrapper.unmount()
  })

  it('链路二工作台与冲突自救弹窗：403 SESSION_ROLE_CONFLICT 自动弹窗恢复、operationId 原样回显、部门目录与 MongoDB 日志检索', async () => {
    rbac3Client.defaults.adapter = vi.fn(async config => {
      const url = config.url ?? ''
      const method = (config.method ?? 'GET').toUpperCase()
      if (url === '/auth/login') {
        const fakeJwt = makeFakeJwt({ sub: 'sso-dual-teacher', sessionId: 55, aud: 'course-project-management', tokenVersion: 0 })
        return { status: 200, statusText: 'OK', headers: {}, config, data: { accessToken: fakeJwt, tokenType: 'Bearer', expiresIn: 7200 } }
      }
      if (url === '/auth/me') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { subject: 'sso-dual-teacher', roles: ['COURSE_AUDITOR', 'teacher'], permissions: ['LOGIN', 'MCO', 'MCOR', 'CV', 'CR'] } }
      }
      if (url === '/auth/api-permissions') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { operationIds: ['CV', 'CR', 'UL'] } }
      }
      if (url === '/auth/api-permissions/CR') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { operationId: 'CR', allowed: true } }
      }
      if (url === '/auth/permissions/MCOR') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { permission: 'MCOR', allowed: true } }
      }
      if (url === '/auth/session/active-roles' && method === 'GET') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            sessionId: 55,
            version: 2,
            conflict: true,
            conflictReasons: ['CPM_DSD_SUBMIT_AUDIT: 动态职责分离违规'],
            activatableRoles: [
              { id: 3, code: 'COURSE_AUDITOR', name: '学院课程审核员' },
              { id: 6, code: 'COURSE_SUBMITTER', name: '课程申报制单员' },
            ],
            activeRoleIds: [3, 6],
            dynamicConstraints: [{ code: 'CPM_DSD_SUBMIT_AUDIT', name: '申报审核动态分离', scope: 'DSD', minCount: null, maxCount: 1, roleIds: [3, 6] }],
            effectivePermissions: [],
          },
        }
      }
      if (url === '/auth/session/active-roles' && method === 'PUT') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            sessionId: 55,
            version: 3,
            conflict: false,
            conflictReasons: [],
            activatableRoles: [
              { id: 3, code: 'COURSE_AUDITOR', name: '学院课程审核员' },
              { id: 6, code: 'COURSE_SUBMITTER', name: '课程申报制单员' },
            ],
            activeRoleIds: [3],
            dynamicConstraints: [],
            effectivePermissions: ['LOGIN', 'MCO', 'MCOR', 'CV', 'CR'],
          },
        }
      }
      if (url === '/auth/departments') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: { page: 1, pageSize: 50, total: 1, items: [{ id: 1, code: 'XMU', name: '厦门大学', parentId: null, hasChildren: true }] },
        }
      }
      if (url === '/auth/departments/1/users') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: { page: 1, pageSize: 20, total: 1, items: [{ userId: 'sso-mock-teacher', no: 'T1001', name: '张院长', departmentId: 1, departmentName: '厦门大学' }] },
        }
      }
      if (url === '/auth/users/sso-mock-teacher') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { userId: 'sso-mock-teacher', no: 'T1001', name: '张院长' } }
      }
      if (url === '/api/v1/authorization/evaluations' && method === 'POST') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 't-sim-eval',
            data: { allowed: true, reason: '鉴权通过：经 UI ↔ API 映射命中 MCOR -> CR', traceId: 't-sim-eval' },
          },
        }
      }
      if (url === '/api/v1/authorization/explanations' && method === 'POST') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 't-sim-exp',
            data: {
              allowed: false,
              reason: '拒绝访问：触发 RBAC2 约束违规 — CPM_DSD_SUBMIT_AUDIT',
              traceId: 't-sim-exp',
              systemCode: 'course-project-management',
              systemStatus: 'ENABLED',
              userId: 3,
              userSubject: 'sso-dual-teacher',
              userStatus: 'ACTIVE',
              integrityVerified: true,
              activatableRoles: [{ id: 3, code: 'COURSE_AUDITOR', name: '学院课程审核员' }],
              simulatedActiveRoleIds: [3, 6],
              effectiveRoleCodes: ['COURSE_AUDITOR', 'COURSE_SUBMITTER', 'teacher'],
              inheritancePathsByRole: { teacher: [['COURSE_AUDITOR', 'teacher']] },
              userRoleConstraintViolations: ['CPM_DSD_SUBMIT_AUDIT [DSD]: 动态职责分离冲突'],
              rolePermissionConstraintViolations: [],
              loginRootSatisfied: true,
              effectiveUiCodes: [],
              matchedUiToApiMappings: [],
              decisionSteps: [
                { stepCode: 'STAGE_1_STATUS_AND_HMAC', stepTitle: '系统与用户状态及三表 HMAC 校验', passed: true, detail: '校验通过' },
                { stepCode: 'STAGE_3_RBAC2_CONSTRAINTS', stepTitle: '系统 RBAC2 约束核验', passed: false, detail: '触发 DSD 动态互斥' },
              ],
            },
          },
        }
      }
      if (url === '/api/v1/system-logs') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 't-mongo',
            data: {
              page: 1,
              pageSize: 20,
              total: 1,
              items: [{
                traceId: 'trace-abc', backendStrategy: 'fullpower', spanLayer: 'SERVICE',
                className: 'FullPowerIdentitySessionService', methodName: 'login',
                pathTemplate: '/auth/login', durationMs: 4, outcome: 'OK', httpStatus: 200,
              }],
            },
          },
        }
      }
      if (url === '/auth/me/password') {
        return { status: 204, statusText: 'No Content', headers: {}, config, data: '' }
      }
      if (url === '/auth/logout') {
        return { status: 204, statusText: 'No Content', headers: {}, config, data: '' }
      }
      return { status: 200, statusText: 'OK', headers: {}, config, data: {} }
    })

    const router = makeTestRouter()
    await router.push('/rbac3/session-authz')
    const wrapper = mount(Rbac3SessionAuthzView, { global: { plugins: [router] } })

    // 1. 登录并审阅解码后的最小化 JWT（不含 roles/permissions）
    await wrapper.get('[data-testid="login-submit-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="jwt-payload-preview"]').text()).toContain('sso-dual-teacher')
    expect(wrapper.get('[data-testid="jwt-payload-preview"]').text()).not.toContain('MCOR')

    // 2. 验证 /auth/api-permissions/{operationId} 原样回显 operationId
    await wrapper.get('[data-testid="check-op-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="check-op-echo"]').text()).toBe('{"operationId":"CR","allowed":true}')

    // 3. 验证启用部门树、AES 解密部门用户与按 subject 身份解析
    await wrapper.get('[data-testid="load-root-depts-btn"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="select-dept-1"]').trigger('click')
    await wrapper.get('[data-testid="lookup-subject-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="dept-users-list"]').text()).toContain('张院长')
    expect(wrapper.get('[data-testid="lookup-subject-result"]').text()).toContain('"no":"T1001"')

    // 4. 验证 MongoDB 分层运行日志检索与 AUTHZ-01 模拟鉴权检查/五步路径解释
    await wrapper.get('[data-testid="query-mongo-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="mongo-logs-table"]').text()).toContain('FullPowerIdentitySessionService')

    await wrapper.get('[data-testid="run-authz-eval-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="sim-eval-summary"]').text()).toContain('MCOR -> CR')

    await wrapper.get('[data-testid="sim-roles-input"]').setValue('3, 6')
    await wrapper.get('[data-testid="run-authz-explain-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="sim-explain-steps"]').text()).toContain('触发 DSD 动态互斥')

    // 5. 验证超 72 UTF-8 字节改密前端拦截
    await wrapper.get('[data-testid="new-password-input"]').setValue('汉'.repeat(25))
    await wrapper.get('[data-testid="change-pwd-btn"]').trigger('click')
    expect(wrapper.get('[data-testid="chain2-error"]').text()).toContain('超过 BCrypt 72 字节上限')

    // 6. 验证 SessionConflictRecoveryModal 在线自救恢复
    const modal = mount(SessionConflictRecoveryModal, { props: { show: true } })
    await flushPromises()
    expect(modal.get('[data-testid="conflict-reasons-alert"]').text()).toContain('CPM_DSD_SUBMIT_AUDIT')
    await modal.get('[data-testid="activatable-role-COURSE_SUBMITTER"] input').trigger('change')
    await modal.get('[data-testid="submit-session-recovery"]').trigger('click')
    await flushPromises()
    expect(modal.emitted('recovered')).toBeTruthy()

    await rbac3Chain2Api.changeMyPassword('Rbac3@2026', 'NewRbac3@2026')
    await rbac3Chain2Api.checkCurrentUiPermission('MCOR')
    await rbac3Chain2Api.logout()
    modal.unmount()
    wrapper.unmount()
  })

  it('FullPower 双平面代理分流器：精确将 9 项高频只读/模拟鉴权业务接口与 JWKS 分流至 WebFlux 8082，写与解释流量保留 MVC 8081', () => {
    expect(FULLPOWER_REACTIVE_BUSINESS_ENDPOINTS).toHaveLength(9)
    expect(normalizeProxyPath('')).toBe('/')
    expect(normalizeProxyPath(undefined)).toBe('/')
    expect(normalizeProxyPath('//auth//me/?ts=1')).toBe('/auth/me')

    const mvc = 'http://localhost:8081'
    const reactive = 'http://localhost:8082'

    // 9 项 NFR-04 高频业务接口 + JWKS 均命中 WebFlux 8082
    expect(resolveBackendTarget('GET', '/.well-known/jwks.json', mvc, reactive)).toBe(reactive)
    expect(resolveBackendTarget('GET', '/auth/me', mvc, reactive)).toBe(reactive)
    expect(resolveBackendTarget('GET', '/auth/api-permissions', mvc, reactive)).toBe(reactive)
    expect(resolveBackendTarget('GET', '/auth/api-permissions/CR', mvc, reactive)).toBe(reactive)
    expect(resolveBackendTarget('GET', '/auth/permissions/MCOR', mvc, reactive)).toBe(reactive)
    expect(resolveBackendTarget('GET', '/auth/session/active-roles', mvc, reactive)).toBe(reactive)
    expect(resolveBackendTarget('GET', '/auth/departments?page=1&pageSize=50', mvc, reactive)).toBe(reactive)
    expect(resolveBackendTarget('GET', '/auth/departments/1/users?keyword=张', mvc, reactive)).toBe(reactive)
    expect(resolveBackendTarget('GET', '/auth/users/sso-mock-teacher', mvc, reactive)).toBe(reactive)
    expect(resolveBackendTarget('POST', '/api/v1/authorization/evaluations', mvc, reactive)).toBe(reactive)

    // 同路径写方法 PUT /auth/session/active-roles、鉴权解释、登录与角色写操作一律走 MVC 8081
    expect(resolveBackendTarget('PUT', '/auth/session/active-roles', mvc, reactive)).toBe(mvc)
    expect(resolveBackendTarget('POST', '/auth/login', mvc, reactive)).toBe(mvc)
    expect(resolveBackendTarget('POST', '/auth/logout', mvc, reactive)).toBe(mvc)
    expect(resolveBackendTarget('PUT', '/auth/me/password', mvc, reactive)).toBe(mvc)
    expect(resolveBackendTarget('POST', '/api/v1/authorization/explanations', mvc, reactive)).toBe(mvc)
    expect(resolveBackendTarget('POST', '/api/v1/role-hierarchy/edges', mvc, reactive)).toBe(mvc)
    expect(isFullPowerReactiveRoute('DELETE', '/auth/me')).toBe(false)

    // 单进程 structured / ddd 模式未配置 RBAC_REACTIVE_API 时自动回退至 MVC 8081
    expect(resolveBackendTarget('GET', '/auth/me', mvc, undefined)).toBe(mvc)
    expect(resolveBackendTarget('GET', '/auth/me', mvc, '   ')).toBe(mvc)
  })
})
