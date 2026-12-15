import type { Directive, DirectiveBinding } from 'vue'
import { enabledResources } from '@/router/routes'
import { useAuthStore } from '@/stores/auth'

/**
 * v-perm="'rbac:user:delete'"：没有该权限时禁用按钮并提示缺少的中文菜单/按钮权限名称；
 * v-perm.hide：没有权限时隐藏。
 * 默认禁用而不是隐藏：按钮直接消失时，用户分不清是功能不存在还是自己没权限（docs/requirements.adoc）。
 * 这只是体验：目标对象是否在管理范围内，以后端的 403 为准。
 */
function resolveLabel(code: string, auth: ReturnType<typeof useAuthStore>): string {
  const matched = enabledResources(auth.menus).find(
    item => item.permissionCode === code || item.code === code,
  )
  return matched?.name ?? code
}

function apply(el: HTMLElement, binding: DirectiveBinding<string>) {
  const auth = useAuthStore()
  const allowed = auth.has(binding.value) || auth.canAct(binding.value)
  if (binding.modifiers.hide) {
    el.style.display = allowed ? '' : 'none'
    return
  }
  const target = (el.tagName === 'BUTTON' ? el : el.querySelector('button')) as HTMLButtonElement | null
  if (allowed) {
    // 只撤销本指令自己加的禁用，不覆盖按钮原本的 :disabled
    if (el.classList.contains('perm-denied')) {
      el.removeAttribute('title')
      el.classList.remove('perm-denied')
      if (target) {
        target.disabled = false
        target.classList.remove('is-disabled')
      }
    }
  } else {
    el.setAttribute('title', `缺少「${resolveLabel(binding.value, auth)}」操作权限`)
    el.classList.add('perm-denied')
    if (target) {
      target.disabled = true
      target.classList.add('is-disabled')
    }
  }
}

export const vPerm: Directive<HTMLElement, string> = {
  mounted: apply,
  updated: apply,
}
