import { flushPromises, mount, type DOMWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { rbac3AdminApi, rbac3Chain1Api, Rbac3ApiError, type ConstraintRuleVO } from '@/api/rbac3'
import { vPerm } from '@/directives/perm'
import { useAuthStore } from '@/stores/auth'
import ConstraintsView from '@/views/ConstraintsView.vue'

const system = {
  id: 1, code: 'qa-system', name: '测试系统', status: 'ENABLED' as const,
  systemGrantVersion: 1, version: 0, uiResourceCount: 0, apiOperationCount: 0,
  constraintRuleCount: 2, switches: { USER_ROLE_MUTUAL_EXCLUSION: true },
}

const dynamicRule: ConstraintRuleVO = {
  id: 1, systemId: 1, systemCode: system.code, code: 'QA_DSD', name: '双岗互斥',
  description: null, dimension: 'USER_ROLE', kind: 'MUTUAL_EXCLUSION', scope: 'DSD',
  minCount: null, maxCount: 1, enabled: true, version: 3, targetRoleId: null,
  memberRoleIds: [1, 2], antecedentRoleId: null, consequentRoleIds: [],
  targetUiResourceId: null, memberUiResourceIds: [], antecedentUiResourceId: null, consequentUiResourceIds: [],
}

const permissionRule: ConstraintRuleVO = {
  ...dynamicRule, id: 2, code: 'QA_PERMISSION_COUNT', name: '权限数量上限',
  dimension: 'ROLE_PERMISSION', kind: 'CARDINALITY', scope: 'ROLE_PERMISSION_COUNT',
  memberRoleIds: [], maxCount: 2,
}

function button(wrapper: Pick<DOMWrapper<Element>, 'findAll'>, text: string) {
  const match = wrapper.findAll('button').find(item => item.text() === text)
  if (!match) throw new Error(`找不到按钮 ${text}`)
  return match
}

async function loadView(initialRules: ConstraintRuleVO[], canDelete = true) {
  const pinia = createPinia()
  setActivePinia(pinia)
  vi.spyOn(useAuthStore(), 'has').mockImplementation(code => code === 'CONSTRAINT_EDIT'
    || (canDelete && code === 'CONSTRAINT_DEL'))

  let rules = [...initialRules]
  const listConstraints = vi.spyOn(rbac3Chain1Api, 'listSystemConstraints').mockImplementation(async (owner) => ({
    traceId: 'qa-read',
    data: {
      systemId: owner === '_global' ? 0 : system.id, systemCode: owner, systemName: system.name,
      categorySwitches: system.switches, switchVersions: { USER_ROLE_MUTUAL_EXCLUSION: 7 }, rules,
    },
  }))
  vi.spyOn(rbac3AdminApi, 'listSystems').mockResolvedValue({ data: [system], traceId: 'qa-systems' })
  vi.spyOn(rbac3Chain1Api, 'getGlobalRoleHierarchy').mockResolvedValue({ data: { roles: [], edges: [] }, traceId: 'qa-roles' })
  vi.spyOn(rbac3AdminApi, 'getSystemResourceCatalog').mockResolvedValue({
    traceId: 'qa-resources',
    data: {
      systemId: system.id, systemCode: system.code, systemName: system.name, systemStatus: 'ENABLED',
      systemGrantVersion: 1, uiNodes: [], apiOperations: [],
    },
  })
  const wrapper = mount(ConstraintsView, {
    global: {
      plugins: [pinia], directives: { perm: vPerm },
      stubs: {
        Modal: { props: ['show'], template: '<section v-if="show"><slot /><slot name="footer" /></section>' },
        teleport: true,
      },
    },
  })
  await flushPromises()
  return { wrapper, listConstraints, setRules: (updated: ConstraintRuleVO[]) => { rules = updated } }
}

describe('CON-01/02 访问约束页面', () => {
  afterEach(() => vi.restoreAllMocks())

  it('全局开关按独立版本提交，业务系统仅列出七种本地规则', async () => {
    const { wrapper } = await loadView([])
    const toggle = vi.spyOn(rbac3Chain1Api, 'toggleSystemConstraintSwitch')
      .mockResolvedValue({ data: { USER_ROLE_MUTUAL_EXCLUSION: false }, traceId: 'qa-toggle' })
    try {
      await wrapper.get('[data-testid="constraint-system-select"]').setValue('_global')
      await flushPromises()
      expect(wrapper.findAll('[role="tab"]')).toHaveLength(0)
      await button(wrapper, '暂停此类别').trigger('click')
      await button(wrapper, '确认关闭').trigger('click')
      await flushPromises()
      expect(toggle).toHaveBeenCalledExactlyOnceWith(0, 'USER_ROLE_MUTUAL_EXCLUSION', false, 7)
      await wrapper.get('[data-testid="constraint-system-select"]').setValue(system.code)
      await flushPromises()
      for (const [index, scopes] of [
        ['SESSION_ROLE_COUNT', 'DSD', 'DYNAMIC_CO'],
        ['ROLE_PERMISSION_COUNT', 'PERMISSION_ROLE_COUNT', 'UI_MUTUAL_EXCLUSION', 'UI_CO_OCCURRENCE'],
      ].entries()) {
        await wrapper.findAll('[role="tab"]')[index]!.trigger('click')
        await wrapper.get('[data-testid="btn-create-constraint"]').trigger('click')
        expect(wrapper.get('#con-scope').findAll('option').map(o => o.attributes('value'))).toEqual(scopes)
        await button(wrapper, '取消').trigger('click')
      }
    } finally {
      wrapper.unmount()
    }
  })

  it('按约束维度和关键字筛选，并显示空结果提示', async () => {
    const { wrapper, listConstraints } = await loadView([dynamicRule, permissionRule])
    try {
      expect(listConstraints).toHaveBeenCalledWith(system.code)
      expect(wrapper.get('[data-testid="constraint-row-QA_DSD"]').text()).toContain('会话激活时拦截')
      expect(wrapper.find('[data-testid="constraint-row-QA_PERMISSION_COUNT"]').exists()).toBe(false)
      await wrapper.findAll('[role="tab"]')[1]!.trigger('click')
      expect(wrapper.get('[data-testid="constraint-row-QA_PERMISSION_COUNT"]').text()).toContain('静态授权变更时拦截')
      await wrapper.get('input[aria-label="搜索约束规则"]').setValue('找不到的规则')
      expect(wrapper.text()).toContain('暂无约束规则')
    } finally {
      wrapper.unmount()
    }
  })

  it('停用被 409 拒绝时保留原状态，重新读取版本后可再次提交', async () => {
    const { wrapper, listConstraints, setRules } = await loadView([dynamicRule])
    const row = () => wrapper.get('[data-testid="constraint-row-QA_DSD"]')
    const changeStatus = vi.spyOn(rbac3Chain1Api, 'changeConstraintRuleStatus')
      .mockRejectedValueOnce(new Rbac3ApiError(409, 'VERSION_CONFLICT', '规则版本已变化'))
      .mockImplementationOnce(async () => {
        const updated = { ...dynamicRule, enabled: false, version: 5 }
        setRules([updated])
        return { data: updated, traceId: 'qa-saved' }
      })
    try {
      expect(button(row(), '删除').attributes('disabled')).toBeDefined()
      await button(row(), '停用').trigger('click')
      expect(changeStatus).not.toHaveBeenCalled()
      await button(wrapper, '确认停用').trigger('click')
      await flushPromises()
      expect(wrapper.get('[role="alert"]').text()).toContain('规则版本已变化')
      expect(row().text()).toContain('已启用')
      expect(listConstraints).toHaveBeenCalledTimes(1)

      setRules([{ ...dynamicRule, version: 4 }])
      await button(wrapper, '取消').trigger('click')
      await wrapper.get('[data-testid="constraint-system-select"]').trigger('change')
      await flushPromises()
      await button(row(), '停用').trigger('click')
      await button(wrapper, '确认停用').trigger('click')
      await flushPromises()
      expect(changeStatus).toHaveBeenNthCalledWith(1, 1, 'DISABLED', 3)
      expect(changeStatus).toHaveBeenNthCalledWith(2, 1, 'DISABLED', 4)
      expect(listConstraints).toHaveBeenCalledTimes(3)
      expect(row().text()).toContain('已停用')
      expect(button(row(), '删除').attributes('disabled')).toBeUndefined()
    } finally {
      wrapper.unmount()
    }
  })

  it('无删除权限时仍禁用已停用规则的删除按钮', async () => {
    const { wrapper } = await loadView([{ ...dynamicRule, enabled: false }], false)
    try {
      expect(button(wrapper.get('[data-testid="constraint-row-QA_DSD"]'), '删除').attributes('disabled')).toBeDefined()
    } finally {
      wrapper.unmount()
    }
  })

  it('创建基数规则被拒绝时保留草稿，修正后保存并按版本编辑', async () => {
    const { wrapper, setRules } = await loadView([])
    const rule: ConstraintRuleVO = {
      ...dynamicRule, id: 9, systemId: 0, systemCode: '_global', code: 'QA_ROLE_LIMIT', name: '角色数上限',
      scope: 'USER_ROLE_COUNT', kind: 'CARDINALITY', minCount: 1, maxCount: 2,
      memberRoleIds: [], version: 5,
    }
    const createRule = vi.spyOn(rbac3Chain1Api, 'createConstraintRule')
      .mockRejectedValueOnce(new Rbac3ApiError(400, 'INVALID_CONSTRAINT_DEFINITION', '上限不能低于下限'))
      .mockImplementationOnce(async () => {
        setRules([rule])
        return { data: rule, traceId: 'qa-created' }
      })
    const updateRule = vi.spyOn(rbac3Chain1Api, 'updateConstraintRule').mockImplementationOnce(async () => {
      const updated = { ...rule, name: '更新后的角色数上限', version: 6 }
      setRules([updated])
      return { data: updated, traceId: 'qa-updated' }
    })

    try {
      await wrapper.get('[data-testid="constraint-system-select"]').setValue('_global')
      await flushPromises()
      expect(rbac3Chain1Api.listSystemConstraints).toHaveBeenLastCalledWith('_global')
      expect(rbac3AdminApi.getSystemResourceCatalog).not.toHaveBeenCalledWith('_global')
      await wrapper.get('[data-testid="btn-create-constraint"]').trigger('click')
      expect(wrapper.get('#con-scope').findAll('option').map(o => o.attributes('value')))
        .toEqual(['ROLE_HOLDER_COUNT', 'USER_ROLE_COUNT', 'SSD', 'STATIC_CO'])
      await wrapper.get('#con-code').setValue(' QA_ROLE_LIMIT ')
      await wrapper.get('#con-name').setValue(' 角色数上限 ')
      await wrapper.get('#con-scope').setValue('USER_ROLE_COUNT')
      await wrapper.get('#con-min').setValue('1')
      await wrapper.get('#con-max').setValue('0')
      await wrapper.get('form.record-form').trigger('submit')
      await flushPromises()
      expect(wrapper.text()).toContain('上限不能低于下限')
      expect((wrapper.get('#con-name').element as HTMLInputElement).value).toBe(' 角色数上限 ')
      expect(wrapper.find('[data-testid="constraint-row-QA_ROLE_LIMIT"]').exists()).toBe(false)

      await wrapper.get('#con-max').setValue('2')
      await wrapper.get('form.record-form').trigger('submit')
      await flushPromises()
      expect(createRule).toHaveBeenNthCalledWith(2, '_global', expect.objectContaining({
        code: rule.code, name: rule.name, dimension: 'USER_ROLE', kind: 'CARDINALITY',
        scope: 'USER_ROLE_COUNT', minCount: 1, maxCount: 2,
      }))
      expect(wrapper.find('form.record-form').exists()).toBe(false)

      const row = () => wrapper.get('[data-testid="constraint-row-QA_ROLE_LIMIT"]')
      await button(row(), '编辑').trigger('click')
      expect(wrapper.get('#con-code').attributes('disabled')).toBeDefined()
      await wrapper.get('#con-name').setValue('更新后的角色数上限')
      await wrapper.get('form.record-form').trigger('submit')
      await flushPromises()
      expect(updateRule).toHaveBeenCalledExactlyOnceWith(9, expect.objectContaining({
        name: '更新后的角色数上限', scope: rule.scope, version: 5,
      }))
      expect(row().text()).toContain('更新后的角色数上限')
    } finally {
      wrapper.unmount()
    }
  })
})
