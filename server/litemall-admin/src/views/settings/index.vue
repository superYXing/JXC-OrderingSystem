<template>
  <div>
    <div class="page-heading">
      <div>
        <div class="eyebrow">政远路店</div>
        <h1>门店设置</h1>
      </div>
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
        </div>

        <template v-if="groupId === 'store'">
          <SystemError v-if="loadError" :message="loadError" @retry="load" />
          <el-form v-else-if="form" class="settings-form" label-position="top" :disabled="!canSave" @submit.prevent="save">
            <el-form-item label="营业时段">
              <div class="settings-fields">
                <el-time-picker v-model="form.openTime" format="HH:mm" value-format="HH:mm"
                  aria-label="开始营业时间" placeholder="开始营业" :clearable="false" />
                <span>至</span>
                <el-time-picker v-model="form.closeTime" format="HH:mm" value-format="HH:mm"
                  aria-label="结束营业时间" placeholder="结束营业" :clearable="false" />
              </div>
            </el-form-item>
            <el-form-item label="未付款有效期（分钟）">
              <el-input-number v-model="form.payMinutes" :min="1" :max="1440" :precision="0" />
              <p class="plain-footnote">到期关单后释放占用库存。</p>
            </el-form-item>
            <el-form-item label="暂停接新单"><el-switch v-model="form.paused" /></el-form-item>
            <el-button v-if="canSave" type="primary" native-type="submit" :loading="saving">保存营业设置</el-button>
          </el-form>
          <p v-else>正在读取门店设置…</p>
        </template>

        <template v-if="groupId === 'delivery'">
          <SystemError v-if="delivery.error" :message="delivery.error" @retry="loadDelivery" />
          <el-form v-else-if="delivery.form" class="settings-form" label-position="top" :disabled="!canSave" @submit.prevent="saveDelivery">
            <el-form-item label="配送范围">
              <span>宝坻城区（宝平街道、钰华街道、海滨街道）</span>
            </el-form-item>
            <fieldset class="settings-section">
              <legend>顾客运费</legend>
              <div class="settings-pricing">
                <el-form-item v-for="field in pricingFields" :key="field.key" :label="field.label">
                  <el-input-number v-model="delivery.form[field.key]" :min="0" :max="field.max"
                    :precision="0" :aria-label="field.label" />
                </el-form-item>
              </div>
            </fieldset>
            <el-button v-if="canSave" type="primary" native-type="submit" :loading="delivery.saving">保存配送设置</el-button>
          </el-form>
          <p v-else>正在读取配送设置…</p>
        </template>

        <template v-if="groupId === 'print'">
          <p>默认在付款确认后打印首张小票。自取和配送使用各自的模板。</p>
          <ReceiptEditor />
        </template>

        <template v-if="groupId === 'rules'">
          <SystemError v-if="completion.error" :message="completion.error" @retry="loadCompletion" />
          <el-form v-else-if="completion.form" class="settings-form" label-position="top" :disabled="!canSave" @submit.prevent="saveCompletion">
            <el-form-item label="付款后自动完成">
              <div class="settings-fields">
                <el-input-number v-model="completion.form.hours" :min="0" :max="35791394" :precision="0" aria-label="自动完成小时数" />
                <span>小时</span>
                <el-input-number v-model="completion.form.minutes" :min="0" :max="59" :precision="0" aria-label="自动完成分钟数" />
                <span>分钟</span>
              </div>
            </el-form-item>
            <el-button v-if="canSave" type="primary" native-type="submit" :loading="completion.saving">保存订单规则</el-button>
          </el-form>
          <p v-else>正在读取订单规则…</p>
        </template>

        <template v-if="groupId === 'devices'">
          <PrinterPanel />
        </template>

      </div>
    </section>
  </div>
</template>

<script>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useStore } from 'vuex'
import request from '@/utils/request'
import ReceiptEditor from './ReceiptEditor.vue'
import PrinterPanel from './PrinterPanel.vue'

const pricingFields = [
  { key: 'includedMeters', label: '起步里程（公里）', max: 2147483 },
  { key: 'baseFeeFen', label: '起步运费（元）', max: 21474836 },
  { key: 'perKmFen', label: '超出后每公里（元）', max: 21474836 }
]

const deliveryScales = { includedMeters: 1000, baseFeeFen: 100, perKmFen: 100 }

function useRuleForm(path, label, toForm) {
  const state = reactive({ form: null, error: '', loading: false, saving: false })
  async function load() {
    if (state.loading) return
    state.loading = true
    state.error = ''
    try {
      state.form = toForm(await request.get(path))
    } catch (error) {
      state.error = label + '读取失败 · ' + error.message
    } finally {
      state.loading = false
    }
  }
  async function save(payload, message) {
    if (state.saving) return
    state.saving = true
    try {
      state.form = toForm(await request.post(path, payload))
      ElMessage.success(message)
    } catch (error) {
      ElMessage.error(error.message || '保存失败')
    } finally {
      state.saving = false
    }
  }
  return { state, load, save }
}

export default {
  name: 'SettingsView',
  components: { ReceiptEditor, PrinterPanel },
  setup() {
    const store = useStore()
    const canSave = computed(() => store.getters.can('POST /admin/shop-settings'))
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
    const loadError = ref('')
    async function load() {
      loadError.value = ''
      try {
        form.value = await request.get('/shop-settings')
      } catch (error) {
        loadError.value = '营业设置读取失败 · ' + error.message
      }
    }
    async function save() {
      if (!canSave.value || !form.value || saving.value) return
      if (!form.value.openTime || !form.value.closeTime) return ElMessage.warning('请填写完整的营业时段')
      saving.value = true
      try {
        const { openTime, closeTime, paused, payMinutes } = form.value
        form.value = await request.post('/shop-settings', { openTime, closeTime, paused, payMinutes })
        ElMessage.success('营业设置已保存')
      } catch (error) {
        ElMessage.error(error.message || '保存失败')
      } finally {
        saving.value = false
      }
    }
    onMounted(load)

    const delivery = useRuleForm('/shop-settings/delivery', '配送设置', (data) => Object.fromEntries(
      Object.entries(deliveryScales).map(([key, scale]) => [key, Math.round(data[key] / scale)])
    ))
    const completion = useRuleForm('/shop-settings/completion', '订单规则', ({ autoCompleteMinutes }) => ({
      hours: Math.floor(autoCompleteMinutes / 60),
      minutes: autoCompleteMinutes % 60
    }))

    watch(groupId, (group) => {
      if (group === 'delivery' && !delivery.state.form) delivery.load()
      if (group === 'rules' && !completion.state.form) completion.load()
    })

    function saveDelivery() {
      if (!canSave.value) return
      const data = delivery.state.form
      if (!Object.keys(deliveryScales).every((key) => Number.isInteger(data[key]) && data[key] >= 0)) {
        return ElMessage.warning('请填写有效的运费规则')
      }
      const payload = Object.fromEntries(
        Object.entries(deliveryScales).map(([key, scale]) => [key, data[key] * scale])
      )
      return delivery.save(payload, '配送设置已保存')
    }

    function saveCompletion() {
      if (!canSave.value) return
      const { hours, minutes } = completion.state.form
      const total = hours * 60 + minutes
      if (!Number.isInteger(hours) || !Number.isInteger(minutes) || total < 1 || total > 2147483647) {
        return ElMessage.warning('请填写有效的自动完成时长，最少 1 分钟')
      }
      return completion.save({ autoCompleteMinutes: total }, '订单规则已保存')
    }

    return {
      groups, groupId, currentLabel, form, saving, loadError, load, save, pricingFields, canSave,
      delivery: delivery.state, loadDelivery: delivery.load, saveDelivery,
      completion: completion.state, loadCompletion: completion.load, saveCompletion
    }
  }
}
</script>

<style scoped>
.settings-form { padding: 8px 0 28px; }
.settings-fields { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.settings-fields .el-date-editor { width: 144px; }
.settings-fields span { color: #62646e; }
.settings-section { margin: 0 0 20px; padding: 14px 16px; border: 1px solid #e9e9ef; border-radius: 10px; }
.settings-section legend { padding: 0 6px; color: #535661; font-size: 14px; }
.settings-pricing { display: flex; flex-wrap: wrap; gap: 12px 20px; }
.settings-pricing .el-form-item { margin-bottom: 4px; }
</style>
