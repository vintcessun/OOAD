import { it, expect } from 'vitest'
import { splitPermissionCode, toInstant } from '@/utils/format'
import { isFullPowerReactiveRoute, resolveBackendTarget } from '@/utils/reactiveProxyRoutes'

it('保留权限码分段解析，审计日期必须转换为带 UTC 时区的 ISO-8601', () => {
  expect(splitPermissionCode('a:b:c')).toEqual(['a', 'b', 'c'])
  expect(toInstant('')).toBeUndefined()
  expect(toInstant('2026-01-01T01:00:00+08:00')).toBe('2025-12-31T17:00:00.000Z')
  expect(() => toInstant('invalid')).toThrow()
})

it('FullPower 双平面代理仅将 9 个高频只读业务接口与 JWKS 分流至 WebFlux 平面', () => {
  const mvc = 'http://localhost:8081'
  const wf = 'http://localhost:8082'
  expect(isFullPowerReactiveRoute('GET', '/auth/me')).toBe(true)
  expect(isFullPowerReactiveRoute('GET', '/auth/api-permissions/CV')).toBe(true)
  expect(isFullPowerReactiveRoute('GET', '/auth/session/active-roles')).toBe(true)
  expect(isFullPowerReactiveRoute('PUT', '/auth/session/active-roles')).toBe(false)
  expect(isFullPowerReactiveRoute('POST', '/api/v1/authorization/evaluations')).toBe(true)
  expect(isFullPowerReactiveRoute('POST', '/api/v1/authorization/explanations')).toBe(false)
  expect(resolveBackendTarget('GET', '/auth/departments?page=1', mvc, wf)).toBe(wf)
  expect(resolveBackendTarget('POST', '/auth/login', mvc, wf)).toBe(mvc)
})
