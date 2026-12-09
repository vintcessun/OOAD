<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import SessionConflictRecoveryModal from '@/components/SessionConflictRecoveryModal.vue'
import {
  decodeMinimalJwtPayload,
  getRbac3Token,
  rbac3Chain2Api,
  Rbac3ApiError,
  setRbac3Token,
  utf8ByteLength,
  type ExternalCurrentIdentityVO,
  type ExternalDepartmentItemVO,
  type ExternalDepartmentUserVO,
  type ExternalLookupUserVO,
  type MongoSystemLogPageVO,
  type SessionActiveRolesVO,
} from '@/api/rbac3'

const loginForm = reactive({
  username: 'T1001',
  password: '',
  targetSystem: 'course-project-management',
  explicitRoleIdsCsv: '',
})

const pwdForm = reactive({ oldPassword: '', newPassword: '' })
const newPwdBytes = computed(() => utf8ByteLength(pwdForm.newPassword))

const rawToken = ref<string | null>(getRbac3Token())
const decodedJwt = computed(() => decodeMinimalJwtPayload(rawToken.value))
const showRecoveryModal = ref(false)

const feedback = ref('')
const errorBanner = ref('')

const identity = ref<ExternalCurrentIdentityVO | null>(null)
const apiPermissions = ref<string[]>([])
const sessionRoles = ref<SessionActiveRolesVO | null>(null)

const checkOpInput = ref('CR')
const checkOpResult = ref<{ operationId: string; allowed: boolean } | null>(null)
const checkUiInput = ref('MCOR')
const checkUiResult = ref<{ permission: string; allowed: boolean } | null>(null)

const departments = ref<ExternalDepartmentItemVO[]>([])
const deptKeyword = ref('')
const selectedDeptId = ref<number | null>(null)
const deptUsers = ref<ExternalDepartmentUserVO[]>([])
const userKeyword = ref('')
const lookupSubjectInput = ref('sso-mock-teacher')
const lookupUserResult = ref<ExternalLookupUserVO | null>(null)

const logFilter = reactive({
  logCategory: 'OPERATION' as 'OPERATION' | 'SECURITY',
  traceId: '',
  systemCode: '',
  eventType: '',
  outcome: '',
  minDurationMs: undefined as number | undefined,
})
const mongoLogs = ref<MongoSystemLogPageVO | null>(null)

function parseOptionalRoleIds(csv: string): number[] | undefined {
  const trimmed = csv.trim()
  if (!trimmed) return undefined
  return trimmed
    .split(',')
    .map(s => Number(s.trim()))
    .filter(n => Number.isInteger(n) && n > 0)
}

async function handleLogin(preset?: { username: string; password: string; system: string; rolesCsv?: string }) {
  if (preset) {
    loginForm.username = preset.username
    loginForm.password = preset.password
    loginForm.targetSystem = preset.system
    loginForm.explicitRoleIdsCsv = preset.rolesCsv ?? ''
  }
  errorBanner.value = ''
  feedback.value = ''
  try {
    const activeRoleIds = parseOptionalRoleIds(loginForm.explicitRoleIdsCsv)
    const res = await rbac3Chain2Api.login({
      username: loginForm.username,
      password: loginForm.password,
      systems: [loginForm.targetSystem],
      activeRoleIds,
    })
    setRbac3Token(res.accessToken)
    rawToken.value = res.accessToken
    feedback.value = `登录成功（tokenType=${res.tokenType}, expiresIn=${res.expiresIn}s），签发不含权限码的最小化 RS256 JWT`
    await refreshCurrentSessionState()
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code} (HTTP ${err.status}): ${err.message}` : '登录失败'
  }
}

async function refreshCurrentSessionState() {
  if (!getRbac3Token()) return
  try {
    const [me, apis, active] = await Promise.all([
      rbac3Chain2Api.getCurrentIdentity(),
      rbac3Chain2Api.listCurrentApiPermissions(),
      rbac3Chain2Api.getSessionActiveRoles(),
    ])
    identity.value = me
    apiPermissions.value = apis.operationIds
    sessionRoles.value = active
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '读取当前会话状态失败'
  }
}

async function handleLogout() {
  errorBanner.value = ''
  try {
    await rbac3Chain2Api.logout()
    setRbac3Token(null)
    rawToken.value = null
    identity.value = null
    apiPermissions.value = []
    sessionRoles.value = null
    feedback.value = '当前会话已撤销，令牌 jti 已写入 sys_token_revocation'
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '退出失败'
  }
}

async function handleChangePassword() {
  errorBanner.value = ''
  if (newPwdBytes.value > 72) {
    errorBanner.value = `INVALID_ARGUMENT: 新密码 UTF-8 字节长度（${newPwdBytes.value}）超过 BCrypt 72 字节上限`
    return
  }
  try {
    await rbac3Chain2Api.changeMyPassword(pwdForm.oldPassword, pwdForm.newPassword)
    setRbac3Token(null)
    rawToken.value = null
    identity.value = null
    feedback.value = '密码已更新并递增 tokenVersion，存量会话与作用域缓存已全部失效，请用新密码重新登录'
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '修改密码失败'
  }
}

async function handleCheckApiOperation() {
  errorBanner.value = ''
  try {
    checkOpResult.value = await rbac3Chain2Api.checkCurrentApiPermission(checkOpInput.value.trim())
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '检查 API 权限失败'
  }
}

async function handleCheckUiPermission() {
  errorBanner.value = ''
  try {
    checkUiResult.value = await rbac3Chain2Api.checkCurrentUiPermission(checkUiInput.value.trim())
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '检查 UI 权限失败'
  }
}

async function handleLoadDepartments(parentId: number | null = null) {
  errorBanner.value = ''
  try {
    const res = await rbac3Chain2Api.listEnabledDepartments({
      parentId,
      keyword: deptKeyword.value.trim() || undefined,
      page: 1,
      pageSize: 50,
    })
    departments.value = res.items
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '加载启用部门失败'
  }
}

async function handleSelectDepartment(deptId: number) {
  selectedDeptId.value = deptId
  errorBanner.value = ''
  try {
    const res = await rbac3Chain2Api.listEnabledDepartmentUsers(deptId, {
      keyword: userKeyword.value.trim() || undefined,
      page: 1,
      pageSize: 20,
    })
    deptUsers.value = res.items
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '加载部门用户失败'
  }
}

async function handleLookupSubject() {
  errorBanner.value = ''
  try {
    lookupUserResult.value = await rbac3Chain2Api.lookupUserBySubject(lookupSubjectInput.value.trim())
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '按 subject 查询用户失败'
  }
}

async function handleQueryMongoLogs() {
  errorBanner.value = ''
  try {
    const res = await rbac3Chain2Api.queryMongoSystemLogs({
      logCategory: logFilter.logCategory,
      traceId: logFilter.traceId.trim() || undefined,
      systemCode: logFilter.systemCode.trim() || undefined,
      eventType: logFilter.eventType.trim() || undefined,
      outcome: logFilter.outcome || undefined,
      minDurationMs: logFilter.minDurationMs,
      page: 1,
      pageSize: 20,
    })
    mongoLogs.value = res.data
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '查询 MongoDB 日志失败'
  }
}

function handleRecovered(updated: SessionActiveRolesVO) {
  sessionRoles.value = updated
  feedback.value = `会话角色已在线恢复（version=${updated.version}），有效权限已刷新`
  void refreshCurrentSessionState()
}

onMounted(() => {
  if (rawToken.value) void refreshCurrentSessionState()
})
</script>

<template>
  <div class="rbac3-page">
    <header class="rbac3-hero">
      <div>
        <h1>链路二：统一身份认证（BCrypt/AES-GCM/三表 HMAC）、动态冲突自救、高频鉴权目录（Spring Cache + WebFlux/R2DBC）与 MongoDB 日志</h1>
        <p>顶层无包裹 JSON 字节级兼容 <code>course-project-management</code> · 最小化 RS256 JWT 不含权限码 · 作用域版本化 Redis 快照</p>
      </div>
      <div>
        <RouterLink to="/rbac3/hierarchy-constraints" class="rbac3-link-pill">← 返回链路一：全局角色继承与 RBAC2 约束工作台</RouterLink>
      </div>
    </header>

    <div v-if="feedback" class="rbac3-ok-banner" role="status" data-testid="chain2-feedback">{{ feedback }}</div>
    <div v-if="errorBanner" class="rbac3-err-banner" role="alert" data-testid="chain2-error">{{ errorBanner }}</div>

    <!-- 面板 1：统一登录、最小化 JWT 审阅、改密（72 字节守卫）与 SES-01 会话角色切换 -->
    <section class="rbac3-card">
      <h2>1. 多系统统一认证、最小化 JWT 载荷审阅与会话动态冲突在线自救（ID-02 / ID-03 / SES-01）</h2>
      <div class="rbac3-inline-controls">
        <label>
          受众业务系统
          <select v-model="loginForm.targetSystem" data-testid="login-system-select">
            <option value="course-project-management">course-project-management（课程项目管理系统）</option>
            <option value="rbac-center">rbac-center（统一身份与权限中心）</option>
          </select>
        </label>
        <label>用户名 <input v-model="loginForm.username" data-testid="login-username" /></label>
        <label>密码 <input v-model="loginForm.password" type="password" placeholder="演示口令 Rbac3@2026" data-testid="login-password" /></label>
        <label>可选激活角色 ID <input v-model="loginForm.explicitRoleIdsCsv" placeholder="留空自动选定合法子集" style="width: 150px" /></label>
        <button type="button" class="rbac3-primary" data-testid="login-submit-btn" @click="handleLogin()">登录签发令牌</button>
        <button type="button" class="rbac3-secondary" @click="showRecoveryModal = true" data-testid="open-role-switcher-btn">
          切换会话激活角色 / 冲突自救
        </button>
        <button type="button" class="rbac3-danger-sm" :disabled="!rawToken" @click="handleLogout">退出当前会话</button>
      </div>

      <div class="rbac3-inline-controls">
        <span>快捷演示身份：</span>
        <button type="button" class="rbac3-secondary" @click="handleLogin({ username: 'T1001', password: 'Rbac3@2026', system: 'course-project-management' })">
          T1001 张院长（菱形继承汇聚课程系统权限 + UL）
        </button>
        <button type="button" class="rbac3-secondary" @click="handleLogin({ username: 'T1002', password: 'Rbac3@2026', system: 'course-project-management' })">
          T1002 李双岗老师（静态兼任 DSD 互斥双角色）
        </button>
        <button type="button" class="rbac3-secondary" @click="handleLogin({ username: 'admin', password: 'Rbac3@2026', system: 'rbac-center' })">
          admin 超级管理员（查看 MongoDB 运行与安全日志）
        </button>
      </div>

      <div class="rbac3-grid-2">
        <div class="rbac3-subbox">
          <h3>解码最小化 RS256 JWT Payload（核验绝不含 roles / permissions）</h3>
          <pre data-testid="jwt-payload-preview">{{ decodedJwt ? JSON.stringify(decodedJwt, null, 2) : '尚未登录' }}</pre>
        </div>
        <div class="rbac3-subbox">
          <h3>修改本人密码（UTF-8 72 字节防 BCrypt 截断守卫：当前 {{ newPwdBytes }} / 72 bytes）</h3>
          <div class="rbac3-inline-controls">
            <input v-model="pwdForm.oldPassword" type="password" placeholder="原密码" />
            <input v-model="pwdForm.newPassword" type="password" placeholder="新密码 (8-64字符, <=72字节)" data-testid="new-password-input" />
            <button type="button" class="rbac3-secondary" data-testid="change-pwd-btn" @click="handleChangePassword">更新密码并推进 tokenVersion</button>
          </div>
        </div>
      </div>
    </section>

    <div class="rbac3-grid-2">
      <!-- 面板 2：高频权限自检（对齐 course-project-mgt UnifiedIdentityClient） -->
      <section class="rbac3-card">
        <h2>2. 高频身份与操作权限查询（EXT-01 · FullPower 支持 WebFlux + R2DBC）</h2>
        <div v-if="identity" class="rbac3-subbox" data-testid="current-identity-box">
          <p><strong>主体 Subject：</strong><code>{{ identity.subject }}</code></p>
          <p><strong>有效角色闭包（roles）：</strong><code>{{ identity.roles.join(', ') || '[]（空/冲突）' }}</code></p>
          <p><strong>目标系统有效权限并集（EffectiveUI ∪ EffectiveAPI）：</strong><code>{{ identity.permissions.join(', ') || '[]' }}</code></p>
          <p><strong>获准后端 API operationIds：</strong><code>{{ apiPermissions.join(', ') || '[]' }}</code></p>
        </div>

        <div class="rbac3-inline-controls" style="margin-top: 10px">
          <label>检查后端 API operationId <input v-model="checkOpInput" style="width: 110px" data-testid="check-op-input" /></label>
          <button type="button" class="rbac3-primary" data-testid="check-op-btn" @click="handleCheckApiOperation">
            调用 /auth/api-permissions/{op}
          </button>
          <code v-if="checkOpResult" data-testid="check-op-echo">{{ JSON.stringify(checkOpResult) }}</code>
        </div>

        <div class="rbac3-inline-controls">
          <label>检查前端 UI 权限短码 <input v-model="checkUiInput" style="width: 110px" /></label>
          <button type="button" class="rbac3-secondary" @click="handleCheckUiPermission">
            调用 /auth/permissions/{perm}
          </button>
          <code v-if="checkUiResult">{{ JSON.stringify(checkUiResult) }}</code>
        </div>
      </section>

      <!-- 面板 3：外部启用组织部门树与 AES 解密用户检索（Spring Cache + WebFlux/R2DBC） -->
      <section class="rbac3-card">
        <h2>3. 启用组织部门树与活动用户身份解析（EXT-02 · Spring Cache + 行 HMAC + AES-GCM 解密）</h2>
        <div class="rbac3-inline-controls">
          <input v-model="deptKeyword" placeholder="部门编码或名称关键字" />
          <button type="button" class="rbac3-primary" data-testid="load-root-depts-btn" @click="handleLoadDepartments(null)">
            加载根部门 / 搜索
          </button>
        </div>

        <ul v-if="departments.length" class="rbac3-dept-list" data-testid="dept-list">
          <li v-for="dept in departments" :key="dept.id" class="rbac3-dept-item">
            <span><strong>{{ dept.name }}</strong>（<code>{{ dept.code }}</code>）</span>
            <div class="rbac3-actions-cell">
              <button v-if="dept.hasChildren" type="button" class="rbac3-secondary" @click="handleLoadDepartments(dept.id)">
                展开子部门
              </button>
              <button type="button" class="rbac3-primary" :data-testid="`select-dept-${dept.id}`" @click="handleSelectDepartment(dept.id)">
                查看活动成员
              </button>
            </div>
          </li>
        </ul>

        <div v-if="selectedDeptId !== null" class="rbac3-subbox" style="margin-top: 10px">
          <h4>部门 #{{ selectedDeptId }} 活动用户（AES-256-GCM 实时解密）：</h4>
          <ul data-testid="dept-users-list">
            <li v-for="u in deptUsers" :key="u.userId">
              <strong>{{ u.name }}</strong> · 工号/学号=<code>{{ u.no }}</code> · subject=<code>{{ u.userId }}</code>（{{ u.departmentName }}）
            </li>
          </ul>
        </div>

        <div class="rbac3-inline-controls" style="margin-top: 10px">
          <label>按 Subject 精确解析 <input v-model="lookupSubjectInput" data-testid="lookup-subject-input" /></label>
          <button type="button" class="rbac3-secondary" data-testid="lookup-subject-btn" @click="handleLookupSubject">
            GET /auth/users/{subject}
          </button>
          <code v-if="lookupUserResult" data-testid="lookup-subject-result">{{ JSON.stringify(lookupUserResult) }}</code>
        </div>
      </section>
    </div>

    <!-- 面板 4：Spring Data MongoDB 运行与安全完整性日志工作台 -->
    <section class="rbac3-card">
      <h2>4. Spring Data MongoDB 分层运行日志与安全完整性告警检索（LOG-01 · 需 rbac-center 管理令牌）</h2>
      <div class="rbac3-inline-controls">
        <label>
          日志集合
          <select v-model="logFilter.logCategory" data-testid="mongo-category-select">
            <option value="OPERATION">OPERATION（rbac_operation_logs 四层耗时）</option>
            <option value="SECURITY">SECURITY（rbac_security_logs 锁定与 HMAC 篡改告警）</option>
          </select>
        </label>
        <label>traceId <input v-model="logFilter.traceId" placeholder="精确 traceId" data-testid="mongo-trace-input" /></label>
        <label>systemCode <input v-model="logFilter.systemCode" placeholder="例如 rbac-center" /></label>
        <label v-if="logFilter.logCategory === 'SECURITY'">eventType <input v-model="logFilter.eventType" placeholder="例如 HMAC_TAMPER_DETECTED" /></label>
        <label v-else>
          outcome
          <select v-model="logFilter.outcome">
            <option value="">全部</option>
            <option value="OK">OK</option>
            <option value="CLIENT_ERROR">CLIENT_ERROR</option>
            <option value="SERVER_ERROR">SERVER_ERROR</option>
          </select>
        </label>
        <button type="button" class="rbac3-primary" data-testid="query-mongo-btn" @click="handleQueryMongoLogs">
          检索 MongoDB 日志
        </button>
      </div>

      <table v-if="mongoLogs" class="rbac3-table" data-testid="mongo-logs-table">
        <thead>
          <tr v-if="logFilter.logCategory === 'OPERATION'">
            <th>traceId</th>
            <th>范式 (backendStrategy)</th>
            <th>切面层级 (spanLayer)</th>
            <th>目标方法 / 路径</th>
            <th>耗时 (ms)</th>
            <th>结果 / HTTP 状态</th>
          </tr>
          <tr v-else>
            <th>traceId</th>
            <th>范式</th>
            <th>安全事件 (eventType)</th>
            <th>级别</th>
            <th>目标表 / 主键</th>
            <th>脱敏详情</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(item, idx) in mongoLogs.items" :key="idx">
            <template v-if="logFilter.logCategory === 'OPERATION'">
              <td><code>{{ item.traceId }}</code></td>
              <td><code>{{ item.backendStrategy }}</code></td>
              <td><code>{{ item.spanLayer }}</code></td>
              <td>{{ item.className }}.{{ item.methodName }} ({{ item.pathTemplate }})</td>
              <td>{{ item.durationMs }} ms</td>
              <td>{{ item.outcome }} ({{ item.httpStatus }})</td>
            </template>
            <template v-else>
              <td><code>{{ item.traceId }}</code></td>
              <td><code>{{ item.backendStrategy }}</code></td>
              <td><code>{{ item.eventType }}</code></td>
              <td><strong>{{ item.severity }}</strong></td>
              <td><code>{{ item.targetTable }}</code> ({{ item.targetKey }})</td>
              <td>{{ item.detail }}</td>
            </template>
          </tr>
        </tbody>
      </table>
    </section>

    <SessionConflictRecoveryModal v-model:show="showRecoveryModal" @recovered="handleRecovered" />
  </div>
</template>

<style scoped>
.rbac3-page { padding: 20px; max-width: 1400px; margin: 0 auto; display: flex; flex-direction: column; gap: 16px; color: #0f172a; }
.rbac3-hero { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; flex-wrap: wrap; }
.rbac3-hero h1 { font-size: 19px; margin: 0 0 6px; }
.rbac3-hero p { margin: 0; font-size: 13px; color: #475569; }
.rbac3-link-pill { background: #eff6ff; color: #1d4ed8; padding: 8px 14px; border-radius: 999px; text-decoration: none; font-size: 13px; font-weight: 600; }
.rbac3-card { background: #fff; border: 1px solid #e2e8f0; border-radius: 10px; padding: 16px; }
.rbac3-card h2 { font-size: 16px; margin: 0 0 12px; }
.rbac3-grid-2 { display: grid; grid-template-columns: repeat(auto-fit, minmax(500px, 1fr)); gap: 16px; }
.rbac3-subbox { background: #f8fafc; border: 1px solid #e2e8f0; border-radius: 8px; padding: 10px 12px; font-size: 13px; }
.rbac3-subbox h3, .rbac3-subbox h4 { margin: 0 0 8px; font-size: 13px; }
.rbac3-subbox pre { margin: 0; font-size: 12px; overflow-x: auto; }
.rbac3-inline-controls { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; margin-bottom: 10px; font-size: 13px; }
.rbac3-inline-controls input, .rbac3-inline-controls select { padding: 5px 8px; border: 1px solid #cbd5e1; border-radius: 6px; margin-left: 4px; }
.rbac3-ok-banner { background: #f0fdf4; border: 1px solid #bbf7d0; color: #166534; padding: 10px 14px; border-radius: 8px; font-size: 13px; }
.rbac3-err-banner { background: #fef2f2; border: 1px solid #fecaca; color: #991b1b; padding: 10px 14px; border-radius: 8px; font-size: 13px; }
.rbac3-dept-list { list-style: none; padding: 0; margin: 8px 0 0; display: flex; flex-direction: column; gap: 6px; }
.rbac3-dept-item { display: flex; justify-content: space-between; align-items: center; padding: 8px 10px; border: 1px solid #e2e8f0; border-radius: 6px; font-size: 13px; }
.rbac3-table { width: 100%; border-collapse: collapse; font-size: 13px; margin-top: 8px; }
.rbac3-table th, .rbac3-table td { border-bottom: 1px solid #e2e8f0; padding: 8px; text-align: left; }
.rbac3-primary { background: #2563eb; color: #fff; border: none; border-radius: 6px; padding: 6px 12px; cursor: pointer; }
.rbac3-secondary { background: #f1f5f9; color: #0f172a; border: 1px solid #cbd5e1; border-radius: 6px; padding: 5px 10px; cursor: pointer; }
.rbac3-danger-sm { background: #fee2e2; color: #991b1b; border: 1px solid #fca5a5; border-radius: 6px; padding: 5px 10px; cursor: pointer; }
.rbac3-actions-cell { display: flex; gap: 6px; }
</style>
