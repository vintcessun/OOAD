<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { NButton, NTag } from 'naive-ui'
import Notice from '@/components/Notice.vue'
import {
  onSessionRoleConflict,
  rbac3Chain2Api,
  Rbac3ApiError,
  type InheritedRoleVO,
  type SessionActiveRolesVO,
} from '@/api/rbac3'

const props = withDefaults(
  defineProps<{
    show: boolean
    inheritedRoles?: InheritedRoleVO[]
  }>(),
  {
    inheritedRoles: () => [],
  },
)

const emit = defineEmits<{
  (e: 'update:show', value: boolean): void
  (e: 'recovered', state: SessionActiveRolesVO): void
}>()

const loading = ref(false)
const submitting = ref(false)
const errorMessage = ref('')
const conflictReloadNotice = ref('')
const sessionState = ref<SessionActiveRolesVO | null>(null)
const selectedRoleIds = ref<number[]>([])

let unsubscribe: (() => void) | null = null

const conflictedRoleIdSet = computed(() => {
  const set = new Set<number>()
  if (!sessionState.value) return set
  for (const rule of sessionState.value.dynamicConstraints) {
    if (sessionState.value.conflict) {
      for (const rid of rule.roleIds) set.add(rid)
    }
  }
  return set
})

const emptySelectionWarning = computed(
  () => sessionState.value !== null && selectedRoleIds.value.length === 0,
)

async function loadSessionRoles(preserveDraft = false) {
  const previousDraft = [...selectedRoleIds.value]
  loading.value = true
  errorMessage.value = ''
  if (!preserveDraft) {
    conflictReloadNotice.value = ''
  }
  try {
    const state = await rbac3Chain2Api.getSessionActiveRoles()
    sessionState.value = state
    if (preserveDraft) {
      const validIds = new Set(state.activatableRoles.map(r => r.id))
      selectedRoleIds.value = previousDraft.filter(id => validIds.has(id))
    } else {
      selectedRoleIds.value = [...state.activeRoleIds]
    }
  } catch (err) {
    errorMessage.value = err instanceof Rbac3ApiError ? err.message : '加载当前会话角色失败'
  } finally {
    loading.value = false
  }
}

function toggleRole(roleId: number) {
  const idx = selectedRoleIds.value.indexOf(roleId)
  if (idx >= 0) selectedRoleIds.value.splice(idx, 1)
  else selectedRoleIds.value.push(roleId)
}

async function submitRecovery() {
  if (!sessionState.value || submitting.value) return
  submitting.value = true
  errorMessage.value = ''
  conflictReloadNotice.value = ''
  try {
    const updated = await rbac3Chain2Api.replaceSessionActiveRoles(
      selectedRoleIds.value,
      sessionState.value.version,
    )
    sessionState.value = updated
    selectedRoleIds.value = [...updated.activeRoleIds]
    emit('recovered', updated)
    emit('update:show', false)
  } catch (err) {
    if (err instanceof Rbac3ApiError && err.status === 409 && err.code === 'VERSION_CONFLICT') {
      await loadSessionRoles(true)
      conflictReloadNotice.value =
        '会话状态刚刚发生并发更新，已自动加载最新会话版本并保留你刚才勾选的角色草稿，请核对后再次保存。'
    } else {
      errorMessage.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '保存会话激活角色失败'
    }
  } finally {
    submitting.value = false
  }
}

watch(
  () => props.show,
  visible => {
    if (visible) void loadSessionRoles(false)
  },
  { immediate: true },
)

onMounted(() => {
  unsubscribe = onSessionRoleConflict(() => {
    emit('update:show', true)
    void loadSessionRoles(false)
  })
})

onBeforeUnmount(() => {
  unsubscribe?.()
})
</script>

<template>
  <div v-if="show" class="modal-backdrop" role="dialog" aria-modal="true" aria-label="切换当前会话激活角色">
    <div class="surface padded editor-modal recovery-modal">
      <header class="section-heading modal-head">
        <div>
          <h2>切换当前会话激活角色</h2>
          <p class="help-text">仅可从本人直接获授且处于启用态的角色中选择；调整后即时刷新导航菜单与操作权限。</p>
        </div>
        <NButton quaternary size="small" :disabled="submitting" @click="emit('update:show', false)">关闭</NButton>
      </header>

      <div v-if="loading" class="read-state">正在读取当前会话角色状态…</div>
      <div v-else-if="sessionState" class="record-form">
        <Notice
          v-if="sessionState.conflict"
          type="error"
          title="当前会话激活的角色组合触发动态职责约束冲突"
          urgent
          data-testid="conflict-reasons-alert"
        >
          <p>请取消勾选冲突角色之一并保存，无需退出重新登录即可恢复业务操作：</p>
          <ul class="reason-list">
            <li v-for="reason in sessionState.conflictReasons" :key="reason">{{ reason }}</li>
          </ul>
        </Notice>

        <Notice v-if="conflictReloadNotice" type="warning" title="已同步最新会话版本并保留草稿" data-testid="version-reload-notice">
          {{ conflictReloadNotice }}
        </Notice>

        <section v-if="sessionState.dynamicConstraints.length" class="constraint-summary">
          <div class="summary-title">当前系统生效的会话级动态约束</div>
          <div class="rule-tags">
            <div v-for="rule in sessionState.dynamicConstraints" :key="rule.code" class="rule-item">
              <NTag size="small" type="warning" :bordered="false">
                {{ rule.scope === 'DSD' ? '动态互斥 DSD' : rule.scope === 'DYNAMIC_CO' ? '动态共现' : '会话角色基数' }}
              </NTag>
              <strong>{{ rule.name }}</strong>
              <span v-if="rule.maxCount !== null" class="muted">最多同时激活 {{ rule.maxCount }} 个</span>
              <span v-if="rule.minCount !== null" class="muted">至少同时激活 {{ rule.minCount }} 个</span>
            </div>
          </div>
        </section>

        <section>
          <div class="section-heading">
            <h3>本人直接获授的可激活角色</h3>
            <span class="muted">会话版本 v{{ sessionState.version }}</span>
          </div>
          <div v-if="sessionState.activatableRoles.length === 0" class="muted">
            当前账号暂无可激活的直接角色，仅可使用个人自助功能。
          </div>
          <div v-else class="role-options">
            <label
              v-for="role in sessionState.activatableRoles"
              :key="role.id"
              class="role-card"
              :class="{
                'is-checked': selectedRoleIds.includes(role.id),
                'is-conflict-highlight': conflictedRoleIdSet.has(role.id),
              }"
              :data-testid="`activatable-role-${role.code}`"
            >
              <input
                type="checkbox"
                :checked="selectedRoleIds.includes(role.id)"
                @change="toggleRole(role.id)"
              />
              <span class="role-meta">
                <span>
                  <strong>{{ role.name }}</strong>
                  <span class="muted role-code-inline">{{ role.code }}</span>
                </span>
                <NTag v-if="conflictedRoleIdSet.has(role.id)" size="small" type="error" :bordered="false">
                  受约束规则限制
                </NTag>
                <NTag v-else size="small" type="info" :bordered="false">直接获授</NTag>
              </span>
            </label>
          </div>
        </section>

        <section v-if="inheritedRoles.length > 0" class="inherited-readonly-box">
          <div class="summary-title">继承获得的角色（只读 · 随上级直接角色自动生效，不可单独勾选）</div>
          <div class="inherited-tag-wrap">
            <span v-for="inh in inheritedRoles" :key="inh.id" class="inherited-chip">
              <strong>{{ inh.name }}</strong>
              <small>由 {{ inh.sourceDirectRoleCodes.join('、') }} 继承</small>
            </span>
          </div>
        </section>

        <Notice
          v-if="emptySelectionWarning"
          type="warning"
          title="即将清空全部激活角色"
          data-testid="empty-roles-warning"
        >
          不勾选任何角色保存后，当前会话将仅保留个人档案查看、修改密码与再次切换角色等个人自助功能，管理菜单将暂时收起。
        </Notice>
      </div>

      <Notice v-if="errorMessage" type="error" urgent data-testid="recovery-error">
        {{ errorMessage }}
      </Notice>

      <footer class="dialog-actions">
        <NButton :disabled="loading || submitting" @click="loadSessionRoles(false)">重新读取</NButton>
        <NButton
          type="primary"
          data-testid="submit-session-recovery"
          :loading="submitting"
          :disabled="loading || submitting || !sessionState"
          @click="submitRecovery"
        >
          {{ submitting ? '正在保存…' : '保存激活角色' }}
        </NButton>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.modal-backdrop {
  position: fixed;
  inset: 0;
  background: rgba(20, 34, 55, 0.48);
  display: grid;
  place-items: center;
  z-index: 1200;
  padding: 16px;
}
.recovery-modal {
  width: min(600px, calc(100vw - 32px));
}
.modal-head {
  padding-top: 0;
  border-bottom: 1px solid var(--line);
  margin-bottom: 14px;
}
.reason-list {
  margin: 6px 0 0;
  padding-inline-start: 18px;
}
.constraint-summary,
.inherited-readonly-box {
  padding: 12px 14px;
  border-radius: 8px;
  background: var(--soft);
  display: grid;
  gap: 8px;
}
.summary-title {
  font-size: 12px;
  font-weight: 650;
  color: var(--muted);
}
.rule-tags {
  display: grid;
  gap: 6px;
}
.rule-item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}
.role-options {
  display: grid;
  gap: 8px;
}
.role-card {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 8px;
  cursor: pointer;
  background: var(--paper);
}
.role-card.is-checked {
  border-color: var(--accent);
  background: var(--accent-soft);
}
.role-card.is-conflict-highlight {
  border-color: #d97706;
}
.role-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex: 1;
}
.role-code-inline {
  margin-left: 8px;
  font-family: var(--mono);
  font-size: 12px;
}
.inherited-tag-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.inherited-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
  padding: 5px 10px;
  border-radius: 6px;
  background: #fff;
  border: 1px dashed #b8c4d8;
  font-size: 12px;
}
.inherited-chip small {
  color: var(--muted);
}
</style>
