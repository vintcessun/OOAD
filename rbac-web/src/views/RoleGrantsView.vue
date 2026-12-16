<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NModal, NTag } from 'naive-ui'
import {
  formatApiError,
  rbac3AdminApi,
  rbac3Chain1Api,
  Rbac3ApiError,
  type NodeProvenanceDetailVO,
  type RoleNodeVO,
  type RoleSystemGrantViewVO,
  type SystemSummaryVO,
  type UiGrantNodeVO,
} from '@/api/rbac3'
import ConfirmAction from '@/components/ConfirmAction.vue'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import StatusTag from '@/components/StatusTag.vue'
import TechText from '@/components/TechText.vue'
import { useAuthStore } from '@/stores/auth'
import {
  computeDirectGrantDiff,
  defaultExpandedNodeIds,
  findDownstreamDeactivatedNodes,
  findMissingRequiredAncestorMenus,
  flattenVisiblePermissionTree,
  UI_TYPE_LABELS,
} from '@/utils/permissionTree'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const loadingBase = ref(false)
const loadingGrants = ref(false)
const savingGrants = ref(false)
const baseError = ref('')
const grantError = ref('')
const feedback = ref('')

const systems = ref<SystemSummaryVO[]>([])
const roles = ref<RoleNodeVO[]>([])
const roleKeyword = ref('')

const selectedRoleId = ref<number>(0)
const selectedSystemCode = ref<string>('course-project-management')
const treeKeyword = ref('')
const expandedIds = ref<Set<number>>(new Set())
const activeNodeId = ref<number | null>(null)

const grantView = ref<RoleSystemGrantViewVO | null>(null)
const provenanceByUiId = ref<Map<number, NodeProvenanceDetailVO>>(new Map())
const currentEtag = ref('')
const checkedDirectIds = ref<Set<number>>(new Set())
const staleConflictBanner = ref(false)

const helperSuggestion = ref<{
  type: 'missing-ancestors' | 'downstream-impact'
  message: string
  missingIds: number[]
} | null>(null)

const showRoleModal = ref(false)
const editingRole = ref<RoleNodeVO | null>(null)
const roleForm = reactive({ code: '', name: '', description: '' })
const roleSubmitting = ref(false)
const roleModalError = ref('')

const confirmDialog = ref<{
  title: string
  description: string
  confirmText?: string
  danger?: boolean
  submit: () => Promise<void>
} | null>(null)

let grantRequestSeq = 0

const selectedRole = computed(() => roles.value.find(r => r.id === selectedRoleId.value) ?? null)
const selectedSystem = computed(() => systems.value.find(s => s.code === selectedSystemCode.value) ?? null)

const filteredRoles = computed(() => {
  const kw = roleKeyword.value.trim().toLowerCase()
  if (!kw) return roles.value
  return roles.value.filter(
    r => r.name.toLowerCase().includes(kw) || r.code.toLowerCase().includes(kw),
  )
})

const baselineDirectSet = computed(() => new Set(grantView.value?.directUiResourceIds ?? []))

const inheritedFromJuniorSet = computed(() => {
  const set = new Set<number>()
  const roleCode = selectedRole.value?.code
  if (!grantView.value || !roleCode) return set
  for (const node of grantView.value.uiTreeNodes) {
    const hasJuniorPath = node.provenanceRolePaths.some(
      path => path.length > 1 || (path.length === 1 && path[0] !== roleCode),
    )
    if (hasJuniorPath) set.add(node.id)
  }
  return set
})

const treeRows = computed(() => {
  const nodes = grantView.value?.uiTreeNodes ?? []
  return flattenVisiblePermissionTree(nodes, expandedIds.value, treeKeyword.value)
})

const grantDiff = computed(() =>
  computeDirectGrantDiff(
    grantView.value?.uiTreeNodes ?? [],
    baselineDirectSet.value,
    checkedDirectIds.value,
    inheritedFromJuniorSet.value,
  ),
)

const selectedTreeNode = computed<UiGrantNodeVO | null>(() => {
  const list = grantView.value?.uiTreeNodes ?? []
  if (!list.length) return null
  return list.find(n => n.id === activeNodeId.value) ?? list[0]
})

const selectedNodeProvenance = computed<NodeProvenanceDetailVO | null>(() => {
  const node = selectedTreeNode.value
  if (!node) return null
  return provenanceByUiId.value.get(node.id) ?? null
})

function confirmDiscardIfDirty(): boolean {
  if (!grantDiff.value.hasChanges) return true
  return window.confirm('当前角色的直接界面授权有尚未保存的修改，确定放弃未保存的更改吗？')
}

const removeLeaveGuard = router.beforeEach((to, from) => {
  if (from.path === route.path && to.path !== route.path && !confirmDiscardIfDirty()) {
    return false
  }
  return true
})
onBeforeUnmount(() => removeLeaveGuard())

async function loadBaseMetadata() {
  loadingBase.value = true
  baseError.value = ''
  try {
    const [hierResp, sysResp] = await Promise.all([
      rbac3Chain1Api.getGlobalRoleHierarchy(),
      rbac3AdminApi.listSystems(),
    ])
    roles.value = hierResp.data.roles
    systems.value = sysResp.data

    const queryRoleId = Number(route.query.roleId)
    const querySys = typeof route.query.system === 'string' ? route.query.system : ''
    if (querySys && systems.value.some(s => s.code === querySys)) {
      selectedSystemCode.value = querySys
    } else if (!systems.value.some(s => s.code === selectedSystemCode.value) && systems.value[0]) {
      selectedSystemCode.value = systems.value[0].code
    }

    if (Number.isInteger(queryRoleId) && roles.value.some(r => r.id === queryRoleId)) {
      selectedRoleId.value = queryRoleId
    } else if (!roles.value.some(r => r.id === selectedRoleId.value)) {
      const preferred = roles.value.find(r => r.code === 'COLLEGE_DEAN') ?? roles.value[0]
      selectedRoleId.value = preferred?.id ?? 0
    }

    if (selectedRoleId.value && selectedSystemCode.value) {
      await loadRoleGrants(false)
    }
  } catch (cause) {
    baseError.value = formatApiError(cause, '加载角色与业务系统列表失败')
  } finally {
    loadingBase.value = false
  }
}

async function loadRoleGrants(preserveDraftSelection = false) {
  if (!selectedRoleId.value || !selectedSystemCode.value) return
  const seq = ++grantRequestSeq
  const preservedDraft = new Set(checkedDirectIds.value)
  loadingGrants.value = true
  grantError.value = ''
  helperSuggestion.value = null

  try {
    const [grantLoaded, provResp] = await Promise.all([
      rbac3Chain1Api.getRoleSystemGrants(selectedRoleId.value, selectedSystemCode.value),
      rbac3Chain1Api.getRoleProvenanceDetails(selectedRoleId.value, selectedSystemCode.value),
    ])
    if (seq !== grantRequestSeq) return

    grantView.value = grantLoaded.view
    currentEtag.value = grantLoaded.etag
    const provMap = new Map<number, NodeProvenanceDetailVO>()
    for (const item of provResp.data.nodes) provMap.set(item.uiResourceId, item)
    provenanceByUiId.value = provMap

    if (preserveDraftSelection) {
      expandedIds.value = new Set([
        ...expandedIds.value,
        ...defaultExpandedNodeIds(grantLoaded.view.uiTreeNodes),
      ])
      const validGrantable = new Set(
        grantLoaded.view.uiTreeNodes.filter(n => n.type !== 'DIRECTORY').map(n => n.id),
      )
      checkedDirectIds.value = new Set([...preservedDraft].filter(id => validGrantable.has(id)))
    } else {
      expandedIds.value = defaultExpandedNodeIds(grantLoaded.view.uiTreeNodes)
      checkedDirectIds.value = new Set(grantLoaded.view.directUiResourceIds)
      staleConflictBanner.value = false
    }

    if (!grantLoaded.view.uiTreeNodes.some(n => n.id === activeNodeId.value)) {
      activeNodeId.value = grantLoaded.view.uiTreeNodes[0]?.id ?? null
    }
  } catch (cause) {
    if (seq === grantRequestSeq) {
      grantError.value = formatApiError(cause, '读取角色系统授权树失败')
    }
  } finally {
    if (seq === grantRequestSeq) {
      loadingGrants.value = false
    }
  }
}

function selectRole(roleId: number) {
  if (roleId === selectedRoleId.value) return
  if (!confirmDiscardIfDirty()) return
  selectedRoleId.value = roleId
  feedback.value = ''
  void router.replace({ path: '/roles', query: { roleId: String(roleId), system: selectedSystemCode.value } })
  void loadRoleGrants(false)
}

function handleSystemChange(event: Event) {
  const nextCode = (event.target as HTMLSelectElement).value
  if (nextCode === selectedSystemCode.value) return
  if (!confirmDiscardIfDirty()) {
    ;(event.target as HTMLSelectElement).value = selectedSystemCode.value
    return
  }
  selectedSystemCode.value = nextCode
  auth.targetSystem = nextCode
  feedback.value = ''
  void router.replace({ path: '/roles', query: { roleId: String(selectedRoleId.value), system: nextCode } })
  void loadRoleGrants(false)
}

function toggleExpand(nodeId: number) {
  const next = new Set(expandedIds.value)
  if (next.has(nodeId)) next.delete(nodeId)
  else next.add(nodeId)
  expandedIds.value = next
}

function expandAllNodes() {
  expandedIds.value = new Set((grantView.value?.uiTreeNodes ?? []).map(n => n.id))
}

function collapseToRoots() {
  expandedIds.value = defaultExpandedNodeIds(grantView.value?.uiTreeNodes ?? [])
}

function toggleDirectGrant(node: UiGrantNodeVO) {
  if (node.type === 'DIRECTORY') return
  activeNodeId.value = node.id
  const next = new Set(checkedDirectIds.value)
  const nodes = grantView.value?.uiTreeNodes ?? []

  if (next.has(node.id)) {
    next.delete(node.id)
    const downstream = findDownstreamDeactivatedNodes(node.id, nodes, next, inheritedFromJuniorSet.value)
    if (downstream.length > 0) {
      const previewNames = downstream.slice(0, 4).map(d => d.labelZh).join('、')
      helperSuggestion.value = {
        type: 'downstream-impact',
        message: `取消「${node.labelZh}」后，下级 ${downstream.length} 项权限（${previewNames}${downstream.length > 4 ? ' 等' : ''}）将因缺少上级菜单授权而不再对本角色生效。`,
        missingIds: [],
      }
    } else {
      helperSuggestion.value = null
    }
  } else {
    next.add(node.id)
    const missingAncestors = findMissingRequiredAncestorMenus(
      node.id,
      nodes,
      next,
      inheritedFromJuniorSet.value,
    )
    if (missingAncestors.length > 0) {
      helperSuggestion.value = {
        type: 'missing-ancestors',
        message: `已勾选「${node.labelZh}」，但该权限生效还需具备上级菜单（${missingAncestors.map(m => `${m.labelZh} · ${m.code}`).join(' → ')}）。`,
        missingIds: missingAncestors.map(m => m.id),
      }
    } else {
      helperSuggestion.value = null
    }
  }
  checkedDirectIds.value = next
}

function applySuggestedAncestors() {
  if (!helperSuggestion.value?.missingIds.length) return
  const next = new Set(checkedDirectIds.value)
  for (const id of helperSuggestion.value.missingIds) next.add(id)
  checkedDirectIds.value = next
  helperSuggestion.value = null
}

function discardDraftChanges() {
  checkedDirectIds.value = new Set(grantView.value?.directUiResourceIds ?? [])
  helperSuggestion.value = null
  staleConflictBanner.value = false
}

async function saveDirectGrants() {
  if (!grantView.value || savingGrants.value) return
  savingGrants.value = true
  grantError.value = ''
  feedback.value = ''
  try {
    const sortedIds = [...checkedDirectIds.value].sort((a, b) => a - b)
    const saved = await rbac3Chain1Api.replaceRoleSystemGrants(
      selectedRoleId.value,
      selectedSystemCode.value,
      currentEtag.value,
      sortedIds,
    )
    grantView.value = saved.view
    currentEtag.value = saved.etag
    checkedDirectIds.value = new Set(saved.view.directUiResourceIds)
    staleConflictBanner.value = false
    helperSuggestion.value = null
    feedback.value = `已保存角色「${saved.view.roleName}」在系统「${selectedSystem.value?.name ?? saved.view.systemCode}」的直接授权（有效界面节点 ${saved.view.effectiveUiResourceIds.length} 项，推导接口 ${saved.view.derivedApiOperationIds.length} 项）`
    const provResp = await rbac3Chain1Api.getRoleProvenanceDetails(selectedRoleId.value, selectedSystemCode.value)
    const provMap = new Map<number, NodeProvenanceDetailVO>()
    for (const item of provResp.data.nodes) provMap.set(item.uiResourceId, item)
    provenanceByUiId.value = provMap
  } catch (cause) {
    if (cause instanceof Rbac3ApiError && cause.status === 412) {
      staleConflictBanner.value = true
      grantError.value = '其他管理员刚刚更新了该角色的系统授权，为避免覆盖他人更改，请点击「加载最新基线并保留我的草稿」核对后再提交。'
    } else {
      grantError.value = formatApiError(cause, '保存角色授权失败')
    }
  } finally {
    savingGrants.value = false
  }
}

async function reloadBaselineKeepingDraft() {
  staleConflictBanner.value = false
  await loadRoleGrants(true)
  feedback.value = '已同步服务器最新授权基线，并保留你刚才勾选的差异草稿供核对提交。'
}

function openCreateRoleModal() {
  editingRole.value = null
  roleForm.code = ''
  roleForm.name = ''
  roleForm.description = ''
  roleModalError.value = ''
  showRoleModal.value = true
}

function openEditRoleModal(role: RoleNodeVO) {
  editingRole.value = role
  roleForm.code = role.code
  roleForm.name = role.name
  roleForm.description = role.description ?? ''
  roleModalError.value = ''
  showRoleModal.value = true
}

async function submitRoleForm() {
  if (roleSubmitting.value) return
  roleSubmitting.value = true
  roleModalError.value = ''
  try {
    if (editingRole.value) {
      await rbac3Chain1Api.updateRole(editingRole.value.id, {
        name: roleForm.name.trim(),
        description: roleForm.description.trim() || undefined,
        version: editingRole.value.version,
      })
      feedback.value = `已更新角色「${roleForm.name.trim()}」`
    } else {
      const created = await rbac3Chain1Api.createRole({
        code: roleForm.code.trim(),
        name: roleForm.name.trim(),
        description: roleForm.description.trim() || undefined,
      })
      selectedRoleId.value = created.data.id
      feedback.value = `已新建全局角色「${created.data.name}」`
    }
    showRoleModal.value = false
    await loadBaseMetadata()
  } catch (cause) {
    roleModalError.value = formatApiError(cause)
  } finally {
    roleSubmitting.value = false
  }
}

function promptToggleRoleStatus(role: RoleNodeVO) {
  const nextStatus = role.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  confirmDialog.value = {
    title: nextStatus === 'DISABLED' ? `停用角色「${role.name}」` : `启用角色「${role.name}」`,
    description:
      nextStatus === 'DISABLED'
        ? `停用后，该角色将立即退出所有会话的有效角色集，且所有途经该角色的继承路径将自动断开（可随时重新启用恢复）。确定停用吗？`
        : `重新启用后，该角色的直接授权与继承传导路径将立即恢复生效。确定启用吗？`,
    confirmText: nextStatus === 'DISABLED' ? '确认停用' : '确认启用',
    danger: nextStatus === 'DISABLED',
    submit: async () => {
      await rbac3Chain1Api.changeRoleStatus(role.id, nextStatus, role.version)
      feedback.value = `已${nextStatus === 'DISABLED' ? '停用' : '启用'}角色「${role.name}」`
      await loadBaseMetadata()
    },
  }
}

function promptDeleteRole(role: RoleNodeVO) {
  confirmDialog.value = {
    title: `删除已停用角色「${role.name}」`,
    description: `仅当角色已停用且在继承图、用户指派、系统授权、部门准入与约束规则中均无引用时才可物理删除。确定删除「${role.name} (${role.code})」吗？`,
    confirmText: '确认删除',
    danger: true,
    submit: async () => {
      await rbac3Chain1Api.deleteRole(role.id)
      feedback.value = `已删除角色「${role.name}」`
      selectedRoleId.value = 0
      await loadBaseMetadata()
    },
  }
}

watch(
  () => route.query.roleId,
  qRole => {
    const id = Number(qRole)
    if (Number.isInteger(id) && id > 0 && id !== selectedRoleId.value && roles.value.some(r => r.id === id)) {
      selectedRoleId.value = id
      void loadRoleGrants(false)
    }
  },
)

onMounted(() => {
  void loadBaseMetadata()
})
</script>

<template>
  <div>
    <PageHeader
      title="角色与系统授权"
      description="维护全局跨系统角色，按业务系统以「登录 LOGIN → 目录 → 菜单 → 按钮」树形结构配置直接授权并核查继承来源。"
    >
      <template #actions>
        <RouterLink
          v-if="selectedRole"
          :to="{ path: '/hierarchy', query: { roleId: selectedRole.id } }"
          custom
          v-slot="{ href, navigate }"
        >
          <NButton tag="a" :href="href" @click="navigate">查看角色继承图 ↗</NButton>
        </RouterLink>
        <span v-perm="'ROLE_MANAGE'">
          <NButton type="primary" data-testid="btn-create-role" @click="openCreateRoleModal">
            新建全局角色
          </NButton>
        </span>
      </template>
    </PageHeader>

    <Notice v-if="feedback" type="success" data-testid="role-grant-feedback">{{ feedback }}</Notice>
    <Notice v-if="baseError" type="error" urgent>{{ baseError }}</Notice>

    <ReadState v-if="loadingBase" :loading="true" />

    <div v-else class="role-grant-layout">
      <!-- 左侧：全局角色列表 -->
      <aside class="surface padded role-list-pane" aria-label="全局角色列表">
        <div class="section-heading" style="padding-top: 0">
          <h2>全局角色（{{ roles.length }}）</h2>
        </div>
        <input
          v-model="roleKeyword"
          placeholder="搜索角色名称或编码…"
          aria-label="搜索角色"
          style="margin-bottom: 10px"
        />

        <ul class="role-selector-list">
          <li
            v-for="role in filteredRoles"
            :key="role.id"
            class="role-selector-item"
            :class="{ 'is-active': role.id === selectedRoleId, 'is-disabled-role': role.status !== 'ENABLED' }"
          >
            <button
              type="button"
              class="role-select-btn"
              :data-testid="`select-role-${role.code}`"
              @click="selectRole(role.id)"
            >
              <div class="role-select-head">
                <strong>{{ role.name }}</strong>
                <StatusTag :value="role.status" />
              </div>
              <div class="role-select-sub">
                <code>{{ role.code }}</code>
                <span v-if="role.builtin" class="builtin-pill">内置</span>
              </div>
            </button>

            <div v-if="role.id === selectedRoleId" class="role-inline-actions">
              <span v-perm="'ROLE_MANAGE'">
                <NButton size="tiny" quaternary @click="openEditRoleModal(role)">编辑</NButton>
              </span>
              <span v-if="!role.builtin" v-perm="'ROLE_MANAGE'">
                <NButton size="tiny" quaternary @click="promptToggleRoleStatus(role)">
                  {{ role.status === 'ENABLED' ? '停用' : '启用' }}
                </NButton>
              </span>
              <span v-if="!role.builtin && role.status === 'DISABLED'" v-perm="'ROLE_MANAGE'">
                <NButton size="tiny" quaternary type="error" @click="promptDeleteRole(role)">删除</NButton>
              </span>
            </div>
          </li>
        </ul>
      </aside>

      <!-- 中部与右侧：系统授权树 + 权限来源与推导接口 -->
      <section class="grant-main-area">
        <!-- 显式上下文横幅 -->
        <div v-if="selectedRole" class="surface grant-context-banner" data-testid="grant-context-banner">
          <div class="context-banner-copy">
            <span class="context-eyebrow">当前授权上下文</span>
            <p>
              正在为角色
              <strong>「{{ selectedRole.name }} ({{ selectedRole.code }})」</strong>
              配置业务系统
              <strong>「{{ selectedSystem?.name ?? selectedSystemCode }}」</strong>
              的直接界面授权
            </p>
          </div>

          <div class="context-banner-controls">
            <label class="inline-picker">
              <span>业务系统</span>
              <select
                aria-label="选择授权业务系统"
                data-testid="grant-system-select"
                :value="selectedSystemCode"
                @change="handleSystemChange"
              >
                <option v-for="sys in systems" :key="sys.id" :value="sys.code">
                  {{ sys.name }} ({{ sys.code }}){{ sys.status !== 'ENABLED' ? ' · 已停用' : '' }}
                </option>
              </select>
            </label>

            <span v-perm="'ROLE_GRANT_SAVE'">
              <NButton
                type="primary"
                data-testid="btn-save-grants"
                :loading="savingGrants"
                :disabled="savingGrants || loadingGrants || !grantDiff.hasChanges"
                @click="saveDirectGrants"
              >
                {{ savingGrants ? '正在保存…' : '保存直接授权' }}
              </NButton>
            </span>
          </div>
        </div>

        <!-- 412 并发版本冲突恢复提示 -->
        <Notice
          v-if="staleConflictBanner"
          type="warning"
          title="检测到并发编辑版本冲突（412 ETag 不匹配）"
          urgent
          data-testid="etag-412-banner"
        >
          <p>{{ grantError }}</p>
          <div style="margin-top: 8px; display: flex; gap: 8px">
            <NButton size="small" type="primary" data-testid="btn-reload-keep-draft" @click="reloadBaselineKeepingDraft">
              加载最新基线并保留我的草稿
            </NButton>
            <NButton size="small" @click="loadRoleGrants(false)">放弃草稿并重载最新授权</NButton>
          </div>
        </Notice>
        <Notice v-else-if="grantError" type="error" urgent>{{ grantError }}</Notice>

        <!-- 父链缺失补齐建议 / 取消父级影响提示 -->
        <Notice
          v-if="helperSuggestion"
          :type="helperSuggestion.type === 'missing-ancestors' ? 'info' : 'warning'"
          data-testid="parent-chain-helper"
        >
          <div class="shell-banner-row">
            <span>{{ helperSuggestion.message }}</span>
            <div style="display: flex; gap: 8px; flex-shrink: 0">
              <NButton
                v-if="helperSuggestion.missingIds.length > 0"
                size="tiny"
                type="primary"
                data-testid="btn-apply-ancestors"
                @click="applySuggestedAncestors"
              >
                一并勾选上级菜单与登录入口
              </NButton>
              <NButton size="tiny" quaternary @click="helperSuggestion = null">知道了</NButton>
            </div>
          </div>
        </Notice>

        <!-- 保存前变更摘要栏 -->
        <div v-if="grantDiff.hasChanges" class="surface diff-summary-strip" data-testid="grant-diff-strip">
          <div>
            <strong>待保存变更：</strong>
            <span v-if="grantDiff.added.length" class="diff-added">
              新增直接授权 {{ grantDiff.added.length }} 项（{{ grantDiff.added.map(n => n.labelZh).join('、') }}）
            </span>
            <span v-if="grantDiff.added.length && grantDiff.removed.length"> · </span>
            <span v-if="grantDiff.removed.length" class="diff-removed">
              撤销直接授权 {{ grantDiff.removed.length }} 项（{{ grantDiff.removed.map(n => n.labelZh).join('、') }}）
            </span>
            <span v-if="grantDiff.stillEffectiveViaInheritance.length" class="diff-inherited-note">
              （提示：其中「{{ grantDiff.stillEffectiveViaInheritance.map(n => n.labelZh).join('、') }}」撤销直接授权后仍通过下级角色继承保持有效）
            </span>
          </div>
          <NButton size="small" @click="discardDraftChanges">放弃未保存修改</NButton>
        </div>

        <div class="grant-tree-and-source">
          <!-- 左侧可折叠树形权限目录 -->
          <div class="surface tree-card">
            <div class="tree-toolbar">
              <input
                v-model="treeKeyword"
                placeholder="筛选权限中文名或编码（自动保留上级路径）…"
                aria-label="筛选权限树"
                data-testid="grant-tree-search"
              />
              <div class="row-actions">
                <NButton size="small" quaternary @click="expandAllNodes">全部展开</NButton>
                <NButton size="small" quaternary @click="collapseToRoots">收起明细</NButton>
              </div>
            </div>

            <ReadState
              v-if="loadingGrants || !grantView || treeRows.length === 0"
              :loading="loadingGrants"
              :empty="!loadingGrants && treeRows.length === 0"
              description="未找到匹配的界面权限节点"
            />

            <div v-else class="perm-tree-list" role="tree" aria-label="界面权限授权树">
              <div
                v-for="row in treeRows"
                :key="row.node.id"
                role="treeitem"
                :aria-expanded="row.hasChildren ? row.expanded : undefined"
                class="perm-tree-row"
                :class="{
                  'is-focused-node': selectedTreeNode?.id === row.node.id,
                  'is-node-disabled': row.node.status !== 'ENABLED' || row.ancestorDisabled,
                }"
                :style="{ paddingLeft: `${14 + row.depth * 22}px` }"
                :data-testid="`tree-row-${row.node.code}`"
                @click="activeNodeId = row.node.id"
              >
                <button
                  v-if="row.hasChildren"
                  type="button"
                  class="tree-expander"
                  :aria-label="row.expanded ? `收起 ${row.node.labelZh}` : `展开 ${row.node.labelZh}`"
                  @click.stop="toggleExpand(row.node.id)"
                >
                  {{ row.expanded ? '▾' : '▸' }}
                </button>
                <span v-else class="tree-expander-placeholder" aria-hidden="true"></span>

                <!-- 目录节点严禁出现勾选框，仅作层级分组容器 -->
                <span
                  v-if="row.node.type === 'DIRECTORY'"
                  class="directory-folder-icon"
                  title="目录节点仅作菜单层级分组，不可直接勾选赋权"
                  aria-hidden="true"
                >
                  ▤
                </span>
                <input
                  v-else
                  type="checkbox"
                  :aria-label="`直接授予 ${row.node.labelZh}`"
                  :data-testid="`check-ui-${row.node.code}`"
                  :checked="checkedDirectIds.has(row.node.id)"
                  :disabled="!auth.has('ROLE_GRANT_SAVE')"
                  :title="auth.permDisabledReason('ROLE_GRANT_SAVE')"
                  @click.stop
                  @change="toggleDirectGrant(row.node)"
                />

                <div class="tree-node-main">
                  <span class="tree-node-title">{{ row.node.labelZh }}</span>
                  <code class="tree-node-code">{{ row.node.code }}</code>
                  <span class="tree-type-pill" :class="`type-${row.node.type.toLowerCase()}`">
                    {{ UI_TYPE_LABELS[row.node.type] }}
                  </span>
                </div>

                <div class="tree-node-badges">
                  <span v-if="row.node.type === 'DIRECTORY'" class="muted" style="font-size: 12px">仅分组</span>
                  <template v-else>
                    <NTag
                      v-if="checkedDirectIds.has(row.node.id)"
                      size="small"
                      type="info"
                      :bordered="false"
                    >
                      直接
                    </NTag>
                    <NTag
                      v-if="inheritedFromJuniorSet.has(row.node.id)"
                      size="small"
                      type="default"
                      :bordered="false"
                    >
                      继承
                    </NTag>
                    <NTag
                      v-if="row.node.status !== 'ENABLED'"
                      size="small"
                      type="warning"
                      :bordered="false"
                    >
                      节点已停用
                    </NTag>
                    <NTag
                      v-else-if="row.ancestorDisabled"
                      size="small"
                      type="warning"
                      :bordered="false"
                    >
                      上级停用阻断
                    </NTag>
                    <NTag
                      v-else-if="row.node.effectivelyGranted"
                      size="small"
                      type="success"
                      :bordered="false"
                    >
                      有效
                    </NTag>
                  </template>
                </div>
              </div>
            </div>
          </div>

          <!-- 右侧：选中节点的权限来源路径与自动推导接口抽屉 -->
          <aside class="surface padded provenance-pane" aria-label="权限来源与自动推导接口">
            <template v-if="selectedTreeNode">
              <div class="section-heading" style="padding-top: 0">
                <div>
                  <h2>{{ selectedTreeNode.labelZh }}</h2>
                  <TechText :value="selectedTreeNode.code" />
                </div>
                <StatusTag :value="selectedTreeNode.type" />
              </div>

              <div class="provenance-status-box">
                <div>
                  <span class="muted">节点运行状态：</span>
                  <StatusTag :value="selectedTreeNode.status" />
                  <NTag
                    v-if="selectedNodeProvenance?.ancestorDisabled"
                    size="small"
                    type="warning"
                    :bordered="false"
                    style="margin-left: 6px"
                  >
                    受上级停用阻断
                  </NTag>
                </div>
                <div v-if="selectedTreeNode.type !== 'DIRECTORY'">
                  <span class="muted">已保存生效结论：</span>
                  <NTag
                    size="small"
                    :type="selectedTreeNode.effectivelyGranted ? 'success' : 'default'"
                    :bordered="false"
                  >
                    {{ selectedTreeNode.effectivelyGranted ? '当前角色已生效' : '当前角色未生效' }}
                  </NTag>
                </div>
              </div>

              <section class="subsection">
                <h3>权限来源路径</h3>
                <p v-if="selectedTreeNode.type === 'DIRECTORY'" class="help-text">
                  目录（DIRECTORY）仅用于组织下级菜单层级，不直接参与勾选授权；停用目录会级联阻断其下全部子菜单与按钮。
                </p>
                <div
                  v-else-if="!selectedNodeProvenance || selectedNodeProvenance.paths.length === 0"
                  class="empty-provenance-card"
                >
                  当前角色既未直接获授该节点，也未通过下级角色继承该节点。
                </div>
                <div v-else class="provenance-path-cards">
                  <div
                    v-for="(pathItem, idx) in selectedNodeProvenance.paths"
                    :key="idx"
                    class="provenance-card"
                    :class="{ 'is-broken-path': !pathItem.effective }"
                    data-testid="provenance-path-card"
                  >
                    <div class="provenance-card-head">
                      <strong>
                        {{ pathItem.roleCodes.length === 1 ? '本角色直接授权' : `继承路径 ${idx + 1}` }}
                      </strong>
                      <NTag size="small" :type="pathItem.effective ? 'success' : 'warning'" :bordered="false">
                        {{ pathItem.effective ? '状态：有效' : '状态：已断开' }}
                      </NTag>
                    </div>
                    <div class="provenance-chain">
                      {{ pathItem.roleCodes.join(' → ') }}
                    </div>
                    <p v-if="pathItem.brokenReasonZh" class="broken-reason-text">
                      断开原因：{{ pathItem.brokenReasonZh }}
                    </p>
                  </div>
                </div>
              </section>

              <section class="subsection">
                <details class="derived-api-drawer" :open="(selectedNodeProvenance?.boundApis.length ?? 0) > 0">
                  <summary>
                    自动推导的接口（只读 · 绑定本节点 {{ selectedNodeProvenance?.boundApis.length ?? 0 }} 项，当前角色全系统共推导 {{ grantView?.derivedApiOperationIds.length ?? 0 }} 项）
                  </summary>
                  <p class="help-text" style="margin: 8px 0">
                    管理员只为角色授予界面菜单与按钮，后端受保护接口由「界面节点 ↔ 接口绑定」自动推导放行。
                  </p>
                  <div v-if="!selectedNodeProvenance?.boundApis.length" class="muted" style="font-size: 13px">
                    该节点未直接绑定受保护后端接口。
                  </div>
                  <ul v-else class="bound-api-list">
                    <li v-for="api in selectedNodeProvenance.boundApis" :key="api.id" class="bound-api-item">
                      <div class="bound-api-route">
                        <span class="http-method-badge">{{ api.method }}</span>
                        <code>{{ api.pathTemplate }}</code>
                      </div>
                      <div class="bound-api-meta">
                        <span class="muted">操作标识：<code>{{ api.operationId }}</code></span>
                        <StatusTag :value="api.enabled ? 'ENABLED' : 'DISABLED'" />
                      </div>
                    </li>
                  </ul>
                  <div v-if="auth.canVisit('/resources')" style="margin-top: 8px">
                    <RouterLink :to="{ path: '/resources', query: { system: selectedSystemCode } }">
                      前往权限目录与接口关联维护绑定 ↗
                    </RouterLink>
                  </div>
                </details>
              </section>
            </template>
          </aside>
        </div>
      </section>
    </div>

    <!-- 新建/编辑全局角色弹窗 -->
    <NModal
      v-model:show="showRoleModal"
      preset="card"
      :title="editingRole ? `编辑角色「${editingRole.name}」` : '新建全局跨系统角色'"
      class="editor-modal"
    >
      <form class="record-form" @submit.prevent="submitRoleForm">
        <div class="field">
          <label for="role-code-input">角色编码（全局唯一）</label>
          <input
            id="role-code-input"
            v-model="roleForm.code"
            :disabled="Boolean(editingRole)"
            placeholder="例如：COLLEGE_SECRETARY"
            required
          />
        </div>
        <div class="field">
          <label for="role-name-input">角色中文名称</label>
          <input
            id="role-name-input"
            v-model="roleForm.name"
            placeholder="例如：学院教学秘书"
            required
          />
        </div>
        <div class="field">
          <label for="role-desc-input">职责说明（可选）</label>
          <input
            id="role-desc-input"
            v-model="roleForm.description"
            placeholder="简述该角色的跨系统业务职责"
          />
        </div>
        <Notice v-if="roleModalError" type="error" urgent>{{ roleModalError }}</Notice>
        <div class="dialog-actions">
          <NButton :disabled="roleSubmitting" @click="showRoleModal = false">取消</NButton>
          <NButton type="primary" attr-type="submit" :loading="roleSubmitting" :disabled="roleSubmitting">
            保存角色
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
