import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import type { ElkNode } from 'elkjs/lib/elk-api'
import { rbac3Chain1Api, Rbac3ApiError, type GlobalRoleHierarchyVO, type RoleNodeVO } from '@/api/rbac3'
import RoleDag from '@/components/RoleDag.vue'
import { vPerm } from '@/directives/perm'
import { useAuthStore } from '@/stores/auth'
import HierarchyView from '@/views/HierarchyView.vue'

const canvas = vi.hoisted(() => ({
  layout: vi.fn<(graph: ElkNode) => Promise<ElkNode>>(),
  terminate: vi.fn(),
  fit: vi.fn(),
  center: vi.fn(),
  zoomIn: vi.fn(),
  zoomOut: vi.fn(),
}))

vi.mock('elkjs/lib/elk-api', () => ({
  default: class {
    layout(graph: ElkNode) { return canvas.layout(graph) }
    terminateWorker() { canvas.terminate() }
  },
}))

vi.mock('@vue-flow/core', async () => {
  const { ref } = await import('vue')
  return {
    MarkerType: { ArrowClosed: 'arrowclosed' },
    Position: { Left: 'left', Right: 'right' },
    Handle: { template: '<span />' },
    BaseEdge: { props: ['path'], template: '<span :data-path="path" />' },
    VueFlow: {
      props: ['nodes', 'edges'],
      template: `<div>
        <slot v-for="node in nodes" name="node-role" v-bind="node" />
        <slot v-for="edge in edges" name="edge-hierarchy" v-bind="edge" />
      </div>`,
    },
    useVueFlow: () => ({
      viewport: ref({ zoom: 1 }), fitView: canvas.fit, setCenter: canvas.center,
      zoomIn: canvas.zoomIn, zoomOut: canvas.zoomOut, onNodesInitialized: vi.fn(),
    }),
  }
})

function role(id: number, code: string, name: string, status: RoleNodeVO['status'] = 'ENABLED'): RoleNodeVO {
  return { id, code, name, status, description: null, builtin: false, closureVersion: 0, version: 0 }
}

const hierarchy: GlobalRoleHierarchyVO = {
  roles: [
    role(1, 'DEAN', '学院院长'), role(2, 'REVIEW', '课程审核员'),
    role(3, 'EDIT', '课程编辑员', 'DISABLED'), role(4, 'ASSISTANT', '课程助教'),
  ],
  edges: [
    { seniorRoleId: 1, juniorRoleId: 2, effective: true },
    { seniorRoleId: 2, juniorRoleId: 4, effective: true },
    { seniorRoleId: 1, juniorRoleId: 3, effective: false },
    { seniorRoleId: 3, juniorRoleId: 4, effective: false },
  ],
}

const wrappers: VueWrapper[] = []
afterEach(() => {
  for (const wrapper of wrappers.splice(0)) wrapper.unmount()
  vi.restoreAllMocks()
  canvas.layout.mockReset()
  canvas.terminate.mockClear()
  canvas.fit.mockClear()
  canvas.center.mockClear()
  canvas.zoomIn.mockClear()
  canvas.zoomOut.mockClear()
})

it('ROLE-03 继承图可从路由定位角色，区分有效和断开路径，失败后可继续提交', async () => {
  const read = vi.spyOn(rbac3Chain1Api, 'getGlobalRoleHierarchy')
    .mockRejectedValueOnce(new Rbac3ApiError(503, 'DIRECTORY_UNAVAILABLE', '继承关系暂不可用'))
    .mockResolvedValue({ data: hierarchy, traceId: 'qa-roles' })
  const add = vi.spyOn(rbac3Chain1Api, 'addRoleInheritanceEdge')
    .mockRejectedValueOnce(new Rbac3ApiError(409, 'ROLE_EDGE_EXISTS', '继承关系已存在'))
    .mockResolvedValueOnce({ data: hierarchy, traceId: 'qa-add' })
  const pinia = createPinia()
  setActivePinia(pinia)
  vi.spyOn(useAuthStore(), 'has').mockReturnValue(true)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/hierarchy', component: HierarchyView },
      { path: '/roles', component: { template: '<div />' } },
    ],
  })
  await router.push('/hierarchy?roleId=1')
  const page = mount(HierarchyView, {
    global: {
      plugins: [pinia, router], directives: { perm: vPerm },
      stubs: {
        RoleDag: true,
        Modal: { props: ['show'], template: '<section v-if="show"><slot /></section>' },
        Select: {
          props: ['options', 'value', 'placeholder'],
          emits: ['update:value'],
          template: `<select :value="value ?? ''" :aria-label="placeholder"
            @change="$emit('update:value', $event.target.value ? Number($event.target.value) : null)">
            <option value="">请选择</option>
            <option v-for="option in options" :key="option.value" :value="option.value">{{ option.label }}</option>
          </select>`,
        },
      },
    },
  })
  wrappers.push(page)
  await flushPromises()
  expect(page.get('[role="alert"]').text()).toContain('继承关系暂不可用')
  await page.findAll('button').find(item => item.text() === '重试')!.trigger('click')
  await flushPromises()
  expect(read).toHaveBeenCalledTimes(2)
  expect(page.get('aside h2').text()).toBe('学院院长')
  await page.get('#trace-target').setValue('4')
  expect(page.get('aside').text()).toContain('高亮全部 2 条路径')
  expect(page.get('aside').text()).toContain('传导有效')
  expect(page.get('aside').text()).toContain('传导已断开')
  await page.findAll('aside input[type="radio"]')[1]!.setValue()
  expect((page.findAll('aside input[type="radio"]')[1]!.element as HTMLInputElement).checked).toBe(true)
  await page.get('input[aria-label="检索继承关系列表"]').setValue(' ASSISTANT ')
  expect(page.findAll('tbody tr')).toHaveLength(2)
  await page.get('input[aria-label="检索继承关系列表"]').setValue('没有该角色')
  expect(page.text()).toContain('暂无匹配的角色继承关系')

  await page.get('[data-testid="btn-open-add-edge"]').trigger('click')
  await page.get('form').trigger('submit')
  expect(page.get('[role="alert"]').text()).toContain('请选择上级角色')
  expect(add).not.toHaveBeenCalled()
  await page.get('select[aria-label="选择被继承的下级角色"]').setValue('2')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(add).toHaveBeenCalledWith(1, 2)
  expect(page.get('[role="alert"]').text()).toContain('继承关系已存在')
  await page.get('select[aria-label="选择被继承的下级角色"]').setValue('4')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(add).toHaveBeenLastCalledWith(1, 4)
  expect(page.text()).toContain('已添加继承关系')
  expect(page.find('form').exists()).toBe(false)
})

it('未定位起点角色时打开添加继承关系弹窗不默认预填首个角色', async () => {
  vi.spyOn(rbac3Chain1Api, 'getGlobalRoleHierarchy').mockResolvedValue({ data: hierarchy, traceId: 'qa-roles-empty' })
  const pinia = createPinia()
  setActivePinia(pinia)
  vi.spyOn(useAuthStore(), 'has').mockReturnValue(true)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/hierarchy', component: HierarchyView }],
  })
  await router.push('/hierarchy')
  const page = mount(HierarchyView, {
    global: {
      plugins: [pinia, router],
      directives: { perm: vPerm },
      stubs: {
        RoleDag: true,
        Modal: { props: ['show'], template: '<section v-if="show"><slot /></section>' },
        Select: {
          props: ['options', 'value', 'placeholder'],
          emits: ['update:value'],
          template: `<select :value="value ?? ''" :aria-label="placeholder"
            @change="$emit('update:value', $event.target.value ? Number($event.target.value) : null)">
            <option value="">请选择</option>
            <option v-for="option in options" :key="option.value" :value="option.value">{{ option.label }}</option>
          </select>`,
        },
      },
    },
  })
  wrappers.push(page)
  await flushPromises()
  await page.get('[data-testid="btn-open-add-edge"]').trigger('click')
  expect((page.get('select[aria-label="选择上级角色"]').element as HTMLSelectElement).value).toBe('')
  expect((page.get('select[aria-label="选择被继承的下级角色"]').element as HTMLSelectElement).value).toBe('')
})

it('角色继承画布在布局失败后可重试，并标记停用节点和当前路径', async () => {
  canvas.layout.mockRejectedValueOnce(new Error('fixture layout failure')).mockImplementationOnce(async graph => ({
    ...graph,
    children: graph.children?.map((node, index) => ({ ...node, x: index * 100, y: index * 10 })),
    edges: graph.edges?.map(edge => ({
      ...edge,
      sections: [{ id: 'line', startPoint: { x: 10, y: 20 }, bendPoints: [{ x: 30, y: 20 }], endPoint: { x: 30, y: 40 } }],
    })),
  }))
  const diagram = mount(RoleDag, { props: {
    graph: hierarchy, selected: 1, filtered: true, activeEdges: new Set(['1:2']),
  } })
  wrappers.push(diagram)
  await flushPromises()
  expect(diagram.get('[role="alert"]').text()).toContain('关系图布局失败')
  await diagram.findAll('button').find(item => item.text() === '重试')!.trigger('click')
  await flushPromises()
  expect(diagram.find('[role="alert"]').exists()).toBe(false)
  expect(diagram.get('button[title="课程编辑员 · EDIT"]').classes()).toContain('is-disabled')
  expect(diagram.get('button[title="学院院长 · DEAN"]').attributes('aria-pressed')).toBe('true')
  expect(diagram.get('[data-path]').attributes('data-path')).toBe('M10,20 L30,20 L30,40')
  await diagram.get('button[title="课程审核员 · REVIEW"]').trigger('click')
  expect(diagram.emitted('select')).toEqual([[2]])
  await diagram.get('button[aria-label="放大"]').trigger('click')
  expect(canvas.zoomIn).toHaveBeenCalledOnce()
  await diagram.setProps({ target: 2, activeEdges: new Set(['1:2', '2:4']) })
  await flushPromises()
  expect(canvas.fit).toHaveBeenCalledWith(expect.objectContaining({ nodes: ['1', '2', '4'] }))
  diagram.unmount()
  wrappers.pop()
  expect(canvas.terminate).toHaveBeenCalledOnce()
})
