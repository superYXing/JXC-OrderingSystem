<template>
  <div>
    <div class="device-card">
      <span class="device-icon"><i class="el-icon-printer" /></span>
      <div>
        <strong>飞鹅云打印机</strong>
        <small aria-live="polite">{{ status }}</small>
      </div>
      <el-button :loading="checking" @click="check(true)">检测状态</el-button>
      <el-button type="primary" :disabled="!configured" :loading="printing" @click="print">
        测试打印
      </el-button>
    </div>
    <div class="setting-row">
      <div class="setting-label">
        来单声音
        <small>在飞鹅订单助手的「设备管理 → 设置 → 播报类型」选择无声、滴滴或真人语音。支持的设备可将真人音量设为小、中或大。</small>
      </div>
      <a href="https://help1.feieyun.com/docs/Q1CnDP" target="_blank" rel="noopener noreferrer">
        查看声音调节步骤
      </a>
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import request from '@/utils/request'

const endpoint = '/shop-settings/printer'
const status = ref('正在读取设备状态…')
const configured = ref(false)
const checking = ref(false)
const printing = ref(false)

async function check(notify = false) {
  if (checking.value) return
  checking.value = true
  try {
    const data = await request.get(endpoint + '/status')
    configured.value = data.configured
    status.value = data.status
    if (notify && data.statusAvailable === false) ElMessage.warning(data.status)
    if (notify && data.statusAvailable !== false) ElMessage.info(data.status)
  } catch (error) {
    status.value = error.message || '设备状态查询失败'
    if (notify) ElMessage.error(status.value)
  } finally {
    checking.value = false
  }
}

async function print() {
  if (printing.value) return
  printing.value = true
  try {
    await request.post(endpoint + '/test')
    ElMessage.success('飞鹅已接收测试小票，请查看打印机是否出纸')
  } catch (error) {
    ElMessage.error(error.message || '发送结果待确认，请先查看是否出纸')
  } finally {
    printing.value = false
  }
}

onMounted(() => check())
</script>
