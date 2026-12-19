import { flushPromises, mount, type DOMWrapper, type VueWrapper } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { rbac3Chain2Api, Rbac3ApiError, type MongoSystemLogPageVO } from '@/api/rbac3'
import SystemLogsView from '@/views/SystemLogsView.vue'

let wrapper: VueWrapper | undefined

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  vi.restoreAllMocks()
})

function logPage(items: MongoSystemLogPageVO['items']) {
  return { data: { page: 1, pageSize: 25, total: items.length, items }, traceId: 'qa-response' }
}

function button(container: Pick<DOMWrapper<Element>, 'findAll'>, text: string) {
  const match = container.findAll('button').find(item => item.text() === text)
  if (!match) throw new Error(`找不到按钮「${text}」`)
  return match
}

async function openPage(traceId?: string) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/system-logs', component: SystemLogsView }],
  })
  await router.push({ path: '/system-logs', query: { traceId } })
  const view = mount(SystemLogsView, { global: { plugins: [router] } })
  wrapper = view
  await flushPromises()
  return { view, router }
}

it('读取路由 TraceId，切换日志类别并显示查询失败，重试后恢复', async () => {
  const queries = vi.spyOn(rbac3Chain2Api, 'queryMongoSystemLogs')
    .mockResolvedValueOnce(logPage([
      { traceId: 'from-audit', outcome: 'OK', durationMs: 12, pathTemplate: '/auth/departments', httpMethod: 'GET' },
      { outcome: 'CLIENT_ERROR', httpStatus: 400, occurredAt: '旧日期格式' },
    ]))
    .mockResolvedValueOnce(logPage([
      { severity: 'CRITICAL', eventType: 'QA_ALERT', detail: '测试告警内容' },
    ]))
    .mockRejectedValueOnce(new Rbac3ApiError(503, 'AUDIT_UNAVAILABLE', '暂时无法读取日志'))
    .mockResolvedValueOnce(logPage([]))
    .mockResolvedValueOnce(logPage([]))
  const { view, router } = await openPage('from-audit')
  expect(queries).toHaveBeenLastCalledWith(expect.objectContaining({ logCategory: 'OPERATION', traceId: 'from-audit' }))
  expect(view.get('tbody').text()).toContain('12 ms')
  await view.findAll('tbody tr')[1]!.trigger('click')
  expect(view.get('aside pre').text()).toContain('CLIENT_ERROR')
  await button(view, '安全与完整性告警日志').trigger('click')
  await flushPromises()
  expect(queries).toHaveBeenLastCalledWith(expect.objectContaining({ logCategory: 'SECURITY' }))
  expect(view.get('tbody').text()).toContain('测试告警内容')
  await view.get('#log-event').setValue(' QA_UNKNOWN ')
  await view.get('#log-event').trigger('keyup.enter')
  await flushPromises()
  expect(queries).toHaveBeenLastCalledWith(expect.objectContaining({ eventType: 'QA_UNKNOWN', page: 1 }))
  expect(view.get('[role="alert"]').text()).toContain('暂时无法读取日志')
  await button(view, '查询日志').trigger('click')
  await flushPromises()
  expect(view.find('[role="alert"]').exists()).toBe(false)
  expect(view.text()).toContain('暂无日志记录')
  expect(view.find('aside').exists()).toBe(false)
  await router.push({ path: '/system-logs', query: { traceId: 'another-trace' } })
  await flushPromises()
  expect(queries).toHaveBeenLastCalledWith(expect.objectContaining({ traceId: 'another-trace', page: 1 }))
})

it('目录缓存核验依次请求两次，任一次失败时展示提示并允许重试', async () => {
  const queries = vi.spyOn(rbac3Chain2Api, 'queryMongoSystemLogs').mockResolvedValue(logPage([]))
  const probe = vi.spyOn(rbac3Chain2Api, 'probeEnabledDepartmentsWithTrace')
    .mockRejectedValueOnce(new Rbac3ApiError(503, 'CACHE_UNAVAILABLE', '首次目录请求失败'))
    .mockResolvedValueOnce({
      seq: 1, traceId: 'qa-probe-first', plane: 'fullpower-reactive',
      durationMs: 25, total: 1, firstDepartmentCode: 'SCHOOL',
    })
    .mockResolvedValueOnce({
      seq: 2, traceId: '', plane: 'fullpower-reactive',
      durationMs: 7, total: 1, firstDepartmentCode: 'SCHOOL',
    })
  const { view } = await openPage()
  const panel = () => view.get('[data-testid="redis-cache-probe-panel"]')
  await button(panel(), '连续发起 2 次同一页部门查询').trigger('click')
  await flushPromises()
  expect(probe.mock.calls).toEqual([[1]])
  expect(panel().text()).toContain('首次目录请求失败')
  expect(panel().find('table').exists()).toBe(false)

  await button(panel(), '连续发起 2 次同一页部门查询').trigger('click')
  await flushPromises()
  expect(probe.mock.calls).toEqual([[1], [1], [2]])
  expect(panel().findAll('tbody tr')).toHaveLength(2)
  expect(panel().text()).not.toContain('首次目录请求失败')
  expect(panel().findAll('tbody tr')[1]!.find('button').exists()).toBe(false)
  expect(queries).toHaveBeenLastCalledWith(expect.objectContaining({ logCategory: 'OPERATION', traceId: 'qa-probe-first' }))
})
