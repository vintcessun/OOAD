import type { Page } from '@playwright/test'
import type {
  ConstraintRuleVO,
  DepartmentTreeNodeVO,
  RoleNodeVO,
  RoleSystemGrantViewVO,
  SessionActiveRolesVO,
  SystemResourceCatalogVO,
  SystemSummaryVO,
  UiResourceCatalogVO,
  UserAdminVO,
} from '../../src/api/rbac3'

export const accountPassword = 'QaBrowserFixture!1'
export const adminUsername = 'admin'
export const adminPassword = process.env.RBAC_BOOTSTRAP_ADMIN_PASSWORD || 'Rbac3@2026'
export const centerSystemCode = 'rbac-center'

const mvcBaseUrl =
  process.env.RBAC_API || `http://127.0.0.1:${process.env.RBAC_E2E_MVC_PORT || '18081'}`

let uniqueSeq = 0

/** 生成当前 E2E 进程内全局唯一的短后缀，确保每次运行的真实数据库对象互不干扰。 */
export function uniqueSuffix(prefix: string): string {
  uniqueSeq += 1
  const rand = Math.random().toString(36).slice(2, 6)
  return `${prefix}_${Date.now().toString(36).slice(-4)}_${uniqueSeq}_${rand}`
}

interface HttpResult<T> {
  status: number
  headers: Headers
  body: T
}

async function rawRequest<T>(
  method: string,
  path: string,
  options: { token?: string; body?: unknown; headers?: Record<string, string> } = {},
): Promise<HttpResult<T>> {
  const headers: Record<string, string> = { ...(options.headers ?? {}) }
  if (options.token) {
    headers.Authorization = `Bearer ${options.token}`
  }
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  const resp = await fetch(`${mvcBaseUrl}${path}`, {
    method,
    headers,
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
  })
  const text = await resp.text()
  const parsed = (text ? JSON.parse(text) : null) as T
  return { status: resp.status, headers: resp.headers, body: parsed }
}

async function adminEnvelope<T>(
  token: string,
  method: string,
  path: string,
  body?: unknown,
  extraHeaders?: Record<string, string>,
): Promise<{ data: T; headers: Headers }> {
  const res = await rawRequest<{ data: T; error?: { code?: string; message?: string } }>(
    method,
    path,
    { token, body, headers: extraHeaders },
  )
  if (res.status < 200 || res.status >= 300) {
    throw new Error(
      `Real backend API ${method} ${path} failed (${res.status}): ${JSON.stringify(res.body)}`,
    )
  }
  return { data: res.body ? res.body.data : (undefined as T), headers: res.headers }
}

/** 登录真实后端并返回签发的 RS256 Bearer 访问令牌。 */
export async function loginViaApi(
  username: string,
  password: string,
  systemCode = centerSystemCode,
): Promise<string> {
  const res = await rawRequest<{ accessToken: string }>('POST', '/auth/login', {
    body: { username, password, systemCode },
  })
  if (res.status !== 200 || !res.body?.accessToken) {
    throw new Error(`Real backend login failed for ${username} (${res.status}): ${JSON.stringify(res.body)}`)
  }
  return res.body.accessToken
}

/** 获取内置超级管理员（admin）的真实后端访问令牌。 */
export async function adminToken(): Promise<string> {
  return loginViaApi(adminUsername, adminPassword, centerSystemCode)
}

/** 使用指定 Bearer 令牌调用真实后端退出接口，在服务端撤销该会话与 jti。 */
export async function logoutTokenViaApi(token: string): Promise<void> {
  const res = await rawRequest<unknown>('POST', '/auth/logout', { token })
  if (res.status !== 204 && res.status !== 200) {
    throw new Error(`Real backend logout failed (${res.status})`)
  }
}

/** 读取浏览器当前 localStorage 中持久化的真实 RS256 访问令牌。 */
export async function readBrowserAccessToken(page: Page): Promise<string> {
  const token = await page.evaluate(() => window.localStorage.getItem('rbac3.access_token'))
  if (!token) {
    throw new Error('Expected rbac3.access_token in browser localStorage, found null')
  }
  return token
}

/** 查询真实组织树中的根部门（/1/）节点。 */
export async function getRootDepartment(token: string): Promise<DepartmentTreeNodeVO> {
  const { data } = await adminEnvelope<DepartmentTreeNodeVO[]>(token, 'GET', '/api/v1/departments/tree')
  const root = data.find(dept => dept.parentId === null)
  if (!root) {
    throw new Error('Root department not found in real backend')
  }
  return root
}

/** 将测试新建角色追加进根部门准入清单（保留既有全部准入角色，绝不破坏其他用例基线）。 */
export async function ensureRootDepartmentAllowsRoles(token: string, roleIds: number[]): Promise<void> {
  const root = await getRootDepartment(token)
  const existingIds = root.allowedRoles.map(role => role.id)
  const merged = Array.from(new Set([...existingIds, ...roleIds]))
  if (merged.length === existingIds.length) {
    return
  }
  await adminEnvelope<DepartmentTreeNodeVO>(
    token,
    'PUT',
    `/api/v1/departments/${root.id}/allowed-roles`,
    { roleIds: merged },
  )
}

/** 在真实后端登记一个新的隔离业务系统（自动初始化顶层 LOGIN 与 6 类约束开关）。 */
export async function createRealSystem(
  token: string,
  prefix = 'e2e_sys',
): Promise<SystemSummaryVO> {
  const suffix = uniqueSuffix(prefix).toLowerCase().replace(/[^a-z0-9-]/g, '-')
  const { data } = await adminEnvelope<SystemSummaryVO>(token, 'POST', '/api/v1/systems', {
    code: suffix,
    name: `E2E验收系统-${suffix}`,
  })
  return data
}

/** 读取真实后端已登记业务系统列表。 */
export async function listRealSystems(token: string): Promise<SystemSummaryVO[]> {
  const { data } = await adminEnvelope<SystemSummaryVO[]>(token, 'GET', '/api/v1/systems')
  return data
}

/** 直接通过真实后端 HTTP 接口切换业务系统约束类别开关。 */
export async function toggleRealSystemSwitch(
  token: string,
  systemId: number,
  category: string,
  enabled: boolean,
  version: number,
): Promise<void> {
  await adminEnvelope<Record<string, boolean>>(
    token,
    'PUT',
    `/api/v1/systems/${systemId}/constraint-switches/${encodeURIComponent(category)}`,
    { enabled, version },
  )
}

/** 读取指定业务系统在真实后端的完整 UI 资源目录。 */
export async function getSystemCatalog(
  token: string,
  systemCode: string,
): Promise<SystemResourceCatalogVO> {
  const { data } = await adminEnvelope<SystemResourceCatalogVO>(
    token,
    'GET',
    `/api/v1/systems/${encodeURIComponent(systemCode)}/resource-catalog`,
  )
  return data
}

/** 在指定系统下新建 UI 资源节点（目录、菜单或按钮）。 */
export async function createRealUiNode(
  token: string,
  systemCode: string,
  payload: {
    parentId: number | null
    type: 'DIRECTORY' | 'MENU' | 'BUTTON'
    code: string
    labelZh: string
    frontendPath?: string
  },
): Promise<UiResourceCatalogVO> {
  const { data } = await adminEnvelope<UiResourceCatalogVO>(
    token,
    'POST',
    `/api/v1/systems/${encodeURIComponent(systemCode)}/ui-resources`,
    payload,
  )
  return data
}

/** 修改真实后端某个 UI 资源节点的启用/停用状态。 */
export async function setRealUiNodeStatus(
  token: string,
  resourceId: number,
  status: 'ENABLED' | 'DISABLED',
  version: number,
): Promise<UiResourceCatalogVO> {
  const { data } = await adminEnvelope<UiResourceCatalogVO>(
    token,
    'PUT',
    `/api/v1/ui-resources/${resourceId}/status`,
    { status, version },
  )
  return data
}

/** 在指定新系统下创建带目录（GROUP）与两个子菜单（REPORTS / WORK）的标准权限树夹具。 */
export async function createGrantableTestSystemTree(token: string) {
  const system = await createRealSystem(token, 'e2e-grant')
  const catalog = await getSystemCatalog(token, system.code)
  const loginNode = catalog.uiNodes.find(n => n.code === 'LOGIN')
  if (!loginNode) {
    throw new Error(`System ${system.code} missing bootstrap LOGIN root`)
  }
  const groupNode = await createRealUiNode(token, system.code, {
    parentId: loginNode.id,
    type: 'DIRECTORY',
    code: 'GROUP',
    labelZh: '测试权限分组',
  })
  const reportsNode = await createRealUiNode(token, system.code, {
    parentId: groupNode.id,
    type: 'MENU',
    code: 'REPORTS',
    labelZh: '报表菜单',
    frontendPath: '/reports',
  })
  const workNode = await createRealUiNode(token, system.code, {
    parentId: groupNode.id,
    type: 'MENU',
    code: 'WORK',
    labelZh: '工作菜单',
    frontendPath: '/work',
  })
  return { system, loginNode, groupNode, reportsNode, workNode }
}

/** 在真实后端新建全局角色并自动加入根部门准入白名单。 */
export async function createRealRole(
  token: string,
  codePrefix: string,
  nameZh: string,
): Promise<RoleNodeVO> {
  const code = uniqueSuffix(codePrefix).toUpperCase().replace(/[^A-Z0-9_]/g, '_')
  const { data } = await adminEnvelope<RoleNodeVO>(token, 'POST', '/api/v1/roles', {
    code,
    name: `${nameZh}-${code.slice(-6)}`,
  })
  await ensureRootDepartmentAllowsRoles(token, [data.id])
  return data
}

/** 修改真实后端全局角色状态（ENABLED / DISABLED）。 */
export async function setRealRoleStatus(
  token: string,
  roleId: number,
  status: 'ENABLED' | 'DISABLED',
  version: number,
): Promise<RoleNodeVO> {
  const { data } = await adminEnvelope<RoleNodeVO>(token, 'PUT', `/api/v1/roles/${roleId}/status`, {
    status,
    version,
  })
  return data
}

/** 在真实后端添加全局角色有向继承边（senior -> junior）。 */
export async function addRealInheritanceEdge(
  token: string,
  seniorRoleId: number,
  juniorRoleId: number,
): Promise<void> {
  await adminEnvelope<unknown>(token, 'POST', '/api/v1/role-hierarchy/edges', {
    seniorRoleId,
    juniorRoleId,
  })
}

/** 读取真实后端某角色在目标系统的授权视图与强 ETag。 */
export async function getRealRoleGrants(
  token: string,
  roleId: number,
  systemCode: string,
): Promise<{ view: RoleSystemGrantViewVO; etag: string }> {
  const { data, headers } = await adminEnvelope<RoleSystemGrantViewVO>(
    token,
    'GET',
    `/api/v1/roles/${roleId}/grants/${encodeURIComponent(systemCode)}`,
  )
  const etag = headers.get('etag') || data.strongEtag
  return { view: data, etag }
}

/** 按 UI 短码列表在真实后端替换某角色在目标系统的直接授权（自动读取最新 If-Match ETag）。 */
export async function grantRoleUiCodes(
  token: string,
  roleId: number,
  systemCode: string,
  uiCodes: string[],
): Promise<{ view: RoleSystemGrantViewVO; etag: string }> {
  const catalog = await getSystemCatalog(token, systemCode)
  const ids = uiCodes.map(code => {
    const found = catalog.uiNodes.find(n => n.code === code)
    if (!found) {
      throw new Error(`UI node ${code} not found in system ${systemCode}`)
    }
    return found.id
  })
  const current = await getRealRoleGrants(token, roleId, systemCode)
  const { data, headers } = await adminEnvelope<RoleSystemGrantViewVO>(
    token,
    'PUT',
    `/api/v1/roles/${roleId}/grants/${encodeURIComponent(systemCode)}`,
    { uiResourceIds: ids },
    { 'If-Match': current.etag },
  )
  return { view: data, etag: headers.get('etag') || data.strongEtag }
}

/** 在真实后端根部门下创建测试账号并指派直接角色集合。 */
export async function createRealUserWithRoles(
  token: string,
  options: {
    usernamePrefix: string
    roleIds: number[]
    mustChangePassword?: boolean
    initialPassword?: string
  },
): Promise<{ user: UserAdminVO; username: string; password: string }> {
  const root = await getRootDepartment(token)
  await ensureRootDepartmentAllowsRoles(token, options.roleIds)
  const username = uniqueSuffix(options.usernamePrefix).toLowerCase()
  const password = options.initialPassword ?? accountPassword
  const { data: user } = await adminEnvelope<UserAdminVO>(token, 'POST', '/api/v1/users', {
    username,
    name: `测试用户-${username}`,
    departmentId: root.id,
    initialPassword: password,
    mustChangePassword: options.mustChangePassword ?? false,
  })
  if (options.roleIds.length > 0) {
    await adminEnvelope<UserAdminVO>(token, 'PUT', `/api/v1/users/${user.id}/roles`, {
      roleIds: options.roleIds,
    })
  }
  return { user, username, password }
}

/** 在指定业务系统创建一条 DSD 动态职责分离规则。 */
export async function createRealDsdConstraint(
  token: string,
  systemCode: string,
  memberRoleIds: number[],
  nameZh = '测试规则要求只保留一个角色',
): Promise<ConstraintRuleVO> {
  const code = uniqueSuffix('E2E_DSD').toUpperCase().replace(/[^A-Z0-9_]/g, '_')
  const { data } = await adminEnvelope<ConstraintRuleVO>(
    token,
    'POST',
    `/api/v1/systems/${encodeURIComponent(systemCode)}/constraints`,
    {
      code,
      name: nameZh,
      description: nameZh,
      dimension: 'USER_ROLE',
      kind: 'MUTUAL_EXCLUSION',
      scope: 'DSD',
      maxCount: 1,
      memberRoleIds,
    },
  )
  return data
}

/** 停用并物理删除测试期临时创建的约束规则，保持共享测试环境干净。 */
export async function cleanupRealConstraint(token: string, ruleId: number): Promise<void> {
  const { data: view } = await adminEnvelope<{ rules: ConstraintRuleVO[] }>(
    token,
    'GET',
    `/api/v1/systems/${centerSystemCode}/constraints`,
  )
  const current = view.rules.find(r => r.id === ruleId)
  if (!current) return
  let version = current.version
  if (current.enabled) {
    const { data: disabled } = await adminEnvelope<ConstraintRuleVO>(
      token,
      'PUT',
      `/api/v1/constraints/${ruleId}/status`,
      { status: 'DISABLED', version },
    )
    version = disabled.version
  }
  await adminEnvelope<void>(token, 'DELETE', `/api/v1/constraints/${ruleId}`)
}

/** 使用用户自己的真实 Bearer 令牌读取或替换会话激活角色（模拟并发标签页推进会话 version）。 */
export async function getSessionActiveRolesViaApi(userToken: string): Promise<SessionActiveRolesVO> {
  const res = await rawRequest<SessionActiveRolesVO>('GET', '/auth/session/active-roles', {
    token: userToken,
  })
  if (res.status !== 200) {
    throw new Error(`GET /auth/session/active-roles failed (${res.status})`)
  }
  return res.body
}

export async function replaceSessionActiveRolesViaApi(
  userToken: string,
  roleIds: number[],
  version: number,
): Promise<SessionActiveRolesVO> {
  const res = await rawRequest<SessionActiveRolesVO>('PUT', '/auth/session/active-roles', {
    token: userToken,
    body: { roleIds, version },
  })
  if (res.status !== 200) {
    throw new Error(
      `PUT /auth/session/active-roles failed (${res.status}): ${JSON.stringify(res.body)}`,
    )
  }
  return res.body
}

/** 在真实登录页面填写账号密码并提交表单。 */
export async function signIn(page: Page, username: string, password = accountPassword): Promise<void> {
  await page.locator('#login-username').fill(username)
  await page.locator('#login-password').fill(password)
  await page.getByTestId('login-submit').click()
}
