<template>
  <div class="login-page">
    <div class="login-card">
      <div class="login-brand">
        <img src="/brand-logo.jpg" alt="津乡厨" class="login-logo" />
        <div>
          <strong>津乡厨</strong>
          <span>商家后台</span>
        </div>
      </div>

      <el-form :model="form" label-position="top" @submit.prevent>
        <el-form-item label="账号">
          <el-input v-model="form.username" placeholder="请输入后台账号" size="large" autocomplete="username" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="请输入密码"
            size="large"
            show-password
            autocomplete="current-password"
            @keyup.enter="submit"
          />
        </el-form-item>
      </el-form>

      <SystemError v-if="systemError" :retry="false" />
      <div v-else-if="error" class="login-error">{{ error }}</div>

      <el-button class="primary login-submit" :loading="loading" @click="submit">登录</el-button>
      <p class="login-note">账号由店主在后台分配；店员登录后只看到订单入口。</p>
    </div>
  </div>
</template>

<script>
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useStore } from 'vuex'

export default {
  name: 'LoginView',
  setup() {
    const store = useStore()
    const router = useRouter()
    const route = useRoute()
    const form = reactive({ username: '', password: '' })
    const loading = ref(false)
    const systemError = ref(false)
    const error = ref('')

    async function submit() {
      if (loading.value) return
      systemError.value = false
      error.value = ''
      if (!form.username || !form.password) {
        error.value = '账号和密码都要填写'
        return
      }
      loading.value = true
      try {
        await store.dispatch('login', { username: form.username, password: form.password })
        await store.dispatch('loadProfile')
        const redirect = route.query.redirect
        router.replace(typeof redirect === 'string' && redirect !== '/login' ? redirect : '/orders')
      } catch (e) {
        systemError.value = !!e.systemError
        error.value = e.message || '登录失败'
      } finally {
        loading.value = false
      }
    }

    return { form, loading, error, systemError, submit }
  }
}
</script>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: #f6f7f9;
}

.login-card {
  width: 380px;
  padding: 34px 32px 28px;
  background: #fff;
  border: 1px solid #edeef1;
  border-radius: 20px;
  box-shadow: 0 18px 50px rgba(29, 29, 31, 0.06);
}

.login-brand {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 28px;
}

.login-logo {
  width: 42px;
  height: 42px;
  border-radius: 12px;
  object-fit: cover;
}

.login-brand strong {
  display: block;
  font-size: 18px;
  font-weight: 650;
  letter-spacing: 0.5px;
}

.login-brand span {
  display: block;
  margin-top: 5px;
  font-size: 11px;
  letter-spacing: 1px;
  color: #98989e;
}

.login-error {
  margin: 4px 0 14px;
  font-size: 12px;
  color: #b52b25;
}

.login-submit {
  width: 100%;
  margin-top: 6px;
  height: 44px !important;
}

.login-note {
  margin: 18px 0 0;
  font-size: 11px;
  line-height: 1.7;
  color: #a0a1ab;
}
</style>
