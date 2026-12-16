import type { Directive, DirectiveBinding } from 'vue'
import { useAuthStore } from '@/stores/auth'

/**
 * v-perm="'ROLE_GRANT_SAVE'"：
 * - 默认保留写操作按钮并置为禁用态，同时在宿主与按钮上写入悬停/无障碍可读的中文缺少权限原因；
 * - v-perm.hide：无权限时隐藏元素。
 */
function apply(el: HTMLElement, binding: DirectiveBinding<string>) {
  const auth = useAuthStore()
  const code = binding.value
  const allowed = auth.has(code)
  if (binding.modifiers.hide) {
    el.style.display = allowed ? '' : 'none'
    return
  }

  const target = (el.tagName === 'BUTTON' ? el : el.querySelector('button')) as HTMLButtonElement | null
  if (allowed) {
    if (el.classList.contains('perm-denied')) {
      el.removeAttribute('title')
      el.removeAttribute('data-perm-reason')
      el.removeAttribute('aria-label')
      el.classList.remove('perm-denied')
      if (target) {
        target.disabled = false
        target.removeAttribute('aria-disabled')
        target.removeAttribute('title')
        target.classList.remove('is-disabled')
      }
    }
  } else {
    const reason = auth.permDisabledReason(code) ?? `缺少「${auth.permLabel(code)}」操作权限`
    el.setAttribute('title', reason)
    el.setAttribute('data-perm-reason', reason)
    el.classList.add('perm-denied')
    if (target) {
      target.disabled = true
      target.setAttribute('aria-disabled', 'true')
      target.setAttribute('title', reason)
      target.classList.add('is-disabled')
    } else if (!el.hasAttribute('tabindex')) {
      el.setAttribute('tabindex', '0')
      el.setAttribute('aria-label', reason)
    }
  }
}

export const vPerm: Directive<HTMLElement, string> = {
  mounted: apply,
  updated: apply,
}
