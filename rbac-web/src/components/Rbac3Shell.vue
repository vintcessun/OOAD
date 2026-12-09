<script setup lang="ts">
import { ref } from 'vue'
import { useRoute } from 'vue-router'

defineProps<{
  group: string
  title: string
  subject?: string
  traceId?: string
}>()

const route = useRoute()
const compact = ref(false)

const navGroups = [
  {
    label: '角色与授权',
    items: [
      { path: '/rbac3/hierarchy-constraints', title: '角色继承与约束', icon: '⋈' },
    ],
  },
  {
    label: '身份与日志',
    items: [
      { path: '/rbac3/session-authz', title: '会话鉴权与日志', icon: '◈' },
    ],
  },
]
</script>

<template>
  <div class="shell" :class="{ 'sidebar-compact': compact }">
    <a class="skip-link" href="#main-content">跳到主要内容</a>
    <aside class="sidebar">
      <RouterLink to="/rbac3/hierarchy-constraints" class="brand" aria-label="统一权限中心">
        <span class="brand-mark" aria-hidden="true"><i></i><i></i></span>
        <span class="brand-name">统一权限中心<small>RBAC3</small></span>
      </RouterLink>
      <nav aria-label="主导航" class="main-nav">
        <div v-for="section in navGroups" :key="section.label" class="nav-group">
          <p>{{ section.label }}</p>
          <RouterLink
            v-for="item in section.items"
            :key="item.path"
            :to="item.path"
            :title="item.title"
            :class="{ 'router-link-active': route.path === item.path }"
          >
            <span class="nav-icon" aria-hidden="true">{{ item.icon }}</span>
            <span class="nav-label">{{ item.title }}</span>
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
          <span>工作台</span>
          <span aria-hidden="true">/</span>
          <span>{{ group }}</span>
          <span aria-hidden="true">/</span>
          <span aria-current="page">{{ title }}</span>
        </nav>
        <div class="topbar-actions">
          <span v-if="traceId" class="tech-value" title="最近一次请求追踪编号">
            <span>Trace</span>
            <code>{{ traceId }}</code>
          </span>
          <div class="account-pill">
            <span class="avatar" aria-hidden="true">{{ subject ? subject.slice(0, 1).toUpperCase() : '未' }}</span>
            <span>{{ subject || '未登录会话' }}</span>
          </div>
        </div>
      </header>
      <main id="main-content" tabindex="-1">
        <slot />
      </main>
    </div>
  </div>
</template>

<style scoped>
.account-pill {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 8px;
  border-radius: 7px;
  background: var(--soft);
  font-size: 13px;
  color: var(--text);
  white-space: nowrap;
}
</style>
