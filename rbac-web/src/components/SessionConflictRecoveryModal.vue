<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { NButton, NTag } from 'naive-ui'
import Notice from '@/components/Notice.vue'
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
  <div v-if="show" class="modal-backdrop" role="dialog" aria-modal="true" aria-label="会话激活角色调整">
    <div class="surface padded editor-modal recovery-modal">
      <header class="section-heading modal-head">
        <div>
          <h2>会话激活角色调整</h2>
          <p class="help-text">选择当前会话需要启用的直接角色子集，无需重新登录即可立即生效。</p>
        </div>
        <NButton quaternary size="small" @click="emit('update:show', false)">关闭</NButton>
      </header>

      <div v-if="loading" class="read-state">正在读取当前会话角色状态…</div>
      <div v-else-if="sessionState" class="record-form">
        <Notice
          v-if="sessionState.conflict"
          type="error"
          title="当前会话存在动态角色冲突"
          urgent
          data-testid="conflict-reasons-alert"
        >
          <ul class="reason-list">
            <li v-for="reason in sessionState.conflictReasons" :key="reason">{{ reason }}</li>
          </ul>
        </Notice>

        <section v-if="sessionState.dynamicConstraints.length" class="constraint-summary">
          <div class="summary-title">当前生效的会话约束</div>
          <div class="rule-tags">
            <div v-for="rule in sessionState.dynamicConstraints" :key="rule.code" class="rule-item">
              <NTag size="small" type="warning" :bordered="false">{{ rule.scope }}</NTag>
              <strong>{{ rule.name }}</strong>
              <span class="tech-value"><code>{{ rule.code }}</code></span>
              <span v-if="rule.maxCount !== null" class="muted">上限 {{ rule.maxCount }}</span>
              <span v-if="rule.minCount !== null" class="muted">下限 {{ rule.minCount }}</span>
            </div>
          </div>
        </section>

        <section>
          <div class="section-heading">
            <h3>可激活角色</h3>
            <span class="tech-value">会话 #{{ sessionState.sessionId }} · 版本 v{{ sessionState.version }}</span>
          </div>
          <div class="role-options">
            <label
              v-for="role in sessionState.activatableRoles"
              :key="role.id"
              class="role-card"
              :class="{ 'is-checked': selectedRoleIds.includes(role.id) }"
              :data-testid="`activatable-role-${role.code}`"
            >
              <input
                type="checkbox"
                :checked="selectedRoleIds.includes(role.id)"
                @change="toggleRole(role.id)"
              />
              <span class="role-meta">
                <strong>{{ role.name }}</strong>
                <span class="tech-value"><code>{{ role.code }}</code></span>
              </span>
            </label>
          </div>
        </section>
      </div>

      <Notice v-if="errorMessage" type="error" urgent data-testid="recovery-error">
        {{ errorMessage }}
      </Notice>

      <footer class="dialog-actions">
        <NButton :disabled="loading" @click="loadSessionRoles">刷新</NButton>
        <NButton
          type="primary"
          data-testid="submit-session-recovery"
          :disabled="loading || submitting || !sessionState"
          @click="submitRecovery"
        >
          {{ submitting ? '保存中…' : '保存激活角色' }}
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
  width: min(580px, calc(100vw - 32px));
}
.modal-head {
  padding-top: 0;
  border-bottom: 1px solid var(--line);
  margin-bottom: 14px;
}
.reason-list {
  margin: 4px 0 0;
  padding-inline-start: 18px;
}
.constraint-summary {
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
.role-meta {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  flex: 1;
}
</style>
