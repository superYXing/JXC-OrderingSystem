<template>
  <div>
    <div class="page-heading">
      <div>
        <div class="eyebrow">政远路店</div>
        <h1>门店设置</h1>
      </div>
      <div class="heading-note">门店营业与订单规则</div>
    </div>

    <section class="surface settings-surface">
      <div class="settings-nav">
        <button
          v-for="group in groups"
          :key="group.id"
          :class="{ active: groupId === group.id }"
          @click="groupId = group.id"
        >
          <i :class="group.icon" />{{ group.label }}
        </button>
      </div>

      <div class="settings-content">
        <div class="settings-title">
          <h2>{{ currentLabel }}</h2>
          <span class="quiet-label">门店规则</span>
        </div>

        <template v-if="groupId === 'store'">
          <SystemError v-if="loadError" @retry="load" />
          <el-form v-else-if="form" label-position="top" @submit.prevent="save">
            <el-form-item label="营业时段">
              <input v-model="form.openTime" type="time" required /> 至
              <input v-model="form.closeTime" type="time" required />
            </el-form-item>
            <el-form-item label="未付款有效期（分钟）">
              <el-input-number v-model="form.payMinutes" :min="1" :max="1440" :precision="0" />
              <p class="plain-footnote">到期关单后释放占用库存。</p>
            </el-form-item>
            <el-form-item label="自取自动同意退款时限（分钟）">
              <el-input-number v-model="form.pickupRefundMinutes" :min="0" :max="1440" :precision="0" />
            </el-form-item>
            <el-form-item label="外送自动同意退款时限（分钟）">
              <el-input-number v-model="form.deliveryRefundMinutes" :min="0" :max="1440" :precision="0" />
              <p class="plain-footnote">从付款起算，接单后转人工。设为 0 表示全部人工审核。</p>
            </el-form-item>
            <el-form-item label="暂停接新单"><el-switch v-model="form.paused" /></el-form-item>
            <el-button type="primary" native-type="submit" :loading="saving">保存营业设置</el-button>
          </el-form>
          <p v-else>正在读取门店设置…</p>
        </template>

        <template v-if="groupId === 'delivery'">
          <div v-for="row in deliveryRows" :key="row.label" class="setting-row">
            <div class="setting-label">{{ row.label }}<small v-if="row.note">{{ row.note }}</small></div>
            <span>{{ row.value }}</span>
          </div>
        </template>

        <template v-if="groupId === 'print'">
          <div v-for="row in printRows" :key="row.label" class="setting-row">
            <div class="setting-label">{{ row.label }}<small v-if="row.note">{{ row.note }}</small></div>
            <span>{{ row.value }}</span>
          </div>
        </template>

        <template v-if="groupId === 'rules'">
          <div v-for="row in ruleRows" :key="row.label" class="setting-row">
            <div class="setting-label">{{ row.label }}<small v-if="row.note">{{ row.note }}</small></div>
            <span>{{ row.value }}</span>
          </div>
        </template>

        <template v-if="groupId === 'devices'">
          <div v-for="device in devices" :key="device.name" class="device-card">
            <span class="device-icon"><i :class="device.icon" /></span>
            <div>
              <strong>{{ device.name }}</strong>
              <small>{{ device.note }}</small>
            </div>
            <span class="device-state">{{ device.state }}</span>
          </div>
          <p class="plain-footnote">设备接入后可管理打印和提醒。</p>
        </template>

        <div v-if="groupId !== 'store'" class="settings-footer">
          <span>相关能力接通后可在此管理。</span>
        </div>
      </div>
    </section>
  </div>
</template>

<script>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import request from '@/utils/request'

export default {
  name: 'SettingsView',
  setup() {
    const groups = [
      { id: 'store', label: '营业', icon: 'el-icon-time' },
      { id: 'delivery', label: '配送', icon: 'el-icon-bicycle' },
      { id: 'print', label: '打印', icon: 'el-icon-printer' },
      { id: 'rules', label: '订单规则', icon: 'el-icon-document' },
      { id: 'devices', label: '设备与提醒', icon: 'el-icon-connection' }
    ]
    const groupId = ref('store')
    const currentLabel = computed(() => (groups.find((g) => g.id === groupId.value) || groups[0]).label)

    const form = ref(null)
    const saving = ref(false)
    const loadError = ref(false)
    async function load() {
      loadError.value = false
      try {
        form.value = await request.get('/shop-settings')
      } catch {
        loadError.value = true
      }
    }
    async function save() {
      if (!form.value || saving.value) return
      saving.value = true
      try {
        form.value = await request.post('/shop-settings', form.value)
        ElMessage.success('营业设置已保存')
      } catch (error) {
        ElMessage.error(error.message || '保存失败')
      } finally {
        saving.value = false
      }
    }
    onMounted(load)

    const deliveryRows = computed(() => [
      { label: '外送方式', value: '店员线下叫单', note: '接单后凭店内订单和收货信息安排' },
      { label: '顾客运费', value: form.value ? '¥' + Number(form.value.deliveryFee || 0).toFixed(2) : '读取中' }
    ])

    const printRows = [
      { label: '打印设备', value: '飞鹅云打印机', note: '设备未连接' },
      { label: '默认自动打印', value: '接单后', note: '付款后打印为可选项' },
      { label: '打印异常', value: '不要求纸质单', note: '用手机单号与骑手口头核对商品' }
    ]

    const ruleRows = [
      { label: '会员计价', value: '有效会员商品 88 折', note: '先取整到分再乘数量，运费不折扣' },
      { label: '到店自取', value: '顾客展示订单码，无需后台核销' },
      { label: '未接单超时', value: '10 分钟提醒商家' },
      { label: '顾客申请退款', value: '未接单且在时限内自动全退', note: '接单后或超过时限由店主审核' }
    ]

    const devices = [
      { name: '飞鹅云打印机', note: '设备账号与纸宽待核验', state: '未连接', icon: 'el-icon-printer' },
      { name: '接单提醒', note: '网页提示音不保证送达，手机端推送待实现', state: '未实现', icon: 'el-icon-bell' }
    ]

    return { groups, groupId, currentLabel, form, saving, loadError, load, save, deliveryRows, printRows, ruleRows, devices }
  }
}
</script>
