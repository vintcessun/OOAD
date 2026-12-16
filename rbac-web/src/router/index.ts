import { createRouter, createWebHistory, type RouteLocation, type RouteLocationNormalized, type Router, type RouterHistory } from 'vue-router'
import { Rbac3ApiError } from '@/api/rbac3'
import { useAuthStore } from '@/stores/auth'
import {
  isSafeInSitePath,
  LEGACY_ROUTE_REDIRECTS,
  managementRetryPath,
  pageByPath,
  pages,
} from './routes'

export const REFRESH_FAILURE_PATH = '/auth-refresh-failed'

export function refreshFailureRedirect(fullPath: string) {
  return { path: REFRESH_FAILURE_PATH, query: { redirect: fullPath } }
}

export function loginRedirectPath(route: RouteLocationNormalized): string | undefined {
  if (route.path === '/login') {
    return isSafeInSitePath(route.query.redirect) ? route.query.redirect : undefined
  }
  if (route.path === REFRESH_FAILURE_PATH) {
    return managementRetryPath(route.query.redirect)
  }
  if (route.path === '/' || route.redirectedFrom?.path === '/') return undefined
  return isSafeInSitePath(route.fullPath) ? route.fullPath : undefined
}

/**
 * 登录完成或已认证访问 `/login`、`/` 时的统一目标地址解析：
 * - 若强制首次改密尚未完成，统一锁定至 `/change-password`；
 * - 若携带站内深链 `redirect`：有对应页面权限则直达原路径，属于管理页但当前账号无权访问则导向 `/403`；
 * - 否则导向当前会话默认首页（有管理菜单进 `/dashboard`，无管理菜单进 `/me`）。
 */
export function signedInDestination(
  router: Router,
  redirect: unknown,
  auth: ReturnType<typeof useAuthStore>,
): string {
  if (auth.mustChangePassword) {
    return '/change-password'
  }
  if (isSafeInSitePath(redirect)) {
    const rawPath = redirect.split(/[?#]/, 1)[0]
    const normalizedRedirect =
      rawPath in LEGACY_ROUTE_REDIRECTS
        ? redirect.replace(rawPath, LEGACY_ROUTE_REDIRECTS[rawPath])
        : redirect
    const resolved = router.resolve(normalizedRedirect)
    const matchedPath = resolved.matched.at(-1)?.path
    if (resolved.path === '/me') return resolved.fullPath
    if (matchedPath && pageByPath.has(matchedPath)) {
      return auth.canVisit(matchedPath) ? resolved.fullPath : '/403'
    }
  }
  return auth.defaultHomePath
}

export function createAppRouter(history: RouterHistory = createWebHistory()) {
  const router = createRouter({
    history,
    routes: [
      {
        path: '/login',
        component: () => import('@/views/LoginView.vue'),
        meta: { title: '登录控制台', publicOnly: true },
      },
      {
        path: '/change-password',
        component: () => import('@/views/ForcePasswordChangeView.vue'),
        meta: { title: '首次登录修改密码' },
      },
      ...Object.entries(LEGACY_ROUTE_REDIRECTS).map(([legacyPath, targetPath]) => ({
        path: legacyPath,
        redirect: (to: RouteLocation) => ({ path: targetPath, query: to.query }),
      })),
      {
        path: '/',
        component: () => import('@/layouts/AppLayout.vue'),
        children: [
          { path: '', redirect: '/dashboard' },
          {
            path: 'me',
            component: () => import('@/views/MeView.vue'),
            meta: { title: '个人档案' },
          },
          ...pages.map(page => ({
            path: page.path.slice(1),
            component: page.view,
            meta: { title: page.title, group: page.group, permCode: page.permCode },
          })),
          {
            path: '403',
            component: () => import('@/views/StatusView.vue'),
            props: { status: 403 },
            meta: { title: '暂无访问权限' },
          },
          {
            path: REFRESH_FAILURE_PATH.slice(1),
            component: () => import('@/views/StatusView.vue'),
            props: { status: 'refresh-failed' },
            meta: { title: '权限刷新失败' },
          },
          {
            path: ':pathMatch(.*)*',
            component: () => import('@/views/StatusView.vue'),
            props: { status: 404 },
            meta: { title: '页面未找到' },
          },
        ],
      },
    ],
  })

  router.beforeEach(async (to, from) => {
    const auth = useAuthStore()
    const redirectParam = loginRedirectPath(to)
    const loginLocation = redirectParam
      ? { path: '/login', query: { redirect: redirectParam } }
      : { path: '/login' }

    // 1. 访客未携带令牌：严禁进入任何管理工作台或个人页，统一收敛至独立 /login
    if (!auth.token) {
      return to.path === '/login' ? true : loginLocation
    }

    // 2. 已携带令牌：首次进入、缓存超过 30s 或跨管理页跳转时同步核验最新会话档案
    const isManagementRoute = pageByPath.has(to.path)
    if (!auth.loaded || Date.now() - auth.loadedAt > 30_000 || (isManagementRoute && to.path !== from.path)) {
      try {
        await auth.refresh()
      } catch (error) {
        if (error instanceof Rbac3ApiError && error.status === 401) {
          auth.clear()
          return to.path === '/login'
            ? true
            : {
                path: '/login',
                query: redirectParam ? { redirect: redirectParam, reason: 'expired' } : { reason: 'expired' },
              }
        }
        if (to.path === REFRESH_FAILURE_PATH) return true
        return refreshFailureRedirect(to.fullPath)
      }
    }

    if (!auth.token) {
      return to.path === '/login' ? true : loginLocation
    }

    // 3. 首次登录强制改密锁定：完成改密前禁止绕入任何业务管理页面
    if (auth.mustChangePassword) {
      return to.path === '/change-password'
        ? true
        : { path: '/change-password', query: redirectParam ? { redirect: redirectParam } : undefined }
    }
    if (to.path === '/change-password') {
      return signedInDestination(router, to.query.redirect, auth)
    }

    // 4. 已登录用户访问 /login 或根路径 /：按菜单权限跳回 redirect 或默认主页
    if (to.path === '/login' || to.path === '/') {
      return signedInDestination(router, to.query.redirect, auth)
    }

    // 5. 动态角色冲突态：引导进入 /me 个人自助视图并由全局冲突弹窗完成在线恢复
    if (auth.inConflict && isManagementRoute) {
      return '/me'
    }

    // 6. 页面级菜单权限校验：根路径默认跳转无概览权限时回退默认主页，显式访问管理路由无权限统一拦截至 /403
    if (isManagementRoute && !auth.canVisit(to.path)) {
      if (to.redirectedFrom?.path === '/' && auth.defaultHomePath !== to.path) {
        return auth.defaultHomePath
      }
      return '/403'
    }

    return true
  })

  router.afterEach(to => {
    document.title = `${String(to.meta.title ?? '统一身份与权限中心')} · RBAC3`
  })

  return router
}
