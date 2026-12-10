<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { businessModules } from './router/modules/business'
import { currentUser, signOut, hasRole, errorText } from './api/access'
import { useRouter } from 'vue-router'
const router = useRouter()
const accountError = ref(''), signingOut = ref(false)

async function logout() {
  signingOut.value = true; accountError.value = ''
  try { await signOut(); await router.push('/login') } catch (e) { accountError.value = errorText(e) } finally { signingOut.value = false }
}
const route = useRoute()
const parent = computed(() => {
  const section = '/' + route.path.split('/')[1]
  if (route.path === '/' || route.path === '/login') return null
  if (section === '/animals' && section !== route.path) return { path: section, title: '待领养动物' }
  const module = businessModules.find(item => item.path === section)
  return module && section !== route.path ? module : { path: '/', title: '工作台' }
})
watch(currentUser, (user, previous) => {
  if (!user && previous && !signingOut.value && route.path !== '/login') {
    void router.replace({ path: '/login', query: { next: route.fullPath } })
  }
})
const menuOpen = ref(false)
function focusMain() { document.getElementById('main')?.focus() }
watch(() => route.fullPath, () => { menuOpen.value = false })
</script>

<template>
  <a class="skip-link" href="#main" @click.prevent="focusMain">跳至主要内容</a>
  <main v-if="route.path === '/login'" class="login-screen" id="main" tabindex="-1">
    <RouterView />
  </main>
  <div v-else-if="currentUser" class="app-shell">
    <aside class="sidebar">
      <RouterLink to="/" class="brand" aria-label="流浪动物救助系统首页">
        <img src="/paw.svg" alt="" width="42" height="42" />
        <span>流浪动物救助<small>校园救助协作平台</small></span>
      </RouterLink>
      <button class="menu-toggle" :aria-expanded="menuOpen" aria-controls="primary-nav" @click="menuOpen = !menuOpen">{{ menuOpen ? '收起菜单' : '打开菜单' }}</button>
      <nav id="primary-nav" aria-label="主导航" :class="{ open: menuOpen }">
        <p class="nav-label">工作空间</p>
        <RouterLink to="/" class="nav-item" exact-active-class="selected"><span class="nav-symbol">⌂</span>项目工作台</RouterLink>
        <p class="nav-label modules-label">业务模块</p>
        <RouterLink v-for="module in businessModules" :key="module.path" :to="module.path" class="nav-item" active-class="selected">
          <span class="nav-number">{{ module.number }}</span>{{ module.title }}
        </RouterLink>
        <template v-if="hasRole('SYSTEM_ADMIN') || hasRole('RESCUE_ADMIN')"><p class="nav-label modules-label">管理入口</p><RouterLink v-if="hasRole('SYSTEM_ADMIN')" to="/access/roles" class="nav-item" active-class="selected">管理角色配置</RouterLink><RouterLink v-if="hasRole('RESCUE_ADMIN')" to="/access/review" class="nav-item" active-class="selected">志愿者申请审核</RouterLink><RouterLink v-if="hasRole('RESCUE_ADMIN')" to="/access/volunteers" class="nav-item" active-class="selected">志愿者资格管理</RouterLink></template>
      </nav>
      <nav v-if="['SYSTEM_ADMIN','RESCUE_ADMIN','ADOPTION_ADMIN'].some(hasRole)" aria-label="审计与事件" :class="{ open: menuOpen }"><RouterLink to="/operations/audit" class="nav-item" active-class="selected">操作审计</RouterLink><RouterLink v-if="hasRole('SYSTEM_ADMIN')" to="/operations/events" class="nav-item" active-class="selected">事件投递监控</RouterLink></nav>
      <div class="sidebar-footer"><span class="small-dot"></span>校园救助协作平台</div>
    </aside>
    <div class="workspace">
      <header class="topbar"><div class="breadcrumbs"><RouterLink v-if="parent" :to="parent.path">← 返回{{ parent.title }}</RouterLink><span>{{ route.meta.title }}</span></div><div class="account-actions"><template v-if="currentUser"><RouterLink to="/access">{{ currentUser.nickname }}</RouterLink><button class="link-button" :disabled="signingOut" @click="logout">退出登录</button></template><RouterLink v-else to="/login" class="stage">登录 / 注册</RouterLink></div></header>
      <p v-if="accountError" class="error-message" role="alert">{{ accountError }}</p>
      <main id="main" tabindex="-1"><RouterView /></main>
      <footer class="page-footer">流浪动物救助系统 <span>Vue 3 · Spring Boot · MySQL</span></footer>
    </div>
  </div>
</template>
