import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import {
  getRbac3Token,
  rbac3AdminApi,
  rbac3Chain2Api,
  setRbac3Token,
  type CurrentSessionProfileVO,
  type ExternalLoginPayload,
  type SessionUiNodeVO,
} from '@/api/rbac3'
import { computePermittedPages, homePath, type AppPageMeta } from '@/router/routes'

export const CENTER_SYSTEM_CODE = 'rbac-center'

export const BUILTIN_PERM_LABELS: Record<string, string> = {
  LOGIN: '登录权限中心',
  USER_VIEW: '用户管理查看',
  USER_EDIT: '新建编辑与调动用户',
  USER_ROLE_EDIT: '维护用户角色指派',
  DEPT_VIEW: '部门与角色准入查看',
  DEPT_EDIT: '维护部门与角色准入',
  ROLE_HIER_VIEW: '角色与系统授权查看',
  ROLE_MANAGE: '新建编辑与启停角色',
  ROLE_EDGE_ADD: '添加角色继承边',
  ROLE_EDGE_DEL: '移除角色继承边',
  ROLE_GRANT_SAVE: '保存角色系统赋权',
  CONSTRAINT_VIEW: '访问约束查看',
  CONSTRAINT_EDIT: '创建编辑与启停约束规则',
  CONSTRAINT_DEL: '删除已停用约束',
  SYSTEM_VIEW: '系统登记查看',
  SYSTEM_EDIT: '新建编辑与启停业务系统',
  RESOURCE_VIEW: '权限目录与接口查看',
  RESOURCE_EDIT: '维护权限目录与接口绑定',
  MANIFEST_SYNC: '导入同步系统资源清单',
  AUDIT_VIEW: '操作审计查看',
  AUTHZ_SIM_VIEW: '鉴权排查查看',
  MONGO_LOG_VIEW: '运行与安全日志查看',
}

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(getRbac3Token())
  const profile = ref<CurrentSessionProfileVO | null>(null)
  const loadedAt = ref(0)
  const targetSystem = ref('course-project-management')
  const sessionEpoch = ref(0)
  let inflightRefresh: { epoch: number; promise: Promise<void>; settled: boolean } | null = null

  const loaded = computed(() => profile.value !== null)
  const mustChangePassword = computed(() => Boolean(profile.value?.mustChangePassword))
  const inConflict = computed(() => Boolean(profile.value?.conflict))

  const effectiveUiSet = computed(() => new Set(profile.value?.effectiveUiCodes ?? []))
  const effectiveApiSet = computed(() => new Set(profile.value?.effectiveApiOperationIds ?? []))
  const centerUiTree = computed<SessionUiNodeVO[]>(() => profile.value?.centerUiTree ?? [])

  const navigation = computed<AppPageMeta[]>(() =>
    computePermittedPages(effectiveUiSet.value, centerUiTree.value, inConflict.value),
  )

  const defaultHomePath = computed(() => homePath(navigation.value))

  const activeRoleSummaryLabel = computed(() => {
    const p = profile.value
    if (!p) return '未加载角色'
    if (p.conflict) return '角色冲突待调整'
    const activeIds = new Set(p.activeRoleIds)
    const activeDirect = p.activatableRoles.filter(r => activeIds.has(r.id))
    if (activeDirect.length === 0) return '仅个人自助权限'
    if (activeDirect.length === 1) return activeDirect[0].name
    return `${activeDirect[0].name} 等 ${activeDirect.length} 个角色`
  })

  function has(code: string): boolean {
    if (inConflict.value) return false
    return effectiveUiSet.value.has(code) || effectiveApiSet.value.has(code)
  }

  function canVisit(path: string): boolean {
    if (path === '/me') return Boolean(token.value) && !mustChangePassword.value
    return navigation.value.some(p => p.path === path)
  }

  function permLabel(code: string): string {
    const fromTree = centerUiTree.value.find(n => n.code === code)
    return fromTree?.labelZh ?? BUILTIN_PERM_LABELS[code] ?? code
  }

  function permDisabledReason(code: string): string | undefined {
    if (has(code)) return undefined
    if (inConflict.value) return '当前会话处于动态角色冲突状态，请先调整激活角色'
    return `缺少「${permLabel(code)}」操作权限`
  }

  function setToken(nextToken: string | null) {
    if (token.value !== nextToken) {
      sessionEpoch.value++
      profile.value = null
      loadedAt.value = 0
      inflightRefresh = null
    }
    token.value = nextToken
    setRbac3Token(nextToken)
  }

  function clear() {
    setToken(null)
  }

  function refresh(force = false): Promise<void> {
    if (!token.value) {
      profile.value = null
      loadedAt.value = 0
      return Promise.resolve()
    }
    const epoch = sessionEpoch.value
    if (!force && inflightRefresh && inflightRefresh.epoch === epoch && !inflightRefresh.settled) {
      return inflightRefresh.promise
    }
    const promise = rbac3AdminApi
      .getSessionProfile()
      .then(resp => {
        if (epoch !== sessionEpoch.value) return
        profile.value = resp.data
        loadedAt.value = Date.now()
      })
      .finally(() => {
        if (inflightRefresh?.promise === promise) {
          inflightRefresh.settled = true
        }
      })
    inflightRefresh = { epoch, promise, settled: false }
    return promise
  }

  async function login(username: string, password: string, activeRoleIds?: number[]) {
    const payload: ExternalLoginPayload = {
      username: username.trim(),
      password,
      systemCode: CENTER_SYSTEM_CODE,
    }
    if (activeRoleIds && activeRoleIds.length > 0) {
      payload.activeRoleIds = activeRoleIds
    }
    const res = await rbac3Chain2Api.login(payload)
    setToken(res.accessToken)
    try {
      await refresh(true)
    } catch (error) {
      if (token.value === res.accessToken) clear()
      throw error
    }
  }

  async function logout() {
    const epoch = sessionEpoch.value
    try {
      if (token.value) {
        await rbac3Chain2Api.logout()
      }
    } finally {
      if (sessionEpoch.value === epoch) {
        clear()
      }
    }
  }

  return {
    token,
    profile,
    loadedAt,
    targetSystem,
    sessionEpoch,
    loaded,
    mustChangePassword,
    inConflict,
    effectiveUiSet,
    effectiveApiSet,
    centerUiTree,
    navigation,
    defaultHomePath,
    activeRoleSummaryLabel,
    has,
    canVisit,
    permLabel,
    permDisabledReason,
    setToken,
    clear,
    refresh,
    login,
    logout,
  }
})
