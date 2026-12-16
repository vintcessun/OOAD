import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory } from 'vue-router'
import { defineComponent } from 'vue'
import {
  getRbac3Token,
  onUnauthenticatedError,
  rbac3Client,
  setRbac3Token,
  type CurrentSessionProfileVO,
} from '@/api/rbac3'
import { vPerm } from '@/directives/perm'
import { createAppRouter, REFRESH_FAILURE_PATH, signedInDestination } from '@/router'
import { computePermittedPages, isSafeInSitePath, managementRetryPath } from '@/router/routes'
import { useAuthStore } from '@/stores/auth'
import { splitPermissionCode, toInstant } from '@/utils/format'
import { meetsPolicy } from '@/utils/password'
import LoginView from '@/views/LoginView.vue'

function buildMockProfile(overrides: Partial<CurrentSessionProfileVO> = {}): CurrentSessionProfileVO {
  return {
    userId: 1,
    subject: 'sso-super-admin',
    username: 'admin',
    name: '系统超级管理员',
    no: 'A0001',
    maskedPhone: '138****8000',
    departmentId: 1,
    departmentCode: 'XMU',
    departmentName: '厦门大学',
    departmentPath: '/1/',
    mustChangePassword: false,
    systemCode: 'rbac-center',
    sessionId: 101,
    sessionVersion: 0,
    conflict: false,
    conflictReasons: [],
    activatableRoles: [{ id: 1, code: 'SUPER_ADMIN', name: '超级管理员' }],
    activeRoleIds: [1],
    inheritedRoles: [],
    effectiveRoleCodes: ['SUPER_ADMIN'],
    dynamicConstraints: [],
    effectiveUiCodes: [
      'LOGIN',
      'ROLE_HIER_VIEW',
      'ROLE_GRANT_SAVE',
      'CONSTRAINT_VIEW',
      'RESOURCE_VIEW',
      'AUDIT_VIEW',
      'AUTHZ_SIM_VIEW',
    ],
    effectiveApiOperationIds: ['getGlobalRoleHierarchy', 'listSystems'],
    centerUiTree: [
      { id: 1, parentId: null, type: 'MENU', code: 'LOGIN', labelZh: '登录权限中心', frontendPath: '/login', status: 'ENABLED', effective: true },
      { id: 2, parentId: 1, type: 'DIRECTORY', code: 'DIR_GOV', labelZh: '角色与授权', frontendPath: null, status: 'ENABLED', effective: false },
      { id: 3, parentId: 2, type: 'MENU', code: 'ROLE_HIER_VIEW', labelZh: '角色与系统授权', frontendPath: '/roles', status: 'ENABLED', effective: true },
      { id: 4, parentId: 3, type: 'BUTTON', code: 'ROLE_GRANT_SAVE', labelZh: '保存角色系统赋权', frontendPath: null, status: 'ENABLED', effective: true },
      { id: 5, parentId: 2, type: 'MENU', code: 'CONSTRAINT_VIEW', labelZh: '访问约束', frontendPath: '/constraints', status: 'ENABLED', effective: true },
    ],
    ...overrides,
  }
}

describe('统一会话 Store、独立登录路由守卫与按钮级中文禁用原因验证', () => {
  const originalAdapter = rbac3Client.defaults.adapter

  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
  })

  afterEach(() => {
    rbac3Client.defaults.adapter = originalAdapter
    vi.restoreAllMocks()
  })

  it('访客访问根路径、管理深链或旧 /rbac3/* 路径时严格收敛至独立 /login 并保留安全站内 redirect', async () => {
    const router = createAppRouter(createMemoryHistory())

    await router.push('/')
    await router.isReady()
    expect(router.currentRoute.value.path).toBe('/login')
    expect(router.currentRoute.value.query.redirect).toBeUndefined()

    await router.push('/roles?system=course-project-management')
    expect(router.currentRoute.value.path).toBe('/login')
    expect(router.currentRoute.value.query.redirect).toBe('/roles?system=course-project-management')

    // 旧 /rbac3/* 路径绝不允许匿名绕过，必须先收敛至规范路径并拦截至 /login
    await router.push('/rbac3/hierarchy-constraints')
    expect(router.currentRoute.value.path).toBe('/login')
    expect(router.currentRoute.value.query.redirect).toBe('/roles')

    expect(isSafeInSitePath('/roles')).toBe(true)
    expect(isSafeInSitePath('//evil.example.com')).toBe(false)
    expect(isSafeInSitePath('https://evil.example.com')).toBe(false)
    expect(managementRetryPath('/roles?roleId=2')).toBe('/roles?roleId=2')
    expect(managementRetryPath('//evil.example.com')).toBeUndefined()
  })

  it('登录成功后按菜单权限恢复 redirect 深链，无目标页权限则导向 /403，退出或 401 彻底清理会话', async () => {
    let currentProfile = buildMockProfile({
      effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW'],
    })

    rbac3Client.defaults.adapter = vi.fn(async config => {
      if (config.url === '/auth/login') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { accessToken: 'tok-1', tokenType: 'Bearer', expiresIn: 7200 } }
      }
      if (config.url === '/auth/logout') {
        return { status: 204, statusText: 'No Content', headers: {}, config, data: '' }
      }
      if (config.url === '/api/v1/session/profile') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { traceId: 't-prof', data: currentProfile } }
      }
      return { status: 200, statusText: 'OK', headers: {}, config, data: { traceId: 't-ok', data: [] } }
    })

    const auth = useAuthStore()
    const router = createAppRouter(createMemoryHistory())

    await auth.login('T1001', 'Rbac3@2026')
    expect(auth.token).toBe('tok-1')
    expect(getRbac3Token()).toBe('tok-1')
    expect(auth.canVisit('/roles')).toBe(true)
    expect(auth.canVisit('/users')).toBe(false)
    expect(auth.activeRoleSummaryLabel).toBe('超级管理员')

    // 有权限的深链（含旧 /rbac3/hierarchy-constraints 映射为 /roles）直接放行
    expect(signedInDestination(router, '/rbac3/hierarchy-constraints', auth)).toBe('/roles')
    // 无权限的管理页深链导向 /403
    expect(signedInDestination(router, '/users', auth)).toBe('/403')

    await router.push('/users')
    expect(router.currentRoute.value.path).toBe('/403')

    // 多激活角色与空角色摘要分支覆盖
    currentProfile = buildMockProfile({
      activatableRoles: [
        { id: 1, code: 'R1', name: '角色一' },
        { id: 2, code: 'R2', name: '角色二' },
      ],
      activeRoleIds: [1, 2],
    })
    await auth.refresh(true)
    expect(auth.activeRoleSummaryLabel).toBe('角色一 等 2 个角色')

    currentProfile = buildMockProfile({ activeRoleIds: [], effectiveUiCodes: ['LOGIN'] })
    await auth.refresh(true)
    expect(auth.activeRoleSummaryLabel).toBe('仅个人自助权限')
    expect(auth.defaultHomePath).toBe('/me')

    // 退出登录清理全部持久化与内存状态
    await auth.logout()
    expect(auth.token).toBeNull()
    expect(getRbac3Token()).toBeNull()
    expect(auth.loaded).toBe(false)
  })

  it('首次登录 mustChangePassword 锁定至 /change-password，401 失效自动回退 /login?reason=expired，非 401 刷新失败进错误页', async () => {
    let mode: 'must-change' | 'expired-401' | 'error-500' = 'must-change'
    rbac3Client.defaults.adapter = vi.fn(async config => {
      if (config.url === '/api/v1/session/profile') {
        if (mode === 'must-change') {
          return {
            status: 200,
            statusText: 'OK',
            headers: {},
            config,
            data: { traceId: 't1', data: buildMockProfile({ mustChangePassword: true }) },
          }
        }
        if (mode === 'expired-401') {
          return Promise.reject({
            config,
            response: { status: 401, headers: {}, data: { error: { code: 'TOKEN_REVOKED', message: '令牌已撤销' } } },
          })
        }
        return Promise.reject({
          config,
          response: { status: 503, headers: {}, data: { error: { code: 'DATA_INTEGRITY_UNAVAILABLE', message: '校验异常' } } },
        })
      }
      return { status: 200, statusText: 'OK', headers: {}, config, data: { data: {}, traceId: 't' } }
    })

    const auth = useAuthStore()
    const router = createAppRouter(createMemoryHistory())
    let unauthTriggered = 0
    const off = onUnauthenticatedError(() => {
      unauthTriggered++
    })

    setRbac3Token('tok-must-change')
    auth.setToken('tok-must-change')
    await router.push('/roles')
    expect(router.currentRoute.value.path).toBe('/change-password')

    // 401 失效回退至 /login?reason=expired
    mode = 'expired-401'
    auth.loadedAt = 0
    await router.push('/constraints')
    expect(router.currentRoute.value.path).toBe('/login')
    expect(router.currentRoute.value.query.reason).toBe('expired')
    expect(unauthTriggered).toBeGreaterThanOrEqual(1)

    // 503 非认证异常导向 /auth-refresh-failed
    mode = 'error-500'
    auth.setToken('tok-503')
    await router.push('/roles')
    expect(router.currentRoute.value.path).toBe(REFRESH_FAILURE_PATH)

    off()
  })

  it('v-perm 指令与密码/格式工具：无权限按钮保持可见禁用并写入可读中文原因，有权限时自动恢复', async () => {
    const auth = useAuthStore()
    auth.profile = buildMockProfile({
      effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW'],
    })

    const TestComp = defineComponent({
      directives: { perm: vPerm },
      template: `
        <div>
          <span v-perm="'ROLE_GRANT_SAVE'" data-testid="wrap-save">
            <button type="button" data-testid="btn-save">保存直接授权</button>
          </span>
          <button v-perm.hide="'ROLE_GRANT_SAVE'" type="button" data-testid="btn-hidden">隐藏按钮</button>
        </div>
      `,
    })

    const wrapper = mount(TestComp)
    const host = wrapper.get('[data-testid="wrap-save"]')
    const btn = wrapper.get('[data-testid="btn-save"]')
    const hidden = wrapper.get('[data-testid="btn-hidden"]')

    expect(host.attributes('title')).toBe('缺少「保存角色系统赋权」操作权限')
    expect((btn.element as HTMLButtonElement).disabled).toBe(true)
    expect(btn.attributes('aria-disabled')).toBe('true')
    expect((hidden.element as HTMLElement).style.display).toBe('none')

    // 赋权后动态恢复可点击
    auth.profile = buildMockProfile({
      effectiveUiCodes: ['LOGIN', 'ROLE_HIER_VIEW', 'ROLE_GRANT_SAVE'],
    })
    await flushPromises()
    wrapper.vm.$forceUpdate()
    await flushPromises()
    expect((btn.element as HTMLButtonElement).disabled).toBe(false)
    expect(host.attributes('title')).toBeUndefined()

    // 冲突态与辅助工具覆盖
    expect(computePermittedPages(new Set(['ROLE_HIER_VIEW']), [], true)).toEqual([])
    expect(meetsPolicy('Short1!')).toBe(false)
    expect(meetsPolicy('Rbac3@2026')).toBe(true)
    expect(splitPermissionCode('rbac:role:save')).toEqual(['rbac', 'role', 'save'])
    expect(toInstant('')).toBeUndefined()
    expect(toInstant('2026-12-16T08:00:00Z')).toContain('2026-12-16')

    // 独立登录卡片渲染核验
    const router = createAppRouter(createMemoryHistory())
    await router.push('/login?reason=expired')
    const loginWrap = mount(LoginView, { global: { plugins: [router] } })
    expect(loginWrap.text()).toContain('统一身份与权限中心')
    expect(loginWrap.text()).toContain('当前登录状态已过期或已退出')
  })
})
