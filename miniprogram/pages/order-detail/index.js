const { syncTheme } = require('../../utils/jxc-theme')
const api = require('../../utils/jxc-api')
const { contactShop, confirmFulfillment } = require('../../utils/jxc-order-actions')
const { getStore, DEFAULT_STORE, openStoreMap } = require('../../utils/jxc-stores')
const { localizePreviewMedia } = require('../../utils/jxc-media')
const { reorderOrder } = require('../../utils/jxc-reorder')

const PLACEHOLDER = '/images/goods-placeholder.png'
const REFUND_NOTES = {
  REVIEW_PENDING: '退款申请待商家审核',
  REFUNDING: '退款处理中，退款到账时间以支付渠道为准',
  REFUNDED: '退款已原路退回',
  REFUND_ERROR: '退款遇到异常，请联系商家'
}

function money(value) {
  return Number(value || 0).toFixed(2)
}

function orderView(info, goods) {
  const shop = getStore(info.storeCode)
  const shopName = shop.code === DEFAULT_STORE ? shop.name : shop.branchName
  const status = info.orderStatusText || '订单处理中'
  const completed = /^(已收货(?:\(系统\))?|已完成)$/.test(status)
  const pickup = info.fulfillmentMode === 'PICKUP' || !!info.pickupState
  const delivery = info.fulfillmentMode === 'DELIVERY'
  const lines = goods.map(item => ({
    id: item.id,
    name: item.goodsName,
    image: item.picUrl || PLACEHOLDER,
    spec: Array.isArray(item.specifications) ? item.specifications.join(' / ') : '',
    quantity: item.number,
    price: money(item.price)
  }))
  const unpaid = !!(info.handleOption && info.handleOption.pay) || status === '未付款'
  const payDeadline = Date.parse(info.payDeadline || '')
  const created = /^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})/.exec(info.addTime || '')
  return {
    status: unpaid ? '待付款' : (completed ? '已完成' : status),
    unpaid,
    paid: info.paid === true,
    payDeadline: Number.isFinite(payDeadline) ? payDeadline : 0,
    note: REFUND_NOTES[info.refundState] || (
      completed ? '感谢光顾津乡厨，下次见！' :
      info.pickupState === 'READY' && info.showPickupCode ? '到店后向店员出示取餐码' : ''
    ),
    orderSn: info.orderSn || '',
    createdAt: created ? created[1] + ' ' + created[2] : '',
    shopName,
    storeCode: shop.code,
    shopHours: shop.hours,
    destinationName: delivery ? info.consignee || '收货地址' : shopName,
    destinationAddress: delivery ? info.address : shop.address,
    modeLabel: delivery ? '跑腿配送' : (pickup ? '到店自取' : ''),
    canContactShop: !!info.canContactShop,
    canConfirmPickup: !!info.canConfirmPickup && !info.pickupPaused,
    canConfirmDelivery: !!info.canConfirmDelivery,
    pickupCode: info.showPickupCode && /^\d{6}$/.test(info.pickupCode || '') ? info.pickupCode : '',
    pickupHint: info.pickupPaused ? '待审核期间暂不可核销'
      : (info.pickupState === 'READY' ? '' : ''),
    mobile: info.mobile || '',
    message: info.message || '',
    lines,
    quantity: lines.reduce((sum, line) => sum + Number(line.quantity || 0), 0),
    goodsTotal: money(info.goodsPrice),
    showFreight: delivery || Number(info.freightPrice) > 0,
    freight: money(info.freightPrice),
    coupon: Number(info.couponPrice) > 0 ? money(info.couponPrice) : '',
    total: money(info.actualPrice),
    totalLabel: unpaid ? '应付' : (info.paid ? '实付' : '订单金额')
  }
}

Page({
  data: {
    fuwang: false,
    order: null, loading: true, error: '', reordering: false,
    countdown: '', expired: false, paying: false, canceling: false, checkingPayment: false, confirming: false
  },

  syncDetailTitle(order) {
    if (this.data.fuwang && typeof wx.setNavigationBarColor === 'function') {
      const unpaid = !!(order && order.unpaid)
      wx.setNavigationBarColor({
        frontColor: unpaid ? '#ffffff' : '#000000',
        backgroundColor: unpaid ? '#941b11' : '#faf5eb'
      })
    }
  },

  onLoad(query) {
    this.returnAfterPayment = query.payment === '1'
    const id = String(query.orderId || '')
    if (/^[1-9]\d*$/.test(id) && Number(id) <= 2147483647) this.orderId = Number(id)
  },

  onShow() {
    syncTheme(this, wx, { native: true, classic: '#F8E8DA' })
    this.syncDetailTitle(this.data.order)
    this.visible = true
    clearInterval(this.timer)
    if (this.paymentConfirmed) {
      this.finishPayment()
      return
    }
    this.updateCountdown(this.data.order)
    this.timer = setInterval(() => this.tick(), 1000)
    if (!this.data.paying) this.load()
  },

  onHide() {
    this.visible = false
    clearInterval(this.timer)
  },

  onUnload() {
    this.onHide()
    this.requestId = (this.requestId || 0) + 1
    this.unloaded = true
  },

  async load() {
    await this.refreshOrder(true)
  },

  async refreshOrder(full = false) {
    if (!this.orderId) {
      this.setData({ loading: false, error: '找不到这笔订单' })
      return
    }
    const requestId = this.requestId = (this.requestId || 0) + 1
    if (full) this.setData({ loading: true, error: '' })
    try {
      const res = await api.get('/wx/order/detail', { orderId: this.orderId })
      if (requestId !== this.requestId) return
      if (res.errno !== 0 || !res.data || !res.data.orderInfo) {
        throw new Error(res.errmsg || '找不到这笔订单')
      }
      const order = orderView(res.data.orderInfo, res.data.orderGoods || [])
      this.syncDetailTitle(order)
      if (!order.unpaid) this.clearPaymentCheck()
      this.setData({ order, error: '' })
      this.updateCountdown(order)
      if (order.paid && this.returnAfterPayment) this.finishPayment()
    } catch (error) {
      if (requestId === this.requestId && full && !this.data.order) {
        this.setData({ error: error.message || '订单详情加载失败' })
      }
    } finally {
      if (requestId === this.requestId) this.setData({ loading: false })
    }
  },

  updateCountdown(order) {
    const seconds = order && order.unpaid && order.payDeadline
      ? Math.max(0, Math.ceil((order.payDeadline - Date.now()) / 1000)) : null
    const minutes = seconds === null ? '' : String(Math.floor(seconds / 60))
    const remainder = seconds === null ? '' : String(seconds % 60).padStart(2, '0')
    const countdown = seconds === null ? '' : (this.data.fuwang
      ? minutes.padStart(2, '0') + ':' + remainder
      : minutes + '分' + remainder + '秒')
    const expired = seconds === 0
    if (countdown !== this.data.countdown || expired !== this.data.expired) this.setData({ countdown, expired })
  },

  tick() {
    const { order, paying, canceling } = this.data
    this.updateCountdown(order)
    if (!order || !order.unpaid || paying || canceling || this.polling || this.data.loading) return
    if ((!this.data.expired && !this.verifyingPaySn) || Date.now() < (this.nextCheckAt || 0)) return
    this.nextCheckAt = Date.now() + 5000
    this.polling = true
    const check = this.verifyingPaySn ? this.checkWechatPayment() : this.refreshOrder()
    check.catch(() => this.refreshOrder()).finally(() => { this.polling = false })
  },

  clearPaymentCheck() {
    this.verifyingPaySn = null
    if (this.data.checkingPayment) this.setData({ checkingPayment: false })
  },

  finishPayment() {
    if (this.unloaded || this.switching) return
    this.paymentConfirmed = true
    if (!this.visible) return
    this.switching = true
    this.clearPaymentCheck()
    wx.switchTab({
      url: '/pages/orders/index',
      fail: () => {
        this.switching = false
        this.paymentConfirmed = false
        this.returnAfterPayment = false
        this.refreshOrder()
        wx.showToast({ title: '已付款，请打开订单页查看', icon: 'none' })
      }
    })
  },

  async checkWechatPayment() {
    const res = await api.post('/wx/order/pay/status', { paySn: this.verifyingPaySn })
    if (this.unloaded) return
    const status = res.errno === 0 && res.data && res.data.status
    if (status === 'SUCCESS') {
      this.finishPayment()
    } else if (!status || status === 'CLOSED' || status === 'REFUND_PENDING' || this.data.expired) {
      await this.refreshOrder()
    }
    return status
  },

  async onPay() {
    const { order, paying, canceling, expired } = this.data
    if (!order || !order.unpaid || paying || canceling || this.polling || this.verifyingPaySn || this.paymentConfirmed ||
        expired || (order.payDeadline && Date.now() >= order.payDeadline)) return
    this.returnAfterPayment = true
    this.setData({ paying: true })
    try {
      const intent = await api.post('/wx/order/pay/intent', { orderId: this.orderId })
      if (this.unloaded) return
      if (intent.errno !== 0 || !intent.data || !intent.data.paySn) {
        throw new Error(intent.errmsg || '发起支付失败')
      }
      const { paySn, wechatPayment } = intent.data
      if (!wechatPayment) {
        const result = await api.post('/wx/order/pay/confirm', { paySn, requestId: 'mp-pay-' + this.orderId })
        if (this.unloaded) return
        if (result.errno === 0 && result.data && result.data.status === 'SUCCESS') {
          this.finishPayment()
          return
        }
        throw new Error(result.errmsg || '付款结果待确认，请查看订单状态')
      }
      const outcome = await new Promise(resolve => {
        wx.requestPayment(Object.assign({}, wechatPayment, {
          success: () => resolve('success'),
          fail: error => resolve(/cancel/i.test(error.errMsg || '') ? 'cancel' : 'fail')
        }))
      })
      if (this.unloaded || outcome === 'cancel') return
      this.verifyingPaySn = paySn
      this.setData({ checkingPayment: true })
      const status = await this.checkWechatPayment()
      if (outcome === 'fail' && status === 'WAIT_PAY') {
        this.clearPaymentCheck()
        wx.showToast({ title: '付款未完成，可重新支付', icon: 'none' })
      }
    } catch (error) {
      if (!this.unloaded) {
        wx.showToast({ title: error.message || '支付结果待确认，请查看订单状态', icon: 'none' })
        await this.refreshOrder()
      }
    } finally {
      if (!this.unloaded) {
        this.nextCheckAt = Date.now() + 5000
        this.setData({ paying: false })
        this.updateCountdown(this.data.order)
      }
    }
  },

  openStoreLocation() {
    openStoreMap(wx, getStore(this.data.order?.storeCode))
  },

  onContactShop() {
    if (this.data.order?.canContactShop) contactShop(wx, getStore(this.data.order.storeCode).phone)
  },

  onConfirmFulfillment() {
    const order = this.data.order
    if (!order || this.data.confirming || (!order.canConfirmPickup && !order.canConfirmDelivery)) return
    confirmFulfillment(wx, api, this.orderId, order.canConfirmDelivery, () => {
      if (this.unloaded || this.data.confirming || this.data.order !== order) return false
      this.setData({ confirming: true })
      return true
    }, () => {
      if (this.unloaded) return
      this.setData({ confirming: false })
      this.refreshOrder()
    })
  },

  onCancel() {
    if (this.data.paying || this.data.canceling || this.data.checkingPayment || this.data.expired) return
    wx.showModal({
      title: '取消订单',
      content: '取消后这笔订单将关闭，确定取消吗？',
      confirmText: '确认取消',
      success: ({ confirm }) => { if (confirm) this.cancelUnpaid() }
    })
  },

  async cancelUnpaid() {
    if (!this.data.order || !this.data.order.unpaid || this.data.canceling ||
        this.data.paying || this.data.checkingPayment || this.data.expired) return
    this.setData({ canceling: true })
    const key = 'jxc.cancelReq.' + this.orderId
    const requestId = wx.getStorageSync(key) || 'mp-cancel-' + this.orderId + '-' + Date.now()
    wx.setStorageSync(key, requestId)
    try {
      const result = await api.post('/wx/order/cancel', {
        orderId: this.orderId, requestId, reason: '用户取消', unpaidOnly: true
      })
      if (this.unloaded) return
      wx.removeStorageSync(key)
      if (result.errno !== 0) throw new Error(result.errmsg || '取消订单失败')
      const canceled = result.data && result.data.action === 'CANCELLED_UNPAID'
      wx.showToast({ title: canceled ? '订单已取消' : '付款状态待确认，请稍后查看', icon: 'none' })
    } catch (error) {
      if (!this.unloaded) wx.showToast({ title: error.message || '取消结果待确认，请稍后查看', icon: 'none' })
    } finally {
      if (!this.unloaded) {
        await this.refreshOrder()
        if (!this.unloaded) this.setData({ canceling: false })
      }
    }
  },

  async onImageError(e) {
    const index = Number(e.currentTarget.dataset.index)
    const line = this.data.order && this.data.order.lines[index]
    if (!line || line.image === PLACEHOLDER) return
    const requestId = this.requestId
    const local = await localizePreviewMedia(line.image, api.baseUrl()).catch(() => line.image)
    if (requestId === this.requestId && this.data.order?.lines[index]?.image === line.image) {
      this.setData({ ['order.lines[' + index + '].image']: local !== line.image ? local : PLACEHOLDER })
    }
  },

  copyOrder() {
    const order = this.data.order
    if (order && order.orderSn) wx.setClipboardData({ data: order.orderSn })
  },

  async onReorder() {
    const order = this.data.order
    if (this.data.reordering || !order || !order.lines.length) return
    this.setData({ reordering: true })
    try {
      await reorderOrder(api, this.orderId)
    } catch (error) {
      if (!this.unloaded) wx.showToast({ title: error.message || '重新加购失败', icon: 'none' })
    } finally {
      if (!this.unloaded) this.setData({ reordering: false })
    }
  }
})
