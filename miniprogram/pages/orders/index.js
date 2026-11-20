const api = require('../../utils/jxc-api')
const CONFIG = require('../../config.js')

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
Page({
  data: {
    tabs: [
      { id: 'all', label: '全部' },
      { id: 'pickup', label: '到店自取' },
      { id: 'delivery', label: '跑腿配送' }
    ],
    activeTab: 'all',
    orders: [],
    loading: true,
    error: '',
    needLogin: false,
    page: 1,
    finished: false,
    canceling: false
  },

  retryLoad() { this.load(true) },

  onShow() {
    wx.nextTick(() => this.load(true))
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
    const query = { showType: 0, page, limit: 10 }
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
          return {
            id: o.id,
            orderSn: o.orderSn || String(o.id),
            statusText: o.orderStatusText || '处理中',
            unpaid: o.orderStatusText === '未付款',
            payDeadlineText: unpaidDeadlineText(o),
            pickupState: o.pickupState || '',
            pickupCode: o.pickupCode || '',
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
              name: g.goodsName,
              number: g.number,
              spec: g.specifications || '',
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

  switchTab(e) {
    const tab = this.data.tabs[e.currentTarget.dataset.index]
    if (!tab || tab.id === this.data.activeTab) return
    this.setData({ activeTab: tab.id, orders: [], page: 1, finished: false })
    return this.load(true)
  },

  goMenu() {
    wx.switchTab({ url: '/pages/menu/index' })
  },

  onPay(e) {
    const order = this.data.orders[e.currentTarget.dataset.index]
    if (!order || order.paying) return
    const setPaying = (paying) => {
      const index = this.data.orders.findIndex((item) => item.id === order.id)
      if (index >= 0) this.setData({ ['orders[' + index + '].paying']: paying })
    }
    setPaying(true)
    api.post('/wx/order/pay/intent', { orderId: order.id })
      .then((intent) => {
        if (intent.errno !== 0) {
          wx.showToast({ title: intent.errmsg || '发起支付失败', icon: 'none' })
          setPaying(false)
          this.load(true)
          return
        }
        const { paySn, wechatPayment } = intent.data
        if (wechatPayment) {
          return new Promise((resolve) => {
            wx.requestPayment({
              ...wechatPayment,
              complete: resolve
            })
          }).then(() => api.post('/wx/order/pay/status', { paySn }))
            .then((result) => {
              setPaying(false)
              const success = result.errno === 0 && result.data.status === 'SUCCESS'
              wx.showToast({ title: success ? '付款已确认' : '请查看订单付款状态', icon: 'none' })
              this.load(true)
            })
        }
        return api.post('/wx/order/pay/confirm', {
          paySn,
          requestId: 'mp-pay-' + order.id
        }).then((paid) => {
          setPaying(false)
          if (paid.errno === 0) {
            wx.showToast({ title: '付款成功', icon: 'success' })
            this.load(true)
            return
          }
          wx.showToast({ title: paid.errmsg || '付款未成功', icon: 'none' })
          this.load(true)
        })
      })
      .catch(() => {
        setPaying(false)
        // 回包丢失：金额与单号都在服务端，按下单页状态为准，重试不会重复扣款
        wx.showModal({
          title: '支付结果未知',
          content: '网络中断，付款结果还没确认。下拉刷新后以订单显示的状态为准；再次点「去支付」会沿用同一笔支付请求。',
          showCancel: false,
          confirmText: '知道了'
        })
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
      title: '取消订单',
      content: copy[order.cancelMode] || '确定取消该订单？',
      confirmText: '确认取消',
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
