<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NModal, NSelect, NTag } from 'naive-ui'
import { formatApiError, rbac3Chain1Api, type GlobalRoleHierarchyVO } from '@/api/rbac3'
import ConfirmAction from '@/components/ConfirmAction.vue'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import RoleDag from '@/components/RoleDag.vue'
import StatusTag from '@/components/StatusTag.vue'
import TechText from '@/components/TechText.vue'
import { useAuthStore } from '@/stores/auth'
import { edgeId, inheritancePaths } from './hierarchy'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const loading = ref(false)
const error = ref('')
const feedback = ref('')
const graph = ref<GlobalRoleHierarchyVO>({ roles: [], edges: [] })
const dag = ref<InstanceType<typeof RoleDag> | null>(null)

const selectedRoleId = ref<number | null>(null)
const targetRoleId = ref<number | null>(null)
const activePathIdx = ref<number | null>(null)
const edgeKeyword = ref('')

const showAddModal = ref(false)
const addBusy = ref(false)
const addError = ref('')
const addForm = reactive({
  seniorRoleId: null as number | null,
  juniorRoleId: null as number | null,
})

const confirmDialog = ref<{
  title: string
  description: string
  confirmText?: string
  danger?: boolean
  submit: () => Promise<void>
} | null>(null)

const byId = computed(() => new Map(graph.value.roles.map(r => [r.id, r])))
const selectedRole = computed(() => (selectedRoleId.value ? byId.value.get(selectedRoleId.value) ?? null : null))
const roleOptions = computed(() =>
  graph.value.roles.map(r => ({
    label: `${r.name} · ${r.code}${r.status !== 'ENABLED' ? '（已停用）' : ''}`,
    value: r.id,
  })),
)

const relatedEdges = computed(() =>
  graph.value.edges.filter(
    e => e.seniorRoleId === selectedRoleId.value || e.juniorRoleId === selectedRoleId.value,
  ),
)

const tracedPaths = computed(() =>
  selectedRoleId.value !== null && targetRoleId.value !== null
    ? inheritancePaths(graph.value, selectedRoleId.value, targetRoleId.value)
    : null,
)

const highlightedEdges = computed(() => {
  if (tracedPaths.value) {
    return activePathIdx.value === null
      ? tracedPaths.value.everyEdge
      : (tracedPaths.value.paths[activePathIdx.value]?.edges ?? tracedPaths.value.everyEdge)
  }
  return new Set(relatedEdges.value.map(e => edgeId(e.seniorRoleId, e.juniorRoleId)))
})

const filteredEdges = computed(() => {
  const kw = edgeKeyword.value.trim().toLowerCase()
  if (!kw) return graph.value.edges
  return graph.value.edges.filter(e => {
    const s = byId.value.get(e.seniorRoleId)
    const j = byId.value.get(e.juniorRoleId)
    const text = `${s?.name ?? ''} ${s?.code ?? ''} ${j?.name ?? ''} ${j?.code ?? ''}`.toLowerCase()
    return text.includes(kw)
  })
})

function roleLabel(id: number): string {
  const r = byId.value.get(id)
  return r ? `${r.name} (${r.code})` : `#${id}`
}

async function loadHierarchy() {
  loading.value = true
  error.value = ''
  try {
    const resp = await rbac3Chain1Api.getGlobalRoleHierarchy()
    graph.value = resp.data
    const qRole = Number(route.query.roleId)
    if (Number.isInteger(qRole) && resp.data.roles.some(r => r.id === qRole)) {
      selectedRoleId.value = qRole
    }
  } catch (cause) {
    error.value = formatApiError(cause, '加载全局角色继承图失败')
  } finally {
    loading.value = false
  }
}

function selectNode(id: number | null, focusCanvas = false) {
  selectedRoleId.value = id
  targetRoleId.value = null
  activePathIdx.value = null
  void router.replace({ path: '/hierarchy', query: id ? { roleId: String(id) } : undefined })
  if (id !== null && focusCanvas) {
    dag.value?.locate(id)
  }
}

function openAddEdgeModal() {
  addForm.seniorRoleId = selectedRoleId.value
  addForm.juniorRoleId = null
  addError.value = ''
  showAddModal.value = true
}

async function submitAddEdge() {
  if (addBusy.value) return
  if (!addForm.seniorRoleId || !addForm.juniorRoleId) {
    addError.value = '请选择上级角色与被继承的下级角色'
    return
  }
  addBusy.value = true
  addError.value = ''
  try {
    const resp = await rbac3Chain1Api.addRoleInheritanceEdge(addForm.seniorRoleId, addForm.juniorRoleId)
    graph.value = resp.data
    showAddModal.value = false
    feedback.value = `已添加继承关系：${roleLabel(addForm.seniorRoleId)} → ${roleLabel(addForm.juniorRoleId)}`
  } catch (cause) {
    addError.value = formatApiError(cause, '添加角色继承边失败')
  } finally {
    addBusy.value = false
  }
}

function promptRemoveEdge(seniorId: number, juniorId: number) {
  confirmDialog.value = {
    title: '移除角色继承关系',
    description: `即将移除「${roleLabel(seniorId)} → ${roleLabel(juniorId)}」。移除后，上级角色将不再通过该路径自动获得下级角色在各业务系统的权限。确认移除吗？`,
    confirmText: '确认移除',
    danger: true,
    submit: async () => {
      await rbac3Chain1Api.removeRoleInheritanceEdge(seniorId, juniorId)
      feedback.value = `已移除继承关系：${roleLabel(seniorId)} → ${roleLabel(juniorId)}`
      await loadHierarchy()
    },
  }
}

watch(targetRoleId, () => {
  activePathIdx.value = null
})

onMounted(() => {
  void loadHierarchy()
})
</script>

<template>
  <div>
    <PageHeader
      title="角色继承"
      description="维护跨业务系统全局生效的角色继承有向无环图（上级角色 → 下级角色，表示上级自动继承下级有效权限）。"
    >
      <template #actions>
        <span v-perm="'ROLE_EDGE_ADD'">
          <NButton
            type="primary"
            data-testid="btn-open-add-edge"
            :disabled="graph.roles.length < 2"
            @click="openAddEdgeModal"
          >
            添加继承关系
          </NButton>
        </span>
      </template>
    </PageHeader>

    <Notice v-if="feedback" type="success">{{ feedback }}</Notice>
    <ReadState v-if="loading || error" :loading="loading" :error="error" @retry="loadHierarchy" />

    <section v-if="graph.roles.length" class="surface graph-workspace">
      <div class="graph-toolbar">
        <div class="field">
          <label for="locate-role">定位起点角色</label>
          <NSelect
            id="locate-role"
            :value="selectedRoleId"
            :options="roleOptions"
            filterable
            clearable
            aria-label="定位角色"
            placeholder="搜索名称或角色编码"
            @update:value="selectNode($event, true)"
          />
        </div>
        <div class="graph-legend">
          <span><i></i> 箭头方向：上级角色 → 被继承下级角色</span>
          <span><i class="legend-dashed"></i> 虚线：路径因角色停用而中断</span>
          <span v-if="selectedRoleId"><i class="legend-active"></i> 蓝色粗线：当前选中路径</span>
        </div>
      </div>

      <div class="graph-body">
        <RoleDag
          ref="dag"
          :graph="graph"
          :selected="selectedRoleId"
          :target="targetRoleId"
          :active-edges="highlightedEdges"
          :filtered="Boolean(selectedRoleId)"
          @select="selectNode($event)"
        />

        <aside class="graph-details" aria-label="选中角色与路径检查">
          <template v-if="selectedRole">
            <div class="section-heading" style="padding-top: 0">
              <h2>{{ selectedRole.name }}</h2>
              <StatusTag :value="selectedRole.status" />
            </div>
            <TechText :value="selectedRole.code" />
            <p v-if="selectedRole.description" class="muted graph-description">
              {{ selectedRole.description }}
            </p>
            <div style="margin-top: 8px">
              <RouterLink :to="{ path: '/roles', query: { roleId: selectedRole.id } }">
                查看该角色的系统授权与权限来源 ↗
              </RouterLink>
            </div>

            <div class="graph-paths">
              <h3>双角色路径检查</h3>
              <div class="field">
                <label for="trace-target">选择被继承的终点角色</label>
                <NSelect
                  id="trace-target"
                  v-model:value="targetRoleId"
                  :options="roleOptions.filter(opt => opt.value !== selectedRole?.id)"
                  filterable
                  clearable
                  placeholder="选择下级角色核查传导路径"
                />
              </div>

              <p v-if="!tracedPaths" class="help-text">
                以「{{ selectedRole.name }}」为上级起点，选择任意下级角色查看全部有效与断路继承链。
              </p>
              <Notice v-else-if="tracedPaths.paths.length === 0" type="info">
                「{{ selectedRole.name }}」未直接或间接继承所选角色。
              </Notice>
              <template v-else>
                <label class="path-option">
                  <input v-model="activePathIdx" type="radio" :value="null" />
                  <span>高亮全部 {{ tracedPaths.paths.length }} 条路径</span>
                </label>
                <label
                  v-for="(p, idx) in tracedPaths.paths"
                  :key="p.nodes.join(':')"
                  class="path-option"
                >
                  <input v-model="activePathIdx" type="radio" :value="idx" />
                  <span>
                    {{ p.nodes.map(id => byId.get(id)?.name ?? id).join(' → ') }}
                    <NTag size="small" :type="p.effective ? 'success' : 'warning'" :bordered="false">
                      {{ p.effective ? '传导有效' : '传导已断开' }}
                    </NTag>
                  </span>
                </label>
              </template>
            </div>
          </template>
          <template v-else>
            <h2>角色与路径检查</h2>
            <p class="muted">点击左侧画布节点或上方搜索框定位角色，可高亮其上下级关系并检验菱形多路径传导。</p>
          </template>
        </aside>
      </div>
    </section>

    <!-- 可检索继承关系表（与图形互补） -->
    <section v-if="graph.roles.length" class="surface padded">
      <div class="section-heading" style="padding-top: 0">
        <h2>全部继承关系列表（{{ filteredEdges.length }} / {{ graph.edges.length }} 条）</h2>
        <input
          v-model="edgeKeyword"
          placeholder="检索上下级角色名称或编码…"
          aria-label="检索继承关系列表"
        />
      </div>

      <ReadState v-if="filteredEdges.length === 0" empty description="暂无匹配的角色继承关系" />
      <div v-else class="table-scroll">
        <table class="data-table">
          <thead>
            <tr>
              <th>上级角色（获得继承权限）</th>
              <th>下级角色（提供基础权限）</th>
              <th>传导状态</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="edge in filteredEdges" :key="edgeId(edge.seniorRoleId, edge.juniorRoleId)">
              <td>
                <button type="button" class="text-button" @click="selectNode(edge.seniorRoleId, true)">
                  <strong>{{ byId.get(edge.seniorRoleId)?.name }}</strong>
                </button>
                <code style="margin-left: 6px">{{ byId.get(edge.seniorRoleId)?.code }}</code>
              </td>
              <td>
                <button type="button" class="text-button" @click="selectNode(edge.juniorRoleId, true)">
                  <strong>{{ byId.get(edge.juniorRoleId)?.name }}</strong>
                </button>
                <code style="margin-left: 6px">{{ byId.get(edge.juniorRoleId)?.code }}</code>
              </td>
              <td>
                <NTag size="small" :type="edge.effective ? 'success' : 'warning'" :bordered="false">
                  {{ edge.effective ? '有效传导' : '因角色停用中断' }}
                </NTag>
              </td>
              <td>
                <span v-perm="'ROLE_EDGE_DEL'">
                  <NButton
                    size="tiny"
                    type="error"
                    quaternary
                    @click="promptRemoveEdge(edge.seniorRoleId, edge.juniorRoleId)"
                  >
                    移除关系
                  </NButton>
                </span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <!-- 添加继承关系弹窗 -->
    <NModal v-model:show="showAddModal" preset="card" title="添加全局角色继承关系" class="editor-modal">
      <form class="record-form" @submit.prevent="submitAddEdge">
        <p class="help-text">
          上级角色将自动继承被继承角色在所有启用业务系统的有效界面权限与推导接口；系统自动阻断自环、有向环及超出当前操作者权限上界的加边操作。
        </p>
        <div class="field">
          <label>上级角色（继承方）</label>
          <NSelect
            v-model:value="addForm.seniorRoleId"
            :options="roleOptions"
            filterable
            clearable
            placeholder="选择上级角色"
          />
        </div>
        <div class="field">
          <label>被继承角色（下级权限来源）</label>
          <NSelect
            v-model:value="addForm.juniorRoleId"
            :options="roleOptions.filter(o => o.value !== addForm.seniorRoleId)"
            filterable
            clearable
            placeholder="选择被继承的下级角色"
          />
        </div>
        <Notice v-if="addError" type="error" urgent>{{ addError }}</Notice>
        <div class="dialog-actions">
          <NButton :disabled="addBusy" @click="showAddModal = false">取消</NButton>
          <NButton type="primary" attr-type="submit" :loading="addBusy" :disabled="addBusy">
            确认添加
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
