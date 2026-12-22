import { defineConfig } from '@playwright/test'

const baseURL = 'http://127.0.0.1:4179'
const mvcPort = Number(process.env.RBAC_E2E_MVC_PORT || 18081)
const reactivePort = Number(process.env.RBAC_E2E_REACTIVE_PORT || 18082)
const readyPort = Number(process.env.RBAC_E2E_READY_PORT || 18083)
const strategy = (process.env.APP_BACKEND_STRATEGY || 'fullpower').trim()
const reactiveUrl =
  strategy.toLowerCase() === 'fullpower'
    ? `http://127.0.0.1:${reactivePort}`
    : `http://127.0.0.1:${mvcPort}`

export default defineConfig({
  testDir: './e2e',
  workers: 1,
  timeout: 60_000,
  reporter: 'list',
  use: {
    browserName: 'chromium',
    channel: process.env.RBAC_PLAYWRIGHT_CHANNEL || undefined,
    baseURL,
    trace: 'retain-on-failure',
  },
  webServer: [
    {
      command: 'node ./e2e/support/start-real-backend.mjs',
      url: `http://127.0.0.1:${readyPort}/ready`,
      timeout: 360_000,
      reuseExistingServer: !process.env.CI,
    },
    {
      command: 'npm run dev -- --host 127.0.0.1 --port 4179 --strictPort',
      url: baseURL,
      timeout: 60_000,
      env: {
        ...process.env,
        RBAC_API: `http://127.0.0.1:${mvcPort}`,
        RBAC_REACTIVE_API: reactiveUrl,
      },
      reuseExistingServer: false,
    },
  ],
})
