import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import test from 'node:test'

const root = resolve(import.meta.dirname, '..')
const prepared = resolve(process.env.COURSE_CACHE || resolve(root, '.cache/course-source'), 'prepared')
const read = path => readFileSync(path, 'utf8')
const load = path => read(resolve(prepared, path))
const pin = read(resolve(root, 'course-integration/UPSTREAM.lock')).match(/^commit=(\w+)$/m)[1]
const resources = resolve(root, 'rbac-center/src/main/resources')
const seed = read(resolve(root, 'rbac-center/src/main/java/com/xmu/rbac3/infrastructure/persistence/bootstrap/Rbac3BootstrapDataInitializer.java'))

test('official backend and web share the verified release and same-origin endpoints', () => {
  assert.equal(load('UPSTREAM_COMMIT').trim(), pin)
  const env = load('web/.env.production')
  assert.match(env, /^VITE_IDENTITY_BASE_URL=\/$/m)
  assert.match(env, /^VITE_API_BASE_URL=\/api$/m)
  assert.match(env, /^VITE_MOCK_ENABLED=false$/m)
  const stack = read(resolve(root, 'deploy/rbac3-swarm.yml'))
  for (const role of ['web','backend']) assert.ok(stack.includes('ooad/course-'+role+':'+pin.slice(0,7)))
  assert.ok(stack.includes('APP_BACKEND_STRATEGY: ddd'))
})

test('every upstream course route has the same method, path and operation ID at the gateway', () => {
  const paths = JSON.parse(load('api/openapi.json')).paths
  const routes = []
  for (const [path, methods] of Object.entries(paths)) {
    if (path.startsWith('/auth/')) continue
    for (const [method, operation] of Object.entries(methods)) {
      if (!operation.operationId) continue
      const pattern = path.replace(/\{[^}]+\}/g, '{}')
      const verb = method.toUpperCase()
      routes.push(verb+' '+pattern+'\t'+operation.operationId)
      if (operation.operationId !== 'courseLogin') {
        const registration = 'createApi(cid, "'+operation.operationId+'", "'+verb+'", "/api'+pattern.replaceAll('{}','*')+'"'
        assert.ok(seed.includes(registration), registration)
      }
    }
  }
  const pinned = read(resolve(resources, 'course-integration-routes.tsv')).trim().split(/\r?\n/)
  assert.deepEqual(routes.sort(), pinned.sort())
})

test('management controls and DDD authority codes are registered in the course system', () => {
  const menu = load('web/src/constants/menu-permissions.ts')
  const authority = load('backend/src/main/java/cn/edu/xmu/projectmgt/infrastructure/security/AuthorityCodes.java')
  const buttons = [...menu.matchAll(/:\s*'([A-Z]+)'/g)]
  const codes = [...authority.matchAll(/static final String \w+\s*=\s*"([A-Z]+)"/g)]
  assert.ok(buttons.length && codes.length)
  for (const [,code] of buttons) assert.match(seed, new RegExp('createUi\\(cid, .*?, "(MENU|BUTTON)", "'+code+'"'))
  for (const [,code] of codes) assert.ok(seed.includes('createApi(cid, "'+code+'"'), code)
})
