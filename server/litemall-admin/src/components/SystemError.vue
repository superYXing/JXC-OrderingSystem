<template>
  <section class="system-error" role="alert">
    <p>{{ message }}</p>
    <el-button v-if="retry" @click="$emit('retry')">重新加载</el-button>
  </section>
</template>

<script>
export default {
  props: {
    message: { type: String, default: '读取失败，请重新加载' },
    retry: { type: Boolean, default: true }
  },
  emits: ['retry']
}
</script>

<style scoped>
.system-error { display: grid; justify-items: center; gap: 12px; padding: 24px 16px; text-align: center; }
.system-error p { margin: 0; color: #643c19; font-size: 14px; overflow-wrap: anywhere; }
.system-error .el-button { min-height: 36px; }
</style>
