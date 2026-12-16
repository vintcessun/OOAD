<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { NButton, NModal, NTag } from 'naive-ui'
import {
  formatApiError,
  rbac3AdminApi,
  rbac3Chain1Api,
  type DepartmentAllowedRolesPreviewVO,
  type DepartmentTreeNodeVO,
  type RoleNodeVO,
} from '@/api/rbac3'
import ConfirmAction from '@/components/ConfirmAction.vue'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import StatusTag from '@/components/StatusTag.vue'
import TechText from '@/components/TechText.vue'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()

const loading = ref(false)
const error = ref('')
const feedback = ref('')

const departments = ref<DepartmentTreeNodeVO[]>([])
const roles = ref<RoleNodeVO[]>([])
const selectedDeptId = ref<number>(0)
const draftAllowedRoleIds = ref<Set<number>>(new Set())

const showDeptModal = ref(false)
const editingDept = ref<DepartmentTreeNodeVO | null>(null)
const deptBusy = ref(false)
const deptModalError = ref('')
const deptForm = reactive({ parentId: 0, code: '', name: '' })

const showAllowedPreviewModal = ref(false)
const previewData = ref<DepartmentAllowedRolesPreviewVO | null>(null)
const allowedBusy = ref(false)
const allowedError = ref('')

const confirmDialog = ref<{
  title: string
  description: string
  confirmText?: string
  danger?: boolean
  submit: () => Promise<void>
} | null>(null)

const selectedDept = computed(
  () => departments.value.find(d => d.id === selectedDeptId.value) ?? departments.value[0] ?? null,
)

function deptDepth(path: string): number {
  return Math.max(0, path.split('/').filter(Boolean).length - 1)
}

function selectDept(dept: DepartmentTreeNodeVO) {
  selectedDeptId.value = dept.id
  draftAllowedRoleIds.value = new Set(dept.allowedRoles.map(r => r.id))
}

async function loadTreeAndRoles() {
  loading.value = true
  error.value = ''
  try {
    const [deptResp, hierResp] = await Promise.all([
      rbac3AdminApi.getDepartmentTree(),
      rbac3Chain1Api.getGlobalRoleHierarchy(),
    ])
    departments.value = deptResp.data
    roles.value = hierResp.data.roles
    const current = deptResp.data.find(d => d.id === selectedDeptId.value) ?? deptResp.data[0]
    if (current) selectDept(current)
  } catch (cause) {
    error.value = formatApiError(cause, '加载部门树与角色准入数据失败')
  } finally {
    loading.value = false
  }
}

function toggleAllowedRole(roleId: number) {
  const next = new Set(draftAllowedRoleIds.value)
  if (next.has(roleId)) next.delete(roleId)
  else next.add(roleId)
  draftAllowedRoleIds.value = next
}

async function openAllowedRolesPreview() {
  if (!selectedDept.value || allowedBusy.value) return
  allowedBusy.value = true
  allowedError.value = ''
  try {
    const resp = await rbac3AdminApi.previewDepartmentAllowedRoles(
      selectedDept.value.id,
      [...draftAllowedRoleIds.value],
    )
    previewData.value = resp.data
    showAllowedPreviewModal.value = true
  } catch (cause) {
    error.value = formatApiError(cause, '预览部门准入变更影响失败')
  } finally {
    allowedBusy.value = false
  }
}

async function commitAllowedRoles() {
  if (!selectedDept.value || allowedBusy.value) return
  allowedBusy.value = true
  allowedError.value = ''
  try {
    await rbac3AdminApi.replaceDepartmentAllowedRoles(selectedDept.value.id, [...draftAllowedRoleIds.value])
    showAllowedPreviewModal.value = false
    feedback.value = `已更新部门「${selectedDept.value.name}」的角色准入白名单并同步完成受影响成员角色回收`
    await loadTreeAndRoles()
  } catch (cause) {
    allowedError.value = formatApiError(cause, '保存部门角色准入白名单失败')
  } finally {
    allowedBusy.value = false
  }
}

function openCreateChildModal(parent: DepartmentTreeNodeVO) {
  editingDept.value = null
  deptForm.parentId = parent.id
  deptForm.code = `${parent.code}-`
  deptForm.name = ''
  deptModalError.value = ''
  showDeptModal.value = true
}

function openRenameModal(dept: DepartmentTreeNodeVO) {
  editingDept.value = dept
  deptForm.parentId = dept.parentId ?? 0
  deptForm.code = dept.code
  deptForm.name = dept.name
  deptModalError.value = ''
  showDeptModal.value = true
}

async function submitDeptForm() {
  if (deptBusy.value) return
  deptBusy.value = true
  deptModalError.value = ''
  try {
    if (editingDept.value) {
      await rbac3AdminApi.updateDepartment(editingDept.value.id, {
        name: deptForm.name.trim(),
        version: editingDept.value.version,
      })
      feedback.value = `已更新部门名称为「${deptForm.name.trim()}」`
    } else {
      const created = await rbac3AdminApi.createDepartment({
        parentId: deptForm.parentId,
        code: deptForm.code.trim(),
        name: deptForm.name.trim(),
      })
      selectedDeptId.value = created.data.id
      feedback.value = `已新建子部门「${created.data.name}」`
    }
    showDeptModal.value = false
    await loadTreeAndRoles()
  } catch (cause) {
    deptModalError.value = formatApiError(cause)
  } finally {
    deptBusy.value = false
  }
}

function disableReasonForDept(dept: DepartmentTreeNodeVO): string | undefined {
  if (!auth.has('DEPT_EDIT')) return auth.permDisabledReason('DEPT_EDIT')
  if (!dept.withinOperatorScope) return '该部门超出当前管理员管辖范围'
  if (dept.parentId === null) return '顶层根部门禁止停用'
  if (dept.status === 'ENABLED' && dept.enabledChildCount > 0) {
    return '仍存在启用中的下级子部门，请先自底向上停用下级叶部门'
  }
  return undefined
}

function deleteReasonForDept(dept: DepartmentTreeNodeVO): string | undefined {
  if (!auth.has('DEPT_EDIT')) return auth.permDisabledReason('DEPT_EDIT')
  if (!dept.withinOperatorScope) return '该部门超出当前管理员管辖范围'
  if (dept.parentId === null) return '顶层根部门禁止删除'
  if (dept.status !== 'DISABLED') return '请先停用该叶部门后再执行物理删除'
  if (dept.childCount > 0) return '存在下级子部门，禁止删除'
  if (dept.totalUserCount > 0) return '该部门存在在职或历史逻辑删除人员记录，禁止物理删除'
  return undefined
}

function promptToggleDeptStatus(dept: DepartmentTreeNodeVO) {
  const next = dept.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  confirmDialog.value = {
    title: `${next === 'DISABLED' ? '停用叶部门' : '恢复启用部门'}「${dept.name}」`,
    description:
      next === 'DISABLED'
        ? `停用叶部门「${dept.name}」后，外部业务系统选人目录将立即隐藏该部门，且禁止向该部门新建或调入用户。确定停用吗？`
        : `确定恢复启用部门「${dept.name}」吗？`,
    confirmText: next === 'DISABLED' ? '确认停用' : '确认启用',
    danger: next === 'DISABLED',
    submit: async () => {
      await rbac3AdminApi.changeDepartmentStatus(dept.id, next, dept.version)
      feedback.value = `已${next === 'DISABLED' ? '停用' : '启用'}部门「${dept.name}」`
      await loadTreeAndRoles()
    },
  }
}

function promptDeleteDept(dept: DepartmentTreeNodeVO) {
  confirmDialog.value = {
    title: `物理删除空叶部门「${dept.name}」`,
    description: `确定永久删除已停用且无任何人员记录的空叶部门「${dept.name} (${dept.code})」吗？`,
    submit: async () => {
      await rbac3AdminApi.deleteDepartment(dept.id)
      feedback.value = `已删除空叶部门「${dept.name}」`
      selectedDeptId.value = 0
      await loadTreeAndRoles()
    },
  }
}

onMounted(() => {
  void loadTreeAndRoles()
})
</script>

<template>
  <div>
    <PageHeader
      title="部门与角色准入"
      description="维护单根组织部门树、叶部门启停/空叶清理，以及各部门允许直接指派给成员的角色白名单。"
    />

    <Notice v-if="feedback" type="success">{{ feedback }}</Notice>
    <ReadState v-if="loading && departments.length === 0" :loading="true" />
    <Notice v-if="error" type="error" urgent>{{ error }}</Notice>

    <div v-if="departments.length > 0" class="split-grid">
      <!-- 左侧单根部门树 -->
      <aside class="surface padded" aria-label="组织部门树">
        <h2 style="margin-bottom: 10px">组织架构树（{{ departments.length }}）</h2>
        <ul class="dept-tree-nav">
          <li v-for="dept in departments" :key="dept.id">
            <button
              type="button"
              class="dept-nav-btn"
              :class="{ 'is-active': selectedDept?.id === dept.id }"
              :style="{ paddingLeft: `${10 + deptDepth(dept.path) * 18}px` }"
              @click="selectDept(dept)"
            >
              <span>
                <strong>{{ dept.name }}</strong>
                <small class="muted" style="margin-left: 6px">{{ dept.code }}</small>
              </span>
              <span>
                <StatusTag :value="dept.status" />
              </span>
            </button>
          </li>
        </ul>
      </aside>

      <!-- 右侧部门治理与角色准入白名单 -->
      <section v-if="selectedDept" class="surface padded">
        <div class="section-heading" style="padding-top: 0">
          <div>
            <h2>{{ selectedDept.name }}</h2>
            <TechText :value="`编码 ${selectedDept.code} · 路径 ${selectedDept.path}`" />
          </div>
          <div class="row-actions" style="flex-wrap: wrap">
            <span v-perm="'DEPT_EDIT'">
              <NButton
                size="small"
                type="primary"
                :disabled="!selectedDept.withinOperatorScope || selectedDept.status !== 'ENABLED' || !auth.has('DEPT_EDIT')"
                :title="selectedDept.status !== 'ENABLED' ? '已停用部门下禁止新建子部门' : auth.permDisabledReason('DEPT_EDIT')"
                @click="openCreateChildModal(selectedDept)"
              >
                新建下级子部门
              </NButton>
            </span>
            <span v-perm="'DEPT_EDIT'">
              <NButton
                size="small"
                :disabled="!selectedDept.withinOperatorScope || !auth.has('DEPT_EDIT')"
                @click="openRenameModal(selectedDept)"
              >
                重命名
              </NButton>
            </span>
            <span v-perm="'DEPT_EDIT'">
              <NButton
                size="small"
                :disabled="Boolean(disableReasonForDept(selectedDept))"
                :title="disableReasonForDept(selectedDept)"
                @click="promptToggleDeptStatus(selectedDept)"
              >
                {{ selectedDept.status === 'ENABLED' ? '停用叶部门' : '恢复启用' }}
              </NButton>
            </span>
            <span v-perm="'DEPT_EDIT'">
              <NButton
                size="small"
                type="error"
                :disabled="Boolean(deleteReasonForDept(selectedDept))"
                :title="deleteReasonForDept(selectedDept)"
                @click="promptDeleteDept(selectedDept)"
              >
                删除空叶部门
              </NButton>
            </span>
          </div>
        </div>

        <dl class="description-grid">
          <div><dt>当前状态</dt><dd><StatusTag :value="selectedDept.status" /></dd></div>
          <div><dt>直接下级部门数</dt><dd>{{ selectedDept.childCount }}（其中启用 {{ selectedDept.enabledChildCount }}）</dd></div>
          <div><dt>在职活跃成员数</dt><dd>{{ selectedDept.activeUserCount }} 人（含历史记录共 {{ selectedDept.totalUserCount }} 人）</dd></div>
          <div><dt>管理范围</dt><dd>{{ selectedDept.withinOperatorScope ? '在当前会话管辖子树内' : '只读（上级或其他分支）' }}</dd></div>
        </dl>

        <section class="subsection">
          <div class="section-heading">
            <div>
              <h3>本部门允许指派的角色白名单（已选 {{ draftAllowedRoleIds.size }} 个）</h3>
              <p class="help-text">
                非超级管理员仅能向本部门成员指派列入此白名单的角色；移出白名单的角色在保存时将联动回收本部门成员身上的对应直接指派。
              </p>
            </div>
            <span v-perm="'DEPT_EDIT'">
              <NButton
                type="primary"
                :loading="allowedBusy"
                :disabled="allowedBusy || !selectedDept.withinOperatorScope || !auth.has('DEPT_EDIT')"
                data-testid="btn-preview-dept-roles"
                @click="openAllowedRolesPreview"
              >
                预览影响并保存白名单
              </NButton>
            </span>
          </div>

          <div class="role-whitelist-grid">
            <label
              v-for="role in roles"
              :key="role.id"
              class="role-card"
              :class="{ 'is-checked': draftAllowedRoleIds.has(role.id) }"
            >
              <input
                type="checkbox"
                :checked="draftAllowedRoleIds.has(role.id)"
                :disabled="!selectedDept.withinOperatorScope || !auth.has('DEPT_EDIT')"
                @change="toggleAllowedRole(role.id)"
              />
              <span class="role-meta">
                <span>
                  <strong>{{ role.name }}</strong>
                  <code style="margin-left: 6px">{{ role.code }}</code>
                </span>
                <StatusTag :value="role.status" />
              </span>
            </label>
          </div>
        </section>
      </section>
    </div>

    <!-- 新建/重命名部门弹窗 -->
    <NModal
      v-model:show="showDeptModal"
      preset="card"
      :title="editingDept ? `重命名部门「${editingDept.name}」` : '新建下级子部门'"
      class="editor-modal"
    >
      <form class="record-form" @submit.prevent="submitDeptForm">
        <div class="field">
          <label for="dept-code">部门唯一编码</label>
          <input id="dept-code" v-model="deptForm.code" :disabled="Boolean(editingDept)" required />
        </div>
        <div class="field">
          <label for="dept-name">部门中文名称</label>
          <input id="dept-name" v-model="deptForm.name" required />
        </div>
        <Notice v-if="deptModalError" type="error" urgent>{{ deptModalError }}</Notice>
        <div class="dialog-actions">
          <NButton :disabled="deptBusy" @click="showDeptModal = false">取消</NButton>
          <NButton type="primary" attr-type="submit" :loading="deptBusy" :disabled="deptBusy">保存部门</NButton>
        </div>
      </form>
    </NModal>

    <!-- 部门角色白名单联动回收预览确认弹窗 -->
    <NModal
      v-model:show="showAllowedPreviewModal"
      preset="card"
      :title="`确认「${previewData?.departmentName ?? ''}」准入白名单变更`"
      class="editor-modal"
    >
      <div v-if="previewData" class="record-form">
        <div>
          <p><strong>新增准入角色：</strong>{{ previewData.addedRoles.map(r => r.name).join('、') || '无' }}</p>
          <p><strong>移出准入角色：</strong>{{ previewData.removedRoles.map(r => r.name).join('、') || '无' }}</p>
        </div>

        <Notice v-if="previewData.affectedMembers.length === 0" type="info">
          本次白名单调整不会回收任何现有部门成员已持有的直接角色。
        </Notice>
        <Notice v-else type="warning" title="以下本部门成员将被联动回收移出白名单的直接角色">
          <ul style="margin: 6px 0 0; padding-inline-start: 18px">
            <li v-for="m in previewData.affectedMembers" :key="m.userId">
              <strong>{{ m.name }} ({{ m.username }})</strong>：将回收 {{ m.revokedRoleCodes.join('、') }}
            </li>
          </ul>
        </Notice>

        <Notice v-if="allowedError" type="error" urgent>{{ allowedError }}</Notice>

        <div class="dialog-actions">
          <NButton :disabled="allowedBusy" @click="showAllowedPreviewModal = false">取消</NButton>
          <NButton type="primary" :loading="allowedBusy" :disabled="allowedBusy" @click="commitAllowedRoles">
            确认更新准入白名单
          </NButton>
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
