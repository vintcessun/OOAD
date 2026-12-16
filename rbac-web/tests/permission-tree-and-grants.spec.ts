import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory } from 'vue-router'
import { rbac3Client, type UiGrantNodeVO } from '@/api/rbac3'
import { vPerm } from '@/directives/perm'
import { createAppRouter } from '@/router'
import { useAuthStore } from '@/stores/auth'
import {
  computeDirectGrantDiff,
  defaultExpandedNodeIds,
  findDownstreamDeactivatedNodes,
  findMissingRequiredAncestorMenus,
  flattenVisiblePermissionTree,
} from '@/utils/permissionTree'
import { inheritancePaths } from '@/views/hierarchy'
import ResourcesDirectoryView from '@/views/ResourcesDirectoryView.vue'
import RoleGrantsView from '@/views/RoleGrantsView.vue'

const SAMPLE_TREE: UiGrantNodeVO[] = [
  {
    id: 10,
    parentId: null,
    type: 'MENU',
    code: 'LOGIN',
    labelZh: '登录课程项目管理系统',
    status: 'ENABLED',
    protectedCore: false,
    directlyGranted: false,
    effectivelyGranted: true,
    provenanceRolePaths: [['COLLEGE_DEAN', 'COURSE_AUDITOR', 'teacher']],
  },
  {
    id: 11,
    parentId: 10,
    type: 'DIRECTORY',
    code: 'DIR_CPM_ADMIN',
    labelZh: '课程管理后台',
    status: 'ENABLED',
    protectedCore: false,
    directlyGranted: false,
    effectivelyGranted: false,
    provenanceRolePaths: [],
  },
  {
    id: 12,
    parentId: 11,
    type: 'MENU',
    code: 'MCO',
    labelZh: '课程管理',
    status: 'ENABLED',
    protectedCore: false,
    directlyGranted: false,
    effectivelyGranted: true,
    provenanceRolePaths: [
      ['COLLEGE_DEAN', 'COURSE_AUDITOR', 'teacher'],
      ['COLLEGE_DEAN', 'COURSE_LEADER', 'teacher'],
    ],
  },
  {
    id: 13,
    parentId: 12,
    type: 'BUTTON',
    code: 'MCOR',
    labelZh: '审核课程',
    status: 'ENABLED',
    protectedCore: false,
    directlyGranted: true,
    effectivelyGranted: true,
    provenanceRolePaths: [
      ['COLLEGE_DEAN'],
      ['COLLEGE_DEAN', 'COURSE_AUDITOR'],
    ],
  },
  {
    id: 14,
    parentId: 12,
    type: 'BUTTON',
    code: 'MCOD',
    labelZh: '删除课程',
    status: 'ENABLED',
    protectedCore: false,
    directlyGranted: false,
    effectivelyGranted: false,
    provenanceRolePaths: [],
  },
]

describe('可折叠权限树算法、角色授权防呆与统一接口清单流程验证', () => {
  const originalAdapter = rbac3Client.defaults.adapter

  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
  })

  afterEach(() => {
    rbac3Client.defaults.adapter = originalAdapter
    vi.restoreAllMocks()
  })

  it('纯函数核验：LOGIN 根层级展开、关键字搜索保留完整父链、父链缺失补齐、取消父级影响与保存前差异摘要', () => {
    const expanded = defaultExpandedNodeIds(SAMPLE_TREE)
    expect(expanded.has(10)).toBe(true)
    expect(expanded.has(11)).toBe(true)

    // 默认未展开 MCO (id=12)，因此下级按钮不出现
    const initialRows = flattenVisiblePermissionTree(SAMPLE_TREE, expanded, '')
    expect(initialRows.map(r => r.node.code)).toEqual(['LOGIN', 'DIR_CPM_ADMIN', 'MCO'])

    // 搜索叶按钮「删除课程」时，自动保留并展开 LOGIN -> DIR_CPM_ADMIN -> MCO -> MCOD 完整祖先路径
    const searchedRows = flattenVisiblePermissionTree(SAMPLE_TREE, new Set(), '删除课程')
    expect(searchedRows.map(r => r.node.code)).toEqual(['LOGIN', 'DIR_CPM_ADMIN', 'MCO', 'MCOD'])

    // 清空搜索词后恢复原有收起状态
    const restoredRows = flattenVisiblePermissionTree(SAMPLE_TREE, new Set([10]), '')
    expect(restoredRows.map(r => r.node.code)).toEqual(['LOGIN', 'DIR_CPM_ADMIN'])

    // 勾选子按钮 MCOD 但既无直接也无继承的 LOGIN 与 MCO 时，准确识别两条缺失上级菜单
    const missing = findMissingRequiredAncestorMenus(14, SAMPLE_TREE, new Set([14]), new Set())
    expect(missing.map(m => m.code)).toEqual(['LOGIN', 'MCO'])

    // 取消父菜单 MCO 且无继承兜底时，准确识别将失效的下级按钮
    const deactivated = findDownstreamDeactivatedNodes(12, SAMPLE_TREE, new Set([10, 13]), new Set())
    expect(deactivated.map(d => d.code)).toEqual(['MCOR'])

    // 撤销直接授权 MCOR 但下级角色仍提供继承时，在 diff 中明确标注仍通过继承有效
    const diff = computeDirectGrantDiff(SAMPLE_TREE, new Set([13]), new Set([14]), new Set([10, 12, 13]))
    expect(diff.added.map(n => n.code)).toEqual(['MCOD'])
    expect(diff.removed.map(n => n.code)).toEqual(['MCOR'])
    expect(diff.stillEffectiveViaInheritance.map(n => n.code)).toEqual(['MCOR'])
  })

  it('角色授权视图：目录节点不渲染勾选框、区分有效与断开继承路径、412 冲突一键重载保留草稿', async () => {
    const adminProfile = {
      userId: 1,
      subject: 'sso-super-admin',
      username: 'admin',
      name: '超级管理员',
      no: 'A0001',
      maskedPhone: '',
      departmentId: 1,
      departmentCode: 'XMU',
      departmentName: '厦门大学',
      departmentPath: '/1/',
      mustChangePassword: false,
      systemCode: 'rbac-center',
      sessionId: 1,
      sessionVersion: 0,
      conflict: false,
      conflictReasons: [],
      activatableRoles: [{ id: 1, code: 'SUPER_ADMIN', name: '超级管理员' }],
      activeRoleIds: [1],
      inheritedRoles: [],
      effectiveRoleCodes: ['SUPER_ADMIN'],
      dynamicConstraints: [],
      effectiveUiCodes: ['LOGIN', 'UI_ROLE_VIEW', 'ROLE_HIER_VIEW', 'ROLE_GRANT_SAVE', 'ROLE_MANAGE', 'RESOURCE_VIEW'],
      effectiveApiOperationIds: [],
      centerUiTree: [],
    }

    let return412OnFirstSave = true
    rbac3Client.defaults.adapter = vi.fn(async config => {
      const url = config.url ?? ''
      const method = (config.method ?? 'GET').toUpperCase()
      if (url === '/api/v1/session/profile') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { traceId: 't-prof', data: adminProfile } }
      }
      if (url === '/api/v1/role-hierarchy') {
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
              ],
              edges: [],
            },
          },
        }
      }
      if (url === '/api/v1/systems') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 't-sys',
            data: [
              { id: 2, code: 'course-project-management', name: '课程项目管理系统', status: 'ENABLED', systemGrantVersion: 1, version: 0, uiResourceCount: 5, apiOperationCount: 3, constraintRuleCount: 1, switches: {} },
            ],
          },
        }
      }
      if (url === '/api/v1/roles/2/grants/course-project-management' && method === 'GET') {
        return {
          status: 200,
          statusText: 'OK',
          headers: { etag: '"etag-v1"' },
          config,
          data: {
            traceId: 't-grant-get',
            data: {
              roleId: 2,
              roleCode: 'COLLEGE_DEAN',
              roleName: '学院教学院长',
              systemCode: 'course-project-management',
              strongEtag: '"etag-v1"',
              directUiResourceIds: [13],
              effectiveUiResourceIds: [10, 12, 13],
              derivedApiOperationIds: ['CR'],
              uiTreeNodes: SAMPLE_TREE,
            },
          },
        }
      }
      if (url === '/api/v1/roles/2/provenance/course-project-management') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 't-prov',
            data: {
              roleId: 2,
              roleCode: 'COLLEGE_DEAN',
              roleName: '学院教学院长',
              systemCode: 'course-project-management',
              nodes: SAMPLE_TREE.map(n => ({
                uiResourceId: n.id,
                parentId: n.parentId,
                type: n.type,
                code: n.code,
                labelZh: n.labelZh,
                status: n.status,
                ancestorDisabled: false,
                directlyGranted: n.directlyGranted,
                effectivelyGranted: n.effectivelyGranted,
                paths:
                  n.code === 'MCO'
                    ? [
                        { roleCodes: ['COLLEGE_DEAN', 'COURSE_AUDITOR', 'teacher'], effective: true, brokenReasonZh: null },
                        { roleCodes: ['COLLEGE_DEAN', 'COURSE_LEADER', 'teacher'], effective: false, brokenReasonZh: '角色「课程组长 (COURSE_LEADER)」已停用' },
                      ]
                    : [],
                boundApis:
                  n.code === 'MCO'
                    ? [{ id: 201, operationId: 'CV', method: 'GET', pathTemplate: '/auth/api-permissions/CV', accessPolicy: 'PROTECTED', enabled: true }]
                    : [],
              })),
            },
          },
        }
      }
      if (url === '/api/v1/roles/2/grants/course-project-management' && method === 'PUT') {
        if (return412OnFirstSave) {
          return412OnFirstSave = false
          return Promise.reject({
            config,
            response: {
              status: 412,
              headers: {},
              data: { error: { code: 'PRECONDITION_FAILED', message: 'ETag 已过期' } },
            },
          })
        }
        return {
          status: 200,
          statusText: 'OK',
          headers: { etag: '"etag-v2"' },
          config,
          data: {
            traceId: 't-grant-put',
            data: {
              roleId: 2,
              roleCode: 'COLLEGE_DEAN',
              roleName: '学院教学院长',
              systemCode: 'course-project-management',
              strongEtag: '"etag-v2"',
              directUiResourceIds: [13, 14],
              effectiveUiResourceIds: [10, 12, 13, 14],
              derivedApiOperationIds: ['CR', 'CD'],
              uiTreeNodes: SAMPLE_TREE,
            },
          },
        }
      }
      return { status: 200, statusText: 'OK', headers: {}, config, data: { traceId: 't0', data: {} } }
    })

    const auth = useAuthStore()
    auth.token = 'admin-tok'
    auth.profile = adminProfile

    const router = createAppRouter(createMemoryHistory())
    await router.push('/roles')
    const wrapper = mount(RoleGrantsView, {
      global: { plugins: [router], directives: { perm: vPerm } },
    })
    await flushPromises()

    // 1. 显式展示当前角色与当前业务系统横幅
    expect(wrapper.get('[data-testid="grant-context-banner"]').text()).toContain('学院教学院长')
    expect(wrapper.get('[data-testid="grant-context-banner"]').text()).toContain('课程项目管理系统')

    // 2. DIRECTORY 目录行绝无 checkbox
    const dirRow = wrapper.get('[data-testid="tree-row-DIR_CPM_ADMIN"]')
    expect(dirRow.find('input[type="checkbox"]').exists()).toBe(false)

    // 3. 点击 MCO 查看右侧权限来源：同时渲染「状态：有效」与「状态：已断开」路径卡片
    await wrapper.get('[data-testid="tree-row-MCO"]').trigger('click')
    await flushPromises()
    const pathCards = wrapper.findAll('[data-testid="provenance-path-card"]')
    expect(pathCards).toHaveLength(2)
    expect(wrapper.text()).toContain('状态：有效')
    expect(wrapper.text()).toContain('状态：已断开')

    // 4. 展开 MCO 并勾选下级按钮 MCOD -> 出现待保存差异摘要 -> 首次保存触发 412 -> 一键重载保留草稿 -> 再次保存成功
    await wrapper.get('[data-testid="tree-row-MCO"] .tree-expander').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="check-ui-MCOD"]').setValue(true)
    expect(wrapper.get('[data-testid="grant-diff-strip"]').text()).toContain('新增直接授权 1 项')

    await wrapper.get('[data-testid="btn-save-grants"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="etag-412-banner"]').text()).toContain('412')

    await wrapper.get('[data-testid="btn-reload-keep-draft"]').trigger('click')
    await flushPromises()
    expect((wrapper.get('[data-testid="check-ui-MCOD"]').element as HTMLInputElement).checked).toBe(true)

    await wrapper.get('[data-testid="btn-save-grants"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="role-grant-feedback"]').text()).toContain('已保存角色')
  })

  it('权限目录与接口关联视图：正常加载树目录、预览清单差异以及继承图多路径计算', async () => {
    const resourceAdminProfile = {
      userId: 1,
      subject: 'sso-super-admin',
      username: 'admin',
      name: '超级管理员',
      no: 'A0001',
      maskedPhone: '',
      departmentId: 1,
      departmentCode: 'XMU',
      departmentName: '厦门大学',
      departmentPath: '/1/',
      mustChangePassword: false,
      systemCode: 'rbac-center',
      sessionId: 1,
      sessionVersion: 0,
      conflict: false,
      conflictReasons: [],
      activatableRoles: [],
      activeRoleIds: [],
      inheritedRoles: [],
      effectiveRoleCodes: ['SUPER_ADMIN'],
      dynamicConstraints: [],
      effectiveUiCodes: ['LOGIN', 'UI_RESOURCE_VIEW', 'RESOURCE_VIEW', 'RESOURCE_EDIT', 'MANIFEST_SYNC'],
      effectiveApiOperationIds: [],
      centerUiTree: [],
    }

    rbac3Client.defaults.adapter = vi.fn(async config => {
      const url = config.url ?? ''
      if (url === '/api/v1/session/profile') {
        return { status: 200, statusText: 'OK', headers: {}, config, data: { traceId: 't-prof2', data: resourceAdminProfile } }
      }
      if (url === '/api/v1/systems') {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 't-sys',
            data: [{ id: 2, code: 'course-project-management', name: '课程项目管理系统', status: 'ENABLED', systemGrantVersion: 1, version: 0, uiResourceCount: 2, apiOperationCount: 1, constraintRuleCount: 0, switches: {} }],
          },
        }
      }
      if (url.endsWith('/resource-catalog')) {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 't-cat',
            data: {
              systemId: 2,
              systemCode: 'course-project-management',
              systemName: '课程项目管理系统',
              systemStatus: 'ENABLED',
              systemGrantVersion: 1,
              uiNodes: [
                { id: 10, parentId: null, type: 'MENU', code: 'LOGIN', frontendName: 'LOGIN', labelZh: '登录课程系统', frontendPath: '/entry', descriptionZh: '登录', status: 'ENABLED', ancestorDisabled: false, protectedCore: false, version: 0, boundApis: [] },
              ],
              apiOperations: [
                { id: 99, operationId: 'getJwks', method: 'GET', pathTemplate: '/.well-known/jwks.json', accessPolicy: 'PUBLIC', enabled: true, protectedCore: true, version: 0, mappingApplicable: false, boundUiResourceIds: [], boundUiCodes: [] },
              ],
            },
          },
        }
      }
      if (url.endsWith('/manifest/preview')) {
        return {
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: {
            traceId: 't-prev',
            data: {
              systemCode: 'course-project-management',
              valid: true,
              addedUiCodes: ['NEW_BTN'],
              updatedUiCodes: [],
              unchangedUiCodes: ['LOGIN'],
              untouchedExistingUiCodes: [],
              addedApiOperationIds: [],
              updatedApiOperationIds: [],
              totalDeclaredMappings: 0,
              issues: [],
            },
          },
        }
      }
      return { status: 200, statusText: 'OK', headers: {}, config, data: { traceId: 't0', data: {} } }
    })

    const auth = useAuthStore()
    auth.token = 'admin-tok'
    auth.profile = resourceAdminProfile

    const router = createAppRouter(createMemoryHistory())
    await router.push('/resources')
    const wrapper = mount(ResourcesDirectoryView, {
      global: { plugins: [router], directives: { perm: vPerm } },
    })
    await flushPromises()
    expect(wrapper.text()).toContain('登录课程系统')

    // 继承图菱形双路径（1 启用 + 1 停用）纯函数覆盖
    const traced = inheritancePaths(
      {
        roles: [
          { id: 1, code: 'DEAN', name: '院长', description: null, status: 'ENABLED', builtin: false, closureVersion: 1, version: 0 },
          { id: 2, code: 'AUDITOR', name: '审核员', description: null, status: 'ENABLED', builtin: false, closureVersion: 1, version: 0 },
          { id: 3, code: 'LEADER', name: '课程组长', description: null, status: 'DISABLED', builtin: false, closureVersion: 1, version: 0 },
          { id: 4, code: 'TEACHER', name: '教师', description: null, status: 'ENABLED', builtin: false, closureVersion: 1, version: 0 },
        ],
        edges: [
          { seniorRoleId: 1, juniorRoleId: 2, effective: true },
          { seniorRoleId: 1, juniorRoleId: 3, effective: false },
          { seniorRoleId: 2, juniorRoleId: 4, effective: true },
          { seniorRoleId: 3, juniorRoleId: 4, effective: false },
        ],
      },
      1,
      4,
    )
    expect(traced.paths).toHaveLength(2)
    expect(traced.paths.filter(p => p.effective)).toHaveLength(1)
    expect(traced.paths.filter(p => !p.effective)).toHaveLength(1)
  })
})
