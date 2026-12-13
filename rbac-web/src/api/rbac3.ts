import axios, { type AxiosError, type AxiosInstance, type AxiosRequestConfig } from 'axios'

export class Rbac3ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
    public traceId?: string,
    public details?: Record<string, unknown>,
  ) {
    super(message)
  }
}

export interface RoleNodeVO {
  id: number
  code: string
  name: string
  description: string | null
  status: 'ENABLED' | 'DISABLED'
  builtin: boolean
  closureVersion: number
  version: number
}

export interface HierarchyEdgeVO {
  seniorRoleId: number
  juniorRoleId: number
  effective: boolean
}

export interface GlobalRoleHierarchyVO {
  roles: RoleNodeVO[]
  edges: HierarchyEdgeVO[]
}

export interface UiGrantNodeVO {
  id: number
  parentId: number | null
  type: 'DIRECTORY' | 'MENU' | 'BUTTON'
  code: string
  labelZh: string
  status: 'ENABLED' | 'DISABLED'
  protectedCore: boolean
  directlyGranted: boolean
  effectivelyGranted: boolean
  provenanceRolePaths: string[][]
}

export interface RoleSystemGrantViewVO {
  roleId: number
  roleCode: string
  roleName: string
  systemCode: string
  strongEtag: string
  directUiResourceIds: number[]
  effectiveUiResourceIds: number[]
  derivedApiOperationIds: string[]
  uiTreeNodes: UiGrantNodeVO[]
}

export interface ConstraintRuleVO {
  id: number
  systemId: number
  systemCode: string
  code: string
  name: string
  description: string | null
  dimension: 'USER_ROLE' | 'ROLE_PERMISSION'
  kind: 'CARDINALITY' | 'MUTUAL_EXCLUSION' | 'CO_OCCURRENCE'
  scope: string
  minCount: number | null
  maxCount: number | null
  enabled: boolean
  version: number
  targetRoleId: number | null
  memberRoleIds: number[]
  antecedentRoleId: number | null
  consequentRoleIds: number[]
  targetUiResourceId: number | null
  memberUiResourceIds: number[]
  antecedentUiResourceId: number | null
  consequentUiResourceIds: number[]
}

export interface SystemConstraintsViewVO {
  systemId: number
  systemCode: string
  systemName: string
  categorySwitches: Record<string, boolean>
  rules: ConstraintRuleVO[]
}

export interface CreateConstraintPayload {
  code: string
  name: string
  description?: string
  dimension: 'USER_ROLE' | 'ROLE_PERMISSION'
  kind: 'CARDINALITY' | 'MUTUAL_EXCLUSION' | 'CO_OCCURRENCE'
  scope: string
  minCount?: number | null
  maxCount?: number | null
  targetRoleId?: number | null
  memberRoleIds?: number[]
  antecedentRoleId?: number | null
  consequentRoleIds?: number[]
  targetUiResourceId?: number | null
  memberUiResourceIds?: number[]
  antecedentUiResourceId?: number | null
  consequentUiResourceIds?: number[]
}

export interface ExternalLoginPayload {
  username: string
  password: string
  systems?: string[]
  systemCode?: string
  activeRoleIds?: number[]
}

export interface ExternalLoginResult {
  accessToken: string
  tokenType: string
  expiresIn: number
}

export interface ExternalCurrentIdentityVO {
  subject: string
  roles: string[]
  permissions: string[]
}

export interface ActivatableRoleVO {
  id: number
  code: string
  name: string
}

export interface DynamicConstraintHintVO {
  code: string
  name: string
  scope: string
  minCount: number | null
  maxCount: number | null
  roleIds: number[]
}

export interface SessionActiveRolesVO {
  sessionId: number
  version: number
  conflict: boolean
  conflictReasons: string[]
  activatableRoles: ActivatableRoleVO[]
  activeRoleIds: number[]
  dynamicConstraints: DynamicConstraintHintVO[]
  effectivePermissions: string[]
}

export interface ExternalDepartmentItemVO {
  id: number
  code: string
  name: string
  parentId: number | null
  hasChildren: boolean
}

export interface ExternalDepartmentPageVO {
  page: number
  pageSize: number
  total: number
  items: ExternalDepartmentItemVO[]
}

export interface ExternalDepartmentUserVO {
  userId: string
  no: string
  name: string
  departmentId: number
  departmentName: string
}

export interface ExternalDepartmentUserPageVO {
  page: number
  pageSize: number
  total: number
  items: ExternalDepartmentUserVO[]
}

export interface ExternalLookupUserVO {
  userId: string
  no: string
  name: string
}

export interface MongoSystemLogPageVO {
  page: number
  pageSize: number
  total: number
  items: Record<string, unknown>[]
}

export interface AuthorizationSimulationPayload {
  systemCode: string
  userId: number
  sessionId?: number | null
  simulatedActiveRoleIds?: number[]
  uiPermissionCode?: string | null
  apiOperationId?: string | null
  httpMethod?: string | null
  requestPath?: string | null
}

export interface AuthorizationEvaluationVO {
  allowed: boolean
  reason: string
  traceId: string
}

export interface DecisionStepTraceVO {
  stepCode: string
  stepTitle: string
  passed: boolean
  detail: string
}

export interface AuthorizationExplanationVO {
  allowed: boolean
  reason: string
  traceId: string
  systemCode: string
  systemStatus: string
  userId: number
  userSubject: string
  userStatus: string
  integrityVerified: boolean
  activatableRoles: ActivatableRoleVO[]
  simulatedActiveRoleIds: number[]
  effectiveRoleCodes: string[]
  inheritancePathsByRole: Record<string, string[][]>
  userRoleConstraintViolations: string[]
  rolePermissionConstraintViolations: string[]
  loginRootSatisfied: boolean
  effectiveUiCodes: string[]
  matchedUiToApiMappings: string[]
  decisionSteps: DecisionStepTraceVO[]
}

export interface AdminEnvelopeResponse<T> {
  data: T
  traceId: string
}

interface AdminErrorBody {
  error?: {
    code?: string
    message?: string
    status?: number
    details?: Record<string, unknown>
  }
  code?: string
  message?: string
  traceId?: string
}

const RBAC3_TOKEN_KEY = 'rbac3.showcase.token'

type ConflictListener = (error: Rbac3ApiError) => void
const conflictListeners = new Set<ConflictListener>()

export function getRbac3Token(): string | null {
  try {
    return localStorage.getItem(RBAC3_TOKEN_KEY) ?? localStorage.getItem('rbac.token')
  } catch {
    return null
  }
}

export function setRbac3Token(token: string | null): void {
  try {
    if (token) localStorage.setItem(RBAC3_TOKEN_KEY, token)
    else localStorage.removeItem(RBAC3_TOKEN_KEY)
  } catch {
    /* ignore storage failures in restricted sandboxes */
  }
}

export function onSessionRoleConflict(listener: ConflictListener): () => void {
  conflictListeners.add(listener)
  return () => conflictListeners.delete(listener)
}

export const rbac3Client: AxiosInstance = axios.create({ baseURL: '/', timeout: 20_000 })

rbac3Client.interceptors.request.use(config => {
  const token = getRbac3Token()
  if (token && !config.headers.has('Authorization')) {
    config.headers.set('Authorization', `Bearer ${token}`)
  }
  return config
})

export function parseRbac3Error(rawError: unknown): Rbac3ApiError {
  if (rawError instanceof Rbac3ApiError) return rawError
  const err = rawError as AxiosError<AdminErrorBody>
  const status = err.response?.status ?? 0
  const body = err.response?.data
  const code = body?.error?.code ?? body?.code ?? 'NETWORK_ERROR'
  const message =
    body?.error?.message
    ?? body?.message
    ?? (status ? `请求失败（HTTP ${status}）` : '无法连接权限中心')
  const traceId =
    body?.traceId
    ?? (typeof err.response?.headers?.['x-trace-id'] === 'string'
      ? err.response.headers['x-trace-id']
      : undefined)
  const mapped = new Rbac3ApiError(status, code, message, traceId, body?.error?.details)
  if (status === 403 && code === 'SESSION_ROLE_CONFLICT') {
    for (const listener of conflictListeners) listener(mapped)
  }
  return mapped
}

async function requestAdmin<T>(config: AxiosRequestConfig): Promise<AdminEnvelopeResponse<T>> {
  try {
    const resp = await rbac3Client.request<AdminEnvelopeResponse<T>>(config)
    if (resp.status === 204) {
      const headerTrace = typeof resp.headers?.['x-trace-id'] === 'string' ? resp.headers['x-trace-id'] : ''
      return { data: undefined as T, traceId: headerTrace }
    }
    return resp.data
  } catch (error) {
    throw parseRbac3Error(error)
  }
}

async function requestExternal<T>(config: AxiosRequestConfig): Promise<T> {
  try {
    const resp = await rbac3Client.request<T>(config)
    return resp.data
  } catch (error) {
    throw parseRbac3Error(error)
  }
}

/** 解码最小化 RS256 JWT 的 Payload（用于前端直观审阅 JWT 绝不含 roles / permissions）。 */
export function decodeMinimalJwtPayload(jwt: string | null): Record<string, unknown> | null {
  if (!jwt) return null
  const parts = jwt.split('.')
  if (parts.length !== 3) return null
  try {
    const base64 = parts[1].replace(/-/g, '+').replace(/_/g, '/')
    const padded = base64.padEnd(Math.ceil(base64.length / 4) * 4, '=')
    return JSON.parse(atob(padded)) as Record<string, unknown>
  } catch {
    return null
  }
}

/** 计算密码字符串的精确 UTF-8 字节长度（前端与后端同步守卫 BCrypt 72 字节边界）。 */
export function utf8ByteLength(value: string): number {
  return new TextEncoder().encode(value).length
}

export const rbac3Chain1Api = {
  getGlobalRoleHierarchy: () =>
    requestAdmin<GlobalRoleHierarchyVO>({ method: 'GET', url: '/api/v1/role-hierarchy' }),

  addRoleInheritanceEdge: (seniorRoleId: number, juniorRoleId: number) =>
    requestAdmin<GlobalRoleHierarchyVO>({
      method: 'POST',
      url: '/api/v1/role-hierarchy/edges',
      data: { seniorRoleId, juniorRoleId },
    }),

  removeRoleInheritanceEdge: (seniorRoleId: number, juniorRoleId: number) =>
    requestAdmin<void>({
      method: 'DELETE',
      url: `/api/v1/role-hierarchy/edges/${seniorRoleId}/${juniorRoleId}`,
    }),

  async getRoleSystemGrants(roleId: number, systemCode: string) {
    try {
      const resp = await rbac3Client.request<AdminEnvelopeResponse<RoleSystemGrantViewVO>>({
        method: 'GET',
        url: `/api/v1/roles/${roleId}/grants/${encodeURIComponent(systemCode)}`,
      })
      const headerEtag = typeof resp.headers?.etag === 'string' ? resp.headers.etag : resp.data.data.strongEtag
      return { view: resp.data.data, etag: headerEtag, traceId: resp.data.traceId }
    } catch (error) {
      throw parseRbac3Error(error)
    }
  },

  async replaceRoleSystemGrants(roleId: number, systemCode: string, ifMatchEtag: string, uiResourceIds: number[]) {
    try {
      const resp = await rbac3Client.request<AdminEnvelopeResponse<RoleSystemGrantViewVO>>({
        method: 'PUT',
        url: `/api/v1/roles/${roleId}/grants/${encodeURIComponent(systemCode)}`,
        headers: { 'If-Match': ifMatchEtag },
        data: { uiResourceIds },
      })
      const headerEtag = typeof resp.headers?.etag === 'string' ? resp.headers.etag : resp.data.data.strongEtag
      return { view: resp.data.data, etag: headerEtag, traceId: resp.data.traceId }
    } catch (error) {
      throw parseRbac3Error(error)
    }
  },

  listSystemConstraints: (systemCode: string, dimension?: string) =>
    requestAdmin<SystemConstraintsViewVO>({
      method: 'GET',
      url: `/api/v1/systems/${encodeURIComponent(systemCode)}/constraints`,
      params: dimension ? { dimension } : undefined,
    }),

  createConstraintRule: (systemCode: string, payload: CreateConstraintPayload) =>
    requestAdmin<ConstraintRuleVO>({
      method: 'POST',
      url: `/api/v1/systems/${encodeURIComponent(systemCode)}/constraints`,
      data: payload,
    }),

  changeConstraintRuleStatus: (constraintId: number, status: 'ENABLED' | 'DISABLED', version: number) =>
    requestAdmin<ConstraintRuleVO>({
      method: 'PUT',
      url: `/api/v1/constraints/${constraintId}/status`,
      data: { status, version },
    }),

  deleteDisabledConstraintRule: (constraintId: number) =>
    requestAdmin<void>({
      method: 'DELETE',
      url: `/api/v1/constraints/${constraintId}`,
    }),

  toggleSystemConstraintSwitch: (systemId: number, category: string, enabled: boolean, version: number) =>
    requestAdmin<Record<string, boolean>>({
      method: 'PUT',
      url: `/api/v1/systems/${systemId}/constraint-switches/${encodeURIComponent(category)}`,
      data: { enabled, version },
    }),
}

export const rbac3Chain2Api = {
  login: (payload: ExternalLoginPayload) =>
    requestExternal<ExternalLoginResult>({ method: 'POST', url: '/auth/login', data: payload }),

  logout: () =>
    requestExternal<void>({ method: 'POST', url: '/auth/logout' }),

  changeMyPassword: (oldPassword: string, newPassword: string) =>
    requestExternal<void>({ method: 'PUT', url: '/auth/me/password', data: { oldPassword, newPassword } }),

  getJwks: () =>
    requestExternal<{ keys: Record<string, unknown>[] }>({ method: 'GET', url: '/.well-known/jwks.json' }),

  getCurrentIdentity: () =>
    requestExternal<ExternalCurrentIdentityVO>({ method: 'GET', url: '/auth/me' }),

  listCurrentApiPermissions: () =>
    requestExternal<{ operationIds: string[] }>({ method: 'GET', url: '/auth/api-permissions' }),

  checkCurrentApiPermission: (operationId: string) =>
    requestExternal<{ operationId: string; allowed: boolean }>({
      method: 'GET',
      url: `/auth/api-permissions/${encodeURIComponent(operationId)}`,
    }),

  checkCurrentUiPermission: (permission: string) =>
    requestExternal<{ permission: string; allowed: boolean }>({
      method: 'GET',
      url: `/auth/permissions/${encodeURIComponent(permission)}`,
    }),

  getSessionActiveRoles: () =>
    requestExternal<SessionActiveRolesVO>({ method: 'GET', url: '/auth/session/active-roles' }),

  replaceSessionActiveRoles: (roleIds: number[], version: number) =>
    requestExternal<SessionActiveRolesVO>({
      method: 'PUT',
      url: '/auth/session/active-roles',
      data: { roleIds, version },
    }),

  listEnabledDepartments: (params?: { parentId?: number | null; keyword?: string; page?: number; pageSize?: number }) =>
    requestExternal<ExternalDepartmentPageVO>({ method: 'GET', url: '/auth/departments', params }),

  listEnabledDepartmentUsers: (
    departmentId: number,
    params?: { keyword?: string; page?: number; pageSize?: number },
  ) =>
    requestExternal<ExternalDepartmentUserPageVO>({
      method: 'GET',
      url: `/auth/departments/${departmentId}/users`,
      params,
    }),

  lookupUserBySubject: (subject: string) =>
    requestExternal<ExternalLookupUserVO>({
      method: 'GET',
      url: `/auth/users/${encodeURIComponent(subject)}`,
    }),

  queryMongoSystemLogs: (params: {
    logCategory: 'OPERATION' | 'SECURITY'
    traceId?: string
    systemCode?: string
    eventType?: string
    outcome?: string
    minDurationMs?: number
    page?: number
    pageSize?: number
  }) =>
    requestAdmin<MongoSystemLogPageVO>({
      method: 'GET',
      url: '/api/v1/system-logs',
      params,
    }),

  evaluateAuthorization: (payload: AuthorizationSimulationPayload) =>
    requestAdmin<AuthorizationEvaluationVO>({
      method: 'POST',
      url: '/api/v1/authorization/evaluations',
      data: payload,
    }),

  explainAuthorization: (payload: AuthorizationSimulationPayload) =>
    requestAdmin<AuthorizationExplanationVO>({
      method: 'POST',
      url: '/api/v1/authorization/explanations',
      data: payload,
    }),
}
