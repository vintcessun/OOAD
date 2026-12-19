<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { NButton, NModal, NTag } from 'naive-ui'
import {
  formatApiError,
  rbac3AdminApi,
  rbac3Chain1Api,
  utf8ByteLength,
  type DepartmentTreeNodeVO,
  type RoleNodeVO,
  type SystemSummaryVO,
  type UserAdminVO,
  type UserEffectivePermissionsVO,
} from '@/api/rbac3'
import ConfirmAction from '@/components/ConfirmAction.vue'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import StatusTag from '@/components/StatusTag.vue'
import TechText from '@/components/TechText.vue'
import { useAuthStore } from '@/stores/auth'
import { meetsPolicy } from '@/utils/password'
import { defaultExpandedNodeIds, flattenVisiblePermissionTree, UI_TYPE_LABELS } from '@/utils/permissionTree'

const auth = useAuthStore()

const loading = ref(false)
const error = ref('')
const feedback = ref('')

const departments = ref<DepartmentTreeNodeVO[]>([])
const roles = ref<RoleNodeVO[]>([])
const systems = ref<SystemSummaryVO[]>([])

const filterDeptId = ref<number | null>(null)
const includeSubtree = ref(true)
const onlyEnabledDepts = ref(true)
const keyword = ref('')
const statusFilter = ref('')
const page = ref(1)
const pageSize = 15
const totalUsers = ref(0)
const users = ref<UserAdminVO[]>([])

const selectedUser = ref<UserAdminVO | null>(null)
const detailTab = ref<'profile' | 'roles' | 'effective'>('roles')
const draftRoleIds = ref<Set<number>>(new Set())
const roleSaving = ref(false)

// 用户多路径有效权限核查
const effSystemCode = ref('course-project-management')
const effLoading = ref(false)
const effData = ref<UserEffectivePermissionsVO | null>(null)
const effExpanded = ref<Set<number>>(new Set())
const effKeyword = ref('')

// 新建/编辑用户弹窗
const showUserModal = ref(false)
const editingUser = ref<UserAdminVO | null>(null)
const userBusy = ref(false)
const userModalError = ref('')
const userForm = reactive({
  username: '',
  password: '',
  name: '',
  no: '',
  phone: '',
  departmentId: 0,
  mustChangePassword: true,
})

// 管理员重置密码，保留打开弹窗时的目标账号和版本
const resetTarget = ref<UserAdminVO | null>(null)
const resetForm = reactive({ newPassword: '', mustChangePassword: true })
const resetBusy = ref(false)
const resetError = ref('')

// 跨部门调动弹窗
const showMoveModal = ref(false)
const moveTargetDeptId = ref<number>(0)
const moveBusy = ref(false)
const moveError = ref('')

const confirmDialog = ref<{
  title: string
  description: string
  confirmText?: string
  danger?: boolean
  submit: () => Promise<void>
} | null>(null)

const visibleDepartments = computed(() =>
  departments.value.filter(d => !onlyEnabledDepts.value || d.status === 'ENABLED'),
)

const manageableEnabledDepts = computed(() =>
  departments.value.filter(d => d.withinOperatorScope && d.status === 'ENABLED'),
)

const pwdBytes = computed(() => utf8ByteLength(userForm.password))
const resetPwdBytes = computed(() => utf8ByteLength(resetForm.newPassword))

const effTreeRows = computed(() => {
  if (!effData.value) return []
  const mapped = effData.value.uiNodes.map(n => ({
    ...n,
    id: n.uiResourceId,
  }))
  return flattenVisiblePermissionTree(mapped, effExpanded.value, effKeyword.value)
})

function deptDepth(path: string): number {
  const parts = path.split('/').filter(Boolean)
  return Math.max(0, parts.length - 1)
}

async function loadMetadataAndUsers() {
  loading.value = true
  error.value = ''
  try {
    const [deptResp, hierResp, sysResp] = await Promise.all([
      rbac3AdminApi.getDepartmentTree(),
      rbac3Chain1Api.getGlobalRoleHierarchy(),
      rbac3AdminApi.listSystems(),
    ])
    departments.value = deptResp.data
    roles.value = hierResp.data.roles
    systems.value = sysResp.data
    if (!systems.value.some(s => s.code === effSystemCode.value) && systems.value[0]) {
      effSystemCode.value = systems.value[0].code
    }
    await loadUsers()
  } catch (cause) {
    error.value = formatApiError(cause, '加载用户管理数据失败')
  } finally {
    loading.value = false
  }
}

async function loadUsers() {
  loading.value = true
  error.value = ''
  try {
    const resp = await rbac3AdminApi.searchUsers({
      keyword: keyword.value.trim() || undefined,
      departmentId: filterDeptId.value,
      includeSubtree: includeSubtree.value,
      status: statusFilter.value || undefined,
      page: page.value,
      pageSize,
    })
    users.value = resp.data.items
    totalUsers.value = resp.data.total
    if (selectedUser.value) {
      const refreshed = resp.data.items.find(u => u.id === selectedUser.value?.id)
      if (refreshed) selectUserRow(refreshed)
    } else if (resp.data.items[0]) {
      selectUserRow(resp.data.items[0])
    }
  } catch (cause) {
    error.value = formatApiError(cause, '检索用户列表失败')
  } finally {
    loading.value = false
  }
}

function selectDeptFilter(deptId: number | null) {
  filterDeptId.value = deptId
  page.value = 1
  void loadUsers()
}

function selectUserRow(user: UserAdminVO) {
  selectedUser.value = user
  draftRoleIds.value = new Set(user.directRoles.map(r => r.id))
  if (detailTab.value === 'effective') {
    void loadUserEffectivePerms()
  }
}

function switchDetailTab(tab: 'profile' | 'roles' | 'effective') {
  detailTab.value = tab
  if (tab === 'effective') {
    void loadUserEffectivePerms()
  }
}

async function loadUserEffectivePerms() {
  if (!selectedUser.value || !effSystemCode.value) return
  effLoading.value = true
  try {
    const resp = await rbac3AdminApi.getUserEffectivePermissions(selectedUser.value.id, effSystemCode.value)
    effData.value = resp.data
    effExpanded.value = defaultExpandedNodeIds(
      resp.data.uiNodes.map(n => ({ ...n, id: n.uiResourceId })),
    )
  } catch (cause) {
    error.value = formatApiError(cause, '加载用户有效权限失败')
  } finally {
    effLoading.value = false
  }
}

function toggleDraftRole(roleId: number) {
  const next = new Set(draftRoleIds.value)
  if (next.has(roleId)) next.delete(roleId)
  else next.add(roleId)
  draftRoleIds.value = next
}

function isRoleAllowedInUserDept(roleId: number): boolean {
  if (auth.profile?.effectiveRoleCodes.includes('SUPER_ADMIN')) return true
  return (selectedUser.value?.departmentAllowedRoles ?? []).some(r => r.id === roleId)
}

async function saveUserRoleBundle() {
  if (!selectedUser.value || roleSaving.value) return
  roleSaving.value = true
  error.value = ''
  try {
    const resp = await rbac3AdminApi.replaceUserDirectRoles(selectedUser.value.id, [...draftRoleIds.value])
    selectedUser.value = resp.data
    draftRoleIds.value = new Set(resp.data.directRoles.map(r => r.id))
    feedback.value = `已保存用户「${resp.data.name}」的直接角色集合（共 ${resp.data.directRoles.length} 个角色）`
    await loadUsers()
  } catch (cause) {
    error.value = formatApiError(cause, '保存用户角色指派失败')
  } finally {
    roleSaving.value = false
  }
}

function openCreateUserModal() {
  editingUser.value = null
  userForm.username = ''
  userForm.password = ''
  userForm.name = ''
  userForm.no = ''
  userForm.phone = ''
  userForm.departmentId = filterDeptId.value ?? manageableEnabledDepts.value[0]?.id ?? 0
  userForm.mustChangePassword = true
  userModalError.value = ''
  showUserModal.value = true
}

function openEditUserModal(user: UserAdminVO) {
  editingUser.value = user
  userForm.username = user.username
  userForm.password = ''
  userForm.name = user.name
  userForm.no = user.no
  userForm.phone = ''
  userForm.departmentId = user.departmentId
  userModalError.value = ''
  showUserModal.value = true
}

function passwordError(password: string): string {
  const bytes = utf8ByteLength(password)
  if (bytes > 72) return `密码 UTF-8 字节数为 ${bytes}，不能超过 72 字节`
  if (password.length > 64 || !meetsPolicy(password)) {
    return '密码须为 8～64 字符，并同时包含大小写字母、数字与特殊字符'
  }
  return ''
}

async function submitUserModal() {
  if (userBusy.value) return
  userModalError.value = editingUser.value ? '' : passwordError(userForm.password)
  if (userModalError.value) return

  userBusy.value = true
  try {
    if (editingUser.value) {
      const updated = await rbac3AdminApi.updateUser(editingUser.value.id, {
        name: userForm.name.trim(),
        no: userForm.no.trim() || undefined,
        phone: userForm.phone.trim() || undefined,
        version: editingUser.value.version,
      })
      selectedUser.value = updated.data
      feedback.value = `已更新用户「${updated.data.name}」的档案信息`
    } else {
      const created = await rbac3AdminApi.createUser({
        username: userForm.username.trim(),
        initialPassword: userForm.password,
        name: userForm.name.trim(),
        no: userForm.no.trim() || undefined,
        phone: userForm.phone.trim() || undefined,
        departmentId: userForm.departmentId,
        mustChangePassword: userForm.mustChangePassword,
      })
      selectedUser.value = created.data
      feedback.value = `已新建加密签名用户「${created.data.name} (${created.data.username})」`
    }
    showUserModal.value = false
    await loadUsers()
  } catch (cause) {
    userModalError.value = formatApiError(cause)
  } finally {
    userBusy.value = false
  }
}

function closeResetPasswordModal() {
  resetTarget.value = null
  resetForm.newPassword = ''
  resetForm.mustChangePassword = true
  resetError.value = ''
}

async function submitResetPassword() {
  const user = resetTarget.value
  if (!user || resetBusy.value) return
  resetError.value = passwordError(resetForm.newPassword)
  if (resetError.value) return

  resetBusy.value = true
  try {
    const updated = await rbac3AdminApi.resetUserPassword(user.id, {
      newPassword: resetForm.newPassword,
      mustChangePassword: resetForm.mustChangePassword,
      version: user.version,
    })
    selectedUser.value = updated.data
    feedback.value = `已重置用户「${user.name}」的密码，原有会话已撤销`
    closeResetPasswordModal()
    await loadUsers()
  } catch (cause) {
    resetError.value = formatApiError(cause, '重置密码失败')
  } finally {
    resetBusy.value = false
  }
}

function openMoveDeptModal(user: UserAdminVO) {
  moveTargetDeptId.value =
    manageableEnabledDepts.value.find(d => d.id !== user.departmentId)?.id ?? user.departmentId
  moveError.value = ''
  showMoveModal.value = true
}

async function submitMoveDepartment() {
  if (!selectedUser.value || moveBusy.value) return
  moveBusy.value = true
  moveError.value = ''
  try {
    const moved = await rbac3AdminApi.moveUserDepartment(
      selectedUser.value.id,
      moveTargetDeptId.value,
      selectedUser.value.version,
    )
    selectedUser.value = moved.data
    draftRoleIds.value = new Set()
    showMoveModal.value = false
    feedback.value = `已将「${moved.data.name}」调入部门「${moved.data.departmentName}」，原部门直接角色与旧会话已自动清理`
    await loadMetadataAndUsers()
  } catch (cause) {
    moveError.value = formatApiError(cause, '跨部门调动失败')
  } finally {
    moveBusy.value = false
  }
}

function promptToggleUserStatus(user: UserAdminVO) {
  const next = user.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  confirmDialog.value = {
    title: `${next === 'DISABLED' ? '停用' : '启用/解锁'}用户「${user.name}」`,
    description:
      next === 'DISABLED'
        ? `停用后，该用户在所有接入系统的活动会话与访问令牌将立即作废。确认停用「${user.name} (${user.username})」吗？`
        : `恢复为正常活跃后，连续失败锁定计数将清零。确认启用「${user.name}」吗？`,
    confirmText: next === 'DISABLED' ? '确认停用' : '确认启用',
    danger: next === 'DISABLED',
    submit: async () => {
      const updated = await rbac3AdminApi.changeUserStatus(user.id, next, user.version)
      selectedUser.value = updated.data
      feedback.value = `已${next === 'DISABLED' ? '停用' : '启用'}用户「${user.name}」`
      await loadUsers()
    },
  }
}

function promptDeleteUser(user: UserAdminVO) {
  confirmDialog.value = {
    title: `逻辑删除用户「${user.name}」`,
    description: `逻辑删除将清空「${user.name} (${user.username})」的全部直接角色、立即作废其所有历史令牌，并从常规选人目录中移除（仅保留不可变主体标识供历史操作审计追溯）。此操作不可恢复，确定删除吗？`,
    confirmText: '确认逻辑删除',
    danger: true,
    submit: async () => {
      await rbac3AdminApi.deleteUser(user.id)
      feedback.value = `已逻辑删除用户「${user.name}」`
      selectedUser.value = null
      await loadMetadataAndUsers()
    },
  }
}

onMounted(() => {
  void loadMetadataAndUsers()
})
</script>

<template>
  <div>
    <PageHeader
      title="用户管理"
      description="按姓名、学工号与启用部门树检索用户，在同一详情面板内完成档案维护、直接角色指派、跨部门调动与多路径有效权限核查。"
    >
      <template #actions>
        <span v-perm="'USER_EDIT'">
          <NButton type="primary" data-testid="btn-create-user" @click="openCreateUserModal">
            新建用户账号
          </NButton>
        </span>
      </template>
    </PageHeader>

    <Notice v-if="feedback" type="success">{{ feedback }}</Notice>
    <Notice v-if="error" type="error" urgent>{{ error }}</Notice>

    <div class="users-workspace-grid">
      <!-- 左侧：启用部门树筛选 -->
      <aside class="surface padded dept-filter-pane" aria-label="部门筛选树">
        <div class="section-heading" style="padding-top: 0">
          <h2>按部门筛选</h2>
          <label class="inline-check">
            <input v-model="onlyEnabledDepts" type="checkbox" />
            <span>仅启用部门</span>
          </label>
        </div>

        <label class="inline-check" style="margin-bottom: 10px">
          <input v-model="includeSubtree" type="checkbox" @change="loadUsers" />
          <span>包含下级子部门人员</span>
        </label>

        <ul class="dept-tree-nav">
          <li>
            <button
              type="button"
              class="dept-nav-btn"
              :class="{ 'is-active': filterDeptId === null }"
              @click="selectDeptFilter(null)"
            >
              <span>全部管辖部门</span>
            </button>
          </li>
          <li v-for="dept in visibleDepartments" :key="dept.id">
            <button
              type="button"
              class="dept-nav-btn"
              :class="{ 'is-active': filterDeptId === dept.id }"
              :style="{ paddingLeft: `${10 + deptDepth(dept.path) * 16}px` }"
              :disabled="!dept.withinOperatorScope"
              @click="selectDeptFilter(dept.id)"
            >
              <span>{{ dept.name }}</span>
              <small class="muted">{{ dept.activeUserCount }}人</small>
            </button>
          </li>
        </ul>
      </aside>

      <!-- 中右部：检索列表 + 用户详情抽屉区 -->
      <div class="users-main-column">
        <section class="surface toolbar" style="margin-bottom: 14px">
          <div class="field wide">
            <label for="user-kw">姓名 / 学工号 / 登录名</label>
            <input
              id="user-kw"
              v-model="keyword"
              placeholder="输入姓名、学工号或用户名回车检索…"
              @keyup.enter="page = 1; loadUsers()"
            />
          </div>
          <div class="field" style="width: 150px">
            <label for="user-st">账号状态</label>
            <select id="user-st" v-model="statusFilter" @change="page = 1; loadUsers()">
              <option value="">全部状态</option>
              <option value="ACTIVE">正常活跃</option>
              <option value="DISABLED">已停用</option>
            </select>
          </div>
          <NButton type="primary" @click="page = 1; loadUsers()">查询</NButton>
        </section>

        <div class="users-table-and-detail">
          <section class="surface table-scroll">
            <ReadState
              v-if="loading && users.length === 0"
              :loading="true"
            />
            <ReadState
              v-else-if="users.length === 0"
              empty
              description="当前筛选条件下暂无匹配用户"
            />
            <table v-else class="data-table">
              <thead>
                <tr>
                  <th>姓名与学工号</th>
                  <th>所属部门</th>
                  <th>脱敏手机</th>
                  <th>直接角色</th>
                  <th>状态</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="u in users"
                  :key="u.id"
                  :class="{ 'is-selected-row': selectedUser?.id === u.id }"
                  style="cursor: pointer"
                  @click="selectUserRow(u)"
                >
                  <td>
                    <strong>{{ u.name }}</strong>
                    <div class="muted"><code>{{ u.no }}</code> · {{ u.username }}</div>
                  </td>
                  <td>{{ u.departmentName }}</td>
                  <td><code>{{ u.maskedPhone || '—' }}</code></td>
                  <td>
                    <span v-if="u.directRoles.length === 0" class="muted">未指派角色</span>
                    <div v-else style="display: flex; flex-wrap: wrap; gap: 4px">
                      <NTag v-for="r in u.directRoles" :key="r.id" size="small" type="info" :bordered="false">
                        {{ r.name }}
                      </NTag>
                    </div>
                  </td>
                  <td><StatusTag :value="u.status" /></td>
                </tr>
              </tbody>
            </table>
          </section>

          <!-- 右侧：选中用户详情、角色指派与有效权限 -->
          <aside v-if="selectedUser" class="surface padded user-detail-pane" aria-label="用户详情与角色维护">
            <div class="section-heading" style="padding-top: 0">
              <div>
                <h2>{{ selectedUser.name }}</h2>
                <TechText :value="`${selectedUser.username} · ${selectedUser.subject}`" />
              </div>
              <StatusTag :value="selectedUser.status" />
            </div>

            <div class="segmented-tabs" role="tablist" style="margin: 10px 0 14px">
              <button
                type="button"
                role="tab"
                :class="{ 'is-active': detailTab === 'roles' }"
                @click="switchDetailTab('roles')"
              >
                直接角色指派
              </button>
              <button
                type="button"
                role="tab"
                :class="{ 'is-active': detailTab === 'effective' }"
                @click="switchDetailTab('effective')"
              >
                多路径有效权限
              </button>
              <button
                type="button"
                role="tab"
                :class="{ 'is-active': detailTab === 'profile' }"
                @click="switchDetailTab('profile')"
              >
                档案与部门调动
              </button>
            </div>

            <!-- Tab 1: 直接角色指派 -->
            <div v-if="detailTab === 'roles'" class="record-form">
              <p class="help-text">
                勾选该用户直接持有的全局角色并成套保存（支持静态共现角色组原子指派）；非超级管理员仅可指派所属部门「{{ selectedUser.departmentName }}」准入白名单内的角色。
              </p>
              <div class="scrollable-check-box">
                <label
                  v-for="role in roles"
                  :key="role.id"
                  class="check-row-item"
                  :class="{ 'is-muted-row': !isRoleAllowedInUserDept(role.id) || role.status !== 'ENABLED' }"
                >
                  <input
                    type="checkbox"
                    :checked="draftRoleIds.has(role.id)"
                    :disabled="!auth.has('USER_ROLE_EDIT') || (!draftRoleIds.has(role.id) && (!isRoleAllowedInUserDept(role.id) || role.status !== 'ENABLED'))"
                    @change="toggleDraftRole(role.id)"
                  />
                  <span>
                    <strong>{{ role.name }}</strong>
                    <code style="margin-left: 6px">{{ role.code }}</code>
                    <NTag
                      v-if="(selectedUser.departmentAllowedRoles ?? []).some(ar => ar.id === role.id)"
                      size="small"
                      type="success"
                      :bordered="false"
                      style="margin-left: 6px"
                    >
                      本部门准入
                    </NTag>
                    <NTag v-if="role.status !== 'ENABLED'" size="small" type="warning" :bordered="false" style="margin-left: 6px">
                      角色已停用
                    </NTag>
                  </span>
                </label>
              </div>
              <div class="dialog-actions">
                <span v-perm="'USER_ROLE_EDIT'">
                  <NButton type="primary" :loading="roleSaving" :disabled="roleSaving" @click="saveUserRoleBundle">
                    保存直接角色指派
                  </NButton>
                </span>
              </div>
            </div>

            <!-- Tab 2: 多路径有效权限核查 (ROLE-05) -->
            <div v-else-if="detailTab === 'effective'" class="record-form">
              <label class="inline-picker">
                <span>业务系统</span>
                <select v-model="effSystemCode" @change="loadUserEffectivePerms">
                  <option v-for="sys in systems" :key="sys.id" :value="sys.code">
                    {{ sys.name }} ({{ sys.code }})
                  </option>
                </select>
              </label>

              <ReadState v-if="effLoading" :loading="true" />
              <template v-else-if="effData">
                <div>
                  <span class="muted">有效角色闭包：</span>
                  <span v-if="effData.effectiveRoles.length === 0" class="muted">无生效角色</span>
                  <NTag
                    v-for="er in effData.effectiveRoles"
                    :key="er.id"
                    size="small"
                    type="info"
                    :bordered="false"
                    style="margin-right: 4px"
                  >
                    {{ er.name }}
                  </NTag>
                </div>

                <input v-model="effKeyword" placeholder="筛选有效界面权限节点…" />

                <div class="scrollable-check-box" style="max-height: 280px">
                  <div
                    v-for="row in effTreeRows"
                    :key="row.node.id"
                    class="eff-perm-row"
                    :style="{ paddingLeft: `${8 + row.depth * 16}px` }"
                  >
                    <div>
                      <strong>{{ row.node.labelZh }}</strong>
                      <code style="margin-left: 6px">{{ row.node.code }}</code>
                      <span class="tree-type-pill" style="margin-left: 6px">{{ UI_TYPE_LABELS[row.node.type] }}</span>
                      <NTag
                        v-if="row.node.type !== 'DIRECTORY'"
                        size="small"
                        :type="row.node.effectivelyGranted ? 'success' : 'default'"
                        :bordered="false"
                        style="margin-left: 6px"
                      >
                        {{ row.node.effectivelyGranted ? '有效' : '未获授/已阻断' }}
                      </NTag>
                    </div>
                    <div v-if="row.node.paths.length > 0" class="eff-path-sub">
                      <span
                        v-for="(p, idx) in row.node.paths"
                        :key="idx"
                        :class="p.effective ? 'path-ok' : 'path-broken'"
                      >
                        {{ p.roleCodes.join('→') }}（{{ p.effective ? '有效' : p.brokenReasonZh }}）
                      </span>
                    </div>
                  </div>
                </div>

                <details class="derived-api-drawer">
                  <summary>自动推导的受保护接口（共 {{ effData.derivedApis.length }} 项）</summary>
                  <ul class="bound-api-list" style="margin-top: 8px">
                    <li v-for="api in effData.derivedApis" :key="api.id" class="bound-api-item">
                      <span class="http-method-badge">{{ api.method }}</span>
                      <code style="margin-left: 6px">{{ api.pathTemplate }}</code>
                      <small class="muted" style="margin-left: 8px">{{ api.operationId }}</small>
                    </li>
                  </ul>
                </details>
              </template>
            </div>

            <!-- Tab 3: 基础档案、启停与跨部门调动 -->
            <div v-else class="record-form">
              <dl class="description-grid">
                <div><dt>登录用户名</dt><dd><code>{{ selectedUser.username }}</code></dd></div>
                <div><dt>学工号</dt><dd><code>{{ selectedUser.no }}</code></dd></div>
                <div><dt>脱敏手机号</dt><dd><code>{{ selectedUser.maskedPhone || '未登记' }}</code></dd></div>
                <div><dt>当前所属部门</dt><dd>{{ selectedUser.departmentName }} (<code>{{ selectedUser.departmentCode }}</code>)</dd></div>
                <div><dt>首次登录需改密</dt><dd>{{ selectedUser.mustChangePassword ? '是' : '否' }}</dd></div>
                <div><dt>连续失败次数</dt><dd>{{ selectedUser.failedLoginCount }}</dd></div>
              </dl>

              <div class="row-actions" style="flex-wrap: wrap">
                <span v-perm="'USER_EDIT'">
                  <NButton size="small" @click="openEditUserModal(selectedUser)">编辑资料</NButton>
                </span>
                <span v-perm="'USER_EDIT'">
                  <NButton size="small" @click="resetTarget = selectedUser">重置密码</NButton>
                </span>
                <span v-perm="'USER_EDIT'">
                  <NButton size="small" @click="openMoveDeptModal(selectedUser)">跨部门调动</NButton>
                </span>
                <span v-perm="'USER_EDIT'">
                  <NButton size="small" @click="promptToggleUserStatus(selectedUser)">
                    {{ selectedUser.status === 'ACTIVE' ? '停用账号' : '启用 / 解锁' }}
                  </NButton>
                </span>
                <span v-perm="'USER_EDIT'">
                  <NButton size="small" type="error" @click="promptDeleteUser(selectedUser)">逻辑删除</NButton>
                </span>
              </div>
            </div>
          </aside>
        </div>
      </div>
    </div>

    <!-- 新建/编辑用户弹窗 -->
    <NModal
      v-model:show="showUserModal"
      preset="card"
      :title="editingUser ? `编辑用户「${editingUser.name}」` : '新建统一身份用户'"
      class="editor-modal"
    >
      <form class="record-form" @submit.prevent="submitUserModal">
        <div style="display: grid; grid-template-columns: 1fr 1fr; gap: 10px">
          <div class="field">
            <label for="u-username">登录用户名</label>
            <input id="u-username" v-model="userForm.username" :disabled="Boolean(editingUser)" required />
          </div>
          <div class="field">
            <label for="u-name">真实姓名（加密存储）</label>
            <input id="u-name" v-model="userForm.name" required />
          </div>
        </div>

        <div style="display: grid; grid-template-columns: 1fr 1fr; gap: 10px">
          <div class="field">
            <label for="u-no">学工号（加密存储）</label>
            <input id="u-no" v-model="userForm.no" placeholder="默认同登录用户名" />
          </div>
          <div class="field">
            <label for="u-phone">手机号（加密存储，展示自动脱敏）</label>
            <input id="u-phone" v-model="userForm.phone" :placeholder="editingUser ? '留空保持原手机号不变' : '可选'" />
          </div>
        </div>

        <div v-if="!editingUser" class="field">
          <label for="u-dept">归属启用部门</label>
          <select id="u-dept" v-model.number="userForm.departmentId" required>
            <option v-for="d in manageableEnabledDepts" :key="d.id" :value="d.id">
              {{ d.name }} ({{ d.code }})
            </option>
          </select>
        </div>

        <div v-if="!editingUser" class="field">
          <label for="u-pwd">初始密码（8～64 字符，最多 72 UTF-8 字节）</label>
          <input
            id="u-pwd"
            v-model="userForm.password"
            type="password"
            maxlength="64"
            autocomplete="new-password"
            required
          />
          <span v-if="userForm.password" class="help-text" :class="{ 'field-error': pwdBytes > 72 }">
            当前 {{ userForm.password.length }} 字符 / {{ pwdBytes }} UTF-8 字节（上限 72 字节）
          </span>
        </div>

        <label v-if="!editingUser" class="inline-check">
          <input v-model="userForm.mustChangePassword" type="checkbox" />
          <span>要求该用户下次登录时先完成密码修改</span>
        </label>

        <Notice v-if="userModalError" type="error" urgent>{{ userModalError }}</Notice>
        <div class="dialog-actions">
          <NButton :disabled="userBusy" @click="showUserModal = false">取消</NButton>
          <NButton type="primary" attr-type="submit" :loading="userBusy" :disabled="userBusy">保存用户</NButton>
        </div>
      </form>
    </NModal>

    <NModal
      :show="Boolean(resetTarget)"
      preset="card"
      :title="`重置密码 · ${resetTarget?.name}（${resetTarget?.username}）`"
      class="editor-modal"
      :closable="!resetBusy"
      :mask-closable="!resetBusy"
      :close-on-esc="!resetBusy"
      @update:show="closeResetPasswordModal"
    >
      <form class="record-form" @submit.prevent="submitResetPassword">
        <p class="help-text">重置后，该用户的所有会话将立即失效，需要使用新密码重新登录。</p>
        <div class="field">
          <label for="u-reset-pwd">新密码（8～64 字符，须含大小写字母、数字与特殊字符）</label>
          <input id="u-reset-pwd" v-model="resetForm.newPassword" type="password" autocomplete="new-password" maxlength="64" required />
          <span class="help-text" :class="{ 'field-error': resetPwdBytes > 72 }">
            当前 {{ resetForm.newPassword.length }} 字符 / {{ resetPwdBytes }} UTF-8 字节（上限 72 字节）
          </span>
        </div>
        <label class="inline-check">
          <input v-model="resetForm.mustChangePassword" type="checkbox" />
          <span>要求该用户下次登录时先完成密码修改</span>
        </label>
        <Notice v-if="resetError" type="error" urgent>{{ resetError }}</Notice>
        <div class="dialog-actions">
          <NButton :disabled="resetBusy" @click="closeResetPasswordModal">取消</NButton>
          <NButton type="primary" attr-type="submit" :loading="resetBusy" :disabled="resetBusy">确认重置密码</NButton>
        </div>
      </form>
    </NModal>

    <!-- 跨部门调动影响确认弹窗 -->
    <NModal
      v-model:show="showMoveModal"
      preset="card"
      :title="`跨部门调动用户「${selectedUser?.name ?? ''}」`"
      class="editor-modal"
    >
      <form class="record-form" @submit.prevent="submitMoveDepartment">
        <Notice type="warning" title="跨部门调动联动清理说明">
          将用户调入新部门后，系统将<strong>自动清空其在原部门「{{ selectedUser?.departmentName }}」的全部直接指派角色</strong>，并立即作废其当前所有活动会话令牌，由新部门按准入白名单重新授权。
        </Notice>
        <div class="field">
          <label for="move-target-dept">目标新部门（仅限管辖范围内启用部门）</label>
          <select id="move-target-dept" v-model.number="moveTargetDeptId" required>
            <option v-for="d in manageableEnabledDepts" :key="d.id" :value="d.id">
              {{ d.name }} ({{ d.code }})
            </option>
          </select>
        </div>
        <Notice v-if="moveError" type="error" urgent>{{ moveError }}</Notice>
        <div class="dialog-actions">
          <NButton :disabled="moveBusy" @click="showMoveModal = false">取消</NButton>
          <NButton type="primary" attr-type="submit" :loading="moveBusy" :disabled="moveBusy">
            确认调动并清理原角色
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
