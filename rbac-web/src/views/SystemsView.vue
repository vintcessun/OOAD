<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { NButton, NModal, NTag } from 'naive-ui'
import { formatApiError, rbac3AdminApi, rbac3Chain1Api, type SystemSummaryVO } from '@/api/rbac3'
import ConfirmAction from '@/components/ConfirmAction.vue'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import StatusTag from '@/components/StatusTag.vue'
import TechText from '@/components/TechText.vue'
import { useAuthStore } from '@/stores/auth'

const SWITCH_NAMES: Record<string, string> = {
  USER_ROLE_CARDINALITY: '会话角色数',
  USER_ROLE_MUTUAL_EXCLUSION: '动态互斥 DSD',
  USER_ROLE_CO_OCCURRENCE: '动态共现',
  ROLE_PERMISSION_CARDINALITY: '角色-权限基数',
  ROLE_PERMISSION_MUTUAL_EXCLUSION: '角色-权限互斥',
  ROLE_PERMISSION_CO_OCCURRENCE: '角色-权限共现',
}

const auth = useAuthStore()

const loading = ref(false)
const error = ref('')
const feedback = ref('')
const systems = ref<SystemSummaryVO[]>([])

const showModal = ref(false)
const editingSys = ref<SystemSummaryVO | null>(null)
const busy = ref(false)
const modalError = ref('')
const form = reactive({ code: '', name: '' })

const confirmDialog = ref<{
  title: string
  description: string
  confirmText?: string
  danger?: boolean
  submit: () => Promise<void>
} | null>(null)

async function loadSystems() {
  loading.value = true
  error.value = ''
  try {
    const resp = await rbac3AdminApi.listSystems()
    systems.value = resp.data
  } catch (cause) {
    error.value = formatApiError(cause, '加载已登记业务系统失败')
  } finally {
    loading.value = false
  }
}

function openCreateModal() {
  editingSys.value = null
  form.code = ''
  form.name = ''
  modalError.value = ''
  showModal.value = true
}

function openEditModal(sys: SystemSummaryVO) {
  editingSys.value = sys
  form.code = sys.code
  form.name = sys.name
  modalError.value = ''
  showModal.value = true
}

async function submitForm() {
  if (busy.value) return
  busy.value = true
  modalError.value = ''
  try {
    if (editingSys.value) {
      await rbac3AdminApi.updateSystem(editingSys.value.id, {
        name: form.name.trim(),
        version: editingSys.value.version,
      })
      feedback.value = `已更新系统「${form.name.trim()}」`
    } else {
      const created = await rbac3AdminApi.createSystem({
        code: form.code.trim(),
        name: form.name.trim(),
      })
      feedback.value = `已接入业务系统「${created.data.name}」，并自动初始化顶层 LOGIN 根权限与六类约束开关`
    }
    showModal.value = false
    await loadSystems()
  } catch (cause) {
    modalError.value = formatApiError(cause)
  } finally {
    busy.value = false
  }
}

function promptToggleSystem(sys: SystemSummaryVO) {
  const next = sys.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  confirmDialog.value = {
    title: `${next === 'DISABLED' ? '停用' : '恢复启用'}业务系统「${sys.name}」`,
    description:
      next === 'DISABLED'
        ? `停用后，该业务系统的新登录请求与所有存量会话访问将立即被阻断。确定停用「${sys.name} (${sys.code})」吗？`
        : `重新启用前将复核本系统的单角色动态互斥和角色权限约束。确定启用「${sys.name}」吗？`,
    confirmText: next === 'DISABLED' ? '确认停用' : '确认启用',
    danger: next === 'DISABLED',
    submit: async () => {
      await rbac3AdminApi.changeSystemStatus(sys.id, next, sys.version)
      feedback.value = `已${next === 'DISABLED' ? '停用' : '启用'}业务系统「${sys.name}」`
      await loadSystems()
    },
  }
}

async function quickToggleSwitch(sys: SystemSummaryVO, cat: string, currentEnabled: boolean) {
  try {
    await rbac3Chain1Api.toggleSystemConstraintSwitch(sys.id, cat, !currentEnabled, sys.switchVersions?.[cat] ?? 0)
    feedback.value = `已${!currentEnabled ? '开启' : '暂停'}系统「${sys.name}」的「${SWITCH_NAMES[cat] ?? cat}」开关`
    await loadSystems()
  } catch (cause) {
    error.value = formatApiError(cause, '切换约束类别开关失败')
  }
}

onMounted(() => {
  void loadSystems()
})
</script>

<template>
  <div>
    <PageHeader
      title="系统登记"
      description="统一管理接入权限中心的各业务系统、资源规模及六类系统开关。全局静态规则可在「访问约束」中配置。"
    >
      <template #actions>
        <span v-perm="'SYSTEM_EDIT'">
          <NButton type="primary" data-testid="btn-create-system" @click="openCreateModal">
            登记新业务系统
          </NButton>
        </span>
      </template>
    </PageHeader>

    <Notice v-if="feedback" type="success">{{ feedback }}</Notice>
    <Notice v-if="error" type="error" urgent>{{ error }}</Notice>
    <ReadState v-if="loading && systems.length === 0" :loading="true" />

    <div class="systems-card-grid">
      <article v-for="sys in systems" :key="sys.id" class="surface padded system-item-card">
        <div class="section-heading" style="padding-top: 0">
          <div>
            <h2>{{ sys.name }}</h2>
            <TechText :value="sys.code" />
          </div>
          <StatusTag :value="sys.status" />
        </div>

        <div class="system-metrics-row">
          <div><span>界面权限节点</span><strong>{{ sys.uiResourceCount }}</strong></div>
          <div><span>登记后端接口</span><strong>{{ sys.apiOperationCount }}</strong></div>
          <div><span>访问约束规则</span><strong>{{ sys.constraintRuleCount }}</strong></div>
        </div>

        <div class="subsection">
          <div class="muted" style="font-size: 12px; margin-bottom: 6px">六类系统开关</div>
          <div style="display: flex; flex-wrap: wrap; gap: 6px">
            <button
              v-for="(enabled, cat) in sys.switches"
              :key="cat"
              type="button"
              class="switch-pill-btn"
              :class="{ 'is-on': enabled }"
              :disabled="!auth.has('SYSTEM_EDIT')"
              :title="auth.permDisabledReason('SYSTEM_EDIT') ?? `点击${enabled ? '暂停' : '开启'}${SWITCH_NAMES[cat] ?? cat}`"
              @click="quickToggleSwitch(sys, String(cat), Boolean(enabled))"
            >
              {{ SWITCH_NAMES[cat] ?? cat }}：{{ enabled ? '开启' : '暂停' }}
            </button>
          </div>
        </div>

        <div class="section-heading" style="margin-top: 14px; padding-bottom: 0; border-top: 1px solid var(--line)">
          <div class="row-actions">
            <RouterLink v-if="auth.canVisit('/resources')" :to="{ path: '/resources', query: { system: sys.code } }">
              权限目录与接口 ↗
            </RouterLink>
            <RouterLink v-if="auth.canVisit('/constraints')" :to="{ path: '/constraints' }" style="margin-left: 10px">
              访问约束 ↗
            </RouterLink>
          </div>

          <div class="row-actions">
            <span v-perm="'SYSTEM_EDIT'">
              <NButton size="small" @click="openEditModal(sys)">修改名称</NButton>
            </span>
            <span v-perm="'SYSTEM_EDIT'">
              <NButton
                size="small"
                :type="sys.status === 'ENABLED' ? 'warning' : 'primary'"
                :disabled="sys.code === 'rbac-center' || !auth.has('SYSTEM_EDIT')"
                :title="sys.code === 'rbac-center' ? '权限中心核心底座系统禁止停用' : auth.permDisabledReason('SYSTEM_EDIT')"
                @click="promptToggleSystem(sys)"
              >
                {{ sys.status === 'ENABLED' ? '停用系统' : '恢复启用' }}
              </NButton>
            </span>
          </div>
        </div>
      </article>
    </div>

    <NModal
      v-model:show="showModal"
      preset="card"
      :title="editingSys ? `修改系统「${editingSys.name}」` : '登记新接入业务系统'"
      class="editor-modal"
    >
      <form class="record-form" @submit.prevent="submitForm">
        <div class="field">
          <label for="sys-code">系统唯一编码（作为令牌受众标识）</label>
          <input
            id="sys-code"
            v-model="form.code"
            :disabled="Boolean(editingSys)"
            placeholder="例如：student-grade-service"
            required
          />
        </div>
        <div class="field">
          <label for="sys-name">系统中文名称</label>
          <input id="sys-name" v-model="form.name" placeholder="例如：学生成绩管理系统" required />
        </div>
        <Notice v-if="!editingSys" type="info">
          新建后将自动创建该系统的顶层「登录 · LOGIN」入口权限节点，并默认开启全部六类约束开关。
        </Notice>
        <Notice v-if="modalError" type="error" urgent>{{ modalError }}</Notice>
        <div class="dialog-actions">
          <NButton :disabled="busy" @click="showModal = false">取消</NButton>
          <NButton type="primary" attr-type="submit" :loading="busy" :disabled="busy">保存系统</NButton>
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
