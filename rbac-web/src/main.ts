import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import './styles.css'
import { onUnauthenticatedError } from './api/rbac3'
import { createAppRouter, loginRedirectPath } from './router'
import { useAuthStore } from './stores/auth'
import { vPerm } from './directives/perm'

const app = createApp(App)
app.use(createPinia())
const router = createAppRouter()
const auth = useAuthStore()

onUnauthenticatedError(() => {
  auth.clear()
  const current = router.currentRoute.value
  if (current.path !== '/login') {
    const redirect = loginRedirectPath(current)
    void router.replace({
      path: '/login',
      query: redirect ? { redirect, reason: 'expired' } : { reason: 'expired' },
    })
  }
})

app.use(router)
app.directive('perm', vPerm)
app.mount('#app')
