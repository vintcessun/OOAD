import { flushPromises, mount, type DOMWrapper, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import {
  rbac3AdminApi, rbac3Chain1Api, Rbac3ApiError,
  type AuditLogItemVO, type DepartmentTreeNodeVO, type RoleNodeVO, type SystemSummaryVO, type UiResourceCatalogVO,
} from '@/api/rbac3'
import { vPerm } from '@/directives/perm'
import { useAuthStore } from '@/stores/auth'
import AuditView from '@/views/AuditView.vue'
import DashboardView from '@/views/DashboardView.vue'
import DepartmentsView from '@/views/DepartmentsView.vue'
import ResourcesDirectoryView from '@/views/ResourcesDirectoryView.vue'
import SystemsView from '@/views/SystemsView.vue'

const demoSystem: SystemSummaryVO = {
  id: 2, code: 'qa-system', name: '教学管理', status: 'ENABLED',
  systemGrantVersion: 4, version: 7, uiResourceCount: 6, apiOperationCount: 2,
  constraintRuleCount: 1, switches: { USER_ROLE_CARDINALITY: true },
}
const reviewer: RoleNodeVO = {
  id: 3, code: 'REVIEWER', name: '课程审核员', description: null,
  status: 'ENABLED', builtin: false, closureVersion: 0, version: 0,
}
const school: DepartmentTreeNodeVO = {
  id: 1, parentId: null, code: 'SCHOOL', name: '测试学校', path: '/1/', status: 'ENABLED',
  version: 7, childCount: 2, enabledChildCount: 2, activeUserCount: 0, totalUserCount: 0,
  withinOperatorScope: true, allowedRoles: [],
}
const college: DepartmentTreeNodeVO = {
  ...school, id: 5, parentId: 1, code: 'COLLEGE', name: '测试学院', path: '/1/5/',
  childCount: 0, enabledChildCount: 0, activeUserCount: 1, totalUserCount: 2, allowedRoles: [reviewer],
}
const otherCollege: DepartmentTreeNodeVO = {
  ...college, id: 6, code: 'OTHER', name: '其他学院', path: '/1/6/', withinOperatorScope: false,
}

const wrappers: VueWrapper[] = []

afterEach(() => {
  for (const wrapper of wrappers.splice(0)) wrapper.unmount()
  vi.restoreAllMocks()
})

function response<T>(data: T) {
  return { data, traceId: 'qa-trace' }
}

function button(wrapper: Pick<DOMWrapper<Element>, 'findAll'>, label: string) {
  const match = wrapper.findAll('button').find(item => item.text() === label)
  if (!match) throw new Error(`找不到按钮「${label}」`)
  return match
}

async function openView(
  view: typeof AuditView | typeof DashboardView | typeof DepartmentsView | typeof SystemsView | typeof ResourcesDirectoryView,
  permissions = ['SYSTEM_EDIT', 'DEPT_EDIT', 'RESOURCE_EDIT'],
) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  vi.spyOn(auth, 'has').mockImplementation(code => permissions.includes(code))
  vi.spyOn(auth, 'canVisit').mockReturnValue(true)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/resources', component: ResourcesDirectoryView }],
  })
  await router.push('/resources')
  const wrapper = mount(view, {
    global: {
      plugins: [pinia, router], directives: { perm: vPerm },
      stubs: {
        Modal: { props: ['show'], template: '<section v-if="show"><slot /><slot name="footer" /></section>' },
        RouterLink: { template: '<a><slot /></a>' },
        teleport: true,
      },
    },
  })
  wrappers.push(wrapper)
  await flushPromises()
  return wrapper
}

it('ID-01 系统登记失败保留表单，成功后重载，更新和启停使用当前版本', async () => {
  const core = { ...demoSystem, id: 1, code: 'rbac-center', name: '权限中心' }
  let systems = [core]
  vi.spyOn(rbac3AdminApi, 'listSystems').mockImplementation(async () => response(systems))
  const create = vi.spyOn(rbac3AdminApi, 'createSystem')
    .mockRejectedValueOnce(new Rbac3ApiError(409, 'SYSTEM_CODE_DUPLICATE', '该系统编码已登记'))
    .mockImplementationOnce(async () => {
      systems = [...systems, demoSystem]
      return response(demoSystem)
    })
  const update = vi.spyOn(rbac3AdminApi, 'updateSystem').mockImplementation(async (_id, payload) => {
    const renamed = { ...demoSystem, name: payload.name, version: demoSystem.version + 1 }
    systems = [core, renamed]
    return response(renamed)
  })
  const status = vi.spyOn(rbac3AdminApi, 'changeSystemStatus').mockImplementation(async (_id, state) => {
    const updated = { ...systems[1]!, status: state }
    systems = [core, updated]
    return response(updated)
  })
  const wrapper = await openView(SystemsView)
  expect(button(wrapper, '停用系统').attributes('disabled')).toBeDefined()
  await wrapper.get('[data-testid="btn-create-system"]').trigger('click')
  await wrapper.get('#sys-code').setValue(' first-choice ')
  await wrapper.get('#sys-name').setValue(' 教学管理 ')
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(wrapper.get('[role="alert"]').text()).toContain('该系统编码已登记')
  expect((wrapper.get('#sys-name').element as HTMLInputElement).value).toBe(' 教学管理 ')
  await wrapper.get('#sys-code').setValue(' qa-system ')
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(create).toHaveBeenLastCalledWith({ code: 'qa-system', name: '教学管理' })
  expect(wrapper.text()).toContain('已接入业务系统「教学管理」')

  const card = () => wrapper.findAll('article').find(item => item.text().includes(demoSystem.code))!
  await button(card(), '修改名称').trigger('click')
  expect(wrapper.get('#sys-code').attributes('disabled')).toBeDefined()
  await wrapper.get('#sys-name').setValue(' 更新后的教学管理 ')
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(update).toHaveBeenCalledWith(demoSystem.id, { name: '更新后的教学管理', version: 7 })
  await button(card(), '停用系统').trigger('click')
  expect(status).not.toHaveBeenCalled()
  await button(wrapper, '确认停用').trigger('click')
  await flushPromises()
  expect(status).toHaveBeenCalledWith(demoSystem.id, 'DISABLED', 8)
  expect(card().text()).toContain('恢复启用')
})

it('ORG-04 部门准入显示回收预览，保存失败保留预览并允许重试', async () => {
  let current = college
  vi.spyOn(rbac3AdminApi, 'getDepartmentTree').mockImplementation(async () => response([school, current, otherCollege]))
  vi.spyOn(rbac3Chain1Api, 'getGlobalRoleHierarchy').mockResolvedValue(response({ roles: [reviewer], edges: [] }))
  const preview = vi.spyOn(rbac3AdminApi, 'previewDepartmentAllowedRoles').mockResolvedValue(response({
    departmentId: college.id, departmentName: college.name, addedRoles: [], removedRoles: [reviewer],
    affectedMembers: [{ userId: 12, username: 'qa-reviewer', name: '测试成员', revokedRoleCodes: [reviewer.code] }],
  }))
  const update = vi.spyOn(rbac3AdminApi, 'replaceDepartmentAllowedRoles')
    .mockRejectedValueOnce(new Rbac3ApiError(409, 'VERSION_CONFLICT', '准入记录已变化'))
    .mockImplementationOnce(async () => {
      current = { ...college, allowedRoles: [] }
      return response(current)
    })
  const wrapper = await openView(DepartmentsView)
  expect(button(wrapper, '停用叶部门').attributes('title')).toBe('顶层根部门禁止停用')
  const departmentButton = (name: string) => wrapper.findAll('aside button')
    .find(item => item.get('strong').text() === name)!
  await departmentButton(otherCollege.name).trigger('click')
  expect(wrapper.get('[data-testid="btn-preview-dept-roles"]').attributes('disabled')).toBeDefined()
  await departmentButton(college.name).trigger('click')
  await wrapper.get('input[type="checkbox"]').setValue(false)
  await wrapper.get('[data-testid="btn-preview-dept-roles"]').trigger('click')
  await flushPromises()
  expect(preview).toHaveBeenCalledWith(college.id, [])
  expect(wrapper.text()).toContain('测试成员 (qa-reviewer)')
  expect(update).not.toHaveBeenCalled()

  await button(wrapper, '确认更新准入白名单').trigger('click')
  await flushPromises()
  expect(wrapper.get('[role="alert"]').text()).toContain('准入记录已变化')
  await button(wrapper, '确认更新准入白名单').trigger('click')
  await flushPromises()
  expect(update.mock.calls).toEqual([[college.id, []], [college.id, []]])
  expect(wrapper.text()).toContain('同步完成受影响成员角色回收')
  expect((wrapper.get('input[type="checkbox"]').element as HTMLInputElement).checked).toBe(false)
})

it('AUD-01 操作审计可翻页、按筛选重置页码，并正确切换快照详情', async () => {
  const log: AuditLogItemVO = {
    id: 20, requestId: 'qa-request', traceId: 'qa-trace', sourceSystemCode: demoSystem.code,
    eventType: 'COURSE_UPDATED', objectType: 'course', objectId: '4', target: '更新教学记录',
    actor: { id: 7, subject: 'qa-user', name: '测试记录人', deleted: true },
    termId: null, courseId: 'course-4', classId: null,
    before: { name: '旧课程' }, after: { name: '新课程' }, occurredAt: '2026-01-12T09:00:00Z',
  }
  vi.spyOn(rbac3AdminApi, 'listSystems').mockResolvedValue(response([demoSystem]))
  const list = vi.spyOn(rbac3AdminApi, 'queryAuditLogs')
    .mockResolvedValueOnce(response({
      items: [log, { ...log, id: 19, target: '旧记录', before: null, after: null, occurredAt: '旧格式' }],
      page: 1, pageSize: 20, total: 21,
    }))
    .mockResolvedValueOnce(response({ items: [{ ...log, id: 2 }], page: 2, pageSize: 20, total: 21 }))
    .mockResolvedValueOnce(response({ items: [], page: 1, pageSize: 20, total: 0 }))
  const wrapper = await openView(AuditView)
  expect(button(wrapper, '上一页').attributes('disabled')).toBeDefined()
  expect(wrapper.text()).toContain('已注销账号')
  expect(wrapper.get('aside pre').text()).toContain('旧课程')
  await wrapper.findAll('tbody tr')[1]!.trigger('click')
  expect(wrapper.get('aside h2').text()).toBe('审计记录 #19')
  expect(wrapper.get('aside pre').text()).toBe('{}')
  await button(wrapper, '下一页').trigger('click')
  await flushPromises()
  expect(wrapper.get('aside h2').text()).toBe('审计记录 #2')
  expect(button(wrapper, '下一页').attributes('disabled')).toBeDefined()

  await wrapper.get('#aud-actor').setValue(' 测试记录人 ')
  await wrapper.get('#aud-course').setValue(' course-4 ')
  await wrapper.get('#aud-sys').setValue(demoSystem.code)
  await flushPromises()
  expect(list).toHaveBeenLastCalledWith(expect.objectContaining({
    actor: '测试记录人', sourceSystemCode: demoSystem.code, courseId: 'course-4', page: 1, pageSize: 20,
  }))
  expect(wrapper.find('aside').exists()).toBe(false)
  expect(wrapper.text()).toContain('暂无操作审计记录')
})

it('RES-01/02 创建权限节点后，登记受保护接口要求绑定并保留提交失败的草稿', async () => {
  const root: UiResourceCatalogVO = {
    id: 10, parentId: null, type: 'MENU', code: 'LOGIN', frontendName: 'LOGIN', labelZh: '登录',
    frontendPath: '/entry', descriptionZh: '系统入口', status: 'ENABLED', ancestorDisabled: false,
    protectedCore: false, version: 2, boundApis: [],
  }
  const reports: UiResourceCatalogVO = {
    ...root, id: 12, parentId: root.id, code: 'REPORTS', frontendName: 'REPORTS',
    labelZh: '教学报表', frontendPath: '/reports',
  }
  let nodes = [root]
  vi.spyOn(rbac3AdminApi, 'listSystems').mockResolvedValue(response([demoSystem]))
  const catalog = vi.spyOn(rbac3AdminApi, 'getSystemResourceCatalog').mockImplementation(async () => response({
    systemId: demoSystem.id, systemCode: demoSystem.code, systemName: demoSystem.name, systemStatus: 'ENABLED',
    systemGrantVersion: 4, uiNodes: nodes, apiOperations: [],
  }))
  const createNode = vi.spyOn(rbac3AdminApi, 'createUiResource').mockImplementation(async () => {
    nodes = [root, reports]
    return response(reports)
  })
  const createApi = vi.spyOn(rbac3AdminApi, 'createApiOperation')
    .mockRejectedValueOnce(new Rbac3ApiError(409, 'RESOURCE_CONFLICT', '接口标识已存在'))
    .mockResolvedValueOnce(response({
      id: 19, operationId: 'reportSummary', method: 'GET', pathTemplate: '/api/reports',
      accessPolicy: 'PROTECTED', enabled: true, protectedCore: false, version: 0,
      mappingApplicable: true, boundUiResourceIds: [reports.id], boundUiCodes: [reports.code],
    }))
  const wrapper = await openView(ResourcesDirectoryView)
  await wrapper.get('[data-testid="btn-create-ui"]').trigger('click')
  await wrapper.get('#ui-code-input').setValue(' REPORTS ')
  await wrapper.get('#ui-label-input').setValue(' 教学报表 ')
  await wrapper.get('#ui-path-input').setValue(' /reports ')
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(createNode).toHaveBeenCalledWith(demoSystem.code, expect.objectContaining({
    parentId: root.id, type: 'MENU', code: reports.code, labelZh: reports.labelZh, frontendPath: '/reports',
  }))
  expect(wrapper.text()).toContain('教学报表')

  await button(wrapper, '登记后端接口').trigger('click')
  await wrapper.get('#api-op-input').setValue(' reportSummary ')
  await wrapper.get('#api-path-input').setValue(' /api/reports ')
  const reportCheckbox = () => wrapper.findAll('form label').find(item => item.text().includes(reports.code))!
    .get('input[type="checkbox"]')
  expect((reportCheckbox().element as HTMLInputElement).checked).toBe(true)
  await reportCheckbox().setValue(false)
  await wrapper.get('form').trigger('submit')
  expect(wrapper.get('[role="alert"]').text()).toContain('至少勾选一个菜单或按钮')
  expect(createApi).not.toHaveBeenCalled()
  await reportCheckbox().setValue(true)
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(wrapper.get('[role="alert"]').text()).toContain('接口标识已存在')
  expect((reportCheckbox().element as HTMLInputElement).checked).toBe(true)
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(createApi).toHaveBeenLastCalledWith(demoSystem.code, {
    operationId: 'reportSummary', method: 'GET', pathTemplate: '/api/reports',
    accessPolicy: 'PROTECTED', status: 'ENABLED', boundUiResourceIds: [reports.id],
  })
  expect(catalog).toHaveBeenCalledTimes(3)
  expect(wrapper.text()).toContain('已登记接口「reportSummary」')
})

it('工作台只请求有权限的统计项，单项读取失败仍展示其他统计', async () => {
  const systems = vi.spyOn(rbac3AdminApi, 'listSystems').mockResolvedValue(response([demoSystem]))
  const roles = vi.spyOn(rbac3Chain1Api, 'getGlobalRoleHierarchy').mockRejectedValue(new Error('目录暂不可读'))
  const departments = vi.spyOn(rbac3AdminApi, 'getDepartmentTree').mockResolvedValue(response([school]))
  const page = await openView(DashboardView, ['listSystems', 'getGlobalRoleHierarchy'])
  expect(systems).toHaveBeenCalledOnce()
  expect(roles).toHaveBeenCalledOnce()
  expect(departments).not.toHaveBeenCalled()
  const stats = page.get('section[aria-label="权限中心概览指标"]')
  expect(stats.findAll('article h3').map(item => item.text())).toEqual(['已接入业务系统', '当前会话可用菜单'])
  expect(stats.get('strong').text()).toBe('1')
})
