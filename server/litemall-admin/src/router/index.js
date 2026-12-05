import { createRouter, createWebHashHistory } from 'vue-router'
import store from '@/store'
import Layout from '@/layout/index.vue'

export const defaultMerchantRoute = import.meta.env.MODE === 'android' ? '/orders' : '/dashboard'

export const dashboardRoute = {
  path: 'dashboard',
  name: 'Dashboard',
  component: () => import('@/views/Dashboard.vue'),
  meta: { title: '数据看板', icon: 'el-icon-data-analysis', perm: 'GET /admin/stat/order' }
}

export const menuRoutes = [
  dashboardRoute,
  {
    path: 'orders',
    name: 'Orders',
    component: () => import('@/views/order/index.vue'),
    meta: { title: '订单', icon: 'el-icon-tickets', perm: 'GET /admin/order/list' }
  },
  {
    path: 'goods',
    name: 'Goods',
    component: () => import('@/views/goods/index.vue'),
    meta: { title: '商品', icon: 'el-icon-goods', perm: 'GET /admin/goods/list' }
  },
  {
    path: 'members',
    name: 'Members',
    component: () => import('@/views/member/index.vue'),
    meta: { title: '会员', icon: 'el-icon-user', perm: 'GET /admin/member/list' }
  },
  {
    path: 'settings',
    name: 'Settings',
    component: () => import('@/views/settings/index.vue'),
    meta: { title: '门店设置', icon: 'el-icon-setting', perm: 'GET /admin/shop-settings' }
  }
]

const routes = [
  { path: '/login', name: 'Login', component: () => import('@/views/login/index.vue') },
  {
    path: '/',
    component: Layout,
    redirect: defaultMerchantRoute,
    children: menuRoutes
  },
  { path: '/:pathMatch(.*)*', redirect: defaultMerchantRoute }
]

const router = createRouter({
  history: createWebHashHistory(),
  routes
})

router.beforeEach(async (to) => {
  if (to.path === '/login') return true
  if (!store.getters.isLogin) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  // 首次进入拉一次身份与权限；失败说明会话失效，回登录页
  if (!store.state.name) {
    try {
      await store.dispatch('loadProfile')
    } catch (e) {
      return { path: '/login' }
    }
  }
  // 直接敲地址也不能越过权限：没有该接口权限就退回第一个可见页面
  if (to.meta && to.meta.perm && !store.getters.can(to.meta.perm)) {
    const fallback = menuRoutes.find((item) => !item.meta.perm || store.getters.can(item.meta.perm))
    return fallback ? { path: '/' + fallback.path } : { path: '/login' }
  }
  return true
})

export default router
