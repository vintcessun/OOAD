import { defineConfig } from 'vitest/config'
import type { ProxyOptions } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'
import { resolveBackendTarget } from './src/utils/reactiveProxyRoutes'

// 开发时默认把 /api、/auth 代理到 MVC 权限中心（RBAC_API，默认 8081）；
// 当启用 FullPower 双平面（同时设置 RBAC_REACTIVE_API=http://localhost:8082）时，按 HTTP 方法+路径将 9 个高频只读业务端点精确分流至 WebFlux 平面；
// 生产部署时由 Nginx 做同等方法+路径转发（见 deploy/rbac3-fullpower-nginx.conf）。
const backend = process.env.RBAC_API ?? 'http://localhost:8081'
const reactiveBackend = process.env.RBAC_REACTIVE_API?.trim() || backend
const dualPlane = new URL(reactiveBackend).href !== new URL(backend).href
const proxy = Object.fromEntries(
  ['^/api(/|$)', '^/auth(/|$)'].map(path => [
    path,
    {
      target: backend,
      changeOrigin: true,
      configure(proxy) {
        if (!dualPlane) return
        // Vite 的代理不读取 router，用每个请求独立的 options 指定上游。
        proxy.before('web', 'stream', (req, res, options) => {
          options.target = new URL(resolveBackendTarget(req.method, req.url, backend, reactiveBackend))
          res.setHeader('X-RBAC3-Evaluation-Plane', 'fullpower-reactive')
        })
      },
    } satisfies ProxyOptions,
  ]),
)

export default defineConfig({
  plugins: [vue()],
  cacheDir: process.env.RBAC_VITE_CACHE_DIR,
  optimizeDeps: { include: ['naive-ui', '@vue-flow/core', 'elkjs/lib/elk-api'] },
  resolve: {
    alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
  },
  server: {
    port: Number(process.env.WEB_PORT ?? 5173),
    proxy,
  },
  preview: {
    port: Number(process.env.WEB_PORT ?? 4173),
    proxy,
  },
  build: {
    chunkSizeWarningLimit: 1500,
  },
  test: {
    environment: 'jsdom',
    include: ['tests/**/*.spec.ts'],
    setupFiles: ['tests/setup.ts'],
    css: false,
    testTimeout: 30_000,
    coverage: {
      provider: 'v8',
      // 单测覆盖核心前端协议、状态、路由守卫、权限指令、双平面代理与两条代表业务链路（见 docs/rbac3/test-cases.adoc）
      include: ['src/{api,stores,router,utils,directives}/**/*.ts'],
      reporter: ['text-summary', 'html', 'lcov'],
      thresholds: { lines: 85, branches: 80 },
    },
  },
})
