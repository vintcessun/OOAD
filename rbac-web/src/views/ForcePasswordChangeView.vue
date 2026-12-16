<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton } from 'naive-ui'
import { formatApiError, rbac3Chain2Api, utf8ByteLength } from '@/api/rbac3'
import Notice from '@/components/Notice.vue'
import { useAuthStore } from '@/stores/auth'
import { meetsPolicy } from '@/utils/password'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const oldPassword = ref('')
const newPassword = ref('')
const confirmPassword = ref('')
const busy = ref(false)
const error = ref('')

const byteLen = computed(() => utf8ByteLength(newPassword.value))
const complexityOk = computed(() => meetsPolicy(newPassword.value))

async function submitChange() {
  if (busy.value) return
  error.value = ''
  if (!oldPassword.value || !newPassword.value) {
    error.value = '请完整填写当前密码与新密码'
    return
  }
  if (newPassword.value !== confirmPassword.value) {
    error.value = '两次输入的新密码不一致'
    return
  }
  if (byteLen.value > 72) {
    error.value = `新密码 UTF-8 长度为 ${byteLen.value} 字节，超出 72 字节上限`
    return
  }
  if (!complexityOk.value) {
    error.value = '新密码须至少 8 位，并同时包含大写字母、小写字母、数字和特殊字符'
    return
  }

  busy.value = true
  try {
    await rbac3Chain2Api.changeMyPassword(oldPassword.value, newPassword.value)
    auth.clear()
    await router.replace({
      path: '/login',
      query: route.query.redirect
        ? { password: 'updated', redirect: String(route.query.redirect) }
        : { password: 'updated' },
    })
  } catch (cause) {
    error.value = formatApiError(cause, '修改密码失败，请核对当前密码')
  } finally {
    busy.value = false
  }
}

async function cancelAndLogout() {
  await auth.logout()
  await router.replace('/login')
}
</script>

<template>
  <main class="standalone-login-page">
    <section class="login-card surface" aria-labelledby="force-pwd-heading">
      <div class="login-card-brand">
        <span class="brand-mark" aria-hidden="true"><i></i><i></i><i></i></span>
        <div>
          <h1 id="force-pwd-heading">首次登录安全改密</h1>
          <p>当前账号（{{ auth.profile?.name ?? auth.profile?.username }}）需先完成密码修改后方可进入工作台</p>
        </div>
      </div>

      <form class="login-card-form" @submit.prevent="submitChange">
        <div class="field">
          <label for="old-pwd">当前密码</label>
          <input id="old-pwd" v-model="oldPassword" type="password" autocomplete="current-password" required />
        </div>

        <div class="field">
          <label for="new-pwd">新密码（8～64 字符，且不超过 72 UTF-8 字节）</label>
          <input id="new-pwd" v-model="newPassword" type="password" autocomplete="new-password" maxlength="64" required />
          <span class="help-text" :class="{ 'field-error': byteLen > 72 }">
            当前 {{ newPassword.length }} 字符 / {{ byteLen }} UTF-8 字节（上限 72 字节）
          </span>
        </div>

        <div class="field">
          <label for="confirm-pwd">确认新密码</label>
          <input id="confirm-pwd" v-model="confirmPassword" type="password" autocomplete="new-password" maxlength="64" required />
        </div>

        <Notice v-if="error" type="error" urgent>{{ error }}</Notice>

        <div class="dialog-actions">
          <NButton :disabled="busy" @click="cancelAndLogout">退出登录</NButton>
          <NButton type="primary" attr-type="submit" :loading="busy" :disabled="busy || byteLen > 72">
            确认修改并重新登录
          </NButton>
        </div>
      </form>
    </section>
  </main>
</template>
