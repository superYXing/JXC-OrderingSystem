<template>
  <div>
    <div class="page-heading">
      <div>
        <div class="eyebrow">政远路店</div>
        <h1>订单工作台</h1>
      </div>
      <div v-if="!pageError" class="heading-note"><span>{{ total }}</span> 笔订单</div>
    </div>

    <section class="surface orders-surface">
      <el-tabs v-model="status" class="status-tabs" @tab-change="changeTab">
        <el-tab-pane v-for="tab in statusTabs" :key="tab.id" :name="tab.id" :disabled="tab.id === 'refund' && !refundAvailable">
          <template #label>
            <span>{{ tab.label }}<em v-if="counts[tab.id]">{{ counts[tab.id] }}</em></span>
          </template>
        </el-tab-pane>
      </el-tabs>

      <div class="filters">
        <el-input
          v-model="query"
          clearable
          prefix-icon="el-icon-search"
          placeholder="搜索完整订单号或收货人"
          class="search-input"
          aria-label="搜索订单"
          @keyup.enter="reload"
          @clear="reload"
        />
        <div class="filter-right">
          <el-select v-model="day" class="day-filter" aria-label="日期" @change="reload">
            <el-option label="今天" value="today" />
            <el-option label="近三天" value="week" />
            <el-option label="全部日期" value="all" />
          </el-select>
          <el-button :loading="loading" @click="refresh">刷新订单</el-button>
        </div>
      </div>

      <SystemError v-if="pageError" :message="pageError" @retry="refresh" />
      <p v-if="refreshError" class="orders-refresh-error" role="status">{{ refreshError }}</p>
      <p v-if="queueUnavailable && !pageError" class="orders-refresh-error" role="status">退款提醒暂不可用</p>
      <el-table v-else
        v-loading="loading"
        :data="orders"
        row-key="id"
        class="order-table"
        :row-class-name="rowClass"
        empty-text="没有符合条件的订单"
        @row-click="openOrder"
      >
        <el-table-column label="订单" width="170">
          <template #default="{ row }">
            <div class="order-number">#{{ row.id }}</div>
            <div class="row-meta">{{ dateTime(row.addTime) }}</div>
          </template>
        </el-table-column>

        <el-table-column label="商品" min-width="260">
          <template #default="{ row }">
            <div class="goods-cell">
              <el-image :src="thumb(row)" fit="cover" class="food-thumb">
                <template #error><i class="el-icon-picture-outline" /></template>
              </el-image>
              <div>
                <div class="goods-name">
                  {{ row.goodsVoList && row.goodsVoList.length ? row.goodsVoList[0].goodsName : '—' }}
                  <span v-if="row.goodsVoList && row.goodsVoList.length > 1"> 等</span>
                </div>
                <div class="row-meta">{{ itemCount(row) }} 件商品 · {{ row.orderSn }}</div>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="实付" width="118">
          <template #default="{ row }">
            <div class="money">¥{{ money(row.actualPrice) }}</div>
            <div v-if="Number(row.freightPrice) > 0" class="row-meta">含运费 ¥{{ money(row.freightPrice) }}</div>
          </template>
        </el-table-column>

        <el-table-column label="顾客" width="150">
          <template #default="{ row }">
            <div>{{ row.consignee || '—' }}</div>
            <div class="row-meta">{{ row.mobile || '' }}</div>
          </template>
        </el-table-column>

        <el-table-column label="状态" width="152">
          <template #default="{ row }">
            <span :class="['status-text', statusForRow(row).tone === 'issue' ? 'warning' : '']">
              <span :class="['status-dot', statusForRow(row).tone]" />
              {{ statusForRow(row).label }}
            </span>
            <div v-if="row.fulfillmentMode" class="row-meta">{{ modeLabel(row.fulfillmentMode) }}</div>
            <div v-if="row.refundReviewPending" class="row-meta warning">退款待审核</div>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="120" align="right">
          <template #default="{ row }">
            <el-button type="text" class="detail-link" @click.stop="openOrder(row)">
              详情<i class="el-icon-arrow-right" />
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="!pageError" v-loading="loading" class="mobile-orders">
        <button v-for="row in orders" :key="row.id" type="button" class="mobile-order" @click="openOrder(row)">
          <span class="mobile-order-meta">
            <strong>#{{ row.id }}</strong>
            <span>{{ dateTime(row.addTime) }}</span>
          </span>
          <span class="mobile-order-goods">
            <img :src="thumb(row)" alt="" />
            <span>
              <strong>{{ row.goodsVoList?.[0]?.goodsName || '订单商品' }}</strong>
              <span>{{ itemCount(row) }} 件 · {{ modeLabel(row.fulfillmentMode) || '订单' }}</span>
            </span>
            <strong>¥{{ money(row.actualPrice) }}</strong>
          </span>
          <span class="mobile-order-meta">
            <span :class="{ warning: row.refundReviewPending }">{{ row.refundReviewPending ? '退款待审核' : statusForRow(row).label }}</span>
            <span>查看详情 ›</span>
          </span>
        </button>
        <p v-if="!loading && !orders.length" class="mobile-orders-empty">没有符合条件的订单</p>
      </div>

      <div class="table-footer">
        <span>{{ orders.length }} 笔订单<span class="footer-divider">·</span>共 {{ total }} 笔</span>
        <el-pagination
          v-model:current-page="page"
          :page-size="limit"
          :total="total"
          layout="prev, pager, next"
          background
          @current-change="load"
        />
      </div>
    </section>

    <el-drawer v-model="drawer" :with-header="false" size="480px" class="order-drawer" :append-to-body="true">
      <p v-if="detailLoading" role="status">正在加载订单详情…</p>
      <template v-else-if="detailError"><el-button aria-label="关闭订单详情" @click="drawer = false">关闭</el-button><SystemError :message="detailError" @retry="openOrder(detailRow)" /></template>
      <div v-else-if="selected" class="drawer-layout">
        <header class="drawer-header">
          <div>
            <small>订单详情<span v-if="jxc?.storeName"> · {{ jxc.storeName }}</span></small>
            <h2>#{{ selected.order.id }}</h2>
          </div>
          <button class="icon-button" aria-label="关闭详情" @click="drawer = false">
            <i class="el-icon-close" />
          </button>
        </header>

        <div class="drawer-body">
          <div class="drawer-status">
            <span :class="['detail-status-dot', detailStatus.tone]" />
            <div>
              <h3>{{ detailStatus.label }}</h3>
              <small>{{ dateTime(selected.order.addTime) }} 下单<span v-if="selected.order.payTime"> · {{ dateTime(selected.order.payTime) }} 付款</span></small>
            </div>
          </div>

          <div v-if="jxc?.fulfillment?.pickupCode" class="pickup-ticket">
            <span>取餐码</span><strong>{{ jxc.fulfillment.pickupCode }}</strong>
          </div>

          <div class="detail-section">
            <div class="detail-section-heading">商品 <small>{{ detailCount }} 件</small></div>
            <div v-for="item in selected.orderGoods" :key="item.id" class="detail-good">
              <el-image :src="item.picUrl || '/poster.jpg'" fit="cover" class="food-thumb">
                <template #error><i class="el-icon-picture-outline" /></template>
              </el-image>
              <div class="detail-good-info">
                <strong>{{ item.goodsName }}</strong>
                <small>{{ specOf(item) }}<span>×{{ item.number }}</span></small>
                <small v-if="cutOf(item)" class="cut-option">{{ cutOf(item) }}</small>
              </div>
              <b>¥{{ money(item.price * item.number) }}</b>
            </div>
            <div v-if="selected.order.message" class="order-remark">
              <span>备注</span>{{ selected.order.message }}
            </div>
          </div>

          <div class="detail-section">
            <div class="detail-section-heading">{{ modeLabel(detailMode) || '顾客信息' }}</div>
            <div class="delivery-address">
              <i class="el-icon-location-outline" />
              <div>
                <strong>{{ selected.order.consignee || '未填写' }}</strong>
                <small>联系电话 {{ selected.order.mobile || '未填写' }}</small>
                <small v-if="detailMode === 'DELIVERY' || (!detailMode && selected.order.address)">{{ selected.order.address || '未填写地址' }}</small>
              </div>
            </div>
            <div v-if="selected.user" class="muted-note">下单账号：{{ selected.user.nickname || selected.user.username || '—' }}</div>
          </div>

          <div class="detail-section amount-section">
            <div class="detail-section-heading">金额</div>
            <div class="amount-line"><span>商品金额</span><span>¥{{ money(selected.order.goodsPrice) }}</span></div>
            <div class="amount-line"><span>运费</span><span>¥{{ money(selected.order.freightPrice) }}</span></div>
            <div class="amount-line amount-total"><span>{{ selected.order.payTime ? '实付' : '订单金额' }}</span><strong>¥{{ money(selected.order.actualPrice) }}</strong></div>
          </div>

          <div v-if="jxc" class="detail-section">
            <div v-if="jxc.print" class="amount-line">
              <span>小票打印</span>
              <span>{{ printStatus(jxc.print) }}<template v-if="jxc.print.providerOrderId"> · {{ jxc.print.providerOrderId }}</template></span>
            </div>
            <div v-if="jxc.print && jxc.print.status === 'FAILED' && jxc.print.note" class="muted-note">{{ jxc.print.note }}</div>
            <el-button v-if="jxc.print && ['PENDING', 'PROCESSING', 'SUBMITTED'].includes(jxc.print.status)" link @click="loadJxc(selected.order.id)">刷新打印状态</el-button>
            <div class="amount-line" v-for="(r, i) in jxc.refunds" :key="i"><span>退款（{{ r.purpose === 'CANCEL' ? '取消订单' : (r.purpose === 'KEEP_FULFILLMENT' ? '保留履约' : '差额或补偿') }}）</span><span>¥{{ money(r.amountFen / 100) }} · {{ refundLabel(r.status) }}<template v-if="r.reason"> · {{ r.reason }}</template></span></div>
            <div v-if="jxc.refundReviewPending || can('REFUND_REVIEW')" class="inline-alert">
              <i class="el-icon-info" />
              {{ detailMode === 'PICKUP' && jxc.orderStatus === 201 ? '退款待店主审核，已暂停确认取餐。' : '顾客申请退款，待店主审核。' }}
            </div>
            <div v-if="jxc.orderStatus === 101" class="inline-alert">
              <i class="el-icon-info" />
              待付款订单：不能提示取餐，等待顾客付款或超时自动关闭。
            </div>
          </div>
          <div v-else-if="jxcError" class="detail-section">
            <div class="inline-alert">
              <i class="el-icon-info" />
              操作信息加载失败，请重试。
            </div>
          </div>
          <p v-else role="status">正在加载打印和售后信息…</p>
        </div>

        <div class="drawer-footer">
          <el-button @click="drawer = false">关闭</el-button>
          <el-button v-if="jxcError" @click="loadJxc(selected.order.id)">操作信息加载失败，重试</el-button>
          <el-button v-if="can('ACCEPT')" type="primary" :loading="acting" @click="doAccept">接单</el-button>
          <el-button v-if="can('READY')" type="primary" :loading="acting" @click="doReady">备好</el-button>
          <el-button v-if="can('COMPLETE_PICKUP')" type="primary" :loading="acting" @click="doComplete">取餐完成</el-button>
          <el-button v-if="can('COMPLETE_DELIVERY')" type="primary" :loading="acting" @click="doDeliveryComplete">标记外送完成</el-button>
          <el-button v-if="can('REFUND_REVIEW')" :loading="acting" @click="doReviewReject">驳回申请</el-button>
          <el-button v-if="can('MERCHANT_REFUND')" type="warning" :loading="acting" @click="openRefund">退款</el-button>
          <el-button v-if="can('CONVERT_PICKUP')" :loading="acting" @click="doConvert">转自取</el-button>
          <el-button v-if="can('REPRINT')" :loading="acting" @click="doReprint">补打小票</el-button>
          <template v-if="can('RESOLVE_UNKNOWN_PRINT')">
            <el-button :loading="acting" @click="resolvePrint(true)">确认已出票</el-button>
            <el-button :loading="acting" @click="resolvePrint(false)">确认未出票</el-button>
          </template>
        </div>
      </div>
    </el-drawer>
    <el-dialog v-model="refundOpen" title="微信原路退款" width="420px" :close-on-click-modal="false">
      <el-form v-if="refundForm" label-position="top" @submit.prevent="submitRefund">
        <el-form-item label="退款金额（元）">
          <el-input-number v-model="refundForm.amount" :min="0.01" :max="refundForm.refundableFen / 100" :precision="2" :controls="false" :disabled="acting" />
        </el-form-item>
        <el-form-item v-if="refundForm.orderCompleted" label="订单处理">保持已完成状态</el-form-item>
        <el-form-item v-else label="订单处理">
          <el-radio-group v-model="refundForm.keepFulfillment" :disabled="acting">
            <el-radio :value="false">取消订单并退款</el-radio>
            <el-radio v-if="refundForm.allowKeepFulfillment" :value="true">仅退款，保留履约</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="退款原因（顾客可见）">
          <el-input v-model="refundForm.reason" maxlength="80" :disabled="acting" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="refundOpen = false" :disabled="acting">返回</el-button>
        <el-button type="primary" :loading="acting" :disabled="!refundForm" @click="submitRefund">确认退款</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script>
import { computed, inject, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listOrders, orderWorkQueue, ORDER_REFRESH, orderDetail, jxcDetail, jxcAccept, jxcReady, jxcCompletePickup, jxcCompleteDelivery, jxcRefundReview, jxcConvertPickup, jxcReprint, jxcResolveUnknownPrint, PENDING_ORDER_CODES } from '@/api/order'
import { dateTime, money, orderStatus } from '@/utils/format'

const STATUS_TABS = [
  { id: 'all', label: '全部', codes: [] },
  { id: 'pending', label: '待处理', codes: PENDING_ORDER_CODES },
  { id: 'refund', label: '退款待审', codes: [] },
  { id: 'unpaid', label: '未付款', codes: [101] },
  { id: 'done', label: '已完成', codes: [401, 402] },
  { id: 'cancelled', label: '已取消', codes: [102, 103, 202, 203] }
]

export default {
  name: 'OrderWorkbench',
  setup() {
    const route = useRoute()
    const router = useRouter()
    const { queue, queueUnavailable, refreshTick, refreshQueue } = inject(ORDER_REFRESH)
    const status = ref(route.query.queue === 'refund' ? 'refund' : 'all')
    const query = ref('')
    const appliedQuery = ref('')
    const day = ref('all')
    const page = ref(1)
    const limit = ref(10)
    const orders = ref([])
    const total = ref(0)
    const pageError = ref('')
    const refreshError = ref('')
    const refundAvailable = computed(() => Number.isFinite(queue.value.refund))
    const loading = ref(false)
    const datedCounts = ref({})
    const counts = computed(() => day.value === 'all' ? queue.value : datedCounts.value)
    const drawer = ref(false)
    const selected = ref(null)
    const detailLoading = ref(false)
    const detailError = ref('')
    const detailRow = ref(null)
    const jxc = ref(null)
    const jxcError = ref(false)
    const acting = ref(false)
    const refundOpen = ref(false)
    const refundForm = ref(null)
    const detailMode = computed(() => jxc.value?.fulfillment?.mode || detailRow.value?.fulfillmentMode)
    const detailStatus = computed(() => orderStatus(
      jxc.value?.orderStatus ?? selected.value?.order.orderStatus,
      detailMode.value,
      jxc.value?.fulfillment?.state ?? detailRow.value?.fulfillmentState
    ))
    let detailRequest = 0
    let jxcRequest = 0
    let listRequest = 0
    let countsRequest = 0
    let listPending = false

    const refundLabel = (status) => ({
      PENDING: '待提交', PROCESSING: '退款处理中', SUCCESS: '退款成功',
      UNKNOWN: '结果待确认', FAILED: '退款关闭', ABNORMAL: '退款异常'
    }[status] || status)
    const modeLabel = (mode) => ({ PICKUP: '到店自取', DELIVERY: '跑腿配送' }[mode] || '')
    const statusForRow = (row) => orderStatus(row.orderStatus, row.fulfillmentMode, row.fulfillmentState)

    function refreshAfterAction(orderId, detailVersion) {
      if (isCurrentOrder(orderId, detailVersion)) loadJxc(orderId)
      refresh()
    }

    function resetActions() {
      jxcRequest++
      jxc.value = null
      jxcError.value = false
      refundOpen.value = false
      refundForm.value = null
    }

    watch(drawer, (open) => {
      if (!open) {
        detailRequest++
        selected.value = null
        resetActions()
      }
    }, { flush: 'sync' })

    function isCurrentOrder(orderId, detailVersion) {
      return drawer.value && detailVersion === detailRequest && selected.value?.order.id === orderId
    }

    function can(action) {
      return !!(jxc.value && Array.isArray(jxc.value.actions) && jxc.value.actions.includes(action))
    }

    function requestId(prefix) {
      return prefix + '-' + Date.now() + '-' + Math.floor(Math.random() * 1000)
    }

    async function runAction(send, doneText) {
      if (acting.value || !selected.value || !jxc.value) return
      const orderId = selected.value.order.id
      const detailVersion = detailRequest
      acting.value = true
      try {
        await send(orderId)
        ElMessage.success(doneText)
        refreshAfterAction(orderId, detailVersion)
      } catch (error) {
        ElMessage.error(error.message || '操作失败')
      } finally {
        acting.value = false
      }
    }

    async function loadJxc(orderId) {
      const detailVersion = detailRequest
      if (!isCurrentOrder(orderId, detailVersion)) return
      resetActions()
      const request = jxcRequest
      try {
        const data = await jxcDetail(orderId)
        if (request !== jxcRequest || !isCurrentOrder(orderId, detailVersion)) return
        if (data?.orderId !== orderId) throw new Error('订单操作信息不匹配')
        jxc.value = data
      } catch {
        if (request === jxcRequest && isCurrentOrder(orderId, detailVersion)) jxcError.value = true
      }
    }

    function doAccept() {
      runAction((orderId) => jxcAccept({ orderId, requestId: requestId('acc') }), '已接单')
    }
    function doReady() {
      const version = jxc.value?.fulfillment?.version ?? 0
      runAction((orderId) => jxcReady({ orderId, version, requestId: requestId('rdy') }), '已备好')
    }
    function doComplete() {
      runAction((orderId) => jxcCompletePickup({ orderId }), '取餐完成')
    }
    function doDeliveryComplete() {
      runAction((orderId) => jxcCompleteDelivery({ orderId }), '已标记外送完成')
    }
    function doReviewReject() {
      runAction((orderId) => jxcRefundReview({ orderId, approve: false, requestId: requestId('rev') }), '已驳回')
    }

    function openRefund() {
      if (acting.value || !selected.value || !can('MERCHANT_REFUND')) return
      refundForm.value = {
        orderId: selected.value.order.id,
        detailVersion: detailRequest,
        refundableFen: jxc.value.refundableFen,
        allowKeepFulfillment: jxc.value.orderStatus === 201,
        orderCompleted: [401, 402].includes(jxc.value.orderStatus),
        amount: jxc.value.refundableFen / 100,
        keepFulfillment: false,
        reason: '',
        requestId: requestId('refund')
      }
      refundOpen.value = true
    }

    async function submitRefund() {
      const form = refundForm.value
      if (acting.value || !refundOpen.value || !form || !isCurrentOrder(form.orderId, form.detailVersion)
        || !can('MERCHANT_REFUND')) return
      const amountFen = Math.round(form.amount * 100)
      const reason = form.reason.trim()
      if (!Number.isSafeInteger(amountFen) || amountFen < 1 || amountFen > jxc.value.refundableFen || !reason) {
        ElMessage.error('请填写正确的金额与原因')
        return
      }
      acting.value = true
      try {
        await jxcRefundReview({ orderId: form.orderId, approve: true, amountFen, reason,
          keepFulfillment: form.orderCompleted || form.keepFulfillment, requestId: form.requestId })
        ElMessage.success('退款已提交，结果以微信回执为准')
        refreshAfterAction(form.orderId, form.detailVersion)
      } catch (error) {
        ElMessage.error(error.message || '退款结果待确认，请查看订单后再操作')
      } finally {
        acting.value = false
      }
    }

    function doConvert() {
      const orderId = selected.value.order.id
      const detailVersion = detailRequest
      ElMessageBox.confirm('确认顾客同意转自取？将退还全部运费。', '转自取', { type: 'warning' })
        .then(() => {
          if (isCurrentOrder(orderId, detailVersion) && can('CONVERT_PICKUP')) {
            runAction(() => jxcConvertPickup({ orderId, requestId: requestId('cvp'),
              customerConsentRef: 'customer-consent-' + Date.now() }), '已转自取，运费退款处理中')
          }
        })
        .catch(() => {})
    }

    function printStatus(print) {
      if (print.status === 'DONE' && print.note === 'MOCK_PRINTED') return '模拟打印完成'
      return ({
        PENDING: '待发送', PROCESSING: '发送中', SUBMITTED: '飞鹅已受理，等待出票',
        DONE: '已出票', UNKNOWN: '结果待核对', FAILED: '未出票'
      })[print.status] || print.status
    }

    function doReprint() {
      const orderId = selected.value.order.id
      const detailVersion = detailRequest
      ElMessageBox.confirm('为此订单补打一张小票？', '补打小票', { type: 'warning' })
        .then(() => {
          if (isCurrentOrder(orderId, detailVersion) && can('REPRINT')) {
            runAction(() => jxcReprint({ orderId, requestId: requestId('rpr') }), '补打任务已提交')
          }
        })
        .catch(() => {})
    }

    function resolvePrint(printed) {
      const orderId = selected.value.order.id
      const detailVersion = detailRequest
      const taskId = jxc.value.print.id
      const message = printed ? '请核对纸票上的订单号。确认这张纸票已打印？'
        : '请核对纸票和飞鹅待打印队列。确认没有出票，且设备端没有本单的待打印任务？'
      ElMessageBox.confirm(message, '核对原打印任务', { type: 'warning' })
        .then(() => {
          if (isCurrentOrder(orderId, detailVersion) && jxc.value?.print?.id === taskId
            && can('RESOLVE_UNKNOWN_PRINT')) {
            runAction(() => jxcResolveUnknownPrint({ orderId, taskId, printed }), '已记录核对结果')
          }
        })
        .catch(() => {})
    }

    const statusTabs = STATUS_TABS

    function range() {
      const end = new Date()
      const start = new Date()
      if (day.value === 'today') {
        start.setHours(0, 0, 0, 0)
      } else if (day.value === 'week') {
        start.setDate(start.getDate() - 2)
        start.setHours(0, 0, 0, 0)
      } else {
        return {}
      }
      return { start: fmt(start), end: fmt(end) }
    }

    function fmt(d) {
      const p = (n) => String(n).padStart(2, '0')
      return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
    }

    function params(extra) {
      const current = STATUS_TABS.find((tab) => tab.id === status.value) || STATUS_TABS[0]
      const base = {
        page: page.value,
        limit: limit.value,
        sort: 'add_time',
        order: 'desc',
        ...range()
      }
      if (current.codes.length) base.orderStatusArray = current.codes
      if (current.id === 'refund') base.refundReviewPending = true
      const keyword = appliedQuery.value
      if (keyword) {
        if (/^\d{6,}$/.test(keyword)) base.orderSn = keyword
        else base.consignee = keyword
      }
      return Object.assign(base, extra || {})
    }

    async function load(quiet = false) {
      if (status.value === 'refund' && !refundAvailable.value) {
        pageError.value = '当前后端未能提供退款待审列表'
        return
      }
      const background = quiet === true && !pageError.value && !loading.value
      if (quiet === true && listPending) return
      const request = ++listRequest
      listPending = true
      if (!background) {
        pageError.value = ''
        refreshError.value = ''
        loading.value = true
      }
      try {
        const data = await listOrders(params())
        if (request !== listRequest) return
        orders.value = data.list || []
        total.value = data.total || 0
        refreshError.value = ''
      } catch (e) {
        if (request === listRequest) {
          if (background) refreshError.value = '自动刷新失败，当前显示上次读取的订单'
          else pageError.value = '订单读取失败 · ' + e.message
        }
      } finally {
        if (request === listRequest) {
          loading.value = false
          listPending = false
        }
      }
    }

    async function loadCounts() {
      const request = ++countsRequest
      if (day.value === 'all') return
      try {
        const data = await orderWorkQueue(range())
        if (request === countsRequest) datedCounts.value = data
      } catch {
        // 下次自动刷新重试。
      }
    }

    function reload() {
      appliedQuery.value = query.value.trim()
      page.value = 1
      load()
      loadCounts()
    }

    function refresh() {
      load()
      loadCounts()
      refreshQueue()
    }

    function changeTab(tab) {
      if (tab !== 'refund' && route.query.queue === 'refund') router.replace({ name: 'Orders' })
      reload()
    }

    watch(() => route.query.queue, (target) => {
      if (target !== 'refund') return
      status.value = 'refund'
      query.value = ''
      day.value = 'all'
      reload()
    })
    watch(refundAvailable, (available) => {
      if (available && status.value === 'refund') load()
    })

    watch(refreshTick, () => {
      if (drawer.value || refundOpen.value || acting.value) return
      load(true)
      loadCounts()
    })

    async function openOrder(row) {
      const request = ++detailRequest
      const orderId = row.id
      detailRow.value = row
      detailLoading.value = true
      detailError.value = ''
      selected.value = null
      resetActions()
      drawer.value = true
      try {
        const data = await orderDetail(orderId)
        if (request !== detailRequest || !drawer.value) return
        if (data?.order?.id !== orderId) throw new Error('订单详情不匹配')
        selected.value = data
        loadJxc(orderId)
      } catch (error) {
        if (request === detailRequest) detailError.value = '订单详情读取失败 · ' + error.message
      } finally {
        if (request === detailRequest) detailLoading.value = false
      }
    }

    const itemCount = (row) => (row.goodsVoList || []).reduce((sum, g) => sum + Number(g.number || 0), 0)
    // 抽屉里的是订单详情（orderGoods），列表行才是 goodsVoList，两者不能混用
    const detailCount = computed(() => (selected.value && selected.value.orderGoods
      ? selected.value.orderGoods.reduce((sum, g) => sum + Number(g.number || 0), 0)
      : 0))
    const thumb = (row) => {
      const first = (row.goodsVoList || [])[0]
      return (first && first.picUrl) || '/poster.jpg'
    }
    const cutLabels = { '切开：是': '需要切开', '切开：否': '无需切开' }
    const specsOf = (item) => {
      const specs = item.specifications
      if (!specs) return []
      if (Array.isArray(specs)) return specs
      try {
        const parsed = JSON.parse(specs)
        return Array.isArray(parsed) ? parsed : [String(specs)]
      } catch (e) {
        return [String(specs)]
      }
    }
    const isCutSpec = (spec) => Object.prototype.hasOwnProperty.call(cutLabels, spec)
    const specOf = (item) => specsOf(item).filter((spec) => !isCutSpec(spec)).join(' / ')
    const cutOf = (item) => cutLabels[specsOf(item).find(isCutSpec)]
    const rowClass = ({ row }) => (orderStatus(row.orderStatus).tone === 'unpaid' ? 'row-unpaid' : '')

    onMounted(() => {
      load()
      loadCounts()
    })

    return {
      pageError, refreshError, refundAvailable, queueUnavailable, detailError, detailLoading, detailRow, jxcError,
      status, statusTabs, query, day, page, limit, orders, total, loading, counts,
      drawer, selected, reload, refresh, changeTab, load, openOrder,
      jxc, acting, refundOpen, refundForm, refundLabel, can, loadJxc,
      doAccept, doReady, doComplete, doDeliveryComplete, doReviewReject, openRefund, submitRefund,
      doConvert, doReprint, printStatus, resolvePrint,
      itemCount, detailCount, detailMode, detailStatus, modeLabel, statusForRow,
      thumb, specOf, cutOf, rowClass, dateTime, money
    }
  }
}
</script>

<style scoped>
.orders-refresh-error { padding: 0 12px; color: #643c19; font-size: 13px; }
</style>

<style scoped>
.pickup-ticket {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  margin-bottom: 12px;
  border-radius: 10px;
  background: #fff3df;
  color: #744b26;
}
.pickup-ticket strong {
  font-size: 26px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.08em;
}
.detail-good-info .cut-option {
  font-weight: 600;
  color: #744b26;
}
</style>
