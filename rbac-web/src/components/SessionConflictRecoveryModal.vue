<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  onSessionRoleConflict,
  rbac3Chain2Api,
  Rbac3ApiError,
  type SessionActiveRolesVO,
} from '@/api/rbac3'

const props = defineProps<{
  show: boolean
}>()

const emit = defineEmits<{
  (e: 'update:show', value: boolean): void
  (e: 'recovered', state: SessionActiveRolesVO): void
}>()

const loading = ref(false)
const submitting = ref(false)
const errorMessage = ref('')
const sessionState = ref<SessionActiveRolesVO | null>(null)
const selectedRoleIds = ref<number[]>([])

let unsubscribe: (() => void) | null = null

async function loadSessionRoles() {
  loading.value = true
  errorMessage.value = ''
  try {
    const state = await rbac3Chain2Api.getSessionActiveRoles()
    sessionState.value = state
    selectedRoleIds.value = [...state.activeRoleIds]
  } catch (err) {
    errorMessage.value = err instanceof Rbac3ApiError ? err.message : '加载会话激活角色失败'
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
  if (!sessionState.value) return
  submitting.value = true
  errorMessage.value = ''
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
    errorMessage.value = err instanceof Rbac3ApiError ? `${err.code}: ${err.message}` : '切换会话角色失败'
  } finally {
    submitting.value = false
  }
}

watch(
  () => props.show,
  visible => {
    if (visible) void loadSessionRoles()
  },
  { immediate: true },
)

onMounted(() => {
  unsubscribe = onSessionRoleConflict(() => {
    emit('update:show', true)
    void loadSessionRoles()
  })
})

onBeforeUnmount(() => {
  unsubscribe?.()
})
</script>

<template>
  <div v-if="show" class="rbac3-modal-backdrop" role="dialog" aria-modal="true" aria-label="会话激活角色切换与冲突自救">
    <div class="rbac3-modal-card">
      <header class="rbac3-modal-header">
        <div>
          <h3>会话激活角色切换与动态冲突在线自救（SES-01）</h3>
          <p class="rbac3-subtle">仅允许激活本人直接指派的角色子集，无需重签发最小化 JWT 即可实时恢复访问。</p>
        </div>
        <button type="button" class="rbac3-btn-ghost" @click="emit('update:show', false)">关闭</button>
      </header>

      <div v-if="loading" class="rbac3-banner">正在读取当前会话角色与动态约束状态...</div>
      <div v-else-if="sessionState" class="rbac3-modal-body">
        <div v-if="sessionState.conflict" class="rbac3-alert-danger" data-testid="conflict-reasons-alert">
          <strong>检测到 403 SESSION_ROLE_CONFLICT 动态会话约束冲突：</strong>
          <ul>
            <li v-for="reason in sessionState.conflictReasons" :key="reason">{{ reason }}</li>
          </ul>
        </div>

        <section v-if="sessionState.dynamicConstraints.length" class="rbac3-section">
          <h4>当前系统生效动态会话约束（DSD / DYNAMIC_CO / SESSION_ROLE_COUNT）</h4>
          <ul class="rbac3-hint-list">
            <li v-for="rule in sessionState.dynamicConstraints" :key="rule.code">
              <code>{{ rule.scope }}</code> · <strong>{{ rule.name }}</strong>（{{ rule.code }}）
              <span v-if="rule.maxCount !== null">｜上限={{ rule.maxCount }}</span>
              <span v-if="rule.minCount !== null">｜下限={{ rule.minCount }}</span>
            </li>
          </ul>
        </section>

        <section class="rbac3-section">
          <h4>可激活直接角色（会话 #{{ sessionState.sessionId }} · version={{ sessionState.version }}）</h4>
          <div class="rbac3-role-checkboxes">
            <label
              v-for="role in sessionState.activatableRoles"
              :key="role.id"
              class="rbac3-role-option"
              :data-testid="`activatable-role-${role.code}`"
            >
              <input
                type="checkbox"
                :checked="selectedRoleIds.includes(role.id)"
                @change="toggleRole(role.id)"
              />
              <span><strong>{{ role.name }}</strong>（<code>{{ role.code }}</code> · ID={{ role.id }}）</span>
            </label>
          </div>
        </section>
      </div>

      <p v-if="errorMessage" class="rbac3-error-text" role="alert" data-testid="recovery-error">{{ errorMessage }}</p>

      <footer class="rbac3-modal-footer">
        <button type="button" class="rbac3-btn-secondary" :disabled="loading" @click="loadSessionRoles">刷新状态</button>
        <button
          type="button"
          class="rbac3-btn-primary"
          data-testid="submit-session-recovery"
          :disabled="loading || submitting || !sessionState"
          @click="submitRecovery"
        >
          {{ submitting ? '提交中...' : '确认应用激活角色子集' }}
        </button>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.rbac3-modal-backdrop {
  position: fixed;
  inset: 0;
  background: rgba(15, 23, 42, 0.55);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 1200;
  padding: 16px;
}
.rbac3-modal-card {
  background: #ffffff;
  border-radius: 10px;
  max-width: 640px;
  width: 100%;
  padding: 20px;
  box-shadow: 0 20px 40px rgba(15, 23, 42, 0.25);
}
.rbac3-modal-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
  border-bottom: 1px solid #e2e8f0;
  padding-bottom: 12px;
}
.rbac3-subtle { color: #64748b; font-size: 13px; margin: 4px 0 0; }
.rbac3-modal-body { margin-top: 14px; display: flex; flex-direction: column; gap: 14px; }
.rbac3-alert-danger {
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #991b1b;
  padding: 10px 14px;
  border-radius: 8px;
  font-size: 13px;
}
.rbac3-section h4 { margin: 0 0 8px; font-size: 14px; color: #1e293b; }
.rbac3-hint-list { margin: 0; padding-left: 18px; font-size: 13px; color: #334155; }
.rbac3-role-checkboxes { display: flex; flex-direction: column; gap: 8px; }
.rbac3-role-option {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid #cbd5e1;
  border-radius: 6px;
  cursor: pointer;
}
.rbac3-error-text { color: #dc2626; font-size: 13px; margin: 10px 0 0; }
.rbac3-modal-footer {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}
.rbac3-btn-primary {
  background: #2563eb;
  color: #fff;
  border: none;
  border-radius: 6px;
  padding: 8px 14px;
  cursor: pointer;
}
.rbac3-btn-secondary, .rbac3-btn-ghost {
  background: #f1f5f9;
  color: #1e293b;
  border: 1px solid #cbd5e1;
  border-radius: 6px;
  padding: 8px 12px;
  cursor: pointer;
}
</style>
