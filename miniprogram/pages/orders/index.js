const { contactShop, confirmFulfillment } = require('../../utils/jxc-order-actions')
const { syncTheme } = require('../../utils/jxc-theme')
const api = require('../../utils/jxc-api')
const CONFIG = require('../../config.js')
const { reorderOrder } = require('../../utils/jxc-reorder')

/** 金额统一两位小数；后端可能给 number 或 string。 */
function money(value) {
  const num = Number(value)
  return isFinite(num) ? num.toFixed(2) : '0.00'
}

/** 未付款订单的付款期限提示：ISO8601 取 HH:mm；无期限返回空串。 */
function unpaidDeadlineText(o) {
  if (!o || o.orderStatusText !== '未付款' || !o.payDeadline) return ''
  const time = String(o.payDeadline).slice(11, 16)
  return time ? '付款期限 ' + time : ''
}

/** 订单列表由服务端先按履约方式筛选，再分页。 */
const HOUR_MS = 60 * 60 * 1000

function completionNotice(deadline, now = Date.now()) {
  const remaining = Date.parse(deadline || '') - now
  if (!Number.isFinite(remaining) || remaining > 12 * HOUR_MS) return ''
  if (remaining <= 0) return '正在更新订单状态'
  if (remaining < HOUR_MS) return '不到 1 小时后自动完成订单'
  return Math.ceil(remaining / HOUR_MS) + ' 小时后自动完成订单'
}

function orderDate(order) {
  const created = typeof order.addTime === 'string'
    && /^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})/.exec(order.addTime)
  if (created) return created[1] + ' ' + created[2]
  const serial = /^(20\d{2})(\d{2})(\d{2})\d{6}$/.exec(order.orderSn || '')
  if (!serial) return ''
  const date = serial.slice(1).join('-')
  const parsed = new Date(date + 'T00:00:00Z')
  return Number.isFinite(parsed.getTime()) && parsed.toISOString().slice(0, 10) === date
    ? date : ''
}

Page({
  data: {
    fuwang: false,
    tabs: [
      { id: 'all', label: '全部' },
      { id: 'pickup', label: '到店自取' },
      { id: 'delivery', label: '跑腿配送' }
    ],
    activeTab: 'all',
    statusIndex: 0,
    statusOptions: [
      { id: 0, label: '全部状态' },
      { id: 1, label: '待付款' },
      { id: 8, label: '进行中' },
      { id: 5, label: '已取消' },
      { id: 6, label: '已完成' },
      { id: 7, label: '已退款' }
    ],
    orders: [],
    loading: true,
    error: '',
    needLogin: false,
    page: 1,
    finished: false,
    canceling: false,
    confirmingPickup: false,
    reorderingId: null,
    moreOrderId: null,
    moreActions: []
  },

  retryLoad() { this.load(true) },

  onShow() {
    syncTheme(this, wx, { tab: true, native: true, title: ['津乡厨', '我的订单'], classic: '#F8E8DA' })
    wx.nextTick(() => this.load(true))
    if (!this.completionTimer) this.completionTimer = setInterval(() => this.refreshCompletionNotices(), 30000)
  },

  onHide() {
    if (this.completionTimer) clearInterval(this.completionTimer)
    this.completionTimer = null
  },

  onUnload() { this.onHide() },

  refreshCompletionNotices() {
    const patch = {}
    let refresh = false
    this.data.orders.forEach((order, index) => {
      const notice = completionNotice(order.autoCompleteAt)
      if (notice !== order.completionNotice) patch['orders[' + index + '].completionNotice'] = notice
      if (order.autoCompleteAt && Date.parse(order.autoCompleteAt) <= Date.now()) refresh = true
    })
    if (Object.keys(patch).length) this.setData(patch)
    if (refresh && !this.data.loading) this.load(true)
  },

  onPullDownRefresh() {
    this.load(true, () => wx.stopPullDownRefresh())
  },

  onReachBottom() {
    if (this.data.finished || this.data.loading) return
    this.load(false)
  },

  load(reset, done) {
    const page = reset ? 1 : this.data.page + 1
    const requestId = this.listRequestId = (this.listRequestId || 0) + 1
    const selectedStatus = this.data.statusOptions[this.data.statusIndex]
    const query = { showType: this.data.activeTab === 'all' ? selectedStatus.id : 0, page, limit: 10 }
    if (this.data.activeTab !== 'all') query.mode = this.data.activeTab
    this.setData({ loading: true, error: '', needLogin: false })
    return api.get('/wx/order/list', query)
      .then((res) => {
        if (requestId !== this.listRequestId) return
        if (res.errno === 501) {
          this.setData({ loading: false, error: '', needLogin: true, orders: reset ? [] : this.data.orders })
          return
        }
        if (res.errno !== 0) {
          this.setData({ loading: false, error: res.errmsg || '订单加载失败' })
          return
        }
        const data = res.data || {}
        const list = (data.list || []).map((o) => {
          const option = o.handleOption || {}
          const pickupCode = typeof o.pickupCode === 'string' && /^[0-9]{6}$/.test(o.pickupCode) ? o.pickupCode : ''
          const activePickup = o.pickupState === 'ACCEPTED' || o.pickupState === 'READY'
          const showPickupCode = !!pickupCode && activePickup
            && (o.showPickupCode == null ? !o.refundState : o.showPickupCode)
          return {
            id: o.id,
            orderSn: o.orderSn || String(o.id),
            orderDate: orderDate(o),
            modeLabel: o.fulfillmentMode === 'PICKUP' ? '到店自取'
              : (o.fulfillmentMode === 'DELIVERY' ? '跑腿配送' : ''),
            statusText: /^已收货(?:\(系统\))?$/.test(o.orderStatusText) ? '已完成' : (o.orderStatusText || '处理中'),
            unpaid: o.orderStatusText === '未付款',
            payDeadlineText: unpaidDeadlineText(o),
            pickupState: o.pickupState || '',
            pickupCode,
            showPickupCode,
            canConfirmPickup: showPickupCode && !!o.canConfirmPickup,
            canConfirmDelivery: !!o.canConfirmDelivery,
            canContactShop: !!o.canContactShop,
            pickupPaused: !!o.pickupPaused,
            autoCompleteAt: o.autoCompleteAt || '',
            completionNotice: completionNotice(o.autoCompleteAt),
            total: money(o.actualPrice),
            // 取消口径由服务端给出（履约记录判定接单，已接单的配送单没有取餐码）
            canCancel: !!o.canCancel,
            cancelMode: o.cancelMode || '',
            refundState: o.refundState || '',
            refunds: (o.refunds || []).filter((r) => r.status !== 'FAILED').map((r) => ({
              id: r.id,
              amount: money(r.amountFen / 100),
              reason: r.reason || '',
              label: r.status === 'SUCCESS' ? '已退款' : (r.status === 'ABNORMAL' ? '退款异常' : '退款处理中')
            })),
            canPay: !!option.pay,
            // 取餐提醒入口：只在"已接单未备好且没有退款/取消流程"时出现。
            // 已接单取消后订单状态为 202，履约记录仍是 ACCEPTED，服务端会拒绝登记（9022），
            // 因此这里按退款状态一并收敛，避免已取消的订单还挂着可点但必失败的按钮。
            canSubscribe: o.pickupState === 'ACCEPTED' && !o.refundState,
            noticeState: '', // 取餐提醒：'' 未订阅 / 'PENDING' 登记中 / 'SUBSCRIBED' 已订阅
            goods: (o.goodsList || []).map((g) => ({
              id: g.id,
              name: g.goodsName,
              number: g.number,
              spec: Array.isArray(g.specifications) ? g.specifications.join(' / ') : (g.specifications || ''),
              price: money(g.price),
              picUrl: g.picUrl || ''
            }))
          }
        })
        const orders = reset ? list : this.data.orders.concat(list)
        this.setData({
          orders,
          loading: false,
          page,
          finished: data.pages == null ? list.length < query.limit : page >= data.pages
        })
      })
      .catch(() => {
        if (requestId === this.listRequestId) {
          this.setData({ loading: false, error: '连不上后端，请确认服务已启动' })
        }
      })
      .then(() => {
        if (done) done()
      })
  },

  onStatusChange(e) {
    const index = Number(e.detail.value)
    if (index === this.data.statusIndex || !this.data.statusOptions[index]) return
    this.setData({ statusIndex: index, orders: [], page: 1, finished: false })
    return this.load(true)
  },

  switchTab(e) {
    const mode = e.currentTarget?.dataset?.mode || e.detail.name
    const tab = this.data.tabs.find(item => item.id === mode)
    if (!tab || tab.id === this.data.activeTab) return
    this.setData({ activeTab: tab.id, orders: [], page: 1, finished: false })
    return this.load(true)
  },

  showMore(e) {
    const order = this.data.orders.find(item => item.id === e.currentTarget.dataset.id)
    if (!order) return
    const actions = []
    if (order.canContactShop) actions.push({ key: 'contact', name: '联系商家' })
    if (order.canSubscribe) {
      const labels = { SUBSCRIBED: '已订阅取餐提醒', PENDING: '登记中…' }
      actions.push({ key: 'notice', name: labels[order.noticeState] || '提醒我取餐', disabled: !!labels[order.noticeState] })
    }
    if (order.canCancel) actions.push({ key: 'cancel', name: order.cancelMode === 'REVIEW' ? '申请退款' : '取消订单' })
    this.setData({ moreOrderId: order.id, moreActions: actions })
  },

  closeMore() {
    this.setData({ moreOrderId: null, moreActions: [] })
  },

  selectMore(e) {
    const index = this.data.orders.findIndex(item => item.id === this.data.moreOrderId)
    const order = this.data.orders[index]
    if (!order) return
    const event = { currentTarget: { dataset: { index } } }
    if (e.detail.key === 'contact' && order.canContactShop) this.onContactShop()
    if (e.detail.key === 'notice' && order.canSubscribe) this.onSubscribeNotice(event)
    if (e.detail.key === 'cancel' && order.canCancel) this.onCancel(event)
  },

  openOrder(e) {
    const id = e.currentTarget.dataset.id
    if (!Number.isSafeInteger(Number(id)) || Number(id) < 1) return
    wx.navigateTo({
      url: '/pages/order-detail/index?orderId=' + id,
      fail: () => wx.showToast({ title: '暂时无法打开订单详情', icon: 'none' })
    })
  },

  onGoodsImageError(e) {
    const { orderIndex, goodsIndex } = e.currentTarget.dataset
    const order = this.data.orders[orderIndex]
    if (order && order.goods[goodsIndex] && order.goods[goodsIndex].picUrl) {
      this.setData({ ['orders[' + orderIndex + '].goods[' + goodsIndex + '].picUrl']: '' })
    }
  },

  goMenu() {
    wx.switchTab({ url: '/pages/menu/index' })
  },

  async onReorder(e) {
    const order = this.data.orders[e.currentTarget.dataset.index]
    if (!order || !order.goods.length || this.data.reorderingId != null) return
    this.setData({ reorderingId: order.id })
    try {
      await reorderOrder(api, order.id)
    } catch (error) {
      wx.showToast({ title: error.message || '重新加购失败', icon: 'none' })
    } finally {
      this.setData({ reorderingId: null })
    }
  },

  onPay(e) {
    const order = this.data.orders[e.currentTarget.dataset.index]
    if (!order || !order.canPay) return
    wx.navigateTo({ url: '/pages/order-detail/index?orderId=' + order.id + '&payment=1' })
  },

  onContactShop() {
    contactShop(wx, CONFIG.shop?.phone)
  },

  onConfirmPickup(e) {
    const order = this.data.orders[e.currentTarget.dataset.index]
    const delivery = e.currentTarget.dataset.mode === 'delivery'
    if (!order || !(delivery ? order.canConfirmDelivery : order.canConfirmPickup) || this.data.confirmingPickup) return
    confirmFulfillment(wx, api, order.id, delivery, () => {
      if (this.data.confirmingPickup) return false
      this.setData({ confirmingPickup: true })
      return true
    }, () => {
      this.setData({ confirmingPickup: false })
      this.load(true)
    })
  },

  onCancel(e) {
    const order = this.data.orders[e.currentTarget.dataset.index]
    if (!order || this.data.canceling) return
    // 文案按服务端给出的取消路径区分，不再用取餐码猜接单状态
    const copy = {
      UNPAID_CLOSE: '取消后该订单关闭，已占用的库存由服务端释放。',
      AUTO_REFUND_FULL: '当前符合自动退款条件，退款将原路退回。提交时以最新订单状态为准。',
      REVIEW: '申请将提交商家审核，审核结果可在订单内查看。'
    }
    wx.showModal({
      title: order.cancelMode === 'REVIEW' ? '申请退款' : '取消订单',
      content: copy[order.cancelMode] || '确定取消该订单？',
      confirmText: order.cancelMode === 'REVIEW' ? '提交申请' : '确认取消',
      success: (res) => {
        if (!res.confirm) return
        this.doCancel(order)
      }
    })
  },

  /**
   * 取消请求的幂等范围：
   * - 同一次操作结果未知（断网）时沿用 storage 里的原请求编号重放；
   * - 拿到明确回执（成功或业务拒绝）后释放，此后是新的合法操作（含审核驳回后再申请），用新编号；
   * - 服务端按订单状态 CAS 保证 101→102、201→202 各只发生一次。
   */
  doCancel(order) {
    if (this.data.canceling) return
    this.setData({ canceling: true })
    const storageKey = 'jxc.cancelReq.' + order.id
    let requestId = wx.getStorageSync(storageKey)
    if (!requestId) {
      requestId = 'mp-cancel-' + order.id + '-' + Date.now()
      wx.setStorageSync(storageKey, requestId)
    }
    api.post('/wx/order/cancel', { orderId: order.id, requestId, reason: '用户取消' })
      .then((r) => {
        this.setData({ canceling: false })
        wx.removeStorageSync(storageKey)
        if (r.errno === 0) {
          const tips = {
            CANCELLED_UNPAID: '订单已取消',
            AUTO_REFUND_FULL: '取消成功，退款处理中，金额将原路退回',
            REVIEW_PENDING: '已提交退款申请，等待商家审核',
            ALREADY_REVIEWING: '退款申请已在处理中',
            PAYMENT_PENDING: '付款状态待确认，请刷新订单'
          }
          const action = r.data && r.data.action
          wx.showToast({ title: tips[action] || '已提交', icon: 'none' })
        } else {
          wx.showToast({ title: r.errmsg || '取消失败', icon: 'none' })
        }
        this.load(true)
      })
      .catch(() => {
        this.setData({ canceling: false })
        wx.showModal({
          title: '取消结果未知',
          content: '网络中断，取消结果还没确认。下拉刷新以订单状态为准；再次点「取消订单」会沿用同一请求编号。',
          showCancel: false,
          confirmText: '知道了'
        })
        this.load(true)
      })
  },

  // -------------------------------------------------------------- 可以取餐订阅提醒

  /**
   * 「提醒我取餐」：仅本人已付款、尚未备好的自取订单可登记。
   * 顾客主动点击并同意微信授权；本地未配置模板时不弹微信授权，仍登记意向，
   * 正式发送由服务端配置决定（保持关闭，见验收报告所缺配置清单）。
   */
  onSubscribeNotice(e) {
    const order = this.data.orders[e.currentTarget.dataset.index]
    if (!order || order.noticeState === 'SUBSCRIBED' || order.noticeState === 'PENDING') return
    this.setData({ ['orders[' + e.currentTarget.dataset.index + '].noticeState']: 'PENDING' })
    const afterAuth = () => this.registerNotice(order.id)
    const templateId = CONFIG.notify && CONFIG.notify.pickupTemplateId
    if (!templateId) {
      // 模板未配置：不请求微信授权，只登记服务端意向（本地 Mock 逻辑）
      afterAuth()
      return
    }
    wx.requestSubscribeMessage({
      tmplIds: [templateId],
      complete: afterAuth
    })
  },

  registerNotice(orderId) {
    api.post('/wx/order/pickup-notify/subscribe', { orderId, requestId: 'mp-notice-' + orderId + '-' + Date.now() })
      .then((res) => {
        if (res.errno === 0) {
          const data = res.data || {}
          if (data.pickupState === 'READY') {
            // 备好先于登记完成：不显示已订阅，刷新即可看到可取餐状态
            this.markNotice(orderId, '')
            wx.showToast({ title: '餐已备好，可直接到店取餐', icon: 'none' })
            this.load(true)
            return
          }
          this.markNotice(orderId, 'SUBSCRIBED')
          wx.showToast({ title: '已订阅，备好后提醒你', icon: 'none' })
          return
        }
        this.markNotice(orderId, '')
        wx.showToast({ title: res.errmsg || '订阅未成功，可稍后重试', icon: 'none' })
      })
      .catch(() => {
        // 登记结果未知：回到未订阅态，重试登记不重复请求微信授权
        this.markNotice(orderId, '')
        wx.showToast({ title: '订阅未成功，可稍后重试', icon: 'none' })
      })
  },

  markNotice(orderId, state) {
    const index = this.data.orders.findIndex((item) => item.id === orderId)
    if (index >= 0) this.setData({ ['orders[' + index + '].noticeState']: state })
  }
})
