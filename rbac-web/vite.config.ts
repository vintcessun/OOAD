import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'
import { resolveBackendTarget } from './src/utils/reactiveProxyRoutes'

// 开发时默认把 /api、/auth、/.well-known 代理到 MVC 权限中心（RBAC_API，默认 8081）；
// 当启用 FullPower 双平面（同时设置 RBAC_REACTIVE_API=http://localhost:8082）时，按 HTTP 方法+路径将 9 个高频只读业务端点及 JWKS 精确分流至 WebFlux 平面；
// 生产部署时由 Nginx 做同等方法+路径转发（见 deploy/rbac3-fullpower-nginx.conf）。
const backend = process.env.RBAC_API ?? 'http://localhost:8081'
const reactiveBackend = process.env.RBAC_REACTIVE_API ?? backend
const proxy = Object.fromEntries(
  ['^/api(/|$)', '^/auth(/|$)', '^/\\.well-known(/|$)'].map(path => [
    path,
    {
      target: backend,
      changeOrigin: true,
      router: (req: { method?: string; url?: string }) =>
        resolveBackendTarget(req.method, req.url, backend, reactiveBackend),
    },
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
      // 单测覆盖逻辑层（请求与错误处理、登录与权限状态、路由、指令、格式化）；
      // 页面由 Playwright 端到端测试连真实后端覆盖（e2e/），见 docs/test-plan.adoc
      include: ['src/{api,stores,router,utils,directives}/**/*.ts'],
      reporter: ['text-summary', 'html', 'lcov'],
      thresholds: { lines: 85, branches: 80 },
    },
  },
})
