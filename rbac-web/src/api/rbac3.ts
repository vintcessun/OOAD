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
    this.name = 'Rbac3ApiError'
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
  switchVersions?: Record<string, number>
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

export interface UpdateConstraintPayload extends Omit<CreateConstraintPayload, 'code'> {
  version: number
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

export interface InheritedRoleVO {
  id: number
  code: string
  name: string
  sourceDirectRoleCodes: string[]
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

export interface SessionUiNodeVO {
  id: number
  parentId: number | null
  type: 'DIRECTORY' | 'MENU' | 'BUTTON'
  code: string
  labelZh: string
  frontendPath: string | null
  status: 'ENABLED' | 'DISABLED'
  effective: boolean
}

export interface CurrentSessionProfileVO {
  userId: number
  subject: string
  username: string
  name: string
  no: string
  maskedPhone: string
  departmentId: number
  departmentCode: string
  departmentName: string
  departmentPath: string
  mustChangePassword: boolean
  systemCode: string
  sessionId: number
  sessionVersion: number
  conflict: boolean
  conflictReasons: string[]
  activatableRoles: ActivatableRoleVO[]
  activeRoleIds: number[]
  inheritedRoles: InheritedRoleVO[]
  effectiveRoleCodes: string[]
  dynamicConstraints: DynamicConstraintHintVO[]
  effectiveUiCodes: string[]
  effectiveApiOperationIds: string[]
  centerUiTree: SessionUiNodeVO[]
}

export interface SystemSummaryVO {
  id: number
  code: string
  name: string
  status: 'ENABLED' | 'DISABLED'
  systemGrantVersion: number
  version: number
  uiResourceCount: number
  apiOperationCount: number
  constraintRuleCount: number
  switches: Record<string, boolean>
  switchVersions?: Record<string, number>
}

export interface BoundApiSummaryVO {
  id: number
  operationId: string
  method: string
  pathTemplate: string
  accessPolicy: 'PUBLIC' | 'AUTHENTICATED' | 'PROTECTED'
  enabled: boolean
}

export interface UiResourceCatalogVO {
  id: number
  parentId: number | null
  type: 'DIRECTORY' | 'MENU' | 'BUTTON'
  code: string
  frontendName: string | null
  labelZh: string
  frontendPath: string | null
  descriptionZh: string
  status: 'ENABLED' | 'DISABLED'
  ancestorDisabled: boolean
  protectedCore: boolean
  version: number
  boundApis: BoundApiSummaryVO[]
}

export interface ApiOperationCatalogVO {
  id: number
  operationId: string
  method: string
  pathTemplate: string
  accessPolicy: 'PUBLIC' | 'AUTHENTICATED' | 'PROTECTED'
  enabled: boolean
  protectedCore: boolean
  version: number
  mappingApplicable: boolean
  boundUiResourceIds: number[]
  boundUiCodes: string[]
}

export interface SystemResourceCatalogVO {
  systemId: number
  systemCode: string
  systemName: string
  systemStatus: 'ENABLED' | 'DISABLED'
  systemGrantVersion: number
  uiNodes: UiResourceCatalogVO[]
  apiOperations: ApiOperationCatalogVO[]
}

export interface ManifestUiItemPayload {
  code: string
  parentCode?: string | null
  type: 'DIRECTORY' | 'MENU' | 'BUTTON'
  labelZh: string
  frontendName?: string | null
  frontendPath?: string | null
  descriptionZh?: string | null
  status?: 'ENABLED' | 'DISABLED'
}

export interface ManifestApiItemPayload {
  operationId: string
  method: string
  pathTemplate: string
  accessPolicy: 'PUBLIC' | 'AUTHENTICATED' | 'PROTECTED'
  status?: 'ENABLED' | 'DISABLED'
  boundUiCodes?: string[]
}

export interface ManifestValidationIssueVO {
  itemType: string
  identifier: string
  reasonZh: string
}

export interface ManifestPreviewVO {
  systemCode: string
  valid: boolean
  addedUiCodes: string[]
  updatedUiCodes: string[]
  unchangedUiCodes: string[]
  untouchedExistingUiCodes: string[]
  addedApiOperationIds: string[]
  updatedApiOperationIds: string[]
  totalDeclaredMappings: number
  issues: ManifestValidationIssueVO[]
}

export interface SimpleRoleRefVO {
  id: number
  code: string
  name: string
  status: 'ENABLED' | 'DISABLED'
}

export interface DepartmentTreeNodeVO {
  id: number
  parentId: number | null
  code: string
  name: string
  path: string
  status: 'ENABLED' | 'DISABLED'
  version: number
  childCount: number
  enabledChildCount: number
  activeUserCount: number
  totalUserCount: number
  withinOperatorScope: boolean
  allowedRoles: SimpleRoleRefVO[]
}

export interface DepartmentAllowedRolesPreviewVO {
  departmentId: number
  departmentName: string
  addedRoles: SimpleRoleRefVO[]
  removedRoles: SimpleRoleRefVO[]
  affectedMembers: {
    userId: number
    username: string
    name: string
    revokedRoleCodes: string[]
  }[]
}

export interface UserAdminVO {
  id: number
  subject: string
  username: string
  name: string
  no: string
  maskedPhone: string
  departmentId: number
  departmentCode: string
  departmentName: string
  departmentPath: string
  status: 'ACTIVE' | 'DISABLED' | 'DELETED'
  mustChangePassword: boolean
  failedLoginCount: number
  lockedUntil: string | null
  version: number
  createdAt: string
  withinOperatorScope: boolean
  directRoles: SimpleRoleRefVO[]
  departmentAllowedRoles: SimpleRoleRefVO[]
}

export interface UserPageVO {
  total: number
  page: number
  pageSize: number
  items: UserAdminVO[]
}

export interface ProvenancePathVO {
  roleCodes: string[]
  effective: boolean
  brokenReasonZh: string | null
}

export interface NodeProvenanceDetailVO {
  uiResourceId: number
  parentId: number | null
  type: 'DIRECTORY' | 'MENU' | 'BUTTON'
  code: string
  labelZh: string
  status: 'ENABLED' | 'DISABLED'
  ancestorDisabled: boolean
  directlyGranted: boolean
  effectivelyGranted: boolean
  paths: ProvenancePathVO[]
  boundApis: BoundApiSummaryVO[]
}

export interface RoleProvenanceDetailsVO {
  roleId: number
  roleCode: string
  roleName: string
  systemCode: string
  nodes: NodeProvenanceDetailVO[]
}

export interface UserEffectivePermissionsVO {
  userId: number
  username: string
  name: string
  systemCode: string
  directRoles: SimpleRoleRefVO[]
  effectiveRoles: SimpleRoleRefVO[]
  uiNodes: NodeProvenanceDetailVO[]
  derivedApis: BoundApiSummaryVO[]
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

export interface AuditActorVO {
  id: number | null
  subject: string | null
  name: string | null
  deleted: boolean
}

export interface AuditLogItemVO {
  id: number
  requestId: string
  traceId: string
  sourceSystemCode: string
  eventType: string
  objectType: string
  objectId: string
  target: string
  actor: AuditActorVO
  termId: string | null
  courseId: string | null
  classId: string | null
  before: Record<string, unknown> | null
  after: Record<string, unknown> | null
  occurredAt: string
}

export interface AuditLogPageVO {
  total: number
  page: number
  pageSize: number
  items: AuditLogItemVO[]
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
  reactiveEvaluation?: boolean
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

export const RBAC3_TOKEN_KEY = 'rbac3.access_token'
const LEGACY_TOKEN_KEYS = ['rbac.token', 'rbac3.showcase.token'] as const

type ConflictListener = (error: Rbac3ApiError) => void
type UnauthenticatedListener = (error: Rbac3ApiError) => void
const conflictListeners = new Set<ConflictListener>()
const unauthenticatedListeners = new Set<UnauthenticatedListener>()

export function getRbac3Token(): string | null {
  try {
    const primary = localStorage.getItem(RBAC3_TOKEN_KEY)
    if (primary) return primary
    for (const legacyKey of LEGACY_TOKEN_KEYS) {
      const legacy = localStorage.getItem(legacyKey)
      if (legacy) return legacy
    }
    return null
  } catch {
    return null
  }
}

export function setRbac3Token(token: string | null): void {
  try {
    for (const legacyKey of LEGACY_TOKEN_KEYS) {
      localStorage.removeItem(legacyKey)
    }
    if (token) localStorage.setItem(RBAC3_TOKEN_KEY, token)
    else localStorage.removeItem(RBAC3_TOKEN_KEY)
  } catch {
    /* ignore storage failures in restricted sandboxes */
  }
}

export interface LastRbac3TraceInfo {
  traceId: string
  method: string
  url: string
  plane: string
  status: number
}

export interface DepartmentCacheProbeSample {
  seq: number
  traceId: string
  plane: string
  durationMs: number
  total: number
  firstDepartmentCode: string
}

let latestBusinessTrace: LastRbac3TraceInfo | null = null

export function getLastBusinessTrace(): LastRbac3TraceInfo | null {
  return latestBusinessTrace
}

function recordBusinessTrace(method: string | undefined, url: string | undefined, status: number, headers: unknown, body: unknown) {
  const cleanUrl = url ?? ''
  if (!cleanUrl || cleanUrl.startsWith('/api/v1/system-logs')) return
  const hdrs = (headers ?? {}) as Record<string, unknown>
  const bodyObj = (body && typeof body === 'object' ? body : {}) as Record<string, unknown>
  const headerTrace = typeof hdrs['x-trace-id'] === 'string' ? hdrs['x-trace-id'] : ''
  const bodyTrace = typeof bodyObj.traceId === 'string' ? bodyObj.traceId : ''
  const traceId = headerTrace || bodyTrace
  if (!traceId) return
  const plane = typeof hdrs['x-rbac3-plane'] === 'string' ? hdrs['x-rbac3-plane'] : 'servlet-mvc'
  latestBusinessTrace = {
    traceId,
    method: (method ?? 'GET').toUpperCase(),
    url: cleanUrl,
    plane,
    status,
  }
}

export function onSessionRoleConflict(listener: ConflictListener): () => void {
  conflictListeners.add(listener)
  return () => conflictListeners.delete(listener)
}

export function onUnauthenticatedError(listener: UnauthenticatedListener): () => void {
  unauthenticatedListeners.add(listener)
  return () => unauthenticatedListeners.delete(listener)
}

export const rbac3Client: AxiosInstance = axios.create({ baseURL: '/', timeout: 20_000 })

rbac3Client.interceptors.request.use(config => {
  const token = getRbac3Token()
  if (token && !config.headers.has('Authorization')) {
    config.headers.set('Authorization', `Bearer ${token}`)
  }
  return config
})

rbac3Client.interceptors.response.use(resp => {
  recordBusinessTrace(resp.config.method, resp.config.url, resp.status, resp.headers, resp.data)
  return resp
})

export function parseRbac3Error(rawError: unknown, requestUrl?: string): Rbac3ApiError {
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
  const url = requestUrl ?? err.config?.url ?? ''
  if (status === 401 && url !== '/auth/login' && url !== '/auth/me/password') {
    for (const listener of unauthenticatedListeners) listener(mapped)
  }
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
    if (config.url === '/api/v1/systems' && config.method === 'GET'
        && resp.headers?.['x-rbac3-evaluation-plane'] === 'fullpower-reactive') {
      return { ...resp.data, reactiveEvaluation: true }
    }
    return resp.data
  } catch (error) {
    throw parseRbac3Error(error, config.url)
  }
}

async function requestExternal<T>(config: AxiosRequestConfig): Promise<T> {
  try {
    const resp = await rbac3Client.request<T>(config)
    return resp.data
  } catch (error) {
    throw parseRbac3Error(error, config.url)
  }
}

/** 解码最小化 RS256 JWT 的 Payload（用于审阅 JWT 仅含身份声明而不含 roles / permissions）。 */
export function decodeMinimalJwtPayload(jwt: string | null): Record<string, unknown> | null {
  if (!jwt) return null
  const parts = jwt.split('.')
  if (parts.length !== 3) return null
  try {
    const base64 = parts[1].replace(/-/g, '+').replace(/\//g, '/').replace(/_/g, '/')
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

/** 将扁平エラー转为清晰中文消息。 */
export function formatApiError(cause: unknown, fallback = '操作未能完成，请稍后重试'): string {
  if (cause instanceof Rbac3ApiError) return cause.message
  if (cause instanceof Error && cause.message) return cause.message
  return fallback
}

export const rbac3Chain1Api = {
  getGlobalRoleHierarchy: () =>
    requestAdmin<GlobalRoleHierarchyVO>({ method: 'GET', url: '/api/v1/role-hierarchy' }),

  createRole: (payload: { code: string; name: string; description?: string }) =>
    requestAdmin<RoleNodeVO>({ method: 'POST', url: '/api/v1/roles', data: payload }),

  updateRole: (roleId: number, payload: { name: string; description?: string; version: number }) =>
    requestAdmin<RoleNodeVO>({ method: 'PUT', url: `/api/v1/roles/${roleId}`, data: payload }),

  changeRoleStatus: (roleId: number, status: 'ENABLED' | 'DISABLED', version: number) =>
    requestAdmin<RoleNodeVO>({ method: 'PUT', url: `/api/v1/roles/${roleId}/status`, data: { status, version } }),

  deleteRole: (roleId: number) =>
    requestAdmin<void>({ method: 'DELETE', url: `/api/v1/roles/${roleId}` }),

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
    const url = `/api/v1/roles/${roleId}/grants/${encodeURIComponent(systemCode)}`
    try {
      const resp = await rbac3Client.request<AdminEnvelopeResponse<RoleSystemGrantViewVO>>({
        method: 'GET',
        url,
      })
      const headerEtag = typeof resp.headers?.etag === 'string' ? resp.headers.etag : resp.data.data.strongEtag
      return { view: resp.data.data, etag: headerEtag, traceId: resp.data.traceId }
    } catch (error) {
      throw parseRbac3Error(error, url)
    }
  },

  async replaceRoleSystemGrants(roleId: number, systemCode: string, ifMatchEtag: string, uiResourceIds: number[]) {
    const url = `/api/v1/roles/${roleId}/grants/${encodeURIComponent(systemCode)}`
    try {
      const resp = await rbac3Client.request<AdminEnvelopeResponse<RoleSystemGrantViewVO>>({
        method: 'PUT',
        url,
        headers: { 'If-Match': ifMatchEtag },
        data: { uiResourceIds },
      })
      const headerEtag = typeof resp.headers?.etag === 'string' ? resp.headers.etag : resp.data.data.strongEtag
      return { view: resp.data.data, etag: headerEtag, traceId: resp.data.traceId }
    } catch (error) {
      throw parseRbac3Error(error, url)
    }
  },

  getRoleProvenanceDetails: (roleId: number, systemCode: string) =>
    requestAdmin<RoleProvenanceDetailsVO>({
      method: 'GET',
      url: `/api/v1/roles/${roleId}/provenance/${encodeURIComponent(systemCode)}`,
    }),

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

  updateConstraintRule: (constraintId: number, payload: UpdateConstraintPayload) =>
    requestAdmin<ConstraintRuleVO>({
      method: 'PUT',
      url: `/api/v1/constraints/${constraintId}`,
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

  probeEnabledDepartmentsWithTrace: async (seq: number): Promise<DepartmentCacheProbeSample> => {
    const t0 = performance.now()
    const resp = await rbac3Client.request<ExternalDepartmentPageVO>({
      method: 'GET',
      url: '/auth/departments',
      params: { page: 1, pageSize: 10 },
    })
    const durationMs = Math.max(1, Math.round(performance.now() - t0))
    const hdrs = (resp.headers ?? {}) as Record<string, unknown>
    const traceId = typeof hdrs['x-trace-id'] === 'string' ? hdrs['x-trace-id'] : ''
    const plane = typeof hdrs['x-rbac3-plane'] === 'string' ? hdrs['x-rbac3-plane'] : 'servlet-mvc'
    return {
      seq,
      traceId,
      plane,
      durationMs,
      total: resp.data.total ?? 0,
      firstDepartmentCode: resp.data.items?.[0]?.code ?? '—',
    }
  },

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

export const rbac3AdminApi = {
  getSessionProfile: () =>
    requestAdmin<CurrentSessionProfileVO>({ method: 'GET', url: '/api/v1/session/profile' }),

  listSystems: () =>
    requestAdmin<SystemSummaryVO[]>({ method: 'GET', url: '/api/v1/systems' }),

  createSystem: (payload: { code: string; name: string }) =>
    requestAdmin<SystemSummaryVO>({ method: 'POST', url: '/api/v1/systems', data: payload }),

  updateSystem: (systemId: number, payload: { name: string; version: number }) =>
    requestAdmin<SystemSummaryVO>({ method: 'PUT', url: `/api/v1/systems/${systemId}`, data: payload }),

  changeSystemStatus: (systemId: number, status: 'ENABLED' | 'DISABLED', version: number) =>
    requestAdmin<SystemSummaryVO>({ method: 'PUT', url: `/api/v1/systems/${systemId}/status`, data: { status, version } }),

  getSystemResourceCatalog: (systemCode: string) =>
    requestAdmin<SystemResourceCatalogVO>({
      method: 'GET',
      url: `/api/v1/systems/${encodeURIComponent(systemCode)}/resource-catalog`,
    }),

  createUiResource: (
    systemCode: string,
    payload: {
      parentId: number | null
      type: 'DIRECTORY' | 'MENU' | 'BUTTON'
      code: string
      frontendName?: string
      labelZh: string
      frontendPath?: string
      descriptionZh?: string
    },
  ) =>
    requestAdmin<UiResourceCatalogVO>({
      method: 'POST',
      url: `/api/v1/systems/${encodeURIComponent(systemCode)}/ui-resources`,
      data: payload,
    }),

  updateUiResource: (
    resourceId: number,
    payload: {
      parentId: number | null
      type: 'DIRECTORY' | 'MENU' | 'BUTTON'
      frontendName?: string
      labelZh: string
      frontendPath?: string
      descriptionZh?: string
      version: number
    },
  ) =>
    requestAdmin<UiResourceCatalogVO>({
      method: 'PUT',
      url: `/api/v1/ui-resources/${resourceId}`,
      data: payload,
    }),

  changeUiResourceStatus: (resourceId: number, status: 'ENABLED' | 'DISABLED', version: number) =>
    requestAdmin<UiResourceCatalogVO>({
      method: 'PUT',
      url: `/api/v1/ui-resources/${resourceId}/status`,
      data: { status, version },
    }),

  deleteUiResource: (resourceId: number) =>
    requestAdmin<void>({ method: 'DELETE', url: `/api/v1/ui-resources/${resourceId}` }),

  replaceUiResourceApiMappings: (resourceId: number, apiOperationIds: number[]) =>
    requestAdmin<UiResourceCatalogVO>({
      method: 'PUT',
      url: `/api/v1/ui-resources/${resourceId}/api-mappings`,
      data: { apiOperationIds },
    }),

  createApiOperation: (
    systemCode: string,
    payload: {
      operationId: string
      method: string
      pathTemplate: string
      accessPolicy: 'PUBLIC' | 'AUTHENTICATED' | 'PROTECTED'
      status?: 'ENABLED' | 'DISABLED'
      boundUiResourceIds?: number[]
    },
  ) =>
    requestAdmin<ApiOperationCatalogVO>({
      method: 'POST',
      url: `/api/v1/systems/${encodeURIComponent(systemCode)}/api-operations`,
      data: payload,
    }),

  updateApiOperation: (
    apiId: number,
    payload: {
      method: string
      pathTemplate: string
      accessPolicy: 'PUBLIC' | 'AUTHENTICATED' | 'PROTECTED'
      boundUiResourceIds?: number[]
      version: number
    },
  ) =>
    requestAdmin<ApiOperationCatalogVO>({
      method: 'PUT',
      url: `/api/v1/api-operations/${apiId}`,
      data: payload,
    }),

  changeApiOperationStatus: (apiId: number, status: 'ENABLED' | 'DISABLED', version: number) =>
    requestAdmin<ApiOperationCatalogVO>({
      method: 'PUT',
      url: `/api/v1/api-operations/${apiId}/status`,
      data: { status, version },
    }),

  deleteApiOperation: (apiId: number) =>
    requestAdmin<void>({ method: 'DELETE', url: `/api/v1/api-operations/${apiId}` }),

  previewSystemManifest: (
    systemCode: string,
    payload: { uiResources: ManifestUiItemPayload[]; apiOperations: ManifestApiItemPayload[] },
  ) =>
    requestAdmin<ManifestPreviewVO>({
      method: 'POST',
      url: `/api/v1/systems/${encodeURIComponent(systemCode)}/manifest/preview`,
      data: payload,
    }),

  syncSystemManifest: (
    systemCode: string,
    payload: { uiResources: ManifestUiItemPayload[]; apiOperations: ManifestApiItemPayload[] },
  ) =>
    requestAdmin<SystemResourceCatalogVO>({
      method: 'POST',
      url: `/api/v1/systems/${encodeURIComponent(systemCode)}/manifest/sync`,
      data: payload,
    }),

  getDepartmentTree: () =>
    requestAdmin<DepartmentTreeNodeVO[]>({ method: 'GET', url: '/api/v1/departments/tree' }),

  createDepartment: (payload: { parentId: number; code: string; name: string }) =>
    requestAdmin<DepartmentTreeNodeVO>({ method: 'POST', url: '/api/v1/departments', data: payload }),

  updateDepartment: (departmentId: number, payload: { name: string; version: number }) =>
    requestAdmin<DepartmentTreeNodeVO>({ method: 'PUT', url: `/api/v1/departments/${departmentId}`, data: payload }),

  changeDepartmentStatus: (departmentId: number, status: 'ENABLED' | 'DISABLED', version: number) =>
    requestAdmin<DepartmentTreeNodeVO>({
      method: 'PUT',
      url: `/api/v1/departments/${departmentId}/status`,
      data: { status, version },
    }),

  deleteDepartment: (departmentId: number) =>
    requestAdmin<void>({ method: 'DELETE', url: `/api/v1/departments/${departmentId}` }),

  previewDepartmentAllowedRoles: (departmentId: number, roleIds: number[]) =>
    requestAdmin<DepartmentAllowedRolesPreviewVO>({
      method: 'POST',
      url: `/api/v1/departments/${departmentId}/allowed-roles/preview`,
      data: { roleIds },
    }),

  replaceDepartmentAllowedRoles: (departmentId: number, roleIds: number[]) =>
    requestAdmin<DepartmentTreeNodeVO>({
      method: 'PUT',
      url: `/api/v1/departments/${departmentId}/allowed-roles`,
      data: { roleIds },
    }),

  searchUsers: (params?: {
    keyword?: string
    departmentId?: number | null
    includeSubtree?: boolean
    status?: string
    page?: number
    pageSize?: number
  }) =>
    requestAdmin<UserPageVO>({ method: 'GET', url: '/api/v1/users', params }),

  getUserDetail: (userId: number) =>
    requestAdmin<UserAdminVO>({ method: 'GET', url: `/api/v1/users/${userId}` }),

  createUser: (payload: {
    username: string
    initialPassword: string
    name: string
    no?: string
    phone?: string
    departmentId: number
    mustChangePassword?: boolean
  }) =>
    requestAdmin<UserAdminVO>({ method: 'POST', url: '/api/v1/users', data: payload }),

  updateUser: (
    userId: number,
    payload: {
      name: string
      no?: string
      phone?: string
      version: number
    },
  ) =>
    requestAdmin<UserAdminVO>({ method: 'PUT', url: `/api/v1/users/${userId}`, data: payload }),

  resetUserPassword: (
    userId: number,
    payload: { newPassword: string; mustChangePassword?: boolean; version: number },
  ) =>
    requestAdmin<UserAdminVO>({ method: 'PUT', url: `/api/v1/users/${userId}/password`, data: payload }),

  changeUserStatus: (userId: number, status: 'ACTIVE' | 'DISABLED', version: number) =>
    requestAdmin<UserAdminVO>({ method: 'PUT', url: `/api/v1/users/${userId}/status`, data: { status, version } }),

  deleteUser: (userId: number) =>
    requestAdmin<void>({ method: 'DELETE', url: `/api/v1/users/${userId}` }),

  moveUserDepartment: (userId: number, targetDepartmentId: number, version: number) =>
    requestAdmin<UserAdminVO>({
      method: 'PUT',
      url: `/api/v1/users/${userId}/department`,
      data: { targetDepartmentId, version },
    }),

  assignUserDirectRole: (userId: number, roleId: number) =>
    requestAdmin<UserAdminVO>({ method: 'POST', url: `/api/v1/users/${userId}/roles`, data: { roleId } }),

  revokeUserDirectRole: (userId: number, roleId: number) =>
    requestAdmin<UserAdminVO>({ method: 'DELETE', url: `/api/v1/users/${userId}/roles/${roleId}` }),

  replaceUserDirectRoles: (userId: number, roleIds: number[]) =>
    requestAdmin<UserAdminVO>({ method: 'PUT', url: `/api/v1/users/${userId}/roles`, data: { roleIds } }),

  getUserEffectivePermissions: (userId: number, systemCode: string) =>
    requestAdmin<UserEffectivePermissionsVO>({
      method: 'GET',
      url: `/api/v1/users/${userId}/effective-permissions/${encodeURIComponent(systemCode)}`,
    }),

  queryAuditLogs: (params?: {
    sourceSystemCode?: string
    actor?: string
    actorId?: number
    target?: string
    eventType?: string
    termId?: string
    courseId?: string
    classId?: string
    from?: string
    to?: string
    page?: number
    pageSize?: number
  }) =>
    requestAdmin<AuditLogPageVO>({ method: 'GET', url: '/api/v1/audit-logs', params }),
}
