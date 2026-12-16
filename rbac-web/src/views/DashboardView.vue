<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { rbac3AdminApi, rbac3Chain1Api } from '@/api/rbac3'
import PageHeader from '@/components/PageHeader.vue'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()

const stats = ref({
  systems: 0,
  roles: 0,
  edges: 0,
  departments: 0,
})

onMounted(async () => {
  const tasks: Promise<void>[] = []
  if (auth.has('listSystems')) {
    tasks.push(
      rbac3AdminApi.listSystems().then(r => {
        stats.value.systems = r.data.length
      }).catch(() => undefined),
    )
  }
  if (auth.has('getGlobalRoleHierarchy')) {
    tasks.push(
      rbac3Chain1Api.getGlobalRoleHierarchy().then(r => {
        stats.value.roles = r.data.roles.length
        stats.value.edges = r.data.edges.length
      }).catch(() => undefined),
    )
  }
  if (auth.has('getDepartmentTree')) {
    tasks.push(
      rbac3AdminApi.getDepartmentTree().then(r => {
        stats.value.departments = r.data.length
      }).catch(() => undefined),
    )
  }
  await Promise.all(tasks)
})
</script>

<template>
  <div class="dashboard-grid">
    <PageHeader
      title="工作台首页"
      :description="`欢迎回来，${auth.profile?.name ?? '管理员'}（当前激活：${auth.activeRoleSummaryLabel}）。从下方快捷入口进入日常身份与权限治理任务。`"
    />

    <section class="counts" aria-label="权限中心概览指标">
      <article v-if="stats.systems > 0">
        <h3>已接入业务系统</h3>
        <strong>{{ stats.systems }}</strong>
        <span>统一托管界面权限树与受保护接口准入</span>
      </article>
      <article v-if="stats.roles > 0">
        <h3>全局跨系统角色</h3>
        <strong>{{ stats.roles }}</strong>
        <span>共 {{ stats.edges }} 条有向继承关系</span>
      </article>
      <article v-if="stats.departments > 0">
        <h3>组织架构部门</h3>
        <strong>{{ stats.departments }}</strong>
        <span>单根部门树与准入角色白名单</span>
      </article>
      <article>
        <h3>当前会话可用菜单</h3>
        <strong>{{ auth.navigation.filter(p => p.path !== '/dashboard').length }}</strong>
        <span>按当前激活角色实时派生</span>
      </article>
    </section>

    <section class="dashboard-section">
      <h2>高频治理任务</h2>
      <div class="quick-links">
        <RouterLink
          v-for="page in auth.navigation.filter(p => p.path !== '/dashboard')"
          :key="page.path"
          :to="page.path"
        >
          <span>
            {{ page.title }}
            <small>{{ page.description }}</small>
          </span>
          <span aria-hidden="true">→</span>
        </RouterLink>
      </div>
    </section>
  </div>
</template>
