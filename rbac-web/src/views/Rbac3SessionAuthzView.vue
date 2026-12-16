<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { NButton, NTag } from 'naive-ui'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import Rbac3Shell from '@/components/Rbac3Shell.vue'
import SessionConflictRecoveryModal from '@/components/SessionConflictRecoveryModal.vue'
import {
  decodeMinimalJwtPayload,
  getRbac3Token,
  rbac3Chain2Api,
  Rbac3ApiError,
  setRbac3Token,
  utf8ByteLength,
  type AuthorizationEvaluationVO,
  type AuthorizationExplanationVO,
  type ExternalCurrentIdentityVO,
  type ExternalDepartmentItemVO,
  type ExternalDepartmentUserVO,
  type ExternalLookupUserVO,
  type MongoSystemLogPageVO,
  type SessionActiveRolesVO,
} from '@/api/rbac3'

const showLocalPresets = import.meta.env.DEV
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

const simForm = reactive({
  systemCode: 'course-project-management',
  userId: 2,
  simulatedRolesCsv: '',
  apiOperationId: 'CR',
  uiPermissionCode: '',
})
const simEvalResult = ref<AuthorizationEvaluationVO | null>(null)
const simExplainResult = ref<AuthorizationExplanationVO | null>(null)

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
    feedback.value = `登录成功（有效期 ${res.expiresIn} 秒）`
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
    feedback.value = '已退出当前会话'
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
    feedback.value = '密码已更新，原会话已失效，请使用新密码重新登录'
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '修改密码失败'
  }
}

async function handleCheckApiOperation() {
  errorBanner.value = ''
  try {
    checkOpResult.value = await rbac3Chain2Api.checkCurrentApiPermission(checkOpInput.value.trim())
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '检查接口权限失败'
  }
}

async function handleCheckUiPermission() {
  errorBanner.value = ''
  try {
    checkUiResult.value = await rbac3Chain2Api.checkCurrentUiPermission(checkUiInput.value.trim())
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '检查界面权限失败'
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
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '加载部门列表失败'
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
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '加载部门成员失败'
  }
}

async function handleLookupSubject() {
  errorBanner.value = ''
  try {
    lookupUserResult.value = await rbac3Chain2Api.lookupUserBySubject(lookupSubjectInput.value.trim())
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '查询用户信息失败'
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
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '查询系统日志失败'
  }
}

function buildSimulationPayload() {
  const simulatedActiveRoleIds = parseOptionalRoleIds(simForm.simulatedRolesCsv)
  return {
    systemCode: simForm.systemCode,
    userId: Number(simForm.userId),
    simulatedActiveRoleIds,
    apiOperationId: simForm.apiOperationId.trim() || undefined,
    uiPermissionCode: simForm.uiPermissionCode.trim() || undefined,
  }
}

async function handleRunSimulationCheck() {
  errorBanner.value = ''
  try {
    const res = await rbac3Chain2Api.evaluateAuthorization(buildSimulationPayload())
    simEvalResult.value = res.data
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '模拟鉴权检查失败'
  }
}

async function handleRunSimulationExplain() {
  errorBanner.value = ''
  try {
    const res = await rbac3Chain2Api.explainAuthorization(buildSimulationPayload())
    simExplainResult.value = res.data
    simEvalResult.value = {
      allowed: res.data.allowed,
      reason: res.data.reason,
      traceId: res.data.traceId,
    }
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '鉴权路径解释失败'
  }
}

function handleRecovered(updated: SessionActiveRolesVO) {
  sessionRoles.value = updated
  feedback.value = `已更新当前会话激活角色（版本 v${updated.version}）`
  void refreshCurrentSessionState()
}

onMounted(() => {
  if (rawToken.value) void refreshCurrentSessionState()
})
</script>

<template>
  <Rbac3Shell group="身份与日志" title="会话鉴权与日志" :subject="identity?.subject">
    <PageHeader
      title="会话鉴权与运行日志"
      description="验证统一身份登录、会话激活角色切换、组织成员目录与系统运行日志。"
    >
      <template #actions>
        <RouterLink to="/rbac3/hierarchy-constraints">
          <NButton>← 角色继承与约束</NButton>
        </RouterLink>
      </template>
    </PageHeader>

    <Notice v-if="feedback" type="success" data-testid="chain2-feedback">{{ feedback }}</Notice>
    <Notice v-if="errorBanner" type="error" urgent data-testid="chain2-error">{{ errorBanner }}</Notice>

    <!-- 1. 会话登录与令牌 -->
    <section class="surface">
      <div class="padded panel-header">
        <div class="section-heading">
          <h2>统一身份登录与会话控制</h2>
          <div class="row-actions">
            <NButton size="small" data-testid="open-role-switcher-btn" @click="showRecoveryModal = true">
              切换激活角色
            </NButton>
            <NButton size="small" :disabled="!rawToken" @click="handleLogout">退出登录</NButton>
          </div>
        </div>
        <p class="help-text">按业务系统登录签发最小化身份令牌，并支持在当前会话内动态切换激活角色子集。</p>
      </div>

      <div class="toolbar panel-toolbar">
        <div class="field wide">
          <label for="login-sys">目标业务系统</label>
          <select id="login-sys" v-model="loginForm.targetSystem" data-testid="login-system-select">
            <option value="course-project-management">课程项目管理系统</option>
            <option value="rbac-center">统一身份与权限中心</option>
          </select>
        </div>
        <div class="field">
          <label for="login-user">用户名</label>
          <input id="login-user" v-model="loginForm.username" data-testid="login-username" />
        </div>
        <div class="field">
          <label for="login-pwd">登录密码</label>
          <input
            id="login-pwd"
            v-model="loginForm.password"
            type="password"
            placeholder="输入登录密码"
            data-testid="login-password"
          />
        </div>
        <div class="field">
          <label for="login-roles">激活角色 ID（可选）</label>
          <input id="login-roles" v-model="loginForm.explicitRoleIdsCsv" placeholder="留空自动分配" />
        </div>
        <NButton type="primary" data-testid="login-submit-btn" @click="handleLogin()">登录</NButton>

        <div v-if="showLocalPresets" class="preset-group">
          <span class="help-text">演示账号：</span>
          <NButton
            size="small"
            @click="handleLogin({ username: 'T1001', password: 'Rbac3@2026', system: 'course-project-management' })"
          >
            张院长
          </NButton>
          <NButton
            size="small"
            @click="handleLogin({ username: 'T1002', password: 'Rbac3@2026', system: 'course-project-management' })"
          >
            李老师（双岗互斥）
          </NButton>
          <NButton
            size="small"
            @click="handleLogin({ username: 'admin', password: 'Rbac3@2026', system: 'rbac-center' })"
          >
            系统管理员
          </NButton>
        </div>
      </div>

      <div class="padded subcard-grid">
        <div class="subcard">
          <div class="section-heading subcard-head">
            <h3>当前令牌载荷</h3>
            <NTag size="small" :bordered="false">RS256</NTag>
          </div>
          <pre class="jwt-box" data-testid="jwt-payload-preview">{{ decodedJwt ? JSON.stringify(decodedJwt, null, 2) : '尚未登录' }}</pre>
        </div>

        <div class="subcard">
          <div class="section-heading subcard-head">
            <h3>修改登录密码</h3>
            <NTag size="small" :type="newPwdBytes > 72 ? 'error' : 'default'" :bordered="false">
              {{ newPwdBytes }} / 72 字节
            </NTag>
          </div>
          <div class="pwd-fields">
            <div class="field">
              <label for="old-pwd">原密码</label>
              <input id="old-pwd" v-model="pwdForm.oldPassword" type="password" placeholder="输入原密码" />
            </div>
            <div class="field">
              <label for="new-pwd">新密码</label>
              <input
                id="new-pwd"
                v-model="pwdForm.newPassword"
                type="password"
                placeholder="8-64 字符，不超过 72 字节"
                data-testid="new-password-input"
              />
            </div>
            <div class="dialog-actions">
              <NButton data-testid="change-pwd-btn" @click="handleChangePassword">更新密码</NButton>
            </div>
          </div>
        </div>
      </div>
    </section>

    <div class="workspace-columns">
      <!-- 2. 当前权限与接口核验 -->
      <section class="surface padded">
        <div class="section-heading">
          <h2>当前权限与鉴权核验</h2>
          <NTag v-if="identity" size="small" type="success" :bordered="false">会话在线</NTag>
        </div>

        <dl v-if="identity" class="description-grid" data-testid="current-identity-box">
          <div>
            <dt>用户主体</dt>
            <dd><code>{{ identity.subject }}</code></dd>
          </div>
          <div>
            <dt>生效角色闭包</dt>
            <dd>
              <div class="tag-wrap">
                <NTag v-for="r in identity.roles" :key="r" size="small" :bordered="false">{{ r }}</NTag>
                <span v-if="!identity.roles.length" class="muted">无生效角色</span>
              </div>
            </dd>
          </div>
          <div>
            <dt>有效权限集合</dt>
            <dd class="tech-value"><code>{{ identity.permissions.join(', ') || '-' }}</code></dd>
          </div>
          <div>
            <dt>获准接口操作码</dt>
            <dd class="tech-value"><code>{{ apiPermissions.join(', ') || '-' }}</code></dd>
          </div>
        </dl>
        <div v-else class="read-state">请先登录以查看当前会话权限快照</div>

        <div class="verify-stack">
          <div class="verify-row">
            <div class="field">
              <label for="op-code">接口操作码核验</label>
              <input id="op-code" v-model="checkOpInput" data-testid="check-op-input" placeholder="如 CR" />
            </div>
            <NButton type="primary" data-testid="check-op-btn" @click="handleCheckApiOperation">核验接口权限</NButton>
            <code v-if="checkOpResult" class="echo-pill" data-testid="check-op-echo">{{ JSON.stringify(checkOpResult) }}</code>
          </div>

          <div class="verify-row">
            <div class="field">
              <label for="ui-code">界面权限码核验</label>
              <input id="ui-code" v-model="checkUiInput" placeholder="如 MCOR" />
            </div>
            <NButton @click="handleCheckUiPermission">核验界面权限</NButton>
            <code v-if="checkUiResult" class="echo-pill">{{ JSON.stringify(checkUiResult) }}</code>
          </div>
        </div>
      </section>

      <!-- 3. 组织部门与成员目录 -->
      <section class="surface padded">
        <div class="section-heading">
          <h2>组织部门与成员目录</h2>
        </div>

        <div class="verify-row">
          <div class="field" style="flex: 1">
            <label for="dept-kw">部门查询</label>
            <input id="dept-kw" v-model="deptKeyword" placeholder="按部门编码或名称筛选" />
          </div>
          <NButton type="primary" data-testid="load-root-depts-btn" @click="handleLoadDepartments(null)">
            加载部门
          </NButton>
        </div>

        <ul v-if="departments.length" class="compact-list dept-list" data-testid="dept-list">
          <li v-for="dept in departments" :key="dept.id">
            <div>
              <strong>{{ dept.name }}</strong>
              <span class="tech-value"> <code>{{ dept.code }}</code></span>
            </div>
            <div class="row-actions">
              <NButton v-if="dept.hasChildren" size="small" @click="handleLoadDepartments(dept.id)">
                查看下级
              </NButton>
              <NButton
                size="small"
                type="primary"
                secondary
                :data-testid="`select-dept-${dept.id}`"
                @click="handleSelectDepartment(dept.id)"
              >
                查看成员
              </NButton>
            </div>
          </li>
        </ul>

        <div v-if="selectedDeptId !== null" class="member-panel">
          <div class="summary-label">部门成员列表</div>
          <ul class="member-list" data-testid="dept-users-list">
            <li v-if="!deptUsers.length" class="muted">该部门暂无启用成员</li>
            <li v-for="u in deptUsers" :key="u.userId">
              <strong>{{ u.name }}</strong>
              <span class="tech-value"><code>{{ u.no }}</code> · <code>{{ u.userId }}</code></span>
              <span class="muted">{{ u.departmentName }}</span>
            </li>
          </ul>
        </div>

        <div class="verify-row subject-lookup">
          <div class="field" style="flex: 1">
            <label for="sub-lookup">按用户标识查询</label>
            <input id="sub-lookup" v-model="lookupSubjectInput" data-testid="lookup-subject-input" />
          </div>
          <NButton data-testid="lookup-subject-btn" @click="handleLookupSubject">查询用户</NButton>
          <code v-if="lookupUserResult" class="echo-pill" data-testid="lookup-subject-result">{{ JSON.stringify(lookupUserResult) }}</code>
        </div>
      </section>
    </div>

    <!-- 4. 无状态鉴权模拟检查与五步决策路径解释（AUTHZ-01） -->
    <section class="surface">
      <div class="padded panel-header">
        <div class="section-heading">
          <h2>鉴权模拟检查与五步决策路径解释</h2>
          <NTag size="small" :bordered="false">AUTHZ-01 · 零会话副作用</NTag>
        </div>
        <p class="help-text">
          在不改动任何真实在线会话版本与已激活角色的前提下，对指定用户与候选直接激活角色执行模拟检查（FullPower 下由 WebFlux + R2DBC 非阻塞承载）与五阶段决策路径解释。
        </p>
      </div>

      <div class="toolbar panel-toolbar">
        <div class="field wide">
          <label for="sim-sys">目标业务系统</label>
          <select id="sim-sys" v-model="simForm.systemCode" data-testid="sim-system-select">
            <option value="course-project-management">课程项目管理系统</option>
            <option value="rbac-center">统一身份与权限中心</option>
          </select>
        </div>
        <div class="field">
          <label for="sim-uid">被查用户 ID</label>
          <input id="sim-uid" v-model.number="simForm.userId" type="number" min="1" data-testid="sim-user-id" />
        </div>
        <div class="field">
          <label for="sim-roles">模拟激活角色 ID（可选）</label>
          <input id="sim-roles" v-model="simForm.simulatedRolesCsv" placeholder="如 3,6（留空取全部直接启用角色）" data-testid="sim-roles-input" />
        </div>
        <div class="field">
          <label for="sim-op">目标接口操作码</label>
          <input id="sim-op" v-model="simForm.apiOperationId" placeholder="如 CR" data-testid="sim-api-op-input" />
        </div>
        <div class="field">
          <label for="sim-ui">目标界面权限码（可选）</label>
          <input id="sim-ui" v-model="simForm.uiPermissionCode" placeholder="如 MCOR" data-testid="sim-ui-code-input" />
        </div>
        <NButton type="primary" data-testid="run-authz-eval-btn" @click="handleRunSimulationCheck">模拟鉴权检查</NButton>
        <NButton data-testid="run-authz-explain-btn" @click="handleRunSimulationExplain">五步决策路径解释</NButton>
      </div>

      <div v-if="simEvalResult" class="padded" data-testid="sim-eval-summary">
        <div class="verify-row">
          <NTag :type="simEvalResult.allowed ? 'success' : 'error'" :bordered="false">
            {{ simEvalResult.allowed ? '允许放行 (ALLOWED)' : '拒绝访问 (DENIED)' }}
          </NTag>
          <span>{{ simEvalResult.reason }}</span>
          <code class="echo-pill">traceId={{ simEvalResult.traceId }}</code>
        </div>
      </div>

      <div v-if="simExplainResult" class="padded sim-steps-box" data-testid="sim-explain-steps">
        <div class="summary-label">
          五阶段决策轨迹（有效角色闭包：{{ simExplainResult.effectiveRoleCodes.join(', ') || '空' }} ·
          命中映射：{{ simExplainResult.matchedUiToApiMappings.join('; ') || '无' }}）
        </div>
        <ul class="compact-list">
          <li v-for="step in simExplainResult.decisionSteps" :key="step.stepCode">
            <div>
              <strong>{{ step.stepTitle }}</strong>
              <span class="muted"> · {{ step.detail }}</span>
            </div>
            <NTag size="small" :type="step.passed ? 'success' : 'error'" :bordered="false">
              {{ step.passed ? '通过' : '阻断' }}
            </NTag>
          </li>
        </ul>
      </div>
    </section>

    <!-- 5. 系统运行与安全日志 -->
    <section class="surface">
      <div class="padded panel-header">
        <div class="section-heading">
          <h2>系统运行与安全日志</h2>
        </div>
        <p class="help-text">检索分层调用耗时记录与数据完整性安全告警（需权限中心管理员身份）。</p>
      </div>

      <div class="toolbar panel-toolbar">
        <div class="field wide">
          <label for="log-cat">日志类别</label>
          <select id="log-cat" v-model="logFilter.logCategory" data-testid="mongo-category-select">
            <option value="OPERATION">运行耗时日志</option>
            <option value="SECURITY">安全与完整性告警</option>
          </select>
        </div>
        <div class="field">
          <label for="log-trace">追踪编号</label>
          <input id="log-trace" v-model="logFilter.traceId" placeholder="输入 TraceId" data-testid="mongo-trace-input" />
        </div>
        <div class="field">
          <label for="log-sys">系统编码</label>
          <input id="log-sys" v-model="logFilter.systemCode" placeholder="如 rbac-center" />
        </div>
        <div v-if="logFilter.logCategory === 'SECURITY'" class="field">
          <label for="log-evt">事件类型</label>
          <input id="log-evt" v-model="logFilter.eventType" placeholder="如 HMAC_TAMPER_DETECTED" />
        </div>
        <div v-else class="field">
          <label for="log-out">执行结果</label>
          <select id="log-out" v-model="logFilter.outcome">
            <option value="">全部</option>
            <option value="OK">正常 (OK)</option>
            <option value="CLIENT_ERROR">客户端拒绝</option>
            <option value="SERVER_ERROR">服务端异常</option>
          </select>
        </div>
        <NButton type="primary" data-testid="query-mongo-btn" @click="handleQueryMongoLogs">查询日志</NButton>
      </div>

      <div v-if="mongoLogs" class="table-scroll">
        <table class="data-table" data-testid="mongo-logs-table">
          <thead>
            <tr v-if="logFilter.logCategory === 'OPERATION'">
              <th>追踪编号</th>
              <th>架构模式</th>
              <th>调用层级</th>
              <th>方法与路径</th>
              <th>耗时</th>
              <th>状态</th>
            </tr>
            <tr v-else>
              <th>追踪编号</th>
              <th>架构模式</th>
              <th>安全事件</th>
              <th>级别</th>
              <th>目标对象</th>
              <th>说明</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="!mongoLogs.items.length">
              <td colspan="6" class="empty-cell">未检索到符合条件的日志记录</td>
            </tr>
            <tr v-for="(item, idx) in mongoLogs.items" :key="idx">
              <template v-if="logFilter.logCategory === 'OPERATION'">
                <td><code>{{ item.traceId }}</code></td>
                <td><NTag size="small" :bordered="false">{{ item.backendStrategy }}</NTag></td>
                <td><code>{{ item.spanLayer }}</code></td>
                <td>
                  <div class="row-title">{{ item.className }}.{{ item.methodName }}</div>
                  <div class="tech-value"><code>{{ item.pathTemplate }}</code></div>
                </td>
                <td class="one-line">{{ item.durationMs }} ms</td>
                <td class="one-line">
                  <NTag size="small" :type="item.outcome === 'OK' ? 'success' : 'warning'" :bordered="false">
                    {{ item.outcome }} ({{ item.httpStatus }})
                  </NTag>
                </td>
              </template>
              <template v-else>
                <td><code>{{ item.traceId }}</code></td>
                <td><NTag size="small" :bordered="false">{{ item.backendStrategy }}</NTag></td>
                <td><code>{{ item.eventType }}</code></td>
                <td>
                  <NTag size="small" type="error" :bordered="false">{{ item.severity }}</NTag>
                </td>
                <td><code>{{ item.targetTable }}</code> ({{ item.targetKey }})</td>
                <td>{{ item.detail }}</td>
              </template>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <SessionConflictRecoveryModal v-model:show="showRecoveryModal" @recovered="handleRecovered" />
  </Rbac3Shell>
</template>

<style scoped>
.panel-header {
  padding-bottom: 12px;
  border-bottom: 1px solid var(--line);
}
.panel-header .section-heading {
  padding: 0 0 4px;
}
.panel-toolbar {
  border-bottom: 1px solid var(--line);
  background: #fafbfd;
}
.preset-group {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
  flex-wrap: wrap;
}
.subcard-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(360px, 100%), 1fr));
  gap: 16px;
}
.subcard {
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: #fafbfd;
}
.subcard-head {
  padding: 0 0 10px;
}
.jwt-box {
  margin: 0;
  min-height: 112px;
  font-size: 12px;
}
.pwd-fields {
  display: grid;
  gap: 10px;
}
.workspace-columns {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(460px, 100%), 1fr));
  gap: 16px;
  margin-top: 16px;
  align-items: start;
}
.workspace-columns > .surface {
  margin-top: 0;
}
.tag-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.verify-stack {
  display: grid;
  gap: 12px;
  margin-top: 14px;
  padding-top: 14px;
  border-top: 1px solid var(--line);
}
.verify-row {
  display: flex;
  align-items: end;
  flex-wrap: wrap;
  gap: 10px;
}
.echo-pill {
  padding: 6px 10px;
  border-radius: 6px;
  background: var(--soft);
  font-size: 12px;
}
.dept-list {
  margin-top: 12px;
}
.member-panel {
  margin-top: 12px;
  padding: 12px 14px;
  border-radius: 8px;
  background: var(--soft);
}
.summary-label {
  font-size: 12px;
  font-weight: 650;
  color: var(--muted);
  margin-bottom: 6px;
}
.member-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 6px;
}
.member-list li {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 10px;
}
.subject-lookup {
  margin-top: 14px;
  padding-top: 14px;
  border-top: 1px solid var(--line);
}
.empty-cell {
  text-align: center;
  color: var(--muted);
  padding: 22px !important;
}
</style>
