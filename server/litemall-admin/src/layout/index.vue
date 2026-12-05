<template>
  <div class="app-shell">
    <aside class="sidebar">
      <router-link class="brand" :to="homePath" aria-label="津乡厨商家后台首页">
        <img class="brand-logo" src="/brand-logo.jpg" alt="" />
        <div><strong>津乡厨</strong><span>商家后台</span></div>
      </router-link>

      <div class="nav-caption">经营管理</div>
      <nav aria-label="主导航">
        <button
          v-for="item in visibleNav"
          :key="item.path"
          :class="['nav-item', { active: route.path === '/' + item.path }]"
          @click="go(item.path)"
        >
          <i :class="item.meta.icon" />
          <span>{{ item.meta.title }}</span>
          <span v-if="item.path === 'orders' && queue.pending" class="nav-count">{{ queue.pending }}</span>
        </button>
      </nav>

      <div class="sidebar-bottom">
        <div class="profile">
          <div class="profile-avatar"><i class="el-icon-user" /></div>
          <div>
            <strong>{{ name || '未登录' }}</strong>
            <small>{{ roleLabel }}</small>
          </div>
          <i class="el-icon-lock" title="退出登录" style="cursor: pointer" @click="onLogout" />
        </div>
      </div>
    </aside>

    <div class="workspace">
      <header class="topbar">
        <div class="breadcrumb">工作空间<span>/</span><b>{{ currentTitle }}</b></div>
        <div class="topbar-right">
          <router-link v-if="queue.refund" class="refund-link" :to="{ name: 'Orders', query: { queue: 'refund' } }">
            退款待审 <strong>{{ queue.refund }}</strong>
          </router-link>
          <span class="today-label">{{ today }}</span>
          <div class="top-avatar">店</div>
          <button class="mobile-logout" type="button" @click="onLogout">退出</button>
        </div>
      </header>
      <main>
        <router-view />
      </main>
    </div>
  </div>
</template>

<script>
import { computed, onMounted, onUnmounted, provide, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useStore } from 'vuex'
import { dashboardRoute, menuRoutes } from '@/router'
import { ORDER_REFRESH, orderWorkQueue } from '@/api/order'

const WEEK = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']
const ORDER_REFRESH_MS = 15000

export default {
  name: 'AdminLayout',
  setup() {
    const route = useRoute()
    const router = useRouter()
    const store = useStore()
    const queue = ref({})
    const queueUnavailable = ref(false)
    const refreshTick = ref(0)
    let queueLoading = false
    let timer

    const name = computed(() => store.state.name)
    const roleLabel = computed(() => {
      const roles = store.state.roles || []
      return roles.length ? roles.join(' · ') : '政远路店'
    })
    // 菜单按服务端返回的权限点过滤：没权限的入口不出现，接口侧仍会再校验一次
    const visibleNav = computed(() => menuRoutes.filter((item) => {
      if (!item.meta.perm) return true
      return store.getters.can(item.meta.perm)
    }))
    const currentTitle = computed(() => route.meta.title)
    const homePath = computed(() => store.getters.can(dashboardRoute.meta.perm)
      ? '/dashboard'
      : visibleNav.value.length ? '/' + visibleNav.value[0].path : '/')
    const today = computed(() => {
      const now = new Date()
      return `${now.getMonth() + 1}月${now.getDate()}日 · ${WEEK[now.getDay()]}`
    })

    function go(path) {
      router.push('/' + path)
    }

    async function refreshQueue() {
      if (queueLoading || !store.getters.can('GET /admin/order/list')) return
      queueLoading = true
      try {
        queue.value = await orderWorkQueue()
        queueUnavailable.value = !Number.isFinite(queue.value.refund)
      } catch {
        queueUnavailable.value = true
      } finally {
        queueLoading = false
      }
    }
    provide(ORDER_REFRESH, { queue, queueUnavailable, refreshTick, refreshQueue })

    function poll() {
      if (document.hidden || !store.getters.can('GET /admin/order/list')) return
      refreshQueue()
      refreshTick.value++
    }

    function visibilityChanged() {
      if (!document.hidden) poll()
    }

    async function onLogout() {
      await store.dispatch('logout')
      router.replace('/login')
    }

    onMounted(() => {
      refreshQueue()
      timer = window.setInterval(poll, ORDER_REFRESH_MS)
      document.addEventListener('visibilitychange', visibilityChanged)
    })
    onUnmounted(() => {
      window.clearInterval(timer)
      document.removeEventListener('visibilitychange', visibilityChanged)
    })

    return { route, name, roleLabel, visibleNav, currentTitle, homePath, today, queue, go, onLogout }
  }
}
</script>

<style scoped>
.brand { color: inherit; text-decoration: none; }
.brand:focus-visible { outline: 2px solid var(--blue); outline-offset: 4px; border-radius: 8px; }
.refund-link {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  border: 1px solid #f0ddbd;
  border-radius: 7px;
  background: #fff8eb;
  color: #815018;
  font-size: 12px;
  text-decoration: none;
}
</style>
