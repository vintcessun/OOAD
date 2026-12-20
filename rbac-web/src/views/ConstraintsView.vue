<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { NButton, NModal, NSelect, NTag } from 'naive-ui'
import {
  formatApiError,
  rbac3AdminApi,
  rbac3Chain1Api,
  type ConstraintRuleVO,
  type RoleNodeVO,
  type SystemConstraintsViewVO,
  type SystemSummaryVO,
  type UiResourceCatalogVO,
} from '@/api/rbac3'
import ConfirmAction from '@/components/ConfirmAction.vue'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import StatusTag from '@/components/StatusTag.vue'
import { useAuthStore } from '@/stores/auth'
import { UI_TYPE_LABELS } from '@/utils/permissionTree'

interface ScopeMeta {
  scope: string
  dimension: 'USER_ROLE' | 'ROLE_PERMISSION'
  kind: 'CARDINALITY' | 'MUTUAL_EXCLUSION' | 'CO_OCCURRENCE'
  label: string
  phaseLabel: '静态变更拦截' | '会话激活拦截' | '单角色预检与会话激活拦截'
  helpZh: string
}

const SCOPE_METAS: ScopeMeta[] = [
  {
    scope: 'ROLE_HOLDER_COUNT',
    dimension: 'USER_ROLE',
    kind: 'CARDINALITY',
    label: '单角色持有人数限额',
    phaseLabel: '静态变更拦截',
    helpZh: '限制指定角色在全库静态持有人数（含继承持有）的最少或最多人数。',
  },
  {
    scope: 'USER_ROLE_COUNT',
    dimension: 'USER_ROLE',
    kind: 'CARDINALITY',
    label: '单用户静态角色数限额',
    phaseLabel: '静态变更拦截',
    helpZh: '限制单个用户静态有效角色总数上下限。',
  },
  {
    scope: 'SESSION_ROLE_COUNT',
    dimension: 'USER_ROLE',
    kind: 'CARDINALITY',
    label: '单会话激活角色数限额',
    phaseLabel: '会话激活拦截',
    helpZh: '限制单次登录会话直接激活的角色数量，不计继承角色。',
  },
  {
    scope: 'SSD',
    dimension: 'USER_ROLE',
    kind: 'MUTUAL_EXCLUSION',
    label: '静态职责分离互斥（SSD）',
    phaseLabel: '静态变更拦截',
    helpZh: '按全局有效角色计数。即使无人持有，单个角色通过继承超过上限也会被拒绝。',
  },
  {
    scope: 'DSD',
    dimension: 'USER_ROLE',
    kind: 'MUTUAL_EXCLUSION',
    label: '动态会话职责分离（DSD）',
    phaseLabel: '单角色预检与会话激活拦截',
    helpZh: '按本系统会话的有效角色计数。若单独激活一个有权限的角色就会因继承超限，配置将被拒绝。',
  },
  {
    scope: 'STATIC_CO',
    dimension: 'USER_ROLE',
    kind: 'CO_OCCURRENCE',
    label: '静态角色共现前提',
    phaseLabel: '静态变更拦截',
    helpZh: '当用户持有前提角色时，必须同时持有全部伴随角色。',
  },
  {
    scope: 'DYNAMIC_CO',
    dimension: 'USER_ROLE',
    kind: 'CO_OCCURRENCE',
    label: '动态会话激活共现',
    phaseLabel: '会话激活拦截',
    helpZh: '当会话激活前提角色时，必须同时在会话内激活伴随角色。',
  },
  {
    scope: 'ROLE_PERMISSION_COUNT',
    dimension: 'ROLE_PERMISSION',
    kind: 'CARDINALITY',
    label: '单角色界面权限数限额',
    phaseLabel: '静态变更拦截',
    helpZh: '限制指定角色（或不填表示全部角色）在本系统拥有的有效界面权限数量。',
  },
  {
    scope: 'PERMISSION_ROLE_COUNT',
    dimension: 'ROLE_PERMISSION',
    kind: 'CARDINALITY',
    label: '单权限授予角色数限额',
    phaseLabel: '静态变更拦截',
    helpZh: '限制某项敏感菜单/按钮最多或最少被多少个启用角色拥有。',
  },
  {
    scope: 'UI_MUTUAL_EXCLUSION',
    dimension: 'ROLE_PERMISSION',
    kind: 'MUTUAL_EXCLUSION',
    label: '角色内界面权限互斥',
    phaseLabel: '静态变更拦截',
    helpZh: '禁止单个角色同时拥有互斥菜单/按钮集合中超过上限数量的权限。',
  },
  {
    scope: 'UI_CO_OCCURRENCE',
    dimension: 'ROLE_PERMISSION',
    kind: 'CO_OCCURRENCE',
    label: '角色内界面权限共现',
    phaseLabel: '静态变更拦截',
    helpZh: '当角色拥有某项前提菜单/按钮时，必须同时拥有指定的伴随权限。',
  },
]

const SWITCH_LABELS: Record<string, { label: string; dimension: 'USER_ROLE' | 'ROLE_PERMISSION' }> = {
  USER_ROLE_CARDINALITY: { label: '会话激活角色数开关', dimension: 'USER_ROLE' },
  USER_ROLE_MUTUAL_EXCLUSION: { label: '动态互斥（DSD）开关', dimension: 'USER_ROLE' },
  USER_ROLE_CO_OCCURRENCE: { label: '动态角色共现开关', dimension: 'USER_ROLE' },
  ROLE_PERMISSION_CARDINALITY: { label: '角色-权限基数约束开关', dimension: 'ROLE_PERMISSION' },
  ROLE_PERMISSION_MUTUAL_EXCLUSION: { label: '角色-权限互斥约束开关', dimension: 'ROLE_PERMISSION' },
  ROLE_PERMISSION_CO_OCCURRENCE: { label: '角色-权限共现约束开关', dimension: 'ROLE_PERMISSION' },
}

const auth = useAuthStore()

const loading = ref(false)
const error = ref('')
const feedback = ref('')

const systems = ref<SystemSummaryVO[]>([])
const GLOBAL = '_global'
const GLOBAL_SCOPES = new Set(['ROLE_HOLDER_COUNT', 'USER_ROLE_COUNT', 'SSD', 'STATIC_CO'])
const GLOBAL_LABELS: Record<string, string> = {
  USER_ROLE_CARDINALITY: '角色持有人数和用户角色数',
  USER_ROLE_MUTUAL_EXCLUSION: '静态互斥（SSD）',
  USER_ROLE_CO_OCCURRENCE: '静态角色共现',
}
const selectedSystemCode = ref('course-project-management')
const isGlobal = computed(() => selectedSystemCode.value === GLOBAL)
const activeDimension = ref<'USER_ROLE' | 'ROLE_PERMISSION'>('USER_ROLE')
const keyword = ref('')

const roles = ref<RoleNodeVO[]>([])
const uiNodes = ref<UiResourceCatalogVO[]>([])
const constraintView = ref<SystemConstraintsViewVO | null>(null)

const showModal = ref(false)
const editingRule = ref<ConstraintRuleVO | null>(null)
const submitting = ref(false)
const modalError = ref('')

const form = reactive({
  code: '',
  name: '',
  description: '',
  scope: 'DSD',
  minCount: null as number | null,
  maxCount: 1 as number | null,
  targetRoleId: null as number | null,
  memberRoleIds: [] as number[],
  antecedentRoleId: null as number | null,
  consequentRoleIds: [] as number[],
  targetUiResourceId: null as number | null,
  memberUiResourceIds: [] as number[],
  antecedentUiResourceId: null as number | null,
  consequentUiResourceIds: [] as number[],
})

const confirmDialog = ref<{
  title: string
  description: string
  confirmText?: string
  danger?: boolean
  submit: () => Promise<void>
} | null>(null)

const roleMap = computed(() => new Map(roles.value.map(r => [r.id, r])))
const uiMap = computed(() => new Map(uiNodes.value.map(u => [u.id, u])))

const roleOptions = computed(() =>
  roles.value.map(r => ({ label: `${r.name} (${r.code})`, value: r.id })),
)

const grantableUiOptions = computed(() =>
  uiNodes.value
    .filter(u => u.type !== 'DIRECTORY')
    .map(u => ({
      label: `[${UI_TYPE_LABELS[u.type]}] ${u.labelZh} (${u.code})`,
      value: u.id,
    })),
)

const dimensionScopes = computed(() =>
  SCOPE_METAS.filter(s => s.dimension === activeDimension.value && GLOBAL_SCOPES.has(s.scope) === isGlobal.value),
)

const activeScopeMeta = computed(
  () => SCOPE_METAS.find(s => s.scope === form.scope) ?? dimensionScopes.value[0] ?? SCOPE_METAS[0],
)

const currentDimensionSwitches = computed(() => {
  const switches = constraintView.value?.categorySwitches ?? {}
  return Object.entries(SWITCH_LABELS)
    .filter(([, meta]) => meta.dimension === activeDimension.value)
    .map(([category, meta]) => ({
      category,
      label: isGlobal.value ? GLOBAL_LABELS[category] : meta.label,
      enabled: Boolean(switches[category]),
    }))
})

const filteredRules = computed(() => {
  const list = (constraintView.value?.rules ?? []).filter(
    r => r.dimension === activeDimension.value,
  )
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return list
  return list.filter(
    r =>
      r.name.toLowerCase().includes(kw)
      || r.code.toLowerCase().includes(kw)
      || describeRuleZh(r).toLowerCase().includes(kw),
  )
})

function roleText(id: number | null): string {
  if (!id) return '任意角色'
  const r = roleMap.value.get(id)
  return r ? `${r.name} (${r.code})` : `角色#${id}`
}

function uiText(id: number | null): string {
  if (!id) return '未指定权限'
  const u = uiMap.value.get(id)
  return u ? `${u.labelZh} (${u.code})` : `权限#${id}`
}

function describeRuleZh(rule: {
  scope: string
  minCount: number | null
  maxCount: number | null
  targetRoleId: number | null
  memberRoleIds: number[]
  antecedentRoleId: number | null
  consequentRoleIds: number[]
  targetUiResourceId: number | null
  memberUiResourceIds: number[]
  antecedentUiResourceId: number | null
  consequentUiResourceIds: number[]
}): string {
  const bounds = [
    rule.minCount !== null ? `不少于 ${rule.minCount}` : '',
    rule.maxCount !== null ? `不超过 ${rule.maxCount}` : '',
  ]
    .filter(Boolean)
    .join(' 且 ')

  switch (rule.scope) {
    case 'ROLE_HOLDER_COUNT':
      return `角色「${roleText(rule.targetRoleId)}」的持有人数须${bounds || '符合限额'}`
    case 'USER_ROLE_COUNT':
      return `单个用户静态持有的有效角色总数须${bounds || '符合限额'}`
    case 'SESSION_ROLE_COUNT':
      return `单次登录会话同时激活的角色数须${bounds || '符合限额'}`
    case 'SSD':
      return `同一用户静态兼任「${rule.memberRoleIds.map(roleText).join('、') || '待选角色组'}」最多 ${rule.maxCount ?? 1} 个`
    case 'DSD':
      return `同一登录会话在「${rule.memberRoleIds.map(roleText).join('、') || '待选角色组'}」中最多同时激活 ${rule.maxCount ?? 1} 个`
    case 'STATIC_CO':
      return `持有前提角色「${roleText(rule.antecedentRoleId)}」时，须同时持有「${rule.consequentRoleIds.map(roleText).join('、') || '待选伴随角色'}」`
    case 'DYNAMIC_CO':
      return `会话激活「${roleText(rule.antecedentRoleId)}」时，须同时激活「${rule.consequentRoleIds.map(roleText).join('、') || '待选伴随角色'}」`
    case 'ROLE_PERMISSION_COUNT':
      return `${rule.targetRoleId ? `角色「${roleText(rule.targetRoleId)}」` : '单个角色'}的有效界面权限数须${bounds || '符合限额'}`
    case 'PERMISSION_ROLE_COUNT':
      return `权限「${uiText(rule.targetUiResourceId)}」被授予的启用角色数须${bounds || '符合限额'}`
    case 'UI_MUTUAL_EXCLUSION':
      return `单个角色在权限组「${rule.memberUiResourceIds.map(uiText).join('、') || '待选权限组'}」中最多同时拥有 ${rule.maxCount ?? 1} 项`
    case 'UI_CO_OCCURRENCE':
      return `角色拥有前提权限「${uiText(rule.antecedentUiResourceId)}」时，须同时拥有「${rule.consequentUiResourceIds.map(uiText).join('、') || '待选伴随权限'}」`
    default:
      return `扩展约束作用域 ${rule.scope}（${bounds || '自定义规则'}）`
  }
}

const draftRulePreviewZh = computed(() => describeRuleZh(form))

async function loadAll() {
  loading.value = true
  error.value = ''
  try {
    const [sysResp, hierResp] = await Promise.all([
      rbac3AdminApi.listSystems(),
      rbac3Chain1Api.getGlobalRoleHierarchy(),
    ])
    systems.value = sysResp.data
    roles.value = hierResp.data.roles
    if (!isGlobal.value && !systems.value.some(s => s.code === selectedSystemCode.value) && systems.value[0]) {
      selectedSystemCode.value = systems.value[0].code
    }
    await loadSystemConstraints()
  } catch (cause) {
    error.value = formatApiError(cause, '加载访问约束工作台失败')
  } finally {
    loading.value = false
  }
}

let requestId = 0
async function loadSystemConstraints() {
  const current = ++requestId
  const owner = selectedSystemCode.value
  constraintView.value = null
  uiNodes.value = []
  loading.value = true
  error.value = ''
  try {
    const [conResp, catResp] = await Promise.all([
      rbac3Chain1Api.listSystemConstraints(owner),
      owner === GLOBAL ? null : rbac3AdminApi.getSystemResourceCatalog(owner),
    ])
    if (current !== requestId) return
    constraintView.value = conResp.data
    uiNodes.value = catResp?.data.uiNodes ?? []
  } catch (cause) {
    if (current === requestId) error.value = formatApiError(cause, '读取约束规则失败')
  } finally {
    if (current === requestId) loading.value = false
  }
}

function handleSystemChange(event: Event) {
  selectedSystemCode.value = (event.target as HTMLSelectElement).value
  if (isGlobal.value) activeDimension.value = 'USER_ROLE'
  keyword.value = ''
  feedback.value = ''
  void loadSystemConstraints()
}

function switchDimension(dim: 'USER_ROLE' | 'ROLE_PERMISSION') {
  activeDimension.value = dim
}

function openCreateModal() {
  editingRule.value = null
  const defaultScope = isGlobal.value ? 'SSD' : activeDimension.value === 'USER_ROLE' ? 'DSD' : 'UI_MUTUAL_EXCLUSION'
  form.code = ''
  form.name = ''
  form.description = ''
  form.scope = defaultScope
  form.minCount = null
  form.maxCount = 1
  form.targetRoleId = null
  form.memberRoleIds = []
  form.antecedentRoleId = null
  form.consequentRoleIds = []
  form.targetUiResourceId = null
  form.memberUiResourceIds = []
  form.antecedentUiResourceId = null
  form.consequentUiResourceIds = []
  modalError.value = ''
  showModal.value = true
}

function openEditModal(rule: ConstraintRuleVO) {
  editingRule.value = rule
  activeDimension.value = rule.dimension
  form.code = rule.code
  form.name = rule.name
  form.description = rule.description ?? ''
  form.scope = rule.scope
  form.minCount = rule.minCount
  form.maxCount = rule.maxCount
  form.targetRoleId = rule.targetRoleId
  form.memberRoleIds = [...rule.memberRoleIds]
  form.antecedentRoleId = rule.antecedentRoleId
  form.consequentRoleIds = [...rule.consequentRoleIds]
  form.targetUiResourceId = rule.targetUiResourceId
  form.memberUiResourceIds = [...rule.memberUiResourceIds]
  form.antecedentUiResourceId = rule.antecedentUiResourceId
  form.consequentUiResourceIds = [...rule.consequentUiResourceIds]
  modalError.value = ''
  showModal.value = true
}

function handleScopeChange() {
  const meta = activeScopeMeta.value
  if (meta.kind === 'MUTUAL_EXCLUSION') {
    form.minCount = null
    if (!form.maxCount || form.maxCount < 1) form.maxCount = 1
  } else if (meta.kind === 'CO_OCCURRENCE') {
    form.minCount = null
    form.maxCount = null
  }
}

async function submitRuleForm() {
  if (submitting.value) return
  const meta = activeScopeMeta.value
  submitting.value = true
  modalError.value = ''
  try {
    const commonPayload = {
      name: form.name.trim(),
      description: form.description.trim() || undefined,
      dimension: meta.dimension,
      kind: meta.kind,
      scope: meta.scope,
      minCount: meta.kind === 'CARDINALITY' ? form.minCount : null,
      maxCount: meta.kind === 'CO_OCCURRENCE' ? null : form.maxCount,
      targetRoleId: meta.scope === 'ROLE_HOLDER_COUNT' || meta.scope === 'ROLE_PERMISSION_COUNT' ? form.targetRoleId : null,
      memberRoleIds: meta.scope === 'SSD' || meta.scope === 'DSD' ? form.memberRoleIds : [],
      antecedentRoleId: meta.scope === 'STATIC_CO' || meta.scope === 'DYNAMIC_CO' ? form.antecedentRoleId : null,
      consequentRoleIds: meta.scope === 'STATIC_CO' || meta.scope === 'DYNAMIC_CO' ? form.consequentRoleIds : [],
      targetUiResourceId: meta.scope === 'PERMISSION_ROLE_COUNT' ? form.targetUiResourceId : null,
      memberUiResourceIds: meta.scope === 'UI_MUTUAL_EXCLUSION' ? form.memberUiResourceIds : [],
      antecedentUiResourceId: meta.scope === 'UI_CO_OCCURRENCE' ? form.antecedentUiResourceId : null,
      consequentUiResourceIds: meta.scope === 'UI_CO_OCCURRENCE' ? form.consequentUiResourceIds : [],
    }

    if (editingRule.value) {
      await rbac3Chain1Api.updateConstraintRule(editingRule.value.id, {
        ...commonPayload,
        version: editingRule.value.version,
      })
      feedback.value = `已更新约束规则「${form.name.trim()}」`
    } else {
      await rbac3Chain1Api.createConstraintRule(selectedSystemCode.value, {
        code: form.code.trim(),
        ...commonPayload,
      })
      feedback.value = `已创建并启用约束规则「${form.name.trim()}」`
    }
    showModal.value = false
    await loadSystemConstraints()
  } catch (cause) {
    modalError.value = formatApiError(cause, '保存约束规则失败')
  } finally {
    submitting.value = false
  }
}

function promptToggleSwitch(category: string, label: string, currentEnabled: boolean) {
  if (!constraintView.value) return
  const systemId = constraintView.value.systemId
  const version = constraintView.value.switchVersions?.[category] ?? 0
  const next = !currentEnabled
  confirmDialog.value = {
    title: `${next ? '开启' : '关闭'}${label}`,
    description: next
      ? `重新开启「${label}」前，系统将自动复核当前存量授权数据是否满足该类别下全部已启用规则；若存在冲突将安全阻断。确认开启吗？`
      : `关闭「${label}」后，${isGlobal.value ? '全局' : '本系统'}该类别的约束规则将暂时停止拦截，但规则定义会完整保留。确认关闭吗？`,
    confirmText: next ? '确认开启' : '确认关闭',
    danger: !next,
    submit: async () => {
      await rbac3Chain1Api.toggleSystemConstraintSwitch(systemId, category, next, version)
      feedback.value = `已${next ? '开启' : '关闭'}「${label}」`
      await loadSystemConstraints()
    },
  }
}

function promptToggleRuleStatus(rule: ConstraintRuleVO) {
  const next = rule.enabled ? 'DISABLED' : 'ENABLED'
  confirmDialog.value = {
    title: `${next === 'DISABLED' ? '停用' : '启用'}约束规则「${rule.name}」`,
    description:
      next === 'DISABLED'
        ? `停用后，规则「${describeRuleZh(rule)}」将暂停拦截；需要删除规则前必须先停用。确认停用吗？`
        : `启用时系统将立即校验现有授权数据是否满足「${describeRuleZh(rule)}」。确认启用吗？`,
    confirmText: next === 'DISABLED' ? '确认停用' : '确认启用',
    danger: next === 'DISABLED',
    submit: async () => {
      await rbac3Chain1Api.changeConstraintRuleStatus(rule.id, next, rule.version)
      feedback.value = `已${next === 'DISABLED' ? '停用' : '启用'}规则「${rule.name}」`
      await loadSystemConstraints()
    },
  }
}

function promptDeleteRule(rule: ConstraintRuleVO) {
  confirmDialog.value = {
    title: `删除已停用规则「${rule.name}」`,
    description: `确定永久删除已停用的约束规则「${rule.name} (${rule.code})」吗？`,
    submit: async () => {
      await rbac3Chain1Api.deleteDisabledConstraintRule(rule.id)
      feedback.value = `已删除约束规则「${rule.name}」`
      await loadSystemConstraints()
    },
  }
}

onMounted(() => {
  void loadAll()
})
</script>

<template>
  <div>
    <PageHeader
      title="访问约束"
      description="全局管理 4 种静态角色规则。选择业务系统可管理 3 种会话规则和 4 种角色权限规则。"
    >
      <template #actions>
        <span v-perm="'CONSTRAINT_EDIT'">
          <NButton type="primary" :disabled="loading || !constraintView" data-testid="btn-create-constraint" @click="openCreateModal">
            新建访问约束
          </NButton>
        </span>
      </template>
    </PageHeader>

    <Notice v-if="feedback" type="success">{{ feedback }}</Notice>
    <Notice v-if="error" type="error" urgent>{{ error }}</Notice>

    <!-- 顶部：先选业务系统，再切换约束维度 -->
    <section class="surface toolbar" style="justify-content: space-between; margin-bottom: 16px">
      <div class="row-actions" style="flex-wrap: wrap; gap: 12px">
        <label class="inline-picker">
          <span>配置范围</span>
          <select
            aria-label="选择约束配置范围"
            data-testid="constraint-system-select"
            :value="selectedSystemCode"
            @change="handleSystemChange"
          >
            <option value="_global">全局角色约束（4 种）</option>
            <option v-for="sys in systems" :key="sys.id" :value="sys.code">
              {{ sys.name }} ({{ sys.code }})
            </option>
          </select>
        </label>

        <div v-if="!isGlobal" class="segmented-tabs" role="tablist" aria-label="约束维度切换">
          <button
            type="button"
            role="tab"
            :aria-selected="activeDimension === 'USER_ROLE'"
            :class="{ 'is-active': activeDimension === 'USER_ROLE' }"
            @click="switchDimension('USER_ROLE')"
          >
            会话约束（3 种）
          </button>
          <button
            type="button"
            role="tab"
            :aria-selected="activeDimension === 'ROLE_PERMISSION'"
            :class="{ 'is-active': activeDimension === 'ROLE_PERMISSION' }"
            @click="switchDimension('ROLE_PERMISSION')"
          >
            角色与权限约束（4 种）
          </button>
        </div>
      </div>

      <input
        v-model="keyword"
        placeholder="搜索规则名称、编码或受控对象…"
        aria-label="搜索约束规则"
        style="max-width: 300px"
      />
    </section>

    <!-- 当前维度的三项类别总开关 -->
    <section v-if="constraintView" class="switch-strip-grid" style="margin-bottom: 16px">
      <div v-for="sw in currentDimensionSwitches" :key="sw.category" class="surface padded switch-card">
        <div>
          <strong>{{ sw.label }}</strong>
          <div style="margin-top: 4px">
            <StatusTag :value="sw.enabled ? 'ENABLED' : 'DISABLED'" />
          </div>
        </div>
        <span v-perm="'CONSTRAINT_EDIT'">
          <NButton size="small" @click="promptToggleSwitch(sw.category, sw.label, sw.enabled)">
            {{ sw.enabled ? '暂停此类别' : '开启此类别' }}
          </NButton>
        </span>
      </div>
    </section>

    <ReadState
      v-if="loading || filteredRules.length === 0"
      :loading="loading"
      :empty="!loading && filteredRules.length === 0"
      description="当前范围暂无约束规则"
    />

    <section v-else class="surface table-scroll">
      <table class="data-table">
        <thead>
          <tr>
            <th>规则名称与编码</th>
            <th>规则类型与拦截时机</th>
            <th>自然语言约束说明（受控对象与阈值）</th>
            <th>状态</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="rule in filteredRules" :key="rule.id" :data-testid="`constraint-row-${rule.code}`">
            <td>
              <strong>{{ rule.name }}</strong>
              <div class="muted"><code>{{ rule.code }}</code></div>
            </td>
            <td>
              <div>{{ SCOPE_METAS.find(m => m.scope === rule.scope)?.label ?? rule.scope }}</div>
              <NTag
                size="small"
                :type="['DSD', 'DYNAMIC_CO', 'SESSION_ROLE_COUNT'].includes(rule.scope) ? 'warning' : 'info'"
                :bordered="false"
                style="margin-top: 4px"
              >
                {{ rule.scope === 'DSD' ? '单角色预检与会话激活时拦截' : ['DYNAMIC_CO', 'SESSION_ROLE_COUNT'].includes(rule.scope) ? '会话激活时拦截' : '静态授权变更时拦截' }}
              </NTag>
            </td>
            <td>
              <div>{{ describeRuleZh(rule) }}</div>
              <small v-if="rule.description" class="muted">{{ rule.description }}</small>
            </td>
            <td><StatusTag :value="rule.enabled ? 'ENABLED' : 'DISABLED'" /></td>
            <td class="row-actions">
              <span v-perm="'CONSTRAINT_EDIT'">
                <NButton size="tiny" @click="openEditModal(rule)">编辑</NButton>
              </span>
              <span v-perm="'CONSTRAINT_EDIT'">
                <NButton size="tiny" @click="promptToggleRuleStatus(rule)">
                  {{ rule.enabled ? '停用' : '启用' }}
                </NButton>
              </span>
              <span v-perm="'CONSTRAINT_DEL'">
                <NButton
                  size="tiny"
                  type="error"
                  :disabled="rule.enabled || !auth.has('CONSTRAINT_DEL')"
                  :title="rule.enabled ? '启用中的规则不可直接删除，请先停用后再删除' : auth.permDisabledReason('CONSTRAINT_DEL')"
                  @click="promptDeleteRule(rule)"
                >
                  删除
                </NButton>
              </span>
            </td>
          </tr>
        </tbody>
      </table>
    </section>

    <!-- 新建/完整编辑约束规则弹窗（全部采用角色/权限选择器，零手填数字 ID） -->
    <NModal
      v-model:show="showModal"
      preset="card"
      :title="editingRule ? `编辑访问约束「${editingRule.name}」` : '新建访问约束规则'"
      class="editor-modal"
      style="width: min(650px, calc(100vw - 32px))"
    >
      <form class="record-form" @submit.prevent="submitRuleForm">
        <div style="display: grid; grid-template-columns: 1fr 1fr; gap: 10px">
          <div class="field">
            <label for="con-code">规则编码</label>
            <input
              id="con-code"
              v-model="form.code"
              :disabled="Boolean(editingRule)"
              placeholder="例如：APPROVAL_LIMIT"
              required
            />
          </div>
          <div class="field">
            <label for="con-name">规则中文名称</label>
            <input id="con-name" v-model="form.name" placeholder="例如：立项申报与终审职责分离" required />
          </div>
        </div>

        <div class="field">
          <label for="con-scope">约束类型（{{ activeDimension === 'USER_ROLE' ? '用户与角色维度' : '角色与权限维度' }}）</label>
          <select id="con-scope" v-model="form.scope" @change="handleScopeChange">
            <option v-for="meta in dimensionScopes" :key="meta.scope" :value="meta.scope">
              {{ meta.label }}（{{ meta.phaseLabel }}）
            </option>
          </select>
          <span class="help-text">{{ activeScopeMeta.helpZh }}</span>
        </div>

        <!-- 按具体约束类型动态呈现角色选择器或权限节点选择器 -->
        <div v-if="form.scope === 'ROLE_HOLDER_COUNT' || form.scope === 'ROLE_PERMISSION_COUNT'" class="field">
          <label>{{ form.scope === 'ROLE_HOLDER_COUNT' ? '目标受控角色（必选）' : '限定特定角色（留空表示对本系统全部角色生效）' }}</label>
          <NSelect
            v-model:value="form.targetRoleId"
            :options="roleOptions"
            filterable
            clearable
            placeholder="从全局角色中选择"
          />
        </div>

        <div v-if="form.scope === 'PERMISSION_ROLE_COUNT'" class="field">
          <label>目标受控菜单或按钮权限（必选，目录不可选）</label>
          <NSelect
            v-model:value="form.targetUiResourceId"
            :options="grantableUiOptions"
            filterable
            placeholder="搜索并选择界面权限节点"
          />
        </div>

        <div v-if="form.scope === 'SSD' || form.scope === 'DSD'" class="field">
          <label>互斥角色集合（至少选择 2 个角色）</label>
          <NSelect
            v-model:value="form.memberRoleIds"
            multiple
            filterable
            :options="roleOptions"
            placeholder="选择构成互斥关系的角色集合"
          />
        </div>

        <div v-if="form.scope === 'UI_MUTUAL_EXCLUSION'" class="field">
          <label>互斥菜单/按钮集合（至少选择 2 项权限，目录不可选）</label>
          <NSelect
            v-model:value="form.memberUiResourceIds"
            multiple
            filterable
            :options="grantableUiOptions"
            placeholder="选择同一角色不可兼得的界面权限"
          />
        </div>

        <template v-if="form.scope === 'STATIC_CO' || form.scope === 'DYNAMIC_CO'">
          <div class="field">
            <label>前提角色（当持有/激活该角色时触发规则）</label>
            <NSelect v-model:value="form.antecedentRoleId" :options="roleOptions" filterable placeholder="选择前提角色" />
          </div>
          <div class="field">
            <label>必须同时具备的伴随角色集合</label>
            <NSelect
              v-model:value="form.consequentRoleIds"
              multiple
              filterable
              :options="roleOptions.filter(o => o.value !== form.antecedentRoleId)"
              placeholder="选择至少 1 个伴随角色"
            />
          </div>
        </template>

        <template v-if="form.scope === 'UI_CO_OCCURRENCE'">
          <div class="field">
            <label>前提界面权限（当角色拥有该权限时触发规则）</label>
            <NSelect
              v-model:value="form.antecedentUiResourceId"
              :options="grantableUiOptions"
              filterable
              placeholder="选择前提菜单或按钮"
            />
          </div>
          <div class="field">
            <label>必须同时拥有的伴随界面权限集合</label>
            <NSelect
              v-model:value="form.consequentUiResourceIds"
              multiple
              filterable
              :options="grantableUiOptions.filter(o => o.value !== form.antecedentUiResourceId)"
              placeholder="选择至少 1 项伴随菜单或按钮"
            />
          </div>
        </template>

        <div v-if="activeScopeMeta.kind === 'CARDINALITY'" style="display: grid; grid-template-columns: 1fr 1fr; gap: 10px">
          <div class="field">
            <label for="con-min">下限数量（可选）</label>
            <input id="con-min" v-model.number="form.minCount" type="number" min="0" placeholder="不限下限则留空" />
          </div>
          <div class="field">
            <label for="con-max">上限数量（可选）</label>
            <input id="con-max" v-model.number="form.maxCount" type="number" min="0" placeholder="不限上限则留空" />
          </div>
        </div>
        <div v-else-if="activeScopeMeta.kind === 'MUTUAL_EXCLUSION'" class="field">
          <label for="con-me-max">允许同时具备的最大数量（默认 1 表示两两互斥）</label>
          <input id="con-me-max" v-model.number="form.maxCount" type="number" min="1" required />
        </div>

        <div class="field">
          <label for="con-desc">补充业务备注（可选）</label>
          <input id="con-desc" v-model="form.description" placeholder="说明设置该约束的内控或制度依据" />
        </div>

        <Notice type="info" title="自然语言规则预览">
          {{ draftRulePreviewZh }}
        </Notice>

        <Notice v-if="modalError" type="error" urgent>{{ modalError }}</Notice>
        <div class="dialog-actions">
          <NButton :disabled="submitting" @click="showModal = false">取消</NButton>
          <NButton type="primary" attr-type="submit" :loading="submitting" :disabled="submitting">
            {{ editingRule ? '保存规则修改' : '创建并启用规则' }}
          </NButton>
        </div>
      </form>
    </NModal>

    <ConfirmAction
      v-if="confirmDialog"
      v-bind="confirmDialog"
      @close="confirmDialog = null"
    />
  </div>
</template>
