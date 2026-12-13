/**
 * RBAC3 `fullpower` 双平面（Servlet MVC 8081 + Spring WebFlux/R2DBC 8082）精确路由分流判定器。
 *
 * 对齐 `docs/rbac3/requirements.adoc#NFR-04` 与 `docs/rbac3/overview-design.adoc` 第 8.3.2 / 16 节：
 * 仅将 9 项高频无状态只读/模拟鉴权业务接口（加公开 JWKS 公钥端点）分流至 `fullpower-reactive` 平面，
 * 登录、登出、改密、`PUT /auth/session/active-roles` 会话切换、`POST /api/v1/authorization/explanations`
 * 及全部管理端写事务一律保留在 Servlet MVC 平面。
 */

export const FULLPOWER_REACTIVE_BUSINESS_ENDPOINTS = [
  'GET /auth/me',
  'GET /auth/api-permissions',
  'GET /auth/api-permissions/{operationId}',
  'GET /auth/permissions/{permission}',
  'GET /auth/session/active-roles',
  'GET /auth/departments',
  'GET /auth/departments/{departmentId}/users',
  'GET /auth/users/{userId}',
  'POST /api/v1/authorization/evaluations',
] as const

/** 规范化请求路径（剥离查询串、合并多余斜杠、移除非根末尾斜杠），与后端 `normalizeRequestPath` 完全一致。 */
export function normalizeProxyPath(rawUrl: string | undefined): string {
  if (!rawUrl) return '/'
  const qIndex = rawUrl.indexOf('?')
  const pathOnly = (qIndex >= 0 ? rawUrl.slice(0, qIndex) : rawUrl).trim()
  if (!pathOnly) return '/'
  const collapsed = pathOnly.replace(/\/+/g, '/')
  return collapsed.length > 1 && collapsed.endsWith('/') ? collapsed.slice(0, -1) : collapsed
}

/** 判断指定 HTTP 方法与请求 URL 是否属于 FullPower WebFlux + R2DBC 高频只读平面承载范围。 */
export function isFullPowerReactiveRoute(method: string | undefined, rawUrl: string | undefined): boolean {
  const upperMethod = (method ?? 'GET').toUpperCase()
  const path = normalizeProxyPath(rawUrl)

  if (upperMethod === 'GET') {
    if (
      path === '/.well-known/jwks.json'
      || path === '/auth/me'
      || path === '/auth/api-permissions'
      || path === '/auth/session/active-roles'
      || path === '/auth/departments'
    ) {
      return true
    }
    if (/^\/auth\/api-permissions\/[^/]+$/.test(path)) return true
    if (/^\/auth\/permissions\/[^/]+$/.test(path)) return true
    if (/^\/auth\/departments\/[^/]+\/users$/.test(path)) return true
    if (/^\/auth\/users\/[^/]+$/.test(path)) return true
    return false
  }

  if (upperMethod === 'POST') {
    return path === '/api/v1/authorization/evaluations'
  }

  return false
}

/**
 * 根据请求方法与路径选择上游目标地址：
 * 未配置独立 `reactiveTarget`（例如 `structured` / `ddd` 单进程模式）时自动回退至 `mvcTarget`。
 */
export function resolveBackendTarget(
  method: string | undefined,
  rawUrl: string | undefined,
  mvcTarget: string,
  reactiveTarget?: string,
): string {
  const effectiveReactive = reactiveTarget && reactiveTarget.trim() ? reactiveTarget.trim() : mvcTarget
  return isFullPowerReactiveRoute(method, rawUrl) ? effectiveReactive : mvcTarget
}
