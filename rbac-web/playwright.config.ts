import { defineConfig } from '@playwright/test'

const baseURL = 'http://127.0.0.1:4179'

export default defineConfig({
  testDir: './e2e',
  reporter: 'list',
  use: {
    browserName: 'chromium',
    channel: process.env.RBAC_PLAYWRIGHT_CHANNEL || undefined,
    baseURL,
    trace: 'retain-on-failure',
  },
  webServer: {
    command: 'npm run dev -- --host 127.0.0.1 --port 4179 --strictPort',
    url: baseURL,
    reuseExistingServer: false,
  },
})
