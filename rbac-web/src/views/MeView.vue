<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NTag } from 'naive-ui'
import { decodeMinimalJwtPayload, formatApiError, rbac3Chain2Api, utf8ByteLength } from '@/api/rbac3'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import TechText from '@/components/TechText.vue'
import { useAuthStore } from '@/stores/auth'
import { meetsPolicy } from '@/utils/password'
import { UI_TYPE_LABELS } from '@/utils/permissionTree'

const auth = useAuthStore()
const router = useRouter()

const oldPassword = ref('')
const newPassword = ref('')
const confirmPassword = ref('')
const pwdBusy = ref(false)
const pwdError = ref('')

const pwdBytes = computed(() => utf8ByteLength(newPassword.value))
const decodedJwt = computed(() => decodeMinimalJwtPayload(auth.token))

const activeDirectRoles = computed(() => {
  const p = auth.profile
  if (!p) return []
  const activeSet = new Set(p.activeRoleIds)
  return p.activatableRoles.filter(r => activeSet.has(r.id))
})

const effectiveCenterResources = computed(() =>
  (auth.profile?.centerUiTree ?? []).filter(n => n.type !== 'DIRECTORY' && n.effective),
)

async function submitPasswordChange() {
  if (pwdBusy.value) return
  pwdError.value = ''
  if (newPassword.value !== confirmPassword.value) {
    pwdError.value = '两次输入的新密码不一致'
    return
  }
  if (pwdBytes.value > 72) {
    pwdError.value = `新密码 UTF-8 字节长度为 ${pwdBytes.value}，超过 72 字节上限`
    return
  }
  if (!meetsPolicy(newPassword.value)) {
    pwdError.value = '新密码须为 8～64 字符，并同时包含大写字母、小写字母、数字和特殊字符'
    return
  }

  pwdBusy.value = true
  try {
    await rbac3Chain2Api.changeMyPassword(oldPassword.value, newPassword.value)
    auth.clear()
    await router.replace({ path: '/login', query: { password: 'updated' } })
  } catch (cause) {
    pwdError.value = formatApiError(cause, '修改密码未成功，请核对当前密码')
  } finally {
    pwdBusy.value = false
  }
}
</script>

<template>
  <div>
    <PageHeader
      title="个人档案"
      description="查看本人身份资料、当前会话已激活的直接角色与继承角色，或修改本人统一登录密码。"
    />

    <Notice v-if="auth.inConflict" type="error" title="当前会话存在动态角色冲突" urgent>
      请点击右上角「会话角色冲突 · 立即处理」调整当前会话激活的角色子集，解除冲突后即可恢复业务操作。
    </Notice>

    <div class="split-grid">
      <!-- 左侧：个人身份与修改密码 -->
      <div style="display: grid; gap: 16px">
        <section v-if="auth.profile" class="surface padded">
          <h2>基本身份信息</h2>
          <dl class="description-grid">
            <div><dt>姓名</dt><dd><strong>{{ auth.profile.name }}</strong></dd></div>
            <div><dt>登录账号 / 学工号</dt><dd><code>{{ auth.profile.username }}</code> / <code>{{ auth.profile.no }}</code></dd></div>
            <div><dt>所属组织部门</dt><dd>{{ auth.profile.departmentName }}（<code>{{ auth.profile.departmentCode }}</code>）</dd></div>
            <div><dt>脱敏手机号</dt><dd><code>{{ auth.profile.maskedPhone || '未登记' }}</code></dd></div>
            <div><dt>统一主体标识 (Subject)</dt><dd><TechText :value="auth.profile.subject" /></dd></div>
          </dl>
        </section>

        <section class="surface padded">
          <h2>修改本人密码</h2>
          <p class="help-text" style="margin: 4px 0 12px">
            修改密码成功后，你在权限中心及所有接入业务系统的已签发令牌与活动会话都将立即作废，需使用新密码重新登录。
          </p>
          <form class="record-form" @submit.prevent="submitPasswordChange">
            <div class="field">
              <label for="me-old-pwd">当前密码</label>
              <input id="me-old-pwd" v-model="oldPassword" type="password" autocomplete="current-password" required />
            </div>
            <div class="field">
              <label for="me-new-pwd">新密码（8～64 字符，且不超过 72 UTF-8 字节）</label>
              <input id="me-new-pwd" v-model="newPassword" type="password" autocomplete="new-password" maxlength="64" required />
              <span v-if="newPassword" class="help-text" :class="{ 'field-error': pwdBytes > 72 }">
                当前 {{ newPassword.length }} 字符 / {{ pwdBytes }} UTF-8 字节（上限 72 字节）
              </span>
            </div>
            <div class="field">
              <label for="me-confirm-pwd">确认新密码</label>
              <input id="me-confirm-pwd" v-model="confirmPassword" type="password" autocomplete="new-password" maxlength="64" required />
            </div>
            <Notice v-if="pwdError" type="error" urgent>{{ pwdError }}</Notice>
            <div class="dialog-actions">
              <NButton type="primary" attr-type="submit" :loading="pwdBusy" :disabled="pwdBusy || pwdBytes > 72">
                更新密码并重新登录
              </NButton>
            </div>
          </form>
        </section>
      </div>

      <!-- 右侧：当前会话激活角色、继承只读角色、有效权限与可折叠凭证诊断 -->
      <div v-if="auth.profile" style="display: grid; gap: 16px">
        <section class="surface padded">
          <h2>当前会话角色状态</h2>
          <div class="effective-roles">
            <div>
              <h3>当前会话已激活的直接角色</h3>
              <span v-if="activeDirectRoles.length === 0" class="muted">当前未激活任何直接角色</span>
              <NTag v-for="r in activeDirectRoles" :key="r.id" type="info" :bordered="false">
                {{ r.name }} ({{ r.code }})
              </NTag>
            </div>
            <div>
              <h3>经角色继承自动生效的角色（只读）</h3>
              <span v-if="auth.profile.inheritedRoles.length === 0" class="muted">无下级继承角色</span>
              <NTag v-for="inh in auth.profile.inheritedRoles" :key="inh.id" type="default" :bordered="false">
                {{ inh.name }} · 由 {{ inh.sourceDirectRoleCodes.join('、') }} 继承
              </NTag>
            </div>
          </div>

          <h3 style="margin: 12px 0 8px">当前会话在权限中心已生效的菜单与操作权限（{{ effectiveCenterResources.length }} 项）</h3>
          <div style="display: flex; flex-wrap: wrap; gap: 6px">
            <span v-if="effectiveCenterResources.length === 0" class="muted">仅个人自助权限</span>
            <span
              v-for="res in effectiveCenterResources"
              :key="res.id"
              class="perm-chip-item"
            >
              <StatusTag :value="res.type" />
              <strong>{{ res.labelZh }}</strong>
              <small class="muted">{{ UI_TYPE_LABELS[res.type] }}</small>
            </span>
          </div>
        </section>

        <section class="surface padded">
          <details class="derived-api-drawer">
            <summary>当前会话凭证技术详情（最小化 JWT 声明核验）</summary>
            <p class="help-text" style="margin: 8px 0">
              访问令牌仅携带主体、会话编号、目标系统受众与令牌版本等最小身份声明，不包含角色与权限列表，确保后台撤权或调整会话角色无需重签发令牌即可即时生效。
            </p>
            <pre>{{ JSON.stringify(decodedJwt ?? {}, null, 2) }}</pre>
          </details>
        </section>
      </div>
    </div>
  </div>
</template>
