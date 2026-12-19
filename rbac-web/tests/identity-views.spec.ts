import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { rbac3Chain2Api, Rbac3ApiError } from '@/api/rbac3'
import AppLayout from '@/layouts/AppLayout.vue'
import { useAuthStore } from '@/stores/auth'
import ForcePasswordChangeView from '@/views/ForcePasswordChangeView.vue'
import LoginView from '@/views/LoginView.vue'
import MeView from '@/views/MeView.vue'

let wrapper: VueWrapper | undefined

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  vi.restoreAllMocks()
  localStorage.clear()
})

async function openPage(path: string, view: typeof ForcePasswordChangeView | typeof LoginView | typeof MeView) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/login', component: LoginView },
      { path: '/change-password', component: ForcePasswordChangeView },
      { path: '/me', component: MeView },
      { path: '/dashboard', component: { template: '<div />' } },
    ],
  })
  await router.push(path)
  const page = mount(view, { global: { plugins: [pinia, router] } })
  wrapper = page
  return { page, router, auth }
}

it('ID-02 登录失败能区分临时锁定，清除输入的密码并留在登录页', async () => {
  const { page, router, auth } = await openPage('/login?reason=expired&redirect=/me', LoginView)
  const login = vi.spyOn(auth, 'login')
    .mockRejectedValueOnce(new Rbac3ApiError(423, 'ACCOUNT_LOCKED', '请稍后再试'))
    .mockResolvedValueOnce(undefined)
  expect(page.text()).toContain('当前登录状态已过期')
  await page.get('form').trigger('submit')
  expect(page.get('[data-testid="login-error"]').text()).toContain('请输入登录账号与密码')
  expect(login).not.toHaveBeenCalled()
  await page.get('#login-username').setValue(' qa-reader ')
  await page.get('#login-password').setValue('fixture-password')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(login).toHaveBeenCalledWith('qa-reader', 'fixture-password')
  expect(page.get('[data-testid="login-error"]').text()).toContain('临时安全锁定期')
  expect((page.get('#login-password').element as HTMLInputElement).value).toBe('')
  expect(router.currentRoute.value.path).toBe('/login')

  await page.get('#login-password').setValue('fixture-password')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(router.currentRoute.value.path).toBe('/me')
})

it('首次改密拦截 73 字节，允许 72 字节并保留站内回跳地址', async () => {
  const { page, router, auth } = await openPage('/change-password?redirect=/me', ForcePasswordChangeView)
  const change = vi.spyOn(rbac3Chain2Api, 'changeMyPassword').mockResolvedValue(undefined)
  const clear = vi.spyOn(auth, 'clear')
  await page.get('form').trigger('submit')
  expect(page.get('[role="alert"]').text()).toContain('请完整填写')
  const atLimit = 'Aa1!' + '课'.repeat(22) + 'ab'
  await page.get('#old-pwd').setValue('fixture-old-password')
  await page.get('#new-pwd').setValue(atLimit + 'c')
  await page.get('#confirm-pwd').setValue(atLimit + 'c')
  expect(page.get('button[type="submit"]').attributes('disabled')).toBeDefined()
  await page.get('form').trigger('submit')
  expect(page.get('[role="alert"]').text()).toContain('73 字节')
  expect(change).not.toHaveBeenCalled()

  await page.get('#new-pwd').setValue(atLimit)
  await page.get('#confirm-pwd').setValue(atLimit)
  expect(page.get('button[type="submit"]').attributes('disabled')).toBeUndefined()
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(change).toHaveBeenCalledOnce()
  expect(change).toHaveBeenCalledWith('fixture-old-password', atLimit)
  expect(clear).toHaveBeenCalledOnce()
  expect(router.currentRoute.value.query).toEqual({ password: 'updated', redirect: '/me' })
})

it('个人档案改密先检查两次输入，服务端拒绝时保留当前会话以便修正', async () => {
  const { page, router, auth } = await openPage('/me', MeView)
  const change = vi.spyOn(rbac3Chain2Api, 'changeMyPassword')
    .mockRejectedValueOnce(new Rbac3ApiError(400, 'PASSWORD_MISMATCH', '当前密码不正确'))
    .mockResolvedValueOnce(undefined)
  const clear = vi.spyOn(auth, 'clear')
  await page.get('#me-old-pwd').setValue('fixture-old-password')
  await page.get('#me-new-pwd').setValue('QaNew99!')
  await page.get('#me-confirm-pwd').setValue('QaOther1!')
  await page.get('form').trigger('submit')
  expect(page.get('[role="alert"]').text()).toContain('两次输入的新密码不一致')
  expect(change).not.toHaveBeenCalled()
  await page.get('#me-confirm-pwd').setValue('QaNew99!')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(page.get('[role="alert"]').text()).toContain('当前密码不正确')
  expect(clear).not.toHaveBeenCalled()
  expect(router.currentRoute.value.path).toBe('/me')

  await page.get('#me-old-pwd').setValue('fixture-correct-password')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(clear).toHaveBeenCalledOnce()
  expect(router.currentRoute.value.path).toBe('/login')
})

it('UI-04 会话恢复后重新读取菜单，原页面已无权访问时跳转到可用首页', async () => {
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.profile = {
    userId: 1, subject: 'qa-reader', username: 'qa-reader', name: '测试人员', no: 'QA1', maskedPhone: '',
    departmentId: 1, departmentCode: 'QA', departmentName: '测试部门', departmentPath: '/1/',
    mustChangePassword: false, systemCode: 'rbac-center', sessionId: 5, sessionVersion: 2,
    conflict: true, conflictReasons: ['测试角色组合冲突'], activatableRoles: [], activeRoleIds: [],
    inheritedRoles: [], effectiveRoleCodes: [], dynamicConstraints: [],
    effectiveUiCodes: ['ROLE_HIER_VIEW'], effectiveApiOperationIds: [], centerUiTree: [],
  }
  const refresh = vi.spyOn(auth, 'refresh').mockImplementation(async () => {
    auth.profile = { ...auth.profile!, conflict: false, effectiveUiCodes: ['USER_VIEW'] }
  })
  const placeholder = { template: '<p>当前页面</p>' }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: ['/roles', '/users', '/me', '/dashboard'].map(path => ({ path, component: placeholder })),
  })
  await router.push('/roles')
  const page = mount(AppLayout, {
    global: {
      plugins: [pinia, router],
      stubs: {
        Dropdown: { template: '<div><slot /></div>' },
        SessionConflictRecoveryModal: {
          props: ['show'], emits: ['recovered', 'update:show'],
          template: `<button v-if="show" data-testid="qa-recovery-done"
            @click="$emit('update:show', false); $emit('recovered')">完成角色重选</button>`,
        },
      },
    },
  })
  wrapper = page
  const navigation = () => page.get('nav[aria-label="主导航"]')
  expect(navigation().text()).toContain('个人档案')
  expect(navigation().text()).not.toContain('角色与系统授权')
  expect(page.text()).toContain('会话角色冲突')
  await page.get('button[aria-label="收起侧栏"]').trigger('click')
  expect(page.get('button[aria-label="展开侧栏"]').attributes('aria-expanded')).toBe('false')
  await page.get('[data-testid="qa-recovery-done"]').trigger('click')
  await flushPromises()
  expect(refresh).toHaveBeenCalledWith(true)
  expect(router.currentRoute.value.path).toBe('/dashboard')
  expect(navigation().text()).toContain('用户管理')
  expect(navigation().text()).not.toContain('角色与系统授权')
  expect(page.text()).toContain('导航与操作权限已同步刷新')
})
