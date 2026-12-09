<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  getRbac3Token,
  rbac3Chain1Api,
  rbac3Chain2Api,
  Rbac3ApiError,
  setRbac3Token,
  type ConstraintRuleVO,
  type GlobalRoleHierarchyVO,
  type RoleSystemGrantViewVO,
  type SystemConstraintsViewVO,
} from '@/api/rbac3'

const PERM_LABELS: Record<string, string> = {
  ROLE_EDGE_ADD: '添加角色继承边',
  ROLE_EDGE_DEL: '移除角色继承边',
  ROLE_GRANT_SAVE: '保存角色系统赋权',
  CONSTRAINT_EDIT: '创建与启停约束规则',
  CONSTRAINT_DEL: '删除已停用约束',
}

const ELEVEN_SCOPES = [
  { scope: 'ROLE_HOLDER_COUNT', dimension: 'USER_ROLE' as const, kind: 'CARDINALITY' as const, label: '1. ROLE_HOLDER_COUNT（单角色持有人数上下限）' },
  { scope: 'USER_ROLE_COUNT', dimension: 'USER_ROLE' as const, kind: 'CARDINALITY' as const, label: '2. USER_ROLE_COUNT（单用户静态有效角色数）' },
  { scope: 'SESSION_ROLE_COUNT', dimension: 'USER_ROLE' as const, kind: 'CARDINALITY' as const, label: '3. SESSION_ROLE_COUNT（单会话激活直接角色数）' },
  { scope: 'SSD', dimension: 'USER_ROLE' as const, kind: 'MUTUAL_EXCLUSION' as const, label: '4. SSD（静态职责分离互斥）' },
  { scope: 'DSD', dimension: 'USER_ROLE' as const, kind: 'MUTUAL_EXCLUSION' as const, label: '5. DSD（动态会话职责分离互斥）' },
  { scope: 'STATIC_CO', dimension: 'USER_ROLE' as const, kind: 'CO_OCCURRENCE' as const, label: '6. STATIC_CO（静态角色持有共现）' },
  { scope: 'DYNAMIC_CO', dimension: 'USER_ROLE' as const, kind: 'CO_OCCURRENCE' as const, label: '7. DYNAMIC_CO（动态会话激活共现）' },
  { scope: 'ROLE_PERMISSION_COUNT', dimension: 'ROLE_PERMISSION' as const, kind: 'CARDINALITY' as const, label: '8. ROLE_PERMISSION_COUNT（单角色有效 UI 权限数）' },
  { scope: 'PERMISSION_ROLE_COUNT', dimension: 'ROLE_PERMISSION' as const, kind: 'CARDINALITY' as const, label: '9. PERMISSION_ROLE_COUNT（单 UI 权限授予角色数）' },
  { scope: 'UI_MUTUAL_EXCLUSION', dimension: 'ROLE_PERMISSION' as const, kind: 'MUTUAL_EXCLUSION' as const, label: '10. UI_MUTUAL_EXCLUSION（角色内 UI 权限互斥）' },
  { scope: 'UI_CO_OCCURRENCE', dimension: 'ROLE_PERMISSION' as const, kind: 'CO_OCCURRENCE' as const, label: '11. UI_CO_OCCURRENCE（角色内 UI 权限共现）' },
]

const loginForm = reactive({ username: 'admin', password: '' })
const currentSubject = ref('')
const currentPermissions = ref<Set<string>>(new Set())
const feedback = ref('')
const errorBanner = ref('')
const preconditionConflict = ref(false)
const lastTraceId = ref('')

const hierarchy = ref<GlobalRoleHierarchyVO>({ roles: [], edges: [] })
const edgeForm = reactive({ seniorRoleId: 0, juniorRoleId: 0 })

const selectedRoleId = ref<number>(0)
const selectedSystemCode = ref('course-project-management')
const grantView = ref<RoleSystemGrantViewVO | null>(null)
const currentEtag = ref('')
const checkedUiIds = ref<number[]>([])

const constraintView = ref<SystemConstraintsViewVO | null>(null)
const ruleForm = reactive({
  code: 'CUSTOM_DSD_RULE',
  name: '新建 RBAC2 约束规则',
  description: '通过统一多态注册表校验',
  scopeIndex: 4,
  minCount: null as number | null,
  maxCount: 1 as number | null,
  targetRoleId: null as number | null,
  memberRoleIdsCsv: '',
  antecedentRoleId: null as number | null,
  consequentRoleIdsCsv: '',
  targetUiResourceId: null as number | null,
  memberUiResourceIdsCsv: '',
  antecedentUiResourceId: null as number | null,
  consequentUiResourceIdsCsv: '',
})

const selectedScopeMeta = computed(() => ELEVEN_SCOPES[ruleForm.scopeIndex] ?? ELEVEN_SCOPES[0])

const roleNameById = computed(() => {
  const map = new Map<number, string>()
  for (const r of hierarchy.value.roles) map.set(r.id, `${r.name} (${r.code})`)
  return map
})

function hasPerm(code: string): boolean {
  return currentPermissions.value.has(code)
}

function permTooltip(code: string): string | undefined {
  if (hasPerm(code)) return undefined
  return `缺少「${PERM_LABELS[code] ?? code}」操作权限`
}

function parseCsvIds(csv: string): number[] {
  return csv
    .split(',')
    .map(s => Number(s.trim()))
    .filter(n => Number.isInteger(n) && n > 0)
}

async function signInCenter(presetUser?: string, presetPassword?: string) {
  if (presetUser) loginForm.username = presetUser
  if (presetPassword !== undefined) loginForm.password = presetPassword
  errorBanner.value = ''
  try {
    const res = await rbac3Chain2Api.login({
      username: loginForm.username,
      password: loginForm.password,
      systemCode: 'rbac-center',
    })
    setRbac3Token(res.accessToken)
    await refreshWorkspace()
    feedback.value = `已作为 ${currentSubject.value} 登录 rbac-center 管理平面`
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '登录失败'
  }
}

async function refreshWorkspace() {
  if (!getRbac3Token()) return
  errorBanner.value = ''
  try {
    const me = await rbac3Chain2Api.getCurrentIdentity()
    currentSubject.value = me.subject
    currentPermissions.value = new Set(me.permissions)
    const hierResp = await rbac3Chain1Api.getGlobalRoleHierarchy()
    hierarchy.value = hierResp.data
    lastTraceId.value = hierResp.traceId
    if (!selectedRoleId.value && hierarchy.value.roles.length > 0) {
      const dean = hierarchy.value.roles.find(r => r.code === 'COLLEGE_DEAN') ?? hierarchy.value.roles[0]
      selectedRoleId.value = dean.id
      edgeForm.seniorRoleId = hierarchy.value.roles[0]?.id ?? 0
      edgeForm.juniorRoleId = hierarchy.value.roles[1]?.id ?? 0
    }
    if (selectedRoleId.value) await loadRoleGrants()
    await loadConstraints()
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '工作台数据加载失败'
  }
}

async function loadRoleGrants() {
  if (!selectedRoleId.value) return
  preconditionConflict.value = false
  try {
    const res = await rbac3Chain1Api.getRoleSystemGrants(selectedRoleId.value, selectedSystemCode.value)
    grantView.value = res.view
    currentEtag.value = res.etag
    checkedUiIds.value = [...res.view.directUiResourceIds]
    lastTraceId.value = res.traceId
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '读取角色赋权树失败'
  }
}

async function loadConstraints() {
  try {
    const res = await rbac3Chain1Api.listSystemConstraints(selectedSystemCode.value)
    constraintView.value = res.data
    lastTraceId.value = res.traceId
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '读取系统约束失败'
  }
}

async function handleAddEdge() {
  errorBanner.value = ''
  try {
    const res = await rbac3Chain1Api.addRoleInheritanceEdge(edgeForm.seniorRoleId, edgeForm.juniorRoleId)
    hierarchy.value = res.data
    lastTraceId.value = res.traceId
    feedback.value = '已添加跨系统角色继承边，并增量推进上级祖先 closure_version'
    await loadRoleGrants()
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '添加继承边失败'
  }
}

async function handleRemoveEdge(seniorId: number, juniorId: number) {
  errorBanner.value = ''
  try {
    await rbac3Chain1Api.removeRoleInheritanceEdge(seniorId, juniorId)
    feedback.value = `已移除角色继承边 ${seniorId} -> ${juniorId}`
    await refreshWorkspace()
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '移除继承边失败'
  }
}

function toggleUiGrantNode(nodeId: number, nodeType: string) {
  if (nodeType === 'DIRECTORY') return
  const idx = checkedUiIds.value.indexOf(nodeId)
  if (idx >= 0) checkedUiIds.value.splice(idx, 1)
  else checkedUiIds.value.push(nodeId)
}

async function handleSaveRoleGrants() {
  if (!grantView.value) return
  errorBanner.value = ''
  preconditionConflict.value = false
  try {
    const res = await rbac3Chain1Api.replaceRoleSystemGrants(
      selectedRoleId.value,
      selectedSystemCode.value,
      currentEtag.value,
      checkedUiIds.value,
    )
    grantView.value = res.view
    currentEtag.value = res.etag
    checkedUiIds.value = [...res.view.directUiResourceIds]
    lastTraceId.value = res.traceId
    feedback.value = `赋权已保存（新 ETag=${res.etag}），已逐行重签 sys_role_ui_resource HMAC-SHA256`
  } catch (err) {
    if (err instanceof Rbac3ApiError && err.status === 412) {
      preconditionConflict.value = true
      errorBanner.value = `${err.code}: ${err.message}`
      return
    }
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '保存角色赋权失败'
  }
}

async function handleToggleSwitch(category: string, currentEnabled: boolean) {
  if (!constraintView.value) return
  errorBanner.value = ''
  try {
    await rbac3Chain1Api.toggleSystemConstraintSwitch(
      constraintView.value.systemId,
      category,
      !currentEnabled,
      0,
    )
    await loadConstraints()
    feedback.value = `已切换约束类别开关 ${category} -> ${!currentEnabled ? '开启' : '关闭'}`
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '切换约束开关失败'
  }
}

async function handleCreateConstraint() {
  const meta = selectedScopeMeta.value
  errorBanner.value = ''
  try {
    await rbac3Chain1Api.createConstraintRule(selectedSystemCode.value, {
      code: ruleForm.code.trim(),
      name: ruleForm.name.trim(),
      description: ruleForm.description,
      dimension: meta.dimension,
      kind: meta.kind,
      scope: meta.scope,
      minCount: ruleForm.minCount,
      maxCount: ruleForm.maxCount,
      targetRoleId: ruleForm.targetRoleId,
      memberRoleIds: parseCsvIds(ruleForm.memberRoleIdsCsv),
      antecedentRoleId: ruleForm.antecedentRoleId,
      consequentRoleIds: parseCsvIds(ruleForm.consequentRoleIdsCsv),
      targetUiResourceId: ruleForm.targetUiResourceId,
      memberUiResourceIds: parseCsvIds(ruleForm.memberUiResourceIdsCsv),
      antecedentUiResourceId: ruleForm.antecedentUiResourceId,
      consequentUiResourceIds: parseCsvIds(ruleForm.consequentUiResourceIdsCsv),
    })
    feedback.value = `已创建约束规则 ${ruleForm.code}（${meta.scope}）`
    await loadConstraints()
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '创建约束规则失败'
  }
}

async function handleToggleRuleStatus(rule: ConstraintRuleVO) {
  errorBanner.value = ''
  const nextStatus = rule.enabled ? 'DISABLED' : 'ENABLED'
  try {
    await rbac3Chain1Api.changeConstraintRuleStatus(rule.id, nextStatus, rule.version)
    feedback.value = `约束规则 ${rule.code} 已切换为 ${nextStatus}`
    await loadConstraints()
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '变更约束状态失败'
  }
}

async function handleDeleteRule(rule: ConstraintRuleVO) {
  errorBanner.value = ''
  try {
    await rbac3Chain1Api.deleteDisabledConstraintRule(rule.id)
    feedback.value = `已删除停用态约束规则 ${rule.code}`
    await loadConstraints()
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '删除约束规则失败'
  }
}

onMounted(() => {
  if (getRbac3Token()) void refreshWorkspace()
})
</script>

<template>
  <div class="rbac3-page">
    <header class="rbac3-hero">
      <div>
        <h1>链路一：全局跨系统角色继承 DAG、多系统 If-Match UI 赋权与 RBAC2 六类（11 种 scope）约束工作台</h1>
        <p>三范式共享同一契约（<code>structured</code> / <code>ddd</code> / <code>fullpower</code>）· 编译期 <code>CloneFactory</code> · 关系行 <code>HMAC-SHA256</code> · 增量 <code>closure_version</code></p>
      </div>
      <div class="rbac3-nav-links">
        <RouterLink to="/rbac3/session-authz" class="rbac3-link-pill">前往链路二：统一认证、动态冲突自救与 MongoDB 日志 →</RouterLink>
      </div>
    </header>

    <section class="rbac3-card rbac3-auth-bar">
      <div class="rbac3-inline-controls">
        <label>管理账号 <input v-model="loginForm.username" data-testid="chain1-username" /></label>
        <label>密码 <input v-model="loginForm.password" type="password" placeholder="默认演示密码 Rbac3@2026" data-testid="chain1-password" /></label>
        <button type="button" class="rbac3-primary" data-testid="chain1-login-btn" @click="signInCenter()">登录 rbac-center</button>
        <button type="button" class="rbac3-secondary" @click="signInCenter('admin', 'Rbac3@2026')">一键超管（全按钮权限）</button>
        <button type="button" class="rbac3-secondary" @click="signInCenter('T1001', 'Rbac3@2026')">一键张院长（只读查看，按钮禁用提示）</button>
      </div>
      <div v-if="currentSubject" class="rbac3-meta-line">
        <span>当前主体：<code>{{ currentSubject }}</code></span>
        <span>最新 <code>X-Trace-Id</code>：<code>{{ lastTraceId || '-' }}</code></span>
      </div>
    </section>

    <div v-if="feedback" class="rbac3-ok-banner" role="status" data-testid="chain1-feedback">{{ feedback }}</div>
    <div v-if="errorBanner" class="rbac3-err-banner" role="alert" data-testid="chain1-error">
      <span>{{ errorBanner }}</span>
      <button
        v-if="preconditionConflict"
        type="button"
        class="rbac3-reload-btn"
        data-testid="reload-etag-btn"
        @click="loadRoleGrants"
      >
        412 并发版本过时：重新拉取最新 ETag 与授权树
      </button>
    </div>

    <div class="rbac3-grid-2">
      <!-- 面板 1：全局跨系统角色继承 DAG -->
      <section class="rbac3-card">
        <h2>1. 全局跨系统角色继承有向无环图（ROLE-03）</h2>
        <div class="rbac3-inline-controls">
          <label>
            上级角色（senior）
            <select v-model.number="edgeForm.seniorRoleId" data-testid="senior-role-select">
              <option v-for="r in hierarchy.roles" :key="r.id" :value="r.id">{{ r.name }} ({{ r.code }})</option>
            </select>
          </label>
          <label>
            下级被继承角色（junior）
            <select v-model.number="edgeForm.juniorRoleId" data-testid="junior-role-select">
              <option v-for="r in hierarchy.roles" :key="r.id" :value="r.id">{{ r.name }} ({{ r.code }})</option>
            </select>
          </label>
          <button
            type="button"
            class="rbac3-primary"
            data-testid="add-edge-btn"
            :disabled="!hasPerm('ROLE_EDGE_ADD')"
            :title="permTooltip('ROLE_EDGE_ADD')"
            @click="handleAddEdge"
          >
            添加继承边
          </button>
        </div>

        <table class="rbac3-table" data-testid="hierarchy-edges-table">
          <thead>
            <tr>
              <th>上级角色（Senior）</th>
              <th>下级角色（Junior）</th>
              <th>有效传递</th>
              <th>独立移除操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="edge in hierarchy.edges" :key="`${edge.seniorRoleId}-${edge.juniorRoleId}`">
              <td>{{ roleNameById.get(edge.seniorRoleId) ?? edge.seniorRoleId }}</td>
              <td>{{ roleNameById.get(edge.juniorRoleId) ?? edge.juniorRoleId }}</td>
              <td>{{ edge.effective ? '生效中' : '被停用节点阻断' }}</td>
              <td>
                <button
                  type="button"
                  class="rbac3-danger-sm"
                  :data-testid="`remove-edge-${edge.seniorRoleId}-${edge.juniorRoleId}`"
                  :disabled="!hasPerm('ROLE_EDGE_DEL')"
                  :title="permTooltip('ROLE_EDGE_DEL')"
                  @click="handleRemoveEdge(edge.seniorRoleId, edge.juniorRoleId)"
                >
                  移除继承边
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </section>

      <!-- 面板 2：多系统 ETag / If-Match UI 树赋权与多路径菱形继承溯源 -->
      <section class="rbac3-card">
        <h2>2. 角色多系统 UI 菜单/按钮赋权与 API 自动推导（ROLE-02）</h2>
        <div class="rbac3-inline-controls">
          <label>
            目标角色
            <select v-model.number="selectedRoleId" data-testid="grant-role-select" @change="loadRoleGrants">
              <option v-for="r in hierarchy.roles" :key="r.id" :value="r.id">
                {{ r.name }} ({{ r.code }} · closureVer={{ r.closureVersion }})
              </option>
            </select>
          </label>
          <label>
            目标业务系统
            <select
              v-model="selectedSystemCode"
              data-testid="grant-system-select"
              @change="() => { loadRoleGrants(); loadConstraints() }"
            >
              <option value="course-project-management">课程项目管理系统 (course-project-management)</option>
              <option value="rbac-center">统一身份与权限中心 (rbac-center)</option>
            </select>
          </label>
          <button
            type="button"
            class="rbac3-primary"
            data-testid="save-grants-btn"
            :disabled="!grantView || !hasPerm('ROLE_GRANT_SAVE')"
            :title="permTooltip('ROLE_GRANT_SAVE')"
            @click="handleSaveRoleGrants"
          >
            携带 If-Match 保存直接赋权
          </button>
        </div>

        <div v-if="grantView" class="rbac3-grant-box">
          <div class="rbac3-etag-bar">
            <span>当前 <code>If-Match</code> 强校验 ETag：<code data-testid="current-etag">{{ currentEtag }}</code></span>
            <span>自动推导受控 API（<code>EffectiveAPI</code>）：<code>{{ grantView.derivedApiOperationIds.join(', ') || '无' }}</code></span>
          </div>

          <ul class="rbac3-ui-tree" data-testid="ui-grant-tree">
            <li v-for="node in grantView.uiTreeNodes" :key="node.id" class="rbac3-ui-node">
              <label :class="{ 'is-directory': node.type === 'DIRECTORY' }">
                <input
                  type="checkbox"
                  :disabled="node.type === 'DIRECTORY'"
                  :checked="checkedUiIds.includes(node.id)"
                  :data-testid="`ui-checkbox-${node.code}`"
                  @change="toggleUiGrantNode(node.id, node.type)"
                />
                <span class="rbac3-badge">{{ node.type }}</span>
                <strong>{{ node.labelZh }}</strong>
                <code>{{ node.code }}</code>
                <span v-if="node.type === 'DIRECTORY'" class="rbac3-hint-tag">结构容器不可直接勾选</span>
                <span v-if="node.protectedCore" class="rbac3-core-tag">核心受保护</span>
              </label>
              <div v-if="node.provenanceRolePaths.length" class="rbac3-provenance" :data-testid="`provenance-${node.code}`">
                生效路径（共 {{ node.provenanceRolePaths.length }} 条）：
                <span v-for="(path, idx) in node.provenanceRolePaths" :key="idx" class="rbac3-path-chip">
                  {{ path.join(' → ') }}
                </span>
              </div>
            </li>
          </ul>
        </div>
      </section>
    </div>

    <!-- 面板 3：RBAC2 双维度六类开关与 11 种 scope 策略管理 -->
    <section v-if="constraintView" class="rbac3-card">
      <h2>3. RBAC2 双维度六类开关与 11 种 Scope 多态约束管理（CON-01 / CON-02 / ID-01，满足开闭原则 OCP）</h2>

      <div class="rbac3-switches-row" data-testid="category-switches">
        <button
          v-for="(enabled, category) in constraintView.categorySwitches"
          :key="category"
          type="button"
          class="rbac3-switch-chip"
          :class="{ active: enabled }"
          :disabled="!hasPerm('CONSTRAINT_EDIT')"
          :title="permTooltip('CONSTRAINT_EDIT')"
          @click="handleToggleSwitch(String(category), Boolean(enabled))"
        >
          {{ category }}：{{ enabled ? '已开启' : '已关闭' }}
        </button>
      </div>

      <div class="rbac3-rule-creator">
        <h3>新建约束规则（覆盖全部 11 种 Scope）</h3>
        <div class="rbac3-inline-controls">
          <label>
            子作用域 Scope
            <select v-model.number="ruleForm.scopeIndex" data-testid="constraint-scope-select">
              <option v-for="(item, index) in ELEVEN_SCOPES" :key="item.scope" :value="index">{{ item.label }}</option>
            </select>
          </label>
          <label>规则编码 <input v-model="ruleForm.code" data-testid="constraint-code-input" /></label>
          <label>中文名称 <input v-model="ruleForm.name" data-testid="constraint-name-input" /></label>
          <label>minCount <input v-model.number="ruleForm.minCount" type="number" style="width: 80px" /></label>
          <label>maxCount <input v-model.number="ruleForm.maxCount" type="number" style="width: 80px" data-testid="constraint-max-input" /></label>
        </div>

        <div class="rbac3-inline-controls">
          <label v-if="['ROLE_HOLDER_COUNT'].includes(selectedScopeMeta.scope)">
            目标角色 ID <input v-model.number="ruleForm.targetRoleId" type="number" />
          </label>
          <label v-if="['SSD', 'DSD'].includes(selectedScopeMeta.scope)">
            互斥成员角色 ID（逗号分隔）<input v-model="ruleForm.memberRoleIdsCsv" placeholder="例如 3,6" data-testid="member-roles-input" />
          </label>
          <label v-if="['STATIC_CO', 'DYNAMIC_CO'].includes(selectedScopeMeta.scope)">
            前提角色 ID <input v-model.number="ruleForm.antecedentRoleId" type="number" />
          </label>
          <label v-if="['STATIC_CO', 'DYNAMIC_CO'].includes(selectedScopeMeta.scope)">
            共现目标角色 ID（逗号分隔）<input v-model="ruleForm.consequentRoleIdsCsv" />
          </label>
          <label v-if="['PERMISSION_ROLE_COUNT'].includes(selectedScopeMeta.scope)">
            目标 UI 节点 ID <input v-model.number="ruleForm.targetUiResourceId" type="number" />
          </label>
          <label v-if="['UI_MUTUAL_EXCLUSION'].includes(selectedScopeMeta.scope)">
            互斥 UI 节点 ID（逗号分隔）<input v-model="ruleForm.memberUiResourceIdsCsv" />
          </label>
          <label v-if="['UI_CO_OCCURRENCE'].includes(selectedScopeMeta.scope)">
            前提 UI 节点 ID <input v-model.number="ruleForm.antecedentUiResourceId" type="number" />
          </label>
          <label v-if="['UI_CO_OCCURRENCE'].includes(selectedScopeMeta.scope)">
            绑定目标 UI 节点 ID（逗号分隔）<input v-model="ruleForm.consequentUiResourceIdsCsv" />
          </label>
          <button
            type="button"
            class="rbac3-primary"
            data-testid="create-constraint-btn"
            :disabled="!hasPerm('CONSTRAINT_EDIT')"
            :title="permTooltip('CONSTRAINT_EDIT')"
            @click="handleCreateConstraint"
          >
            创建并校验存量合规
          </button>
        </div>
      </div>

      <table class="rbac3-table" data-testid="constraints-table">
        <thead>
          <tr>
            <th>规则编码 / 名称</th>
            <th>维度 × 类别 × Scope</th>
            <th>阈值参数</th>
            <th>状态（version）</th>
            <th>生命周期操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="rule in constraintView.rules" :key="rule.id">
            <td><strong>{{ rule.name }}</strong>（<code>{{ rule.code }}</code>）</td>
            <td><code>{{ rule.dimension }}</code> · <code>{{ rule.kind }}</code> · <code>{{ rule.scope }}</code></td>
            <td>min={{ rule.minCount ?? '-' }} / max={{ rule.maxCount ?? '-' }}</td>
            <td>{{ rule.enabled ? 'ENABLED' : 'DISABLED' }}（v{{ rule.version }}）</td>
            <td class="rbac3-actions-cell">
              <button
                type="button"
                class="rbac3-secondary"
                :data-testid="`toggle-rule-${rule.code}`"
                :disabled="!hasPerm('CONSTRAINT_EDIT')"
                :title="permTooltip('CONSTRAINT_EDIT')"
                @click="handleToggleRuleStatus(rule)"
              >
                {{ rule.enabled ? '停用' : '启用' }}
              </button>
              <button
                type="button"
                class="rbac3-danger-sm"
                :data-testid="`delete-rule-${rule.code}`"
                :disabled="rule.enabled || !hasPerm('CONSTRAINT_DEL')"
                :title="!hasPerm('CONSTRAINT_DEL') ? permTooltip('CONSTRAINT_DEL') : (rule.enabled ? '须先停用规则才允许删除' : undefined)"
                @click="handleDeleteRule(rule)"
              >
                删除停用规则
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </section>
  </div>
</template>

<style scoped>
.rbac3-page { padding: 20px; max-width: 1400px; margin: 0 auto; display: flex; flex-direction: column; gap: 16px; color: #0f172a; }
.rbac3-hero { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; flex-wrap: wrap; }
.rbac3-hero h1 { font-size: 20px; margin: 0 0 6px; }
.rbac3-hero p { margin: 0; font-size: 13px; color: #475569; }
.rbac3-link-pill { background: #eff6ff; color: #1d4ed8; padding: 8px 14px; border-radius: 999px; text-decoration: none; font-size: 13px; font-weight: 600; }
.rbac3-card { background: #fff; border: 1px solid #e2e8f0; border-radius: 10px; padding: 16px; }
.rbac3-card h2 { font-size: 16px; margin: 0 0 12px; }
.rbac3-grid-2 { display: grid; grid-template-columns: repeat(auto-fit, minmax(520px, 1fr)); gap: 16px; }
.rbac3-inline-controls { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; margin-bottom: 10px; font-size: 13px; }
.rbac3-inline-controls input, .rbac3-inline-controls select { padding: 5px 8px; border: 1px solid #cbd5e1; border-radius: 6px; margin-left: 4px; }
.rbac3-meta-line, .rbac3-etag-bar { display: flex; gap: 18px; flex-wrap: wrap; font-size: 12px; color: #475569; background: #f8fafc; padding: 8px 10px; border-radius: 6px; }
.rbac3-ok-banner { background: #f0fdf4; border: 1px solid #bbf7d0; color: #166534; padding: 10px 14px; border-radius: 8px; font-size: 13px; }
.rbac3-err-banner { background: #fef2f2; border: 1px solid #fecaca; color: #991b1b; padding: 10px 14px; border-radius: 8px; font-size: 13px; display: flex; justify-content: space-between; align-items: center; gap: 12px; }
.rbac3-reload-btn { background: #b91c1c; color: #fff; border: none; border-radius: 6px; padding: 6px 12px; cursor: pointer; }
.rbac3-table { width: 100%; border-collapse: collapse; font-size: 13px; margin-top: 8px; }
.rbac3-table th, .rbac3-table td { border-bottom: 1px solid #e2e8f0; padding: 8px; text-align: left; }
.rbac3-ui-tree { list-style: none; padding: 0; margin: 10px 0 0; display: flex; flex-direction: column; gap: 8px; max-height: 360px; overflow-y: auto; }
.rbac3-ui-node { border: 1px solid #e2e8f0; border-radius: 6px; padding: 8px 10px; font-size: 13px; }
.rbac3-badge { background: #e2e8f0; padding: 2px 6px; border-radius: 4px; font-size: 11px; margin: 0 6px; }
.rbac3-hint-tag { color: #64748b; font-size: 11px; margin-left: 8px; }
.rbac3-core-tag { background: #fef3c7; color: #92400e; padding: 2px 6px; border-radius: 4px; font-size: 11px; margin-left: 8px; }
.rbac3-provenance { margin-top: 5px; font-size: 12px; color: #334155; }
.rbac3-path-chip { background: #eff6ff; color: #1e40af; padding: 2px 8px; border-radius: 999px; margin-right: 6px; display: inline-block; }
.rbac3-switches-row { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 14px; }
.rbac3-switch-chip { border: 1px solid #cbd5e1; background: #f8fafc; padding: 6px 10px; border-radius: 6px; font-size: 12px; cursor: pointer; }
.rbac3-switch-chip.active { background: #dcfce7; border-color: #86efac; color: #166534; font-weight: 600; }
.rbac3-rule-creator { background: #f8fafc; padding: 12px; border-radius: 8px; margin-bottom: 12px; }
.rbac3-rule-creator h3 { margin: 0 0 8px; font-size: 14px; }
.rbac3-primary { background: #2563eb; color: #fff; border: none; border-radius: 6px; padding: 6px 12px; cursor: pointer; }
.rbac3-primary:disabled, .rbac3-secondary:disabled, .rbac3-danger-sm:disabled, .rbac3-switch-chip:disabled { opacity: 0.45; cursor: not-allowed; }
.rbac3-secondary { background: #f1f5f9; color: #0f172a; border: 1px solid #cbd5e1; border-radius: 6px; padding: 5px 10px; cursor: pointer; }
.rbac3-danger-sm { background: #fee2e2; color: #991b1b; border: 1px solid #fca5a5; border-radius: 6px; padding: 4px 10px; cursor: pointer; }
.rbac3-actions-cell { display: flex; gap: 6px; }
</style>
