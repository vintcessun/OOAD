import type { Component } from 'vue'
import type { SessionUiNodeVO } from '@/api/rbac3'

export const groups = ['用户与部门', '角色与授权', '应用与资源', '审计与排查'] as const
export type NavGroupName = (typeof groups)[number]

export interface AppPageMeta {
  path: string
  title: string
  group?: NavGroupName
  permCode?: string
  icon: string
  description: string
  view: () => Promise<{ default: Component }>
}

export const pages: AppPageMeta[] = [
  {
    path: '/dashboard',
    title: '工作台首页',
    icon: 'home',
    description: '快捷进入高频治理任务与当前系统运行概览',
    view: () => import('@/views/DashboardView.vue'),
  },
  {
    path: '/users',
    title: '用户管理',
    group: '用户与部门',
    permCode: 'USER_VIEW',
    icon: 'users',
    description: '按姓名与学工号检索用户，维护直接角色指派与多路径有效权限',
    view: () => import('@/views/UsersView.vue'),
  },
  {
    path: '/departments',
    title: '部门与角色准入',
    group: '用户与部门',
    permCode: 'DEPT_VIEW',
    icon: 'tree',
    description: '维护单根组织部门树、叶部门启停与部门角色准入白名单',
    view: () => import('@/views/DepartmentsView.vue'),
  },
  {
    path: '/roles',
    title: '角色与系统授权',
    group: '角色与授权',
    permCode: 'ROLE_HIER_VIEW',
    icon: 'key',
    description: '维护全局角色并按业务系统配置树形界面授权与权限来源追溯',
    view: () => import('@/views/RoleGrantsView.vue'),
  },
  {
    path: '/hierarchy',
    title: '角色继承',
    group: '角色与授权',
    permCode: 'ROLE_HIER_VIEW',
    icon: 'graph',
    description: '查看与调整跨系统全局角色继承有向无环图及传导状态',
    view: () => import('@/views/HierarchyView.vue'),
  },
  {
    path: '/constraints',
    title: '访问约束',
    group: '角色与授权',
    permCode: 'CONSTRAINT_VIEW',
    icon: 'shield',
    description: '按业务系统管理用户-角色与角色-权限六类十一项访问约束',
    view: () => import('@/views/ConstraintsView.vue'),
  },
  {
    path: '/systems',
    title: '系统登记',
    group: '应用与资源',
    permCode: 'SYSTEM_VIEW',
    icon: 'systems',
    description: '维护接入业务系统生命状态与六类约束类别总开关',
    view: () => import('@/views/SystemsView.vue'),
  },
  {
    path: '/resources',
    title: '权限目录与接口关联',
    group: '应用与资源',
    permCode: 'RESOURCE_VIEW',
    icon: 'menu',
    description: '在同一流程内维护树形界面权限目录、接口绑定与清单差异同步',
    view: () => import('@/views/ResourcesDirectoryView.vue'),
  },
  {
    path: '/audit',
    title: '操作审计',
    group: '审计与排查',
    permCode: 'AUDIT_VIEW',
    icon: 'audit',
    description: '核查跨系统权威业务变更审计记录与前后状态差异',
    view: () => import('@/views/AuditView.vue'),
  },
  {
    path: '/authorization',
    title: '鉴权排查',
    group: '审计与排查',
    permCode: 'AUTHZ_SIM_VIEW',
    icon: 'search',
    description: '模拟用户与会话角色组合，逐层解释五步鉴权放行或阻断原因',
    view: () => import('@/views/AuthorizationView.vue'),
  },
  {
    path: '/system-logs',
    title: '运行与安全日志',
    group: '审计与排查',
    permCode: 'MONGO_LOG_VIEW',
    icon: 'code',
    description: '检索分层运行耗时日志与密码学完整性安全告警日志',
    view: () => import('@/views/SystemLogsView.vue'),
  },
]

export const pageByPath = new Map<string, AppPageMeta>(pages.map(page => [page.path, page]))

export const LEGACY_ROUTE_REDIRECTS: Record<string, string> = {
  '/rbac3/hierarchy-constraints': '/roles',
  '/rbac3/session-authz': '/authorization',
  '/permissions': '/resources',
  '/ui-resources': '/resources',
  '/api-operations': '/resources',
  '/mappings': '/resources',
}

export function isSafeInSitePath(candidate: unknown): candidate is string {
  return typeof candidate === 'string' && /^\/(?![\/\\])/.test(candidate)
}

export function managementRetryPath(redirect: unknown): string | undefined {
  if (!isSafeInSitePath(redirect)) return undefined
  const rawPath = redirect.split(/[?#]/, 1)[0]
  if (pageByPath.has(rawPath) || rawPath in LEGACY_ROUTE_REDIRECTS || rawPath === '/me') {
    return redirect
  }
  return undefined
}

/**
 * 根据会话当前生效的 UI 权限码集合与中心界面节点状态，计算侧边栏可见任务页面列表。
 */
export function computePermittedPages(
  effectiveUiCodes: ReadonlySet<string>,
  centerUiTree: SessionUiNodeVO[],
  inConflict: boolean,
): AppPageMeta[] {
  if (inConflict) return []
  const disabledNodeCodes = new Set(
    centerUiTree.filter(n => n.status !== 'ENABLED').map(n => n.code),
  )
  const businessPages = pages.filter(p => {
    if (!p.permCode) return false
    if (disabledNodeCodes.has(p.permCode)) return false
    return effectiveUiCodes.has(p.permCode)
  })
  if (businessPages.length === 0) return []
  const dashboardPage = pageByPath.get('/dashboard')
  return dashboardPage ? [dashboardPage, ...businessPages] : businessPages
}

export function homePath(permittedPages: AppPageMeta[]): string {
  return permittedPages.some(p => p.path === '/dashboard') ? '/dashboard' : '/me'
}
