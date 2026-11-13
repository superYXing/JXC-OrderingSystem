<template>
  <div class="app-shell">
    <aside class="sidebar">
      <div class="brand">
        <img class="brand-logo" src="/brand-logo.jpg" alt="津乡厨" />
        <div><strong>津乡厨</strong><span>商家后台</span></div>
      </div>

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
          <span v-if="item.path === 'orders' && pendingCount" class="nav-count">{{ pendingCount }}</span>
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
          <span class="today-label">{{ today }}</span>
          <div class="top-avatar">店</div>
        </div>
      </header>
      <main>
        <router-view />
      </main>
    </div>
  </div>
</template>

<script>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useStore } from 'vuex'
import { menuRoutes } from '@/router'
import { listOrders } from '@/api/order'

const WEEK = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

export default {
  name: 'AdminLayout',
  setup() {
    const route = useRoute()
    const router = useRouter()
    const store = useStore()
    const pendingCount = ref(0)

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
    const currentTitle = computed(() => {
      const hit = menuRoutes.find((item) => route.path === '/' + item.path)
      return hit ? hit.meta.title : '订单'
    })
    const today = computed(() => {
      const now = new Date()
      return `${now.getMonth() + 1}月${now.getDate()}日 · ${WEEK[now.getDay()]}`
    })

    function go(path) {
      router.push('/' + path)
    }

    async function loadPending() {
      if (!store.getters.can('GET /admin/order/list')) return
      try {
        const data = await listOrders({ orderStatusArray: [201], page: 1, limit: 1 })
        pendingCount.value = data.total || 0
      } catch (e) {
        pendingCount.value = 0
      }
    }

    async function onLogout() {
      await store.dispatch('logout')
      router.replace('/login')
    }

    onMounted(loadPending)

    return { route, name, roleLabel, visibleNav, currentTitle, today, pendingCount, go, onLogout }
  }
}
</script>
