<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { NButton, NTag } from 'naive-ui'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import Rbac3Shell from '@/components/Rbac3Shell.vue'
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

const CATEGORY_LABELS: Record<string, string> = {
  USER_ROLE_CARDINALITY: '用户角色基数',
  USER_ROLE_MUTUAL_EXCLUSION: '用户角色互斥',
  USER_ROLE_CO_OCCURRENCE: '用户角色共现',
  ROLE_PERMISSION_CARDINALITY: '角色权限基数',
  ROLE_PERMISSION_MUTUAL_EXCLUSION: '角色权限互斥',
  ROLE_PERMISSION_CO_OCCURRENCE: '角色权限共现',
}

const NODE_TYPE_LABELS: Record<string, string> = {
  DIRECTORY: '目录',
  MENU: '菜单',
  BUTTON: '按钮',
}

const ELEVEN_SCOPES = [
  { scope: 'ROLE_HOLDER_COUNT', dimension: 'USER_ROLE' as const, kind: 'CARDINALITY' as const, label: '单角色持有人数限额 (ROLE_HOLDER_COUNT)' },
  { scope: 'USER_ROLE_COUNT', dimension: 'USER_ROLE' as const, kind: 'CARDINALITY' as const, label: '单用户静态角色数限额 (USER_ROLE_COUNT)' },
  { scope: 'SESSION_ROLE_COUNT', dimension: 'USER_ROLE' as const, kind: 'CARDINALITY' as const, label: '单会话激活角色数限额 (SESSION_ROLE_COUNT)' },
  { scope: 'SSD', dimension: 'USER_ROLE' as const, kind: 'MUTUAL_EXCLUSION' as const, label: '静态职责分离互斥 (SSD)' },
  { scope: 'DSD', dimension: 'USER_ROLE' as const, kind: 'MUTUAL_EXCLUSION' as const, label: '动态会话职责分离 (DSD)' },
  { scope: 'STATIC_CO', dimension: 'USER_ROLE' as const, kind: 'CO_OCCURRENCE' as const, label: '静态角色持有共现 (STATIC_CO)' },
  { scope: 'DYNAMIC_CO', dimension: 'USER_ROLE' as const, kind: 'CO_OCCURRENCE' as const, label: '动态会话激活共现 (DYNAMIC_CO)' },
  { scope: 'ROLE_PERMISSION_COUNT', dimension: 'ROLE_PERMISSION' as const, kind: 'CARDINALITY' as const, label: '单角色界面权限数限额 (ROLE_PERMISSION_COUNT)' },
  { scope: 'PERMISSION_ROLE_COUNT', dimension: 'ROLE_PERMISSION' as const, kind: 'CARDINALITY' as const, label: '单权限授予角色数限额 (PERMISSION_ROLE_COUNT)' },
  { scope: 'UI_MUTUAL_EXCLUSION', dimension: 'ROLE_PERMISSION' as const, kind: 'MUTUAL_EXCLUSION' as const, label: '角色内界面权限互斥 (UI_MUTUAL_EXCLUSION)' },
  { scope: 'UI_CO_OCCURRENCE', dimension: 'ROLE_PERMISSION' as const, kind: 'CO_OCCURRENCE' as const, label: '角色内界面权限共现 (UI_CO_OCCURRENCE)' },
]

const showLocalPresets = import.meta.env.DEV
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
  name: '新建访问约束规则',
  description: '',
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

const roleById = computed(() => {
  const map = new Map<number, { name: string; code: string }>()
  for (const r of hierarchy.value.roles) map.set(r.id, { name: r.name, code: r.code })
  return map
})

function hasPerm(code: string): boolean {
  return currentPermissions.value.has(code)
}

function permTooltip(code: string): string | undefined {
  if (hasPerm(code)) return undefined
  return `缺少「${PERM_LABELS[code] ?? code}」操作权限`
}

function categoryLabel(category: string): string {
  return CATEGORY_LABELS[category] ?? category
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
    feedback.value = `已登录权限中心（当前身份：${currentSubject.value}）`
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
    feedback.value = '已添加角色继承关系'
    await loadRoleGrants()
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '添加继承关系失败'
  }
}

async function handleRemoveEdge(seniorId: number, juniorId: number) {
  errorBanner.value = ''
  try {
    await rbac3Chain1Api.removeRoleInheritanceEdge(seniorId, juniorId)
    feedback.value = '已移除角色继承关系'
    await refreshWorkspace()
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '移除继承关系失败'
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
    feedback.value = `角色界面授权已保存（版本 ${res.etag}）`
  } catch (err) {
    if (err instanceof Rbac3ApiError && err.status === 412) {
      preconditionConflict.value = true
      errorBanner.value = `${err.code}: ${err.message}`
      return
    }
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '保存角色授权失败'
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
    feedback.value = `${categoryLabel(category)}已${!currentEnabled ? '开启' : '关闭'}`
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
    feedback.value = `已创建约束规则「${ruleForm.name}」`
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
    feedback.value = `约束规则「${rule.name}」已${rule.enabled ? '停用' : '启用'}`
    await loadConstraints()
  } catch (err) {
    errorBanner.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '变更约束状态失败'
  }
}

async function handleDeleteRule(rule: ConstraintRuleVO) {
  errorBanner.value = ''
  try {
    await rbac3Chain1Api.deleteDisabledConstraintRule(rule.id)
    feedback.value = `已删除约束规则「${rule.name}」`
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
  <Rbac3Shell group="角色与授权" title="角色继承与约束" :subject="currentSubject" :trace-id="lastTraceId">
    <PageHeader
      title="角色继承与访问约束"
      description="管理跨系统角色继承关系、界面菜单与按钮授权及访问控制约束规则。"
    >
      <template #actions>
        <RouterLink to="/rbac3/session-authz">
          <NButton>会话鉴权与日志 →</NButton>
        </RouterLink>
      </template>
    </PageHeader>

    <section class="surface">
      <div class="toolbar auth-toolbar">
        <div class="field">
          <label for="c1-user">管理账号</label>
          <input id="c1-user" v-model="loginForm.username" data-testid="chain1-username" placeholder="输入用户名" />
        </div>
        <div class="field">
          <label for="c1-pwd">登录密码</label>
          <input
            id="c1-pwd"
            v-model="loginForm.password"
            type="password"
            placeholder="输入登录密码"
            data-testid="chain1-password"
          />
        </div>
        <NButton type="primary" data-testid="chain1-login-btn" @click="signInCenter()">登录</NButton>
        <div v-if="showLocalPresets" class="preset-group">
          <span class="help-text">演示账号：</span>
          <NButton size="small" @click="signInCenter('admin', 'Rbac3@2026')">系统管理员</NButton>
          <NButton size="small" @click="signInCenter('T1001', 'Rbac3@2026')">教学院长（只读）</NButton>
        </div>
      </div>
    </section>

    <Notice v-if="feedback" type="success" data-testid="chain1-feedback">{{ feedback }}</Notice>
    <Notice v-if="errorBanner" type="error" urgent data-testid="chain1-error">
      <div class="error-row">
        <span>{{ errorBanner }}</span>
        <NButton
          v-if="preconditionConflict"
          size="small"
          type="error"
          data-testid="reload-etag-btn"
          @click="loadRoleGrants"
        >
          重新加载最新授权版本
        </NButton>
      </div>
    </Notice>

    <div class="workspace-columns">
      <!-- 1. 角色继承关系 -->
      <section class="surface">
        <div class="padded panel-header">
          <div class="section-heading">
            <h2>角色继承关系</h2>
            <NTag size="small" :bordered="false">{{ hierarchy.edges.length }} 条关系</NTag>
          </div>
          <p class="help-text">高级角色自动继承下级角色在各业务系统的有效权限。</p>
        </div>

        <div class="toolbar panel-toolbar">
          <div class="field wide">
            <label for="senior-role">高级角色</label>
            <select id="senior-role" v-model.number="edgeForm.seniorRoleId" data-testid="senior-role-select">
              <option v-for="r in hierarchy.roles" :key="r.id" :value="r.id">{{ r.name }}（{{ r.code }}）</option>
            </select>
          </div>
          <div class="field wide">
            <label for="junior-role">被继承角色</label>
            <select id="junior-role" v-model.number="edgeForm.juniorRoleId" data-testid="junior-role-select">
              <option v-for="r in hierarchy.roles" :key="r.id" :value="r.id">{{ r.name }}（{{ r.code }}）</option>
            </select>
          </div>
          <button
            type="button"
            class="action-btn action-btn-primary"
            data-testid="add-edge-btn"
            :disabled="!hasPerm('ROLE_EDGE_ADD')"
            :title="permTooltip('ROLE_EDGE_ADD')"
            @click="handleAddEdge"
          >
            添加关系
          </button>
        </div>

        <div class="table-scroll">
          <table class="data-table" data-testid="hierarchy-edges-table">
            <thead>
              <tr>
                <th>高级角色</th>
                <th>被继承角色</th>
                <th>传递状态</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="!hierarchy.edges.length">
                <td colspan="4" class="empty-cell">暂无继承关系，请先登录或添加角色关系</td>
              </tr>
              <tr v-for="edge in hierarchy.edges" :key="`${edge.seniorRoleId}-${edge.juniorRoleId}`">
                <td>
                  <div class="row-title">{{ roleById.get(edge.seniorRoleId)?.name ?? `#${edge.seniorRoleId}` }}</div>
                  <div class="tech-value"><code>{{ roleById.get(edge.seniorRoleId)?.code ?? edge.seniorRoleId }}</code></div>
                </td>
                <td>
                  <div class="row-title">{{ roleById.get(edge.juniorRoleId)?.name ?? `#${edge.juniorRoleId}` }}</div>
                  <div class="tech-value"><code>{{ roleById.get(edge.juniorRoleId)?.code ?? edge.juniorRoleId }}</code></div>
                </td>
                <td class="one-line">
                  <NTag size="small" :type="edge.effective ? 'success' : 'warning'" :bordered="false">
                    {{ edge.effective ? '生效中' : '路径中断' }}
                  </NTag>
                </td>
                <td class="row-actions">
                  <button
                    type="button"
                    class="action-btn action-btn-ghost"
                    :data-testid="`remove-edge-${edge.seniorRoleId}-${edge.juniorRoleId}`"
                    :disabled="!hasPerm('ROLE_EDGE_DEL')"
                    :title="permTooltip('ROLE_EDGE_DEL')"
                    @click="handleRemoveEdge(edge.seniorRoleId, edge.juniorRoleId)"
                  >
                    移除
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <!-- 2. 界面资源授权 -->
      <section class="surface">
        <div class="padded panel-header">
          <div class="section-heading">
            <h2>界面资源授权</h2>
            <span v-if="currentEtag" class="tech-value">
              <span>版本</span>
              <code data-testid="current-etag">{{ currentEtag }}</code>
            </span>
          </div>
          <p class="help-text">勾选角色直接拥有的菜单与按钮，后端接口访问权限将按映射关系自动推导。</p>
        </div>

        <div class="toolbar panel-toolbar">
          <div class="field wide">
            <label for="grant-role">目标角色</label>
            <select id="grant-role" v-model.number="selectedRoleId" data-testid="grant-role-select" @change="loadRoleGrants">
              <option v-for="r in hierarchy.roles" :key="r.id" :value="r.id">{{ r.name }}（{{ r.code }}）</option>
            </select>
          </div>
          <div class="field wide">
            <label for="grant-system">业务系统</label>
            <select
              id="grant-system"
              v-model="selectedSystemCode"
              data-testid="grant-system-select"
              @change="() => { loadRoleGrants(); loadConstraints() }"
            >
              <option value="course-project-management">课程项目管理系统</option>
              <option value="rbac-center">统一身份与权限中心</option>
            </select>
          </div>
          <button
            type="button"
            class="action-btn action-btn-primary"
            data-testid="save-grants-btn"
            :disabled="!grantView || !hasPerm('ROLE_GRANT_SAVE')"
            :title="permTooltip('ROLE_GRANT_SAVE')"
            @click="handleSaveRoleGrants"
          >
            保存授权
          </button>
        </div>

        <div v-if="grantView" class="padded grant-body">
          <div class="derived-bar">
            <span class="derived-label">自动关联接口</span>
            <template v-if="grantView.derivedApiOperationIds.length">
              <NTag v-for="op in grantView.derivedApiOperationIds" :key="op" size="small" type="info" :bordered="false">
                {{ op }}
              </NTag>
            </template>
            <span v-else class="help-text">暂无关联接口</span>
          </div>

          <ul class="ui-resource-list" data-testid="ui-grant-tree">
            <li v-for="node in grantView.uiTreeNodes" :key="node.id" class="ui-resource-item">
              <label class="ui-resource-row" :class="{ 'is-directory': node.type === 'DIRECTORY' }">
                <input
                  type="checkbox"
                  :disabled="node.type === 'DIRECTORY'"
                  :checked="checkedUiIds.includes(node.id)"
                  :data-testid="`ui-checkbox-${node.code}`"
                  @change="toggleUiGrantNode(node.id, node.type)"
                />
                <NTag size="small" :bordered="false" :type="node.type === 'BUTTON' ? 'info' : 'default'">
                  {{ NODE_TYPE_LABELS[node.type] ?? node.type }}
                </NTag>
                <strong>{{ node.labelZh }}</strong>
                <span class="tech-value"><code>{{ node.code }}</code></span>
                <span v-if="node.type === 'DIRECTORY'" class="help-text">目录容器不可直接勾选</span>
                <NTag v-if="node.protectedCore" size="small" type="warning" :bordered="false">核心保护</NTag>
              </label>

              <div v-if="node.provenanceRolePaths.length" class="provenance-row" :data-testid="`provenance-${node.code}`">
                <span class="help-text">继承路径（{{ node.provenanceRolePaths.length }}）：</span>
                <span v-for="(path, idx) in node.provenanceRolePaths" :key="idx" class="path-pill">
                  {{ path.join(' → ') }}
                </span>
              </div>
            </li>
          </ul>
        </div>
        <div v-else class="read-state">登录后选择目标角色查看界面资源授权</div>
      </section>
    </div>

    <!-- 3. 访问约束规则 -->
    <section v-if="constraintView" class="surface">
      <div class="padded panel-header">
        <div class="section-heading">
          <h2>访问约束规则</h2>
          <NTag size="small" :bordered="false">{{ constraintView.systemName }}</NTag>
        </div>
        <p class="help-text">按系统维度管理类别开关及基数、职责分离互斥与共现规则。</p>
      </div>

      <div class="padded switch-section">
        <div class="category-grid" data-testid="category-switches">
          <button
            v-for="(enabled, category) in constraintView.categorySwitches"
            :key="category"
            type="button"
            class="category-card"
            :class="{ 'is-enabled': enabled }"
            :disabled="!hasPerm('CONSTRAINT_EDIT')"
            :title="permTooltip('CONSTRAINT_EDIT')"
            @click="handleToggleSwitch(String(category), Boolean(enabled))"
          >
            <div>
              <div class="category-title">{{ categoryLabel(String(category)) }}</div>
              <div class="tech-value"><code>{{ category }}</code></div>
            </div>
            <NTag size="small" :type="enabled ? 'success' : 'default'" :bordered="false">
              {{ enabled ? '已开启' : '已关闭' }}
            </NTag>
          </button>
        </div>

        <div class="creator-card">
          <h3>新建约束规则</h3>
          <div class="toolbar creator-toolbar">
            <div class="field scope-field">
              <label for="con-scope">约束类型</label>
              <select id="con-scope" v-model.number="ruleForm.scopeIndex" data-testid="constraint-scope-select">
                <option v-for="(item, index) in ELEVEN_SCOPES" :key="item.scope" :value="index">{{ item.label }}</option>
              </select>
            </div>
            <div class="field">
              <label for="con-code">规则编码</label>
              <input id="con-code" v-model="ruleForm.code" data-testid="constraint-code-input" />
            </div>
            <div class="field">
              <label for="con-name">规则名称</label>
              <input id="con-name" v-model="ruleForm.name" data-testid="constraint-name-input" />
            </div>
            <div class="field small-field">
              <label for="con-min">下限</label>
              <input id="con-min" v-model.number="ruleForm.minCount" type="number" placeholder="可选" />
            </div>
            <div class="field small-field">
              <label for="con-max">上限</label>
              <input id="con-max" v-model.number="ruleForm.maxCount" type="number" data-testid="constraint-max-input" />
            </div>

            <div v-if="['ROLE_HOLDER_COUNT'].includes(selectedScopeMeta.scope)" class="field">
              <label>目标角色 ID</label>
              <input v-model.number="ruleForm.targetRoleId" type="number" />
            </div>
            <div v-if="['SSD', 'DSD'].includes(selectedScopeMeta.scope)" class="field">
              <label>互斥角色 ID（逗号分隔）</label>
              <input v-model="ruleForm.memberRoleIdsCsv" placeholder="如 3, 6" data-testid="member-roles-input" />
            </div>
            <div v-if="['STATIC_CO', 'DYNAMIC_CO'].includes(selectedScopeMeta.scope)" class="field">
              <label>前提角色 ID</label>
              <input v-model.number="ruleForm.antecedentRoleId" type="number" />
            </div>
            <div v-if="['STATIC_CO', 'DYNAMIC_CO'].includes(selectedScopeMeta.scope)" class="field">
              <label>共现角色 ID（逗号分隔）</label>
              <input v-model="ruleForm.consequentRoleIdsCsv" placeholder="如 2, 4" />
            </div>
            <div v-if="['PERMISSION_ROLE_COUNT'].includes(selectedScopeMeta.scope)" class="field">
              <label>目标资源 ID</label>
              <input v-model.number="ruleForm.targetUiResourceId" type="number" />
            </div>
            <div v-if="['UI_MUTUAL_EXCLUSION'].includes(selectedScopeMeta.scope)" class="field">
              <label>互斥资源 ID（逗号分隔）</label>
              <input v-model="ruleForm.memberUiResourceIdsCsv" />
            </div>
            <div v-if="['UI_CO_OCCURRENCE'].includes(selectedScopeMeta.scope)" class="field">
              <label>前提资源 ID</label>
              <input v-model.number="ruleForm.antecedentUiResourceId" type="number" />
            </div>
            <div v-if="['UI_CO_OCCURRENCE'].includes(selectedScopeMeta.scope)" class="field">
              <label>绑定资源 ID（逗号分隔）</label>
              <input v-model="ruleForm.consequentUiResourceIdsCsv" />
            </div>

            <button
              type="button"
              class="action-btn action-btn-primary"
              data-testid="create-constraint-btn"
              :disabled="!hasPerm('CONSTRAINT_EDIT')"
              :title="permTooltip('CONSTRAINT_EDIT')"
              @click="handleCreateConstraint"
            >
              新建规则
            </button>
          </div>
        </div>
      </div>

      <div class="table-scroll">
        <table class="data-table" data-testid="constraints-table">
          <thead>
            <tr>
              <th>规则名称</th>
              <th>约束类型</th>
              <th>阈值</th>
              <th>状态</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="!constraintView.rules.length">
              <td colspan="5" class="empty-cell">当前系统暂无约束规则</td>
            </tr>
            <tr v-for="rule in constraintView.rules" :key="rule.id">
              <td>
                <div class="row-title">{{ rule.name }}</div>
                <div class="tech-value"><code>{{ rule.code }}</code></div>
              </td>
              <td>
                <NTag size="small" :bordered="false">{{ rule.scope }}</NTag>
                <div class="tech-value"><code>{{ rule.dimension }} · {{ rule.kind }}</code></div>
              </td>
              <td class="one-line">
                下限 {{ rule.minCount ?? '-' }} / 上限 {{ rule.maxCount ?? '-' }}
              </td>
              <td class="one-line">
                <NTag size="small" :type="rule.enabled ? 'success' : 'default'" :bordered="false">
                  {{ rule.enabled ? '已启用' : '已停用' }}
                </NTag>
                <span class="tech-value"> v{{ rule.version }}</span>
              </td>
              <td class="row-actions">
                <button
                  type="button"
                  class="action-btn action-btn-ghost"
                  :data-testid="`toggle-rule-${rule.code}`"
                  :disabled="!hasPerm('CONSTRAINT_EDIT')"
                  :title="permTooltip('CONSTRAINT_EDIT')"
                  @click="handleToggleRuleStatus(rule)"
                >
                  {{ rule.enabled ? '停用' : '启用' }}
                </button>
                <button
                  type="button"
                  class="action-btn action-btn-danger"
                  :data-testid="`delete-rule-${rule.code}`"
                  :disabled="rule.enabled || !hasPerm('CONSTRAINT_DEL')"
                  :title="!hasPerm('CONSTRAINT_DEL') ? permTooltip('CONSTRAINT_DEL') : (rule.enabled ? '须先停用规则才允许删除' : undefined)"
                  @click="handleDeleteRule(rule)"
                >
                  删除
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </Rbac3Shell>
</template>

<style scoped>
.auth-toolbar {
  justify-content: flex-start;
}
.preset-group {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
  flex-wrap: wrap;
}
.error-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.workspace-columns {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(480px, 100%), 1fr));
  gap: 16px;
  margin-top: 16px;
  align-items: start;
}
.workspace-columns > .surface {
  margin-top: 0;
}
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
.grant-body {
  padding-top: 14px;
}
.derived-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--soft);
  margin-bottom: 12px;
}
.derived-label {
  font-size: 12px;
  font-weight: 650;
  color: var(--muted);
  margin-right: 4px;
}
.ui-resource-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 8px;
  max-height: 400px;
  overflow: auto;
}
.ui-resource-item {
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 9px 12px;
  background: var(--paper);
}
.ui-resource-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  cursor: pointer;
}
.ui-resource-row.is-directory {
  cursor: default;
  color: var(--muted);
}
.provenance-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 7px;
  padding-top: 7px;
  border-top: 1px dashed var(--line);
}
.path-pill {
  font-size: 12px;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--accent-soft);
  color: var(--accent);
}
.switch-section {
  padding-top: 14px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--line);
}
.category-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(230px, 1fr));
  gap: 10px;
  margin-bottom: 16px;
}
.category-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 11px 14px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: var(--paper);
  text-align: left;
}
.category-card.is-enabled {
  border-color: #b7dfc5;
  background: #f5fbf7;
}
.category-card:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.category-title {
  font-weight: 650;
  font-size: 13px;
  color: var(--text);
}
.creator-card {
  padding: 14px 16px;
  border-radius: 8px;
  background: var(--soft);
}
.creator-toolbar {
  padding: 10px 0 0;
}
.scope-field {
  width: 295px !important;
}
.empty-cell {
  text-align: center;
  color: var(--muted);
  padding: 22px !important;
}
.action-btn {
  min-height: 34px;
  padding: 0 14px;
  border-radius: 7px;
  font-size: 13px;
  font-weight: 500;
  border: 1px solid var(--line);
  background: var(--paper);
  color: var(--text);
  white-space: nowrap;
}
.action-btn:hover:not(:disabled) {
  border-color: var(--accent);
  color: var(--accent);
}
.action-btn-primary {
  background: var(--accent);
  border-color: var(--accent);
  color: #fff;
}
.action-btn-primary:hover:not(:disabled) {
  background: #194bb1;
  border-color: #194bb1;
  color: #fff;
}
.action-btn-ghost {
  min-height: 28px;
  padding: 0 10px;
  font-size: 12px;
}
.action-btn-danger {
  min-height: 28px;
  padding: 0 10px;
  font-size: 12px;
  color: var(--danger);
  border-color: #ebccd0;
  background: #fff7f7;
}
.action-btn-danger:hover:not(:disabled) {
  border-color: var(--danger);
  color: var(--danger);
}
.action-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
</style>
