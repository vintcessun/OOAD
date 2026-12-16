<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { NButton, NSelect, NTag } from 'naive-ui'
import {
  formatApiError,
  rbac3AdminApi,
  rbac3Chain2Api,
  type ApiOperationCatalogVO,
  type AuthorizationEvaluationVO,
  type AuthorizationExplanationVO,
  type SimpleRoleRefVO,
  type SystemSummaryVO,
  type UiResourceCatalogVO,
  type UserAdminVO,
} from '@/api/rbac3'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import TechText from '@/components/TechText.vue'
import { useAuthStore } from '@/stores/auth'
import { UI_TYPE_LABELS } from '@/utils/permissionTree'

const auth = useAuthStore()

const loadingBase = ref(false)
const runningSim = ref(false)
const error = ref('')

const systems = ref<SystemSummaryVO[]>([])
const users = ref<UserAdminVO[]>([])
const uiNodes = ref<UiResourceCatalogVO[]>([])
const apiOperations = ref<ApiOperationCatalogVO[]>([])

const form = reactive({
  systemCode: 'course-project-management',
  userId: 0,
  useCustomRoles: false,
  simulatedRoleIds: [] as number[],
  targetType: 'API' as 'API' | 'UI',
  apiOperationId: 'CR',
  uiPermissionCode: 'MCOR',
})

const evalResult = ref<AuthorizationEvaluationVO | null>(null)
const explainResult = ref<AuthorizationExplanationVO | null>(null)

const selectedUser = computed(() => users.value.find(u => u.id === form.userId) ?? null)
const userDirectRoles = computed<SimpleRoleRefVO[]>(() => selectedUser.value?.directRoles ?? [])

const userOptions = computed(() =>
  users.value.map(u => ({
    label: `${u.name}（${u.no} · ${u.departmentName}）`,
    value: u.id,
  })),
)

const apiOptions = computed(() =>
  apiOperations.value.map(a => ({
    label: `${a.operationId} · ${a.method} ${a.pathTemplate} (${a.accessPolicy})`,
    value: a.operationId,
  })),
)

const uiOptions = computed(() =>
  uiNodes.value
    .filter(u => u.type !== 'DIRECTORY')
    .map(u => ({
      label: `[${UI_TYPE_LABELS[u.type]}] ${u.labelZh} (${u.code})`,
      value: u.code,
    })),
)

async function loadMetadata() {
  loadingBase.value = true
  error.value = ''
  try {
    const [sysResp, userResp] = await Promise.all([
      rbac3AdminApi.listSystems(),
      rbac3AdminApi.searchUsers({ page: 1, pageSize: 100 }),
    ])
    systems.value = sysResp.data
    users.value = userResp.data.items
    if (!systems.value.some(s => s.code === form.systemCode) && systems.value[0]) {
      form.systemCode = systems.value[0].code
    }
    const preferredUser =
      users.value.find(u => u.username === 'T1001') ?? users.value[0]
    if (preferredUser) {
      form.userId = preferredUser.id
      form.simulatedRoleIds = preferredUser.directRoles.map(r => r.id)
    }
    await loadSystemTargets()
  } catch (cause) {
    error.value = formatApiError(cause, '加载鉴权排查选择器失败')
  } finally {
    loadingBase.value = false
  }
}

async function loadSystemTargets() {
  if (!form.systemCode) return
  try {
    const catResp = await rbac3AdminApi.getSystemResourceCatalog(form.systemCode)
    uiNodes.value = catResp.data.uiNodes
    apiOperations.value = catResp.data.apiOperations
    if (!apiOperations.value.some(a => a.operationId === form.apiOperationId)) {
      form.apiOperationId = apiOperations.value[0]?.operationId ?? ''
    }
    const grantable = uiNodes.value.filter(u => u.type !== 'DIRECTORY')
    if (!grantable.some(u => u.code === form.uiPermissionCode)) {
      form.uiPermissionCode = grantable[0]?.code ?? ''
    }
  } catch (cause) {
    error.value = formatApiError(cause, '加载目标系统权限与接口清单失败')
  }
}

function handleUserChange(userId: number) {
  form.userId = userId
  const u = users.value.find(item => item.id === userId)
  form.simulatedRoleIds = u ? u.directRoles.map(r => r.id) : []
}

function toggleSimRole(roleId: number) {
  const idx = form.simulatedRoleIds.indexOf(roleId)
  if (idx >= 0) form.simulatedRoleIds.splice(idx, 1)
  else form.simulatedRoleIds.push(roleId)
}

async function runDiagnosis() {
  if (runningSim.value || !form.userId) return
  runningSim.value = true
  error.value = ''
  try {
    const payload = {
      systemCode: form.systemCode,
      userId: form.userId,
      simulatedActiveRoleIds: form.useCustomRoles ? form.simulatedRoleIds : undefined,
      apiOperationId: form.targetType === 'API' ? form.apiOperationId : undefined,
      uiPermissionCode: form.targetType === 'UI' ? form.uiPermissionCode : undefined,
    }
    const [evalResp, expResp] = await Promise.all([
      rbac3Chain2Api.evaluateAuthorization(payload),
      rbac3Chain2Api.explainAuthorization(payload),
    ])
    evalResult.value = evalResp.data
    explainResult.value = expResp.data
  } catch (cause) {
    error.value = formatApiError(cause, '执行鉴权模拟与推导失败')
  } finally {
    runningSim.value = false
  }
}

onMounted(() => {
  void loadMetadata()
})
</script>

<template>
  <div>
    <PageHeader
      title="鉴权排查"
      description="通过业务系统、用户、会话激活角色与目标权限选择器进行无副作用模拟，逐层定位允许或拒绝的真实原因。"
    />

    <Notice v-if="error" type="error" urgent>{{ error }}</Notice>
    <ReadState v-if="loadingBase" :loading="true" />

    <div v-else class="split-grid">
      <!-- 左侧：选择器表单 -->
      <section class="surface padded record-form" aria-label="鉴权模拟条件">
        <h2>排查条件（只读模拟，不修改真实会话）</h2>

        <div class="field">
          <label for="sim-sys">目标业务系统</label>
          <select id="sim-sys" v-model="form.systemCode" @change="loadSystemTargets">
            <option v-for="sys in systems" :key="sys.id" :value="sys.code">
              {{ sys.name }} ({{ sys.code }})
            </option>
          </select>
        </div>

        <div class="field">
          <label>被排查用户</label>
          <NSelect
            :value="form.userId"
            :options="userOptions"
            filterable
            placeholder="搜索用户姓名或学工号"
            @update:value="handleUserChange"
          />
        </div>

        <div class="field">
          <label class="inline-check">
            <input v-model="form.useCustomRoles" type="checkbox" />
            <span>自定义模拟激活的直接角色子集（不勾选则默认激活该用户全部直接启用角色）</span>
          </label>
          <div v-if="form.useCustomRoles" class="role-options" style="margin-top: 6px">
            <span v-if="userDirectRoles.length === 0" class="muted">该用户当前无直接指派角色</span>
            <label
              v-for="r in userDirectRoles"
              :key="r.id"
              class="check-row-item"
            >
              <input
                type="checkbox"
                :checked="form.simulatedRoleIds.includes(r.id)"
                @change="toggleSimRole(r.id)"
              />
              <span><strong>{{ r.name }}</strong> <code style="margin-left: 6px">{{ r.code }}</code></span>
            </label>
          </div>
        </div>

        <div class="field">
          <label>待校验权限类型</label>
          <div class="segmented-tabs">
            <button
              type="button"
              :class="{ 'is-active': form.targetType === 'API' }"
              @click="form.targetType = 'API'"
            >
              后端接口操作
            </button>
            <button
              type="button"
              :class="{ 'is-active': form.targetType === 'UI' }"
              @click="form.targetType = 'UI'"
            >
              界面菜单 / 按钮
            </button>
          </div>
        </div>

        <div v-if="form.targetType === 'API'" class="field">
          <label>选择目标后端接口</label>
          <NSelect
            v-model:value="form.apiOperationId"
            :options="apiOptions"
            filterable
            placeholder="搜索接口 operationId 或路由路径"
          />
        </div>
        <div v-else class="field">
          <label>选择目标界面菜单或按钮</label>
          <NSelect
            v-model:value="form.uiPermissionCode"
            :options="uiOptions"
            filterable
            placeholder="搜索菜单或按钮中文名称/短码"
          />
        </div>

        <NButton
          type="primary"
          size="large"
          block
          :loading="runningSim"
          :disabled="runningSim || !form.userId"
          data-testid="btn-run-authz-diagnosis"
          @click="runDiagnosis"
        >
          {{ runningSim ? '正在推导鉴权链路…' : '执行鉴权诊断与路径解释' }}
        </NButton>
      </section>

      <!-- 右侧：先展示允许/拒绝与业务原因，再展开五步推导与可折叠技术详情 -->
      <section class="surface padded" aria-label="鉴权诊断结论">
        <div v-if="!explainResult" class="read-state">
          在左侧选择用户与目标接口/菜单后点击「执行鉴权诊断与路径解释」，即可查看逐层裁决依据。
        </div>

        <div v-else class="record-form">
          <div
            class="verdict-banner"
            :class="explainResult.allowed ? 'verdict-pass' : 'verdict-deny'"
            data-testid="authz-verdict-banner"
          >
            <div class="verdict-badge">
              {{ explainResult.allowed ? '允许访问（ALLOW）' : '拒绝访问（DENY）' }}
            </div>
            <div>
              <h2>{{ explainResult.reason }}</h2>
              <p class="muted">
                有效角色闭包：{{ explainResult.effectiveRoleCodes.join('、') || '无生效角色' }} ·
                顶层 LOGIN 根权限：{{ explainResult.loginRootSatisfied ? '已满足' : '未满足' }}
              </p>
            </div>
          </div>

          <Notice v-if="explainResult.userRoleConstraintViolations.length" type="error" title="触发会话动态角色约束阻断">
            <ul style="margin: 4px 0 0; padding-inline-start: 18px">
              <li v-for="v in explainResult.userRoleConstraintViolations" :key="v">{{ v }}</li>
            </ul>
          </Notice>

          <section>
            <h3 style="margin-bottom: 10px">五步鉴权推导路径</h3>
            <div class="step-trace-list">
              <div
                v-for="step in explainResult.decisionSteps"
                :key="step.stepCode"
                class="step-trace-card"
                :class="step.passed ? 'step-ok' : 'step-fail'"
              >
                <div class="step-trace-head">
                  <strong>{{ step.stepCode }} · {{ step.stepTitle }}</strong>
                  <NTag size="small" :type="step.passed ? 'success' : 'error'" :bordered="false">
                    {{ step.passed ? '通过' : '阻断' }}
                  </NTag>
                </div>
                <p>{{ step.detail }}</p>
              </div>
            </div>
          </section>

          <section v-if="explainResult.matchedUiToApiMappings.length">
            <h3>命中的「界面节点 → 后端接口」推导链</h3>
            <div style="display: flex; flex-wrap: wrap; gap: 6px; margin-top: 6px">
              <NTag v-for="m in explainResult.matchedUiToApiMappings" :key="m" size="small" type="info" :bordered="false">
                {{ m }}
              </NTag>
            </div>
          </section>

          <!-- 技术详情默认折叠并支持一键复制与联动查看日志 -->
          <details class="derived-api-drawer">
            <summary>技术诊断详情（TraceId 与原始推导快照）</summary>
            <div style="margin-top: 10px; display: grid; gap: 8px">
              <div style="display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px">
                <div>
                  <span class="muted">解释链路 TraceId：</span>
                  <TechText :value="explainResult.traceId" />
                </div>
                <div v-if="evalResult">
                  <span class="muted">高频判定 TraceId：</span>
                  <TechText :value="evalResult.traceId" />
                </div>
                <RouterLink
                  v-if="auth.canVisit('/system-logs')"
                  :to="{ path: '/system-logs', query: { traceId: explainResult.traceId } }"
                >
                  按此 TraceId 查看分层运行日志 ↗
                </RouterLink>
              </div>
              <pre>{{ JSON.stringify(explainResult, null, 2) }}</pre>
            </div>
          </details>
        </div>
      </section>
    </div>
  </div>
</template>
