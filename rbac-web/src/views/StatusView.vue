<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { NButton } from 'naive-ui'
import { managementRetryPath } from '@/router/routes'
import { useAuthStore } from '@/stores/auth'

const props = defineProps<{ status: 403 | 404 | 'refresh-failed' }>()
const auth = useAuthStore()
const route = useRoute()

const messages = {
  403: {
    title: '暂无当前页面访问权限',
    detail: '当前登录会话未获授此页面的菜单权限，或你刚刚切换了会话激活角色。如需访问，请联系管理员或切换激活角色。',
  },
  404: {
    title: '页面地址不存在',
    detail: '访问的路径未对应任何控制台页面，请从左侧导航继续操作。',
  },
  'refresh-failed': {
    title: '会话权限同步失败',
    detail: '暂时无法从权限中心读取最新会话档案，请检查网络或服务状态后重试。',
  },
}

const retryPath = computed(() =>
  props.status === 'refresh-failed' ? managementRetryPath(route.query.redirect) : undefined,
)
const destination = computed(() => retryPath.value ?? auth.defaultHomePath)
</script>

<template>
  <section class="status-page">
    <span v-if="status !== 'refresh-failed'" class="status-number">{{ status }}</span>
    <h1>{{ messages[status].title }}</h1>
    <p>{{ messages[status].detail }}</p>
    <RouterLink :to="destination" :replace="Boolean(retryPath)" custom v-slot="{ href, navigate }">
      <NButton tag="a" :href="href" type="primary" @click="navigate">
        {{ retryPath ? '重试打开页面' : destination === '/me' ? '前往个人档案' : '返回工作台首页' }}
      </NButton>
    </RouterLink>
  </section>
</template>
