<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NModal, NTag } from 'naive-ui'
import {
  formatApiError,
  rbac3AdminApi,
  type ApiOperationCatalogVO,
  type ManifestApiItemPayload,
  type ManifestPreviewVO,
  type ManifestUiItemPayload,
  type SystemResourceCatalogVO,
  type SystemSummaryVO,
  type UiResourceCatalogVO,
} from '@/api/rbac3'
import ConfirmAction from '@/components/ConfirmAction.vue'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import StatusTag from '@/components/StatusTag.vue'
import TechText from '@/components/TechText.vue'
import { useAuthStore } from '@/stores/auth'
import {
  defaultExpandedNodeIds,
  flattenVisiblePermissionTree,
  UI_TYPE_LABELS,
} from '@/utils/permissionTree'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const loading = ref(false)
const error = ref('')
const feedback = ref('')

const systems = ref<SystemSummaryVO[]>([])
const selectedSystemCode = ref('course-project-management')
const catalog = ref<SystemResourceCatalogVO | null>(null)
const activeTab = ref<'tree' | 'apis'>('tree')

const treeKeyword = ref('')
const apiKeyword = ref('')
const expandedIds = ref<Set<number>>(new Set())
const selectedUiId = ref<number | null>(null)

// UI 节点新建/编辑弹窗
const showUiModal = ref(false)
const editingUi = ref<UiResourceCatalogVO | null>(null)
const uiSubmitting = ref(false)
const uiModalError = ref('')
const uiForm = reactive({
  parentId: null as number | null,
  type: 'MENU' as 'DIRECTORY' | 'MENU' | 'BUTTON',
  code: '',
  labelZh: '',
  frontendPath: '',
  descriptionZh: '',
})

// 节点关联受保护接口弹窗
const showBindingModal = ref(false)
const bindingSubmitting = ref(false)
const bindingError = ref('')
const bindingApiIds = ref<Set<number>>(new Set())

// 统一流程：登记/编辑后端接口 + 同步绑定界面节点
const showApiModal = ref(false)
const editingApi = ref<ApiOperationCatalogVO | null>(null)
const apiSubmitting = ref(false)
const apiModalError = ref('')
const apiForm = reactive({
  operationId: '',
  method: 'GET',
  pathTemplate: '/api/',
  accessPolicy: 'PROTECTED' as 'PROTECTED' | 'AUTHENTICATED' | 'PUBLIC',
  status: 'ENABLED' as 'ENABLED' | 'DISABLED',
  boundUiResourceIds: [] as number[],
})

// 清单导入预览与原子同步弹窗
const showManifestModal = ref(false)
const manifestJsonText = ref('')
const manifestPreview = ref<ManifestPreviewVO | null>(null)
const manifestBusy = ref(false)
const manifestError = ref('')

const confirmDialog = ref<{
  title: string
  description: string
  confirmText?: string
  danger?: boolean
  submit: () => Promise<void>
} | null>(null)

let catalogSeq = 0

const treeRows = computed(() => {
  const nodes = catalog.value?.uiNodes ?? []
  return flattenVisiblePermissionTree(
    nodes,
    expandedIds.value,
    treeKeyword.value,
    node => node.boundApis.map(a => `${a.operationId} ${a.pathTemplate}`).join(' '),
  )
})

const selectedUiNode = computed<UiResourceCatalogVO | null>(() => {
  const list = catalog.value?.uiNodes ?? []
  return list.find(n => n.id === selectedUiId.value) ?? list[0] ?? null
})

const parentCandidates = computed(() =>
  (catalog.value?.uiNodes ?? []).filter(
    n => n.type !== 'BUTTON' && (!editingUi.value || n.id !== editingUi.value.id),
  ),
)

const grantableUiNodes = computed(() =>
  (catalog.value?.uiNodes ?? []).filter(n => n.type !== 'DIRECTORY'),
)

const protectedApis = computed(() =>
  (catalog.value?.apiOperations ?? []).filter(a => a.accessPolicy === 'PROTECTED'),
)

const filteredApis = computed(() => {
  const list = catalog.value?.apiOperations ?? []
  const kw = apiKeyword.value.trim().toLowerCase()
  if (!kw) return list
  return list.filter(
    a =>
      a.operationId.toLowerCase().includes(kw)
      || a.pathTemplate.toLowerCase().includes(kw)
      || a.method.toLowerCase().includes(kw)
      || a.boundUiCodes.some(c => c.toLowerCase().includes(kw)),
  )
})

async function loadSystemsAndCatalog() {
  loading.value = true
  error.value = ''
  try {
    const sysResp = await rbac3AdminApi.listSystems()
    systems.value = sysResp.data
    const qSys = typeof route.query.system === 'string' ? route.query.system : ''
    if (qSys && systems.value.some(s => s.code === qSys)) {
      selectedSystemCode.value = qSys
    } else if (!systems.value.some(s => s.code === selectedSystemCode.value) && systems.value[0]) {
      selectedSystemCode.value = systems.value[0].code
    }
    await loadCatalog()
  } catch (cause) {
    error.value = formatApiError(cause, '加载系统资源目录失败')
  } finally {
    loading.value = false
  }
}

async function loadCatalog() {
  if (!selectedSystemCode.value) return
  const seq = ++catalogSeq
  loading.value = true
  error.value = ''
  try {
    const resp = await rbac3AdminApi.getSystemResourceCatalog(selectedSystemCode.value)
    if (seq !== catalogSeq) return
    catalog.value = resp.data
    expandedIds.value = defaultExpandedNodeIds(resp.data.uiNodes)
    if (!resp.data.uiNodes.some(n => n.id === selectedUiId.value)) {
      selectedUiId.value = resp.data.uiNodes[0]?.id ?? null
    }
  } catch (cause) {
    if (seq === catalogSeq) {
      error.value = formatApiError(cause, '读取权限目录与接口关联失败')
    }
  } finally {
    if (seq === catalogSeq) {
      loading.value = false
    }
  }
}

function handleSystemChange(event: Event) {
  selectedSystemCode.value = (event.target as HTMLSelectElement).value
  auth.targetSystem = selectedSystemCode.value
  feedback.value = ''
  void router.replace({ path: '/resources', query: { system: selectedSystemCode.value } })
  void loadCatalog()
}

function toggleExpand(id: number) {
  const next = new Set(expandedIds.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  expandedIds.value = next
}

function openCreateUiModal(defaultParent?: UiResourceCatalogVO | null) {
  editingUi.value = null
  const loginRoot = catalog.value?.uiNodes.find(n => n.code === 'LOGIN') ?? null
  const parent = defaultParent && defaultParent.type !== 'BUTTON' ? defaultParent : loginRoot
  uiForm.parentId = parent?.id ?? null
  uiForm.type = parent?.type === 'MENU' && parent.code !== 'LOGIN' ? 'BUTTON' : 'MENU'
  uiForm.code = ''
  uiForm.labelZh = ''
  uiForm.frontendPath = ''
  uiForm.descriptionZh = ''
  uiModalError.value = ''
  showUiModal.value = true
}

function openEditUiModal(node: UiResourceCatalogVO) {
  editingUi.value = node
  uiForm.parentId = node.parentId
  uiForm.type = node.type
  uiForm.code = node.code
  uiForm.labelZh = node.labelZh
  uiForm.frontendPath = node.frontendPath ?? ''
  uiForm.descriptionZh = node.descriptionZh ?? ''
  uiModalError.value = ''
  showUiModal.value = true
}

async function submitUiForm() {
  if (uiSubmitting.value) return
  uiSubmitting.value = true
  uiModalError.value = ''
  try {
    if (editingUi.value) {
      const updated = await rbac3AdminApi.updateUiResource(editingUi.value.id, {
        parentId: uiForm.parentId,
        type: uiForm.type,
        labelZh: uiForm.labelZh.trim(),
        frontendPath: uiForm.frontendPath.trim() || undefined,
        descriptionZh: uiForm.descriptionZh.trim() || undefined,
        version: editingUi.value.version,
      })
      selectedUiId.value = updated.data.id
      feedback.value = `已更新界面权限节点「${updated.data.labelZh}」`
    } else {
      const created = await rbac3AdminApi.createUiResource(selectedSystemCode.value, {
        parentId: uiForm.parentId,
        type: uiForm.type,
        code: uiForm.code.trim(),
        labelZh: uiForm.labelZh.trim(),
        frontendPath: uiForm.frontendPath.trim() || undefined,
        descriptionZh: uiForm.descriptionZh.trim() || undefined,
      })
      selectedUiId.value = created.data.id
      feedback.value = `已新建界面权限节点「${created.data.labelZh}」`
    }
    showUiModal.value = false
    await loadCatalog()
  } catch (cause) {
    uiModalError.value = formatApiError(cause)
  } finally {
    uiSubmitting.value = false
  }
}

function openNodeBindingModal(node: UiResourceCatalogVO) {
  selectedUiId.value = node.id
  bindingApiIds.value = new Set(node.boundApis.map(a => a.id))
  bindingError.value = ''
  showBindingModal.value = true
}

function toggleBindingApi(apiId: number) {
  const next = new Set(bindingApiIds.value)
  if (next.has(apiId)) next.delete(apiId)
  else next.add(apiId)
  bindingApiIds.value = next
}

async function submitNodeBindings() {
  if (!selectedUiNode.value || bindingSubmitting.value) return
  bindingSubmitting.value = true
  bindingError.value = ''
  try {
    await rbac3AdminApi.replaceUiResourceApiMappings(selectedUiNode.value.id, [...bindingApiIds.value])
    showBindingModal.value = false
    feedback.value = `已更新节点「${selectedUiNode.value.labelZh}」关联的受保护接口（共 ${bindingApiIds.value.size} 项）`
    await loadCatalog()
  } catch (cause) {
    bindingError.value = formatApiError(cause)
  } finally {
    bindingSubmitting.value = false
  }
}

function openCreateApiModal(preboundUi?: UiResourceCatalogVO | null) {
  editingApi.value = null
  apiForm.operationId = ''
  apiForm.method = 'GET'
  apiForm.pathTemplate = '/api/'
  apiForm.accessPolicy = 'PROTECTED'
  apiForm.status = 'ENABLED'
  apiForm.boundUiResourceIds =
    preboundUi && preboundUi.type !== 'DIRECTORY' ? [preboundUi.id] : []
  apiModalError.value = ''
  showApiModal.value = true
}

function openEditApiModal(api: ApiOperationCatalogVO) {
  editingApi.value = api
  apiForm.operationId = api.operationId
  apiForm.method = api.method
  apiForm.pathTemplate = api.pathTemplate
  apiForm.accessPolicy = api.accessPolicy
  apiForm.status = api.enabled ? 'ENABLED' : 'DISABLED'
  apiForm.boundUiResourceIds = [...api.boundUiResourceIds]
  apiModalError.value = ''
  showApiModal.value = true
}

function toggleApiFormUiId(uiId: number) {
  const idx = apiForm.boundUiResourceIds.indexOf(uiId)
  if (idx >= 0) apiForm.boundUiResourceIds.splice(idx, 1)
  else apiForm.boundUiResourceIds.push(uiId)
}

async function submitApiForm() {
  if (apiSubmitting.value) return
  apiModalError.value = ''
  const effectiveUiIds = apiForm.accessPolicy === 'PROTECTED' ? apiForm.boundUiResourceIds : []
  if (apiForm.accessPolicy === 'PROTECTED' && apiForm.status === 'ENABLED' && effectiveUiIds.length === 0) {
    apiModalError.value = '处于启用状态的受保护（PROTECTED）接口必须至少勾选一个菜单或按钮节点作为权限来源'
    return
  }

  apiSubmitting.value = true
  try {
    if (editingApi.value) {
      await rbac3AdminApi.updateApiOperation(editingApi.value.id, {
        method: apiForm.method,
        pathTemplate: apiForm.pathTemplate.trim(),
        accessPolicy: apiForm.accessPolicy,
        boundUiResourceIds: effectiveUiIds,
        version: editingApi.value.version,
      })
      feedback.value = `已更新接口「${editingApi.value.operationId}」及其界面节点关联`
    } else {
      await rbac3AdminApi.createApiOperation(selectedSystemCode.value, {
        operationId: apiForm.operationId.trim(),
        method: apiForm.method,
        pathTemplate: apiForm.pathTemplate.trim(),
        accessPolicy: apiForm.accessPolicy,
        status: apiForm.status,
        boundUiResourceIds: effectiveUiIds,
      })
      feedback.value = `已登记接口「${apiForm.operationId.trim()}」并完成权限节点绑定`
    }
    showApiModal.value = false
    await loadCatalog()
  } catch (cause) {
    apiModalError.value = formatApiError(cause)
  } finally {
    apiSubmitting.value = false
  }
}

function promptToggleUiStatus(node: UiResourceCatalogVO) {
  const next = node.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  confirmDialog.value = {
    title: `${next === 'DISABLED' ? '停用' : '启用'}权限节点「${node.labelZh}」`,
    description:
      next === 'DISABLED'
        ? `停用后，该节点及其全部下级子菜单与按钮在所有角色会话中均将暂停生效。确定停用吗？`
        : `重新启用后，已获授该节点的角色将立即恢复生效。确定启用吗？`,
    confirmText: next === 'DISABLED' ? '确认停用' : '确认启用',
    danger: next === 'DISABLED',
    submit: async () => {
      await rbac3AdminApi.changeUiResourceStatus(node.id, next, node.version)
      feedback.value = `已${next === 'DISABLED' ? '停用' : '启用'}节点「${node.labelZh}」`
      await loadCatalog()
    },
  }
}

function promptDeleteUi(node: UiResourceCatalogVO) {
  confirmDialog.value = {
    title: `删除权限节点「${node.labelZh}」`,
    description: `仅当节点已停用、无下级子节点且无角色直接授权或约束引用时可物理删除。确定删除「${node.code}」吗？`,
    submit: async () => {
      await rbac3AdminApi.deleteUiResource(node.id)
      feedback.value = `已删除节点「${node.labelZh}」`
      selectedUiId.value = null
      await loadCatalog()
    },
  }
}

function promptToggleApiStatus(api: ApiOperationCatalogVO) {
  const next = api.enabled ? 'DISABLED' : 'ENABLED'
  confirmDialog.value = {
    title: `${next === 'DISABLED' ? '停用' : '启用'}后端接口「${api.operationId}」`,
    description:
      next === 'DISABLED'
        ? `停用后，路由守门层将按默认拒绝策略立即拦截「${api.method} ${api.pathTemplate}」。确定停用吗？`
        : `确定重新启用「${api.method} ${api.pathTemplate}」吗？`,
    confirmText: next === 'DISABLED' ? '确认停用' : '确认启用',
    danger: next === 'DISABLED',
    submit: async () => {
      await rbac3AdminApi.changeApiOperationStatus(api.id, next, api.version)
      feedback.value = `已${next === 'DISABLED' ? '停用' : '启用'}接口「${api.operationId}」`
      await loadCatalog()
    },
  }
}

function promptDeleteApi(api: ApiOperationCatalogVO) {
  confirmDialog.value = {
    title: `删除已停用接口「${api.operationId}」`,
    description: `确定物理删除已停用接口「${api.method} ${api.pathTemplate}」及其映射记录吗？`,
    submit: async () => {
      await rbac3AdminApi.deleteApiOperation(api.id)
      feedback.value = `已删除接口「${api.operationId}」`
      await loadCatalog()
    },
  }
}

function openManifestModal() {
  manifestPreview.value = null
  manifestError.value = ''
  const byId = new Map((catalog.value?.uiNodes ?? []).map(u => [u.id, u.code]))
  const samplePayload: {
    uiResources: ManifestUiItemPayload[]
    apiOperations: ManifestApiItemPayload[]
  } = {
    uiResources: (catalog.value?.uiNodes ?? []).map(u => ({
      code: u.code,
      parentCode: u.parentId ? (byId.get(u.parentId) ?? null) : null,
      type: u.type,
      labelZh: u.labelZh,
      frontendPath: u.frontendPath,
      status: u.status,
    })),
    apiOperations: (catalog.value?.apiOperations ?? []).slice(0, 8).map(a => ({
      operationId: a.operationId,
      method: a.method,
      pathTemplate: a.pathTemplate,
      accessPolicy: a.accessPolicy,
      status: a.enabled ? 'ENABLED' : 'DISABLED',
      boundUiCodes: a.boundUiCodes,
    })),
  }
  manifestJsonText.value = JSON.stringify(samplePayload, null, 2)
  showManifestModal.value = true
}

function parseManifestJson(): { uiResources: ManifestUiItemPayload[]; apiOperations: ManifestApiItemPayload[] } | null {
  try {
    const parsed = JSON.parse(manifestJsonText.value)
    return {
      uiResources: Array.isArray(parsed.uiResources) ? parsed.uiResources : [],
      apiOperations: Array.isArray(parsed.apiOperations) ? parsed.apiOperations : [],
    }
  } catch {
    manifestError.value = '清单 JSON 语法格式有误，请检查括号与引号'
    return null
  }
}

async function runManifestPreview() {
  manifestError.value = ''
  const payload = parseManifestJson()
  if (!payload || manifestBusy.value) return
  manifestBusy.value = true
  try {
    const resp = await rbac3AdminApi.previewSystemManifest(selectedSystemCode.value, payload)
    manifestPreview.value = resp.data
  } catch (cause) {
    manifestError.value = formatApiError(cause, '清单预览校验失败')
  } finally {
    manifestBusy.value = false
  }
}

async function commitManifestSync() {
  manifestError.value = ''
  const payload = parseManifestJson()
  if (!payload || manifestBusy.value) return
  manifestBusy.value = true
  try {
    await rbac3AdminApi.syncSystemManifest(selectedSystemCode.value, payload)
    showManifestModal.value = false
    feedback.value = `已原子同步系统「${selectedSystemCode.value}」的权限与接口清单`
    await loadCatalog()
  } catch (cause) {
    manifestError.value = formatApiError(cause, '清单原子同步失败（已整体回滚）')
  } finally {
    manifestBusy.value = false
  }
}

onMounted(() => {
  void loadSystemsAndCatalog()
})
</script>

<template>
  <div>
    <PageHeader
      title="权限目录与接口关联"
      description="在同一工作流内维护「登录 LOGIN → 目录 → 菜单 → 按钮」层级树、受保护接口绑定及清单差异预览同步。"
    >
      <template #actions>
        <NButton data-testid="btn-open-manifest" @click="openManifestModal">
          清单导入与差异预览
        </NButton>
        <span v-perm="'RESOURCE_EDIT'">
          <NButton @click="openCreateApiModal(selectedUiNode)">登记后端接口</NButton>
        </span>
        <span v-perm="'RESOURCE_EDIT'">
          <NButton type="primary" data-testid="btn-create-ui" @click="openCreateUiModal(selectedUiNode)">
            新建权限节点
          </NButton>
        </span>
      </template>
    </PageHeader>

    <Notice v-if="feedback" type="success">{{ feedback }}</Notice>
    <Notice v-if="error" type="error" urgent>{{ error }}</Notice>

    <section class="surface toolbar" style="justify-content: space-between; margin-bottom: 16px">
      <div class="row-actions" style="flex-wrap: wrap; gap: 12px">
        <label class="inline-picker">
          <span>业务系统</span>
          <select aria-label="选择业务系统" :value="selectedSystemCode" @change="handleSystemChange">
            <option v-for="sys in systems" :key="sys.id" :value="sys.code">
              {{ sys.name }} ({{ sys.code }})
            </option>
          </select>
        </label>

        <div class="segmented-tabs" role="tablist" aria-label="资源视图切换">
          <button
            type="button"
            role="tab"
            :aria-selected="activeTab === 'tree'"
            :class="{ 'is-active': activeTab === 'tree' }"
            @click="activeTab = 'tree'"
          >
            界面权限目录树（{{ catalog?.uiNodes.length ?? 0 }}）
          </button>
          <button
            type="button"
            role="tab"
            :aria-selected="activeTab === 'apis'"
            :class="{ 'is-active': activeTab === 'apis' }"
            @click="activeTab = 'apis'"
          >
            后端接口台账（{{ catalog?.apiOperations.length ?? 0 }}）
          </button>
        </div>
      </div>

      <input
        v-if="activeTab === 'tree'"
        v-model="treeKeyword"
        placeholder="搜索权限名称、编码或关联接口（自动保留父链）…"
        aria-label="搜索权限目录树"
        style="max-width: 330px"
      />
      <input
        v-else
        v-model="apiKeyword"
        placeholder="搜索 operationId、HTTP 方法或路径模板…"
        aria-label="搜索接口台账"
        style="max-width: 330px"
      />
    </section>

    <ReadState v-if="loading && !catalog" :loading="true" />

    <!-- 视图一：树形权限目录 + 右侧节点接口关联面板 -->
    <div v-else-if="activeTab === 'tree'" class="grant-tree-and-source">
      <div class="surface table-scroll">
        <table class="data-table">
          <thead>
            <tr>
              <th>权限层级与名称</th>
              <th>权限编码</th>
              <th>节点类型</th>
              <th>状态</th>
              <th>已关联接口</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="row in treeRows"
              :key="row.node.id"
              :class="{ 'is-selected-row': selectedUiNode?.id === row.node.id }"
              style="cursor: pointer"
              @click="selectedUiId = row.node.id"
            >
              <td>
                <div class="dir-tree-cell" :style="{ paddingLeft: `${row.depth * 20}px` }">
                  <button
                    v-if="row.hasChildren"
                    type="button"
                    class="tree-expander"
                    :aria-label="row.expanded ? '收起' : '展开'"
                    @click.stop="toggleExpand(row.node.id)"
                  >
                    {{ row.expanded ? '▾' : '▸' }}
                  </button>
                  <span v-else class="tree-expander-placeholder" aria-hidden="true"></span>
                  <strong>{{ row.node.labelZh }}</strong>
                  <span v-if="row.node.frontendPath" class="muted" style="font-size: 12px">
                    {{ row.node.frontendPath }}
                  </span>
                </div>
              </td>
              <td><code>{{ row.node.code }}</code></td>
              <td><StatusTag :value="row.node.type" /></td>
              <td>
                <StatusTag :value="row.node.status" />
                <NTag v-if="row.ancestorDisabled" size="small" type="warning" :bordered="false" style="margin-left: 4px">
                  上级已停用
                </NTag>
              </td>
              <td>
                <span v-if="row.node.type === 'DIRECTORY'" class="muted">分组容器（不绑接口）</span>
                <span v-else-if="row.node.boundApis.length === 0" class="muted">未关联接口</span>
                <NTag v-else size="small" type="info" :bordered="false">
                  {{ row.node.boundApis.length }} 个受保护接口
                </NTag>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <aside v-if="selectedUiNode" class="surface padded provenance-pane" aria-label="节点详情与接口关联">
        <div class="section-heading" style="padding-top: 0">
          <div>
            <h2>{{ selectedUiNode.labelZh }}</h2>
            <TechText :value="selectedUiNode.code" />
          </div>
          <StatusTag :value="selectedUiNode.type" />
        </div>

        <dl class="description-grid">
          <div>
            <dt>前端路由路径</dt>
            <dd>{{ selectedUiNode.frontendPath || '—（非路由节点）' }}</dd>
          </div>
          <div>
            <dt>节点启用状态</dt>
            <dd>
              <StatusTag :value="selectedUiNode.status" />
              <span v-if="selectedUiNode.protectedCore" class="builtin-pill" style="margin-left: 6px">核心自举保护</span>
            </dd>
          </div>
        </dl>

        <div class="row-actions" style="flex-wrap: wrap; margin-bottom: 14px">
          <span v-perm="'RESOURCE_EDIT'">
            <NButton size="small" @click="openEditUiModal(selectedUiNode)">编辑节点</NButton>
          </span>
          <span v-if="selectedUiNode.type !== 'BUTTON'" v-perm="'RESOURCE_EDIT'">
            <NButton size="small" @click="openCreateUiModal(selectedUiNode)">新建下级节点</NButton>
          </span>
          <span v-if="!selectedUiNode.protectedCore" v-perm="'RESOURCE_EDIT'">
            <NButton size="small" @click="promptToggleUiStatus(selectedUiNode)">
              {{ selectedUiNode.status === 'ENABLED' ? '停用节点' : '启用节点' }}
            </NButton>
          </span>
          <span v-if="!selectedUiNode.protectedCore && selectedUiNode.status === 'DISABLED'" v-perm="'RESOURCE_EDIT'">
            <NButton size="small" type="error" @click="promptDeleteUi(selectedUiNode)">删除节点</NButton>
          </span>
        </div>

        <section class="subsection">
          <div class="section-heading">
            <h3>关联的后端受保护接口（{{ selectedUiNode.boundApis.length }}）</h3>
            <div v-if="selectedUiNode.type !== 'DIRECTORY'" class="row-actions">
              <span v-perm="'RESOURCE_EDIT'">
                <NButton size="tiny" @click="openNodeBindingModal(selectedUiNode)">选择已有接口绑定</NButton>
              </span>
              <span v-perm="'RESOURCE_EDIT'">
                <NButton size="tiny" type="primary" @click="openCreateApiModal(selectedUiNode)">新登记接口并绑定</NButton>
              </span>
            </div>
          </div>

          <Notice v-if="selectedUiNode.type === 'DIRECTORY'" type="info">
            目录（DIRECTORY）仅承担导航分组，不直接授予角色，也不绑定后端受保护接口。
          </Notice>
          <p v-else-if="selectedUiNode.boundApis.length === 0" class="muted">
            当前菜单/按钮尚未绑定任何受保护后端接口。
          </p>
          <ul v-else class="bound-api-list">
            <li v-for="api in selectedUiNode.boundApis" :key="api.id" class="bound-api-item">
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
        </section>
      </aside>
    </div>

    <!-- 视图二：后端接口与关联节点台账 -->
    <section v-else class="surface table-scroll">
      <table class="data-table">
        <thead>
          <tr>
            <th>方法与路由模板</th>
            <th>操作标识 (operationId)</th>
            <th>访问策略</th>
            <th>状态</th>
            <th>关联的界面权限节点</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="api in filteredApis" :key="api.id">
            <td>
              <span class="http-method-badge">{{ api.method }}</span>
              <code style="margin-left: 6px">{{ api.pathTemplate }}</code>
            </td>
            <td><code>{{ api.operationId }}</code></td>
            <td><StatusTag :value="api.accessPolicy" /></td>
            <td><StatusTag :value="api.enabled ? 'ENABLED' : 'DISABLED'" /></td>
            <td>
              <span v-if="!api.mappingApplicable" class="muted">
                公开/仅需登录接口（映射不适用）
              </span>
              <div v-else style="display: flex; flex-wrap: wrap; gap: 4px">
                <NTag v-for="code in api.boundUiCodes" :key="code" size="small" type="info" :bordered="false">
                  {{ code }}
                </NTag>
              </div>
            </td>
            <td class="row-actions">
              <span v-perm="'RESOURCE_EDIT'">
                <NButton size="tiny" @click="openEditApiModal(api)">编辑与绑定</NButton>
              </span>
              <span v-if="!api.protectedCore" v-perm="'RESOURCE_EDIT'">
                <NButton size="tiny" @click="promptToggleApiStatus(api)">
                  {{ api.enabled ? '停用' : '启用' }}
                </NButton>
              </span>
              <span v-if="!api.protectedCore && !api.enabled" v-perm="'RESOURCE_EDIT'">
                <NButton size="tiny" type="error" @click="promptDeleteApi(api)">删除</NButton>
              </span>
            </td>
          </tr>
        </tbody>
      </table>
    </section>

    <!-- 弹窗 1：新建/编辑 UI 节点 -->
    <NModal
      v-model:show="showUiModal"
      preset="card"
      :title="editingUi ? `编辑界面节点「${editingUi.labelZh}」` : '新建界面权限树节点'"
      class="editor-modal"
    >
      <form class="record-form" @submit.prevent="submitUiForm">
        <div class="field">
          <label for="ui-parent-select">上级父节点</label>
          <select
            id="ui-parent-select"
            v-model="uiForm.parentId"
            :disabled="editingUi?.code === 'LOGIN'"
          >
            <option v-if="editingUi?.code === 'LOGIN'" :value="null">（顶层 LOGIN 根入口，无父节点）</option>
            <option v-for="p in parentCandidates" :key="p.id" :value="p.id">
              [{{ UI_TYPE_LABELS[p.type] }}] {{ p.labelZh }} ({{ p.code }})
            </option>
          </select>
        </div>
        <div class="field">
          <label for="ui-type-select">节点类型</label>
          <select id="ui-type-select" v-model="uiForm.type" :disabled="editingUi?.code === 'LOGIN'">
            <option value="DIRECTORY">目录（DIRECTORY · 仅分组不可勾选授权）</option>
            <option value="MENU">菜单（MENU · 页面导航入口）</option>
            <option value="BUTTON">按钮（BUTTON · 页面内操作权限）</option>
          </select>
        </div>
        <div class="field">
          <label for="ui-code-input">权限短码</label>
          <input id="ui-code-input" v-model="uiForm.code" :disabled="Boolean(editingUi)" placeholder="例如：COURSE_EXPORT" required />
        </div>
        <div class="field">
          <label for="ui-label-input">中文名称</label>
          <input id="ui-label-input" v-model="uiForm.labelZh" placeholder="例如：导出课程花名册" required />
        </div>
        <div v-if="uiForm.type === 'MENU'" class="field">
          <label for="ui-path-input">前端路由路径（可选）</label>
          <input id="ui-path-input" v-model="uiForm.frontendPath" placeholder="例如：/admin/courses" />
        </div>
        <div class="field">
          <label for="ui-desc-input">功能描述（可选）</label>
          <input id="ui-desc-input" v-model="uiForm.descriptionZh" placeholder="说明该权限控制的界面或动作范围" />
        </div>
        <Notice v-if="uiModalError" type="error" urgent>{{ uiModalError }}</Notice>
        <div class="dialog-actions">
          <NButton :disabled="uiSubmitting" @click="showUiModal = false">取消</NButton>
          <NButton type="primary" attr-type="submit" :loading="uiSubmitting" :disabled="uiSubmitting">保存节点</NButton>
        </div>
      </form>
    </NModal>

    <!-- 弹窗 2：从节点侧选择受保护接口绑定 -->
    <NModal
      v-model:show="showBindingModal"
      preset="card"
      :title="`为「${selectedUiNode?.labelZh ?? ''}」关联受保护接口`"
      class="editor-modal"
    >
      <p class="help-text" style="margin-bottom: 10px">
        公开（PUBLIC）与仅需登录（AUTHENTICATED）接口不依赖菜单/按钮授权，此处仅列出本系统受保护（PROTECTED）接口：
      </p>
      <div class="scrollable-check-box">
        <label v-for="api in protectedApis" :key="api.id" class="check-row-item">
          <input
            type="checkbox"
            :checked="bindingApiIds.has(api.id)"
            @change="toggleBindingApi(api.id)"
          />
          <span>
            <span class="http-method-badge">{{ api.method }}</span>
            <code style="margin-left: 6px">{{ api.pathTemplate }}</code>
            <small class="muted" style="margin-left: 8px">{{ api.operationId }}</small>
          </span>
        </label>
      </div>
      <Notice v-if="bindingError" type="error" urgent>{{ bindingError }}</Notice>
      <template #footer>
        <div class="dialog-actions">
          <NButton :disabled="bindingSubmitting" @click="showBindingModal = false">取消</NButton>
          <NButton type="primary" :loading="bindingSubmitting" :disabled="bindingSubmitting" @click="submitNodeBindings">
            保存接口关联
          </NButton>
        </div>
      </template>
    </NModal>

    <!-- 弹窗 3：统一流程登记/编辑后端接口并绑定界面节点 -->
    <NModal
      v-model:show="showApiModal"
      preset="card"
      :title="editingApi ? `编辑接口「${editingApi.operationId}」与权限绑定` : '登记后端接口并绑定界面权限'"
      class="editor-modal"
    >
      <form class="record-form" @submit.prevent="submitApiForm">
        <div class="field">
          <label for="api-op-input">操作标识 (operationId)</label>
          <input
            id="api-op-input"
            v-model="apiForm.operationId"
            :disabled="Boolean(editingApi)"
            placeholder="例如：exportCourseGrades"
            required
          />
        </div>
        <div style="display: grid; grid-template-columns: 130px 1fr; gap: 10px">
          <div class="field">
            <label for="api-method-select">HTTP 方法</label>
            <select id="api-method-select" v-model="apiForm.method">
              <option v-for="m in ['GET', 'POST', 'PUT', 'PATCH', 'DELETE']" :key="m" :value="m">{{ m }}</option>
            </select>
          </div>
          <div class="field">
            <label for="api-path-input">路由路径模板</label>
            <input id="api-path-input" v-model="apiForm.pathTemplate" placeholder="/api/courses/*" required />
          </div>
        </div>
        <div class="field">
          <label for="api-policy-select">访问控制策略</label>
          <select id="api-policy-select" v-model="apiForm.accessPolicy">
            <option value="PROTECTED">受保护（PROTECTED · 须至少绑定一个可授权菜单/按钮）</option>
            <option value="AUTHENTICATED">仅需登录认证（AUTHENTICATED · 映射不适用）</option>
            <option value="PUBLIC">公开访问（PUBLIC · 映射不适用）</option>
          </select>
        </div>

        <Notice v-if="apiForm.accessPolicy !== 'PROTECTED'" type="info" data-testid="api-mapping-na-note">
          公开访问或仅需登录认证的接口由安全网关按令牌认证状态直接放行，<strong>界面权限节点映射不适用</strong>。
        </Notice>
        <div v-else class="field">
          <label>关联的可授权菜单/按钮节点（启用态受保护接口至少选 1 项，目录不可选）</label>
          <div class="scrollable-check-box">
            <label v-for="ui in grantableUiNodes" :key="ui.id" class="check-row-item">
              <input
                type="checkbox"
                :checked="apiForm.boundUiResourceIds.includes(ui.id)"
                @change="toggleApiFormUiId(ui.id)"
              />
              <span>
                <strong>{{ ui.labelZh }}</strong>
                <code style="margin-left: 6px">{{ ui.code }}</code>
                <span class="tree-type-pill" style="margin-left: 6px">{{ UI_TYPE_LABELS[ui.type] }}</span>
              </span>
            </label>
          </div>
        </div>

        <Notice v-if="apiModalError" type="error" urgent>{{ apiModalError }}</Notice>
        <div class="dialog-actions">
          <NButton :disabled="apiSubmitting" @click="showApiModal = false">取消</NButton>
          <NButton type="primary" attr-type="submit" :loading="apiSubmitting" :disabled="apiSubmitting">
            保存接口与关联
          </NButton>
        </div>
      </form>
    </NModal>

    <!-- 弹窗 4：清单导入先预览差异与冲突，再原子同步 -->
    <NModal
      v-model:show="showManifestModal"
      preset="card"
      :title="`系统「${selectedSystemCode}」资源清单差异预览与原子同步`"
      class="editor-modal"
      style="width: min(760px, calc(100vw - 32px))"
    >
      <div class="record-form">
        <p class="help-text">
          导入前请先执行「预览差异与冲突检查」核对新增、更新节点及潜在错误；只有全部条目校验通过后才允许执行单事务原子同步。
        </p>
        <div class="field">
          <label for="manifest-json-textarea">清单 JSON（含 uiResources 与 apiOperations）</label>
          <textarea
            id="manifest-json-textarea"
            v-model="manifestJsonText"
            rows="10"
            class="code-textarea"
            @input="manifestPreview = null"
          ></textarea>
        </div>

        <div v-if="manifestPreview" class="manifest-preview-box" data-testid="manifest-preview-result">
          <div class="section-heading" style="padding-top: 0">
            <strong>预览结论：{{ manifestPreview.valid ? '全部校验通过，可安全同步' : '存在冲突条目，无法提交' }}</strong>
            <NTag :type="manifestPreview.valid ? 'success' : 'error'" size="small">
              {{ manifestPreview.valid ? '可原子提交' : `${manifestPreview.issues.length} 项冲突` }}
            </NTag>
          </div>
          <div class="manifest-stats-grid">
            <span>新增界面节点：<strong>{{ manifestPreview.addedUiCodes.length }}</strong></span>
            <span>更新界面节点：<strong>{{ manifestPreview.updatedUiCodes.length }}</strong></span>
            <span>保留既有未声明节点：<strong>{{ manifestPreview.untouchedExistingUiCodes.length }}</strong></span>
            <span>新增接口：<strong>{{ manifestPreview.addedApiOperationIds.length }}</strong></span>
            <span>更新接口：<strong>{{ manifestPreview.updatedApiOperationIds.length }}</strong></span>
            <span>声明映射关系：<strong>{{ manifestPreview.totalDeclaredMappings }}</strong></span>
          </div>
          <ul v-if="manifestPreview.issues.length > 0" class="manifest-issue-list">
            <li v-for="(issue, idx) in manifestPreview.issues" :key="idx">
              <strong>[{{ issue.itemType }} · {{ issue.identifier }}]</strong> {{ issue.reasonZh }}
            </li>
          </ul>
        </div>

        <Notice v-if="manifestError" type="error" urgent>{{ manifestError }}</Notice>

        <div class="dialog-actions">
          <NButton :disabled="manifestBusy" @click="showManifestModal = false">关闭</NButton>
          <NButton :loading="manifestBusy" :disabled="manifestBusy" data-testid="btn-preview-manifest" @click="runManifestPreview">
            预览差异与冲突检查
          </NButton>
          <span v-perm="'MANIFEST_SYNC'">
            <NButton
              type="primary"
              :loading="manifestBusy"
              :disabled="manifestBusy || !manifestPreview?.valid"
              data-testid="btn-commit-manifest"
              @click="commitManifestSync"
            >
              确认单事务原子同步
            </NButton>
          </span>
        </div>
      </div>
    </NModal>

    <ConfirmAction
      v-if="confirmDialog"
      v-bind="confirmDialog"
      @close="confirmDialog = null"
    />
  </div>
</template>
