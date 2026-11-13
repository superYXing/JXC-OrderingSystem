import { createStore } from 'vuex'
import { getToken, setToken, removeToken } from '@/utils/auth'
import { login as loginApi, logout as logoutApi, getInfo } from '@/api/auth'

export default createStore({
  state: {
    token: getToken(),
    name: '',
    roles: [],
    perms: []
  },
  getters: {
    isLogin: (state) => !!state.token,
    /** 权限点判断：服务端仍会逐接口校验，这里只决定菜单/按钮是否出现。 */
    can: (state) => (perm) => {
      if (!state.token) return false
      if (state.perms.includes('*')) return true
      return state.perms.includes(perm)
    }
  },
  mutations: {
    SET_TOKEN(state, token) {
      state.token = token || ''
    },
    SET_PROFILE(state, payload) {
      state.name = payload.name || ''
      state.roles = payload.roles || []
      state.perms = payload.perms || []
    }
  },
  actions: {
    async login({ commit }, { username, password }) {
      const data = await loginApi(username, password)
      commit('SET_PROFILE', {})
      setToken(data.token)
      commit('SET_TOKEN', data.token)
      return data
    },
    async loadProfile({ commit }) {
      const data = await getInfo()
      commit('SET_PROFILE', {
        name: data.name,
        roles: Array.from(data.roles || []),
        perms: Array.from(data.perms || [])
      })
      return data
    },
    async logout({ commit }) {
      try {
        await logoutApi()
      } catch (e) {
        // 会话可能已过期，退出失败不影响本地清理
      }
      removeToken()
      commit('SET_TOKEN', '')
      commit('SET_PROFILE', {})
    }
  }
})
