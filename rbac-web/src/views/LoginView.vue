<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton } from 'naive-ui'
import { formatApiError, Rbac3ApiError } from '@/api/rbac3'
import Notice from '@/components/Notice.vue'
import { signedInDestination } from '@/router'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const username = ref('')
const password = ref('')
const error = ref('')
const busy = ref(false)
const showDevHint = import.meta.env.DEV

const passwordUpdated = computed(() => route.query.password === 'updated')
const sessionExpired = computed(() => route.query.reason === 'expired')

async function submitLogin() {
  if (busy.value) return
  if (!username.value.trim() || !password.value) {
    error.value = '请输入登录账号与密码'
    return
  }
  busy.value = true
  error.value = ''
  try {
    await auth.login(username.value.trim(), password.value)
    await router.replace(signedInDestination(router, route.query.redirect, auth))
  } catch (cause) {
    if (cause instanceof Rbac3ApiError && cause.status === 423) {
      error.value = `账号处于临时安全锁定期：${cause.message}`
    } else {
      error.value = formatApiError(cause, '登录未成功，请核对账号与密码')
    }
  } finally {
    password.value = ''
    busy.value = false
  }
}

function fillDevPreset(presetUser: string) {
  username.value = presetUser
  password.value = 'Rbac3@2026'
}
</script>

<template>
  <main class="standalone-login-page">
    <section class="login-card surface" aria-labelledby="login-heading">
      <div class="login-card-brand">
        <span class="brand-mark" aria-hidden="true"><i></i><i></i><i></i></span>
        <div>
          <h1 id="login-heading">统一身份与权限中心</h1>
          <p>请使用统一身份账号登录管理控制台</p>
        </div>
      </div>

      <Notice v-if="passwordUpdated" type="success">
        密码已修改，历史令牌已全部作废，请使用新密码重新登录。
      </Notice>
      <Notice v-else-if="sessionExpired" type="warning">
        当前登录状态已过期或已退出，请重新登录。
      </Notice>

      <form class="login-card-form" @submit.prevent="submitLogin">
        <div class="field">
          <label for="login-username">账号</label>
          <input
            id="login-username"
            v-model="username"
            autocomplete="username"
            maxlength="128"
            placeholder="请输入用户名或学工号"
            required
          />
        </div>

        <div class="field">
          <label for="login-password">密码</label>
          <input
            id="login-password"
            v-model="password"
            type="password"
            autocomplete="current-password"
            maxlength="64"
            placeholder="请输入登录密码"
            required
          />
        </div>

        <Notice v-if="error" type="error" urgent data-testid="login-error">
          {{ error }}
        </Notice>

        <NButton
          type="primary"
          size="large"
          attr-type="submit"
          block
          :loading="busy"
          :disabled="busy"
          data-testid="login-submit"
        >
          {{ busy ? '正在验证身份…' : '登录' }}
        </NButton>
      </form>

      <div v-if="showDevHint" class="dev-preset-bar" aria-label="本地开发快速填入">
        <span class="muted">本地调试填入：</span>
        <button type="button" class="text-button" @click="fillDevPreset('admin')">超级管理员 (admin)</button>
        <button type="button" class="text-button" @click="fillDevPreset('T1001')">只读教学院长 (T1001)</button>
      </div>
    </section>
  </main>
</template>
