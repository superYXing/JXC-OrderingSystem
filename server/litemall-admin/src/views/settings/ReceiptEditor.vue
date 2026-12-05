<template>
  <div>
    <div class="receipt-actions">
      <el-radio-group :model-value="mode" :disabled="busy || saving" @change="switchMode">
        <el-radio-button value="pickup">到店自取</el-radio-button>
        <el-radio-button value="delivery">跑腿配送</el-radio-button>
      </el-radio-group>
      <el-button v-if="rows" :disabled="saving" @click="restore">恢复默认</el-button>
      <el-button v-if="rows" type="primary" :loading="saving" @click="save">保存模板</el-button>
    </div>
    <p v-if="busy">正在读取小票模板…</p>
    <el-alert v-else-if="loadError" :title="loadError" type="error" :closable="false" />
    <el-button v-if="loadError" @click="load">重新读取</el-button>
    <div v-if="rows && !busy" class="receipt-layout">
      <div>
        <div class="receipt-actions">
          <el-button :disabled="full" @click="add(rows.length, 'text')">添加文字</el-button>
          <el-button :disabled="full" @click="add(rows.length, 'rule')">添加分隔线</el-button>
          <el-button :disabled="full || hasQr" @click="add(rows.length, 'qr')">添加微信二维码</el-button>
        </div>
        <fieldset :disabled="saving">
          <div v-for="(row, index) in rows" :key="row.id" class="receipt-row">
            <input v-if="row.kind === 'text'" v-model="row.text" maxlength="48" :aria-label="'第 ' + (index + 1) + ' 行文字'" />
            <template v-else-if="row.kind === 'qr'">
              <label>微信二维码 <input type="file" accept="image/png,image/jpeg,image/webp" @change="importQr(row, $event)" /></label>
              <input v-model="row.text" maxlength="240" aria-label="二维码内容" placeholder="上传微信二维码或粘贴二维码内容" />
            </template>
            <strong v-else>{{ labels[row.kind] }}</strong>
            <div v-if="row.kind === 'text'" class="receipt-actions">
              <select v-model="row.align" aria-label="文字对齐">
                <option value="left">左对齐</option><option value="center">居中</option><option value="right">右对齐</option>
              </select>
              <label><input v-model="row.large" type="checkbox" /> 放大</label>
              <label><input v-model="row.bold" type="checkbox" /> 加粗</label>
            </div>
            <div class="receipt-actions">
              <button type="button" :disabled="full || saving" @click="add(index + 1, 'text')">下方插入</button>
              <button type="button" :disabled="full || hasQr || saving" @click="add(index + 1, 'qr')">下方插码</button>
              <button type="button" aria-label="上移" :disabled="!index || saving" @click="move(index, -1)">↑</button>
              <button type="button" aria-label="下移" :disabled="index === rows.length - 1 || saving" @click="move(index, 1)">↓</button>
              <button v-if="!protectedKinds.includes(row.kind)" type="button" :disabled="saving" @click="rows.splice(index, 1)">删除</button>
            </div>
          </div>
        </fieldset>
      </div>
      <aside class="receipt-preview" aria-label="小票预览">
        <p>58 mm 小票 · 样例预览</p>
        <div class="receipt-paper">
          <template v-for="row in rows" :key="row.id">
            <div v-if="row.kind === 'qr'" class="receipt-qr">
              <img v-if="qrImage" :src="qrImage" alt="客服微信二维码" />
              <span v-else>微信二维码</span>
            </div>
            <div v-else v-for="(part, partIndex) in preview(row)" :key="partIndex"
              :style="{ textAlign: part.align, fontWeight: part.bold ? 'bold' : 'normal', fontSize: part.large ? '20px' : undefined }"
              class="receipt-line">{{ part.text }}</div>
          </template>
        </div>
      </aside>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import jsQR from 'jsqr'
import QRCode from 'qrcode'
import request from '@/utils/request'

const endpoint = '/shop-settings/receipt-template'
const labels = { title: '结账单标题', code: '取餐码', order: '订单信息', goods: '商品明细', totals: '费用合计', phone: '门店电话', rule: '分隔线' }
const protectedKinds = ['title', 'code', 'order', 'goods', 'totals']
let nextId = 0
const mode = ref('pickup')
const rows = ref(null)
const defaults = ref([])
const busy = ref(false)
const saving = ref(false)
const loadError = ref('')
const saved = ref('')
const qrImage = ref('')
const full = computed(() => rows.value?.length >= 24)
const payload = () => rows.value.map(({ id, ...row }) => row)
const withIds = list => list.map(row => ({ ...row, id: ++nextId }))
const qrText = computed(() => rows.value?.find(row => row.kind === 'qr')?.text || '')
const hasQr = computed(() => rows.value?.some(row => row.kind === 'qr'))
async function load() {
  busy.value = true
  loadError.value = ''
  rows.value = null
  try {
    const data = await request.get(endpoint, { params: { mode: mode.value } })
    defaults.value = data.defaults
    rows.value = withIds(data.rows)
    saved.value = JSON.stringify(payload())
  } catch (error) {
    loadError.value = error.message || '读取小票模板失败'
  } finally {
    busy.value = false
  }
}
async function switchMode(value) {
  if (value === mode.value) return
  if (rows.value && JSON.stringify(payload()) !== saved.value) {
    try { await ElMessageBox.confirm('当前模板有未保存的改动。切换后将丢弃这些改动。', '切换模板') } catch { return }
  }
  mode.value = value
  await load()
}
async function save() {
  saving.value = true
  try {
    const data = payload()
    await request.post(endpoint, data, { params: { mode: mode.value } })
    saved.value = JSON.stringify(data)
    ElMessage.success('小票模板已保存')
  } catch (error) {
    ElMessage.error(error.message || '保存失败')
  } finally {
    saving.value = false
  }
}
function restore() { rows.value = withIds(defaults.value) }
function add(index, kind) {
  if (full.value || (kind === 'qr' && hasQr.value)) return
  rows.value.splice(index, 0, { kind, text: '', align: kind === 'qr' ? 'center' : 'left', large: false, bold: false, id: ++nextId })
}
function move(index, offset) {
  const [row] = rows.value.splice(index, 1)
  rows.value.splice(index + offset, 0, row)
}
function readQr({ data, width, height }) {
  const original = jsQR(data, width, height)
  if (original) return original
  // WeChat's green dotted codes can need a quiet zone and slightly thicker modules.
  const margin = 20
  const stride = width + margin * 2
  const paddedHeight = height + margin * 2
  for (const threshold of [90, 150, 200]) {
    const pixels = new Uint8ClampedArray(stride * paddedHeight * 4).fill(255)
    for (let y = 0; y < height; y++) {
      for (let x = 0; x < width; x++) {
        const source = (y * width + x) * 4
        if (data[source + 3] < 128 || data[source] >= threshold) continue
        const target = ((y + margin) * stride + x + margin) * 4
        for (const dy of [-stride, 0, stride]) {
          for (const dx of [-4, 0, 4]) {
            const offset = target + dy * 4 + dx
            pixels[offset] = pixels[offset + 1] = pixels[offset + 2] = 0
          }
        }
      }
    }
    const decoded = jsQR(pixels, stride, paddedHeight, { inversionAttempts: 'dontInvert' })
    if (decoded) return decoded
  }
  return null
}
async function importQr(row, event) {
  const file = event.target.files[0]
  if (!file) return
  try {
    if (file.size > 5 * 1024 * 1024) throw new Error('二维码图片需小于 5 MB')
    const bitmap = await createImageBitmap(file)
    try {
      const scale = Math.min(1, 1200 / Math.max(bitmap.width, bitmap.height))
      const canvas = document.createElement('canvas')
      canvas.width = Math.max(1, Math.round(bitmap.width * scale))
      canvas.height = Math.max(1, Math.round(bitmap.height * scale))
      const context = canvas.getContext('2d')
      context.drawImage(bitmap, 0, 0, canvas.width, canvas.height)
      const pixels = context.getImageData(0, 0, canvas.width, canvas.height)
      const decoded = readQr(pixels)
      if (!decoded?.data) throw new Error('没有识别到二维码，请选择清晰的二维码原图')
      if (decoded.data.length > 240 || /[<>&]/.test(decoded.data)) throw new Error('二维码内容超出当前打印接口支持的格式')
      if (rows.value?.includes(row)) row.text = decoded.data
    } finally { bitmap.close() }
  } catch (error) { ElMessage.error(error.message || '无法读取二维码') }
  finally { event.target.value = '' }
}
watch(qrText, async (value, _old, onCleanup) => {
  let stale = false
  onCleanup(() => { stale = true })
  qrImage.value = ''
  if (!value || value.length > 240) return
  try {
    const image = await QRCode.toDataURL(value, { margin: 4, width: 160 })
    if (!stale) qrImage.value = image
  } catch { /* Invalid values can still be edited. */ }
})
const width = text => Array.from(text).reduce((sum, char) => sum + (char.codePointAt(0) < 128 ? 1 : 2), 0)
const columns = (left, right) => left + ' '.repeat(Math.max(1, 32 - width(left) - width(right))) + right
const rule = '-'.repeat(32)
const part = (text, align = 'left', large = false, bold = false) => ({ text, align, large, bold })
function wrap(row) {
  const result = ['']
  const limit = row.large ? 16 : 32
  for (const char of row.text) {
    if (width(result[result.length - 1]) + width(char) > limit) result.push('')
    result[result.length - 1] += char
  }
  return result.map(text => ({ ...row, text }))
}
function preview(row) {
  const delivery = mode.value === 'delivery'
  switch (row.kind) {
    case 'text': return wrap(row)
    case 'rule': return [part(rule)]
    case 'title': return [part(delivery ? '结账单 · 跑腿配送' : '结账单 · 自取', 'center')]
    case 'code': return [part('取餐码', 'center'), part('230002', 'center', true, true)]
    case 'phone': return [part('门店电话 13211198988', 'center')]
    case 'order': return [rule, '订单号 20261123000001', '付款时间 11-23 10:42',
      ...(delivery ? ['收货人 测试顾客', '电话 13800000000', '地址 天津市宝坻区（示例）'] : ['手机尾号 0000']),
      '备注 分开装'].map(text => part(text))
    case 'goods': return [rule, columns('商品 / 规格', '数量   金额'), '扣碗丸子/碗', columns('', '1  26.90'), '切开：是',
      '扣碗丸子/碗', columns('', '1  26.90'), '切开：否', '辣椒面', columns('1包', '2  0.00')].map(text => part(text))
    case 'totals': return [rule, columns('商品原价', '53.80'), columns('会员优惠', '-6.46'),
      ...(delivery ? [columns('配送运费', '5.00')] : []), columns('实际付款', delivery ? '52.34' : '47.34'), rule].map(text => part(text))
    default: return []
  }
}
onMounted(load)
</script>

<style scoped>
.receipt-layout { display: grid; grid-template-columns: minmax(0, 1fr) minmax(230px, 285px); align-items: start; gap: 20px; }
.receipt-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-bottom: 10px; }
.receipt-actions .el-button { margin-left: 0; }
fieldset { margin: 0; padding: 0; border: 0; min-width: 0; }
.receipt-row { background: #f6f7f5; border-radius: 8px; padding: 10px; margin-bottom: 8px; }
.receipt-row input:not([type=checkbox]) { display: block; width: 100%; margin-bottom: 8px; }
.receipt-row button, .receipt-row select { padding: 4px 8px; border: 1px solid #d7ddd3; border-radius: 6px; background: white; }
.receipt-row button:disabled { opacity: .45; }
.receipt-row strong { display: block; margin-bottom: 8px; }
.receipt-preview { position: sticky; top: 12px; text-align: center; background: #edf0eb; padding: 12px; border-radius: 10px; }
.receipt-preview p { margin: 0 0 10px; }
.receipt-paper { width: 58mm; max-width: 100%; margin: auto; padding: 4mm 3mm; background: white; color: #111; font: 10px/1.45 "Courier New", "Microsoft YaHei", monospace; }
.receipt-line { min-height: 1.45em; white-space: pre-wrap; overflow-wrap: anywhere; }
.receipt-qr { padding: 1mm 0; }
.receipt-qr img { width: 30mm; max-width: 100%; }
@media (max-width: 820px) { .receipt-layout { grid-template-columns: 1fr; } .receipt-preview { position: static; } }
</style>
