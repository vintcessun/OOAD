<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NDropdown, NTag } from 'naive-ui'
import Notice from '@/components/Notice.vue'
import SessionConflictRecoveryModal from '@/components/SessionConflictRecoveryModal.vue'
import { groups, pageByPath } from '@/router/routes'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const compact = ref(false)
const showRoleSwitcher = ref(false)
const shellNotice = ref('')
const routeReloadNonce = ref(0)

const icons: Record<string, string> = {
  home: '⌂',
  users: '♙',
  tree: '⋔',
  key: '◇',
  graph: '⋈',
  shield: '◈',
  systems: '▣',
  menu: '☷',
  audit: '≡',
  search: '⌕',
  code: '⌘',
}

const accountDropdownOptions = computed(() => [
  { label: '个人档案与修改密码', key: 'profile' },
  { label: '切换当前会话激活角色', key: 'switch-roles' },
  { label: '刷新会话权限', key: 'refresh' },
  { type: 'divider' as const, key: 'd1' },
  { label: '退出登录', key: 'logout' },
])

const displayUserName = computed(() => auth.profile?.name || auth.profile?.username || '当前用户')

async function handleAccountSelect(key: string) {
  shellNotice.value = ''
  if (key === 'profile') {
    await router.push('/me')
    return
  }
  if (key === 'switch-roles') {
    showRoleSwitcher.value = true
    return
  }
  if (key === 'refresh') {
    try {
      await auth.refresh(true)
      shellNotice.value = '已同步最新会话权限与导航菜单'
      if (pageByPath.has(route.path) && !auth.canVisit(route.path)) {
        await router.replace(auth.defaultHomePath)
      }
    } catch {
      shellNotice.value = '刷新会话状态失败，请稍后重试'
    }
    return
  }
  if (key === 'logout') {
    try {
      await auth.logout()
    } finally {
      await router.replace('/login')
    }
  }
}

async function handleSessionRolesUpdated() {
  try {
    await auth.refresh(true)
    shellNotice.value = '当前会话激活角色已更新，导航与操作权限已同步刷新'
    if (pageByPath.has(route.path) && !auth.canVisit(route.path)) {
      await router.replace(auth.defaultHomePath)
    } else {
      routeReloadNonce.value++
    }
  } catch {
    shellNotice.value = '激活角色已保存，请刷新页面查看最新权限'
  }
}

watch(
  () => auth.inConflict,
  conflict => {
    if (conflict) {
      showRoleSwitcher.value = true
    }
  },
  { immediate: true },
)
</script>

<template>
  <div class="shell" :class="{ 'sidebar-compact': compact }">
    <a class="skip-link" href="#main-content">跳到主要内容</a>

    <aside class="sidebar">
      <RouterLink :to="auth.defaultHomePath" class="brand" aria-label="统一身份与权限中心">
        <span class="brand-mark" aria-hidden="true"><i></i><i></i><i></i></span>
        <span class="brand-name">统一权限中心<small>RBAC3 CONSOLE</small></span>
      </RouterLink>

      <nav aria-label="主导航" class="main-nav">
        <RouterLink
          v-if="auth.canVisit('/dashboard')"
          to="/dashboard"
          title="工作台首页"
        >
          <span class="nav-icon" aria-hidden="true">{{ icons.home }}</span>
          <span class="nav-label">工作台首页</span>
        </RouterLink>

        <template v-for="group in groups" :key="group">
          <div
            v-if="auth.navigation.some(page => page.group === group)"
            class="nav-group"
          >
            <p>{{ group }}</p>
            <RouterLink
              v-for="page in auth.navigation.filter(p => p.group === group)"
              :key="page.path"
              :to="page.path"
              :title="page.title"
            >
              <span class="nav-icon" aria-hidden="true">{{ icons[page.icon] ?? '•' }}</span>
              <span class="nav-label">{{ page.title }}</span>
            </RouterLink>
          </div>
        </template>

        <div v-if="auth.navigation.length === 0" class="nav-group">
          <p>个人自助</p>
          <RouterLink to="/me" title="个人档案">
            <span class="nav-icon" aria-hidden="true">◎</span>
            <span class="nav-label">个人档案</span>
          </RouterLink>
        </div>
      </nav>

      <div class="sidebar-footer">
        <button
          type="button"
          class="collapse-button"
          :aria-label="compact ? '展开侧栏' : '收起侧栏'"
          :aria-expanded="!compact"
          @click="compact = !compact"
        >
          <span aria-hidden="true">{{ compact ? '»' : '«' }}</span>
          <span class="nav-label">收起侧栏</span>
        </button>
      </div>
    </aside>

    <div class="workspace">
      <header class="topbar">
        <nav class="breadcrumbs" aria-label="面包屑">
          <RouterLink :to="auth.defaultHomePath">工作台</RouterLink>
          <span aria-hidden="true">/</span>
          <template v-if="route.meta.group">
            <span>{{ route.meta.group }}</span>
            <span aria-hidden="true">/</span>
          </template>
          <span aria-current="page">{{ route.meta.title ?? '控制台' }}</span>
        </nav>

        <div class="topbar-actions">
          <NButton
            v-if="auth.inConflict"
            size="small"
            type="error"
            @click="showRoleSwitcher = true"
          >
            会话角色冲突 · 立即处理
          </NButton>

          <NDropdown
            :options="accountDropdownOptions"
            trigger="click"
            @select="handleAccountSelect"
          >
            <button
              type="button"
              class="account-button account-pill-btn"
              aria-label="个人与会话角色菜单"
              data-testid="topbar-account-menu"
            >
              <span class="avatar" aria-hidden="true">{{ displayUserName.slice(0, 1) }}</span>
              <span class="account-summary-text">
                <strong>{{ displayUserName }}</strong>
                <span class="account-role-dot">·</span>
                <NTag
                  size="small"
                  :bordered="false"
                  :type="auth.inConflict ? 'error' : 'info'"
                >
                  {{ auth.activeRoleSummaryLabel }}
                </NTag>
              </span>
              <span aria-hidden="true">▾</span>
            </button>
          </NDropdown>
        </div>
      </header>

      <main id="main-content" tabindex="-1">
        <Notice v-if="shellNotice" type="info" class="shell-banner">
          <div class="shell-banner-row">
            <span>{{ shellNotice }}</span>
            <button type="button" class="text-button" @click="shellNotice = ''">关闭</button>
          </div>
        </Notice>

        <RouterView :key="`${route.path}:${routeReloadNonce}`" />
      </main>
    </div>

    <SessionConflictRecoveryModal
      v-model:show="showRoleSwitcher"
      :inherited-roles="auth.profile?.inheritedRoles ?? []"
      @recovered="handleSessionRolesUpdated"
    />
  </div>
</template>
