import { execFileSync, spawn, spawnSync } from 'node:child_process'
import fs from 'node:fs'
import http from 'node:http'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const repoRoot = path.resolve(__dirname, '../../..')
const centerDir = path.join(repoRoot, 'rbac-center')
const targetDir = path.join(centerDir, 'target')
const cpFile = path.join(targetDir, 'e2e-test-classpath.txt')

const strategy = (process.env.APP_BACKEND_STRATEGY || 'fullpower').trim()
const mvcPort = Number(process.env.RBAC_E2E_MVC_PORT || 18081)
const reactivePort = Number(process.env.RBAC_E2E_REACTIVE_PORT || 18082)
const readyPort = Number(process.env.RBAC_E2E_READY_PORT || 18083)

function resolveJdkEnv() {
  const javacExe = process.platform === 'win32' ? 'javac.exe' : 'javac'
  const javaExe = process.platform === 'win32' ? 'java.exe' : 'java'
  let jdkHome = process.env.JAVA_HOME?.trim() || ''

  if (!jdkHome || !fs.existsSync(path.join(jdkHome, 'bin', javacExe))) {
    try {
      const locator = process.platform === 'win32' ? 'where.exe' : 'which'
      const found = execFileSync(locator, ['javac'], { encoding: 'utf8' })
        .split(/\r?\n/)
        .map(line => line.trim())
        .find(Boolean)
      if (found && fs.existsSync(found)) {
        jdkHome = path.resolve(path.dirname(found), '..')
      }
    } catch {
      // keep existing env if where/which fails
    }
  }

  const env = { ...process.env }
  let javaBin = 'java'
  if (jdkHome && fs.existsSync(path.join(jdkHome, 'bin', javaExe))) {
    env.JAVA_HOME = jdkHome
    const binDir = path.join(jdkHome, 'bin')
    env.PATH = `${binDir}${path.delimiter}${env.PATH || ''}`
    javaBin = path.join(binDir, javaExe)
  }
  return { env, javaBin }
}

function compileBackendAndBuildClasspath(env) {
  if (process.env.RBAC_SKIP_E2E_BUILD === 'true' && fs.existsSync(cpFile)) {
    return
  }
  const args = [
    '-B',
    '-ntp',
    '-pl',
    'rbac-center',
    'test-compile',
    'dependency:build-classpath',
    `-Dmdep.outputFile=${cpFile}`,
  ]
  const result =
    process.platform === 'win32'
      ? spawnSync('cmd.exe', ['/d', '/s', '/c', 'mvnw.cmd', ...args], {
          cwd: repoRoot,
          stdio: 'inherit',
          env,
        })
      : spawnSync('bash', ['./mvnw', ...args], {
          cwd: repoRoot,
          stdio: 'inherit',
          env,
        })
  if (result.status !== 0) {
    throw new Error(`rbac-center test-compile failed with exit code ${result.status}`)
  }
}

async function waitForPlanes(child) {
  const deadline = Date.now() + 300_000
  while (Date.now() < deadline) {
    if (child.exitCode !== null) {
      throw new Error(`Rbac3E2eDualPlaneLauncher exited early with code ${child.exitCode}`)
    }
    try {
      const mvcResp = await fetch(`http://127.0.0.1:${mvcPort}/auth/me`)
      if (
        mvcResp.status === 401 &&
        mvcResp.headers.get('x-rbac3-plane') === 'servlet-mvc'
      ) {
        if (strategy.toLowerCase() !== 'fullpower') {
          return
        }
        const reactiveResp = await fetch(`http://127.0.0.1:${reactivePort}/auth/me`)
        if (
          reactiveResp.status === 401 &&
          reactiveResp.headers.get('x-rbac3-plane') === 'fullpower-reactive'
        ) {
          return
        }
      }
    } catch {
      // keep polling while Spring Boot initializes
    }
    await new Promise(resolve => setTimeout(resolve, 400))
  }
  throw new Error('Timed out waiting for RBAC3 MVC + Reactive E2E planes to become ready')
}

async function main() {
  const { env, javaBin } = resolveJdkEnv()
  compileBackendAndBuildClasspath(env)

  const dependencyClasspath = fs.readFileSync(cpFile, 'utf8').trim()
  const fullClasspath = [
    path.join(targetDir, 'test-classes'),
    path.join(targetDir, 'classes'),
    dependencyClasspath,
  ].join(path.delimiter)

  const child = spawn(
    javaBin,
    ['-cp', fullClasspath, 'com.xmu.rbac3.e2e.Rbac3E2eDualPlaneLauncher'],
    {
      cwd: centerDir,
      stdio: 'inherit',
      env: {
        ...env,
        APP_BACKEND_STRATEGY: strategy,
        RBAC_E2E_MVC_PORT: String(mvcPort),
        RBAC_E2E_REACTIVE_PORT: String(reactivePort),
      },
    },
  )

  let readyServer = null
  const shutdown = () => {
    if (readyServer) {
      try {
        readyServer.close()
      } catch {
        // ignore
      }
    }
    if (child.exitCode === null && !child.killed) {
      child.kill('SIGTERM')
    }
  }

  process.on('SIGINT', () => {
    shutdown()
    process.exit(0)
  })
  process.on('SIGTERM', () => {
    shutdown()
    process.exit(0)
  })
  process.on('exit', shutdown)

  await waitForPlanes(child)

  readyServer = http.createServer((_req, res) => {
    res.writeHead(200, { 'content-type': 'application/json' })
    res.end(JSON.stringify({ status: 'UP', strategy, mvcPort, reactivePort }))
  })
  readyServer.listen(readyPort, '127.0.0.1', () => {
    console.log(`[RBAC3-E2E-HEALTH] Ready probe listening on http://127.0.0.1:${readyPort}/ready`)
  })

  child.on('exit', code => {
    if (readyServer) readyServer.close()
    process.exit(code ?? 1)
  })
}

main().catch(err => {
  console.error(err)
  process.exit(1)
})
