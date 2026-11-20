const api = require('../../utils/jxc-api')
const { shop } = require('../../config.js')

const PENDING_KEY = 'jxc.pendingSubmit'
const EXPLICIT_REJECTIONS = [401, 402, 501, 9020, 9021, 9022, 9024, 9031, 9032, 9033]

function money(fen) {
  return Number.isInteger(fen) ? (fen / 100).toFixed(2) : ''
}

Page({
  data: {
    shop,
    mode: 'pickup',
    address: null,
    addressText: '',
    phone: '',
    message: '',
    lines: [],
    goodsTotal: '',
    freight: '',
    payable: '',
    loading: false,
    error: '',
    quoteHint: '',
    pending: false,
    submitting: false,
    submitted: false
  },

  onLoad(query) {
    const pending = wx.getStorageSync(PENDING_KEY)
    const hasPending = !!(pending && pending.submitKey)
    const mode = (hasPending ? pending.mode : query.mode) === 'delivery' ? 'delivery' : 'pickup'
    this.setData({ mode, pending: hasPending })
    if (!hasPending) this.loadCheckout()
  },

  onUnload() {
    this.unloaded = true
  },

  onPhone(e) {
    this.phoneEdited = true
    this.setData({ phone: e.detail.value })
  },

  onMessage(e) {
    this.setData({ message: e.detail.value })
  },

  showCancellationPolicy() {
    wx.showModal({
      title: '配送退款说明',
      content: '商家接单后，退款由店主处理。如已安排骑手，店主会先核对配送情况，再确认退款金额。',
      showCancel: false,
      confirmText: '知道了'
    })
  },

  openAddressBook() {
    if (this.data.submitting || this.data.submitted) return
    wx.navigateTo({
      url: '/packages/address/pages/jxc-address/index?mode=select',
      events: { select: (address) => { if (address) this.selectAddress(address) } },
      fail: () => wx.showToast({ title: '打不开地址簿', icon: 'none' })
    })
  },

  selectAddress(address) {
    const regions = [address.province, address.city, address.county]
    const addressText = regions.filter((name, index) => name && regions.indexOf(name) === index)
      .concat(address.addressDetail || '').join('')
    this.setData({ address, addressText, phone: this.phoneEdited ? this.data.phone : (address.tel || '') })
    return this.loadCheckout()
  },

  async loadCheckout() {
    const seq = this.sequence = (this.sequence || 0) + 1
    const { address } = this.data
    const delivery = this.data.mode === 'delivery'
    const current = () => !this.unloaded && seq === this.sequence
    this.quote = null
    this.setData({ loading: true, error: '', quoteHint: '', freight: '', payable: '' })
    const request = (mode, addressId) => api.get('/wx/order/checkout', addressId ? { mode, addressId } : { mode })
    const read = async (mode, addressId) => {
      const res = await request(mode, addressId)
      if (res.errno !== 0) throw new Error(res.errmsg || '结算信息加载失败')
      return res.data
    }
    try {
      await api.ensureLogin()
      let preview = await read(delivery && address ? 'delivery' : 'pickup', address && address.id)
      if (!current()) return
      this.showItems(preview)
      if (!delivery) {
        this.setData({ payable: money(preview.payableFen) })
        return
      }
      if (!address) return
      if (preview.needQuote || preview.needLocation) {
        const res = await api.post('/wx/order/delivery/quote', {
          addressId: address.id,
          cartIds: preview.lines.map((line) => line.cartId)
        })
        if (!current()) return
        if (res.errno !== 0) {
          let quoteHint = res.errmsg || '获取配送费失败'
          if (res.errno === 9033) quoteHint = '跑腿配送暂不可用，可返回改选到店自取。'
          if (res.errno === 9031) quoteHint = '当前无法获取配送费，请稍后重试。'
          this.setData({ quoteHint })
          return
        }
        // 重新读服务端结算视图，校验地址和购物车仍匹配，并使用服务端应付金额。
        preview = await read('delivery', address.id)
        if (!current()) return
        this.showItems(preview)
      }
      const freight = money(preview.freightFen)
      const payable = money(preview.payableFen)
      if (preview.quoteId && freight && payable) {
        this.quote = { id: preview.quoteId, expiresAt: preview.quoteExpiresAt }
        this.setData({ freight, payable })
      } else {
        this.setData({ quoteHint: '配送费待确认，请重新获取。' })
      }
    } catch (error) {
      if (current()) this.setData({ error: error.message || '结算信息加载失败，请重试' })
    } finally {
      if (current()) this.setData({ loading: false })
    }
  },

  showItems(preview) {
    const lines = preview.lines.map((line) => ({
      cartId: line.cartId,
      name: line.goodsName,
      spec: Array.isArray(line.specifications) ? line.specifications.join(' / ') : (line.specifications || ''),
      number: line.number,
      price: money(line.priceFen),
      amount: money(line.amountFen)
    }))
    this.setData({ lines, goodsTotal: money(preview.goodsTotalFen) })
  },

  submit() {
    const { submitting, submitted, loading, error, lines, payable, address, mode } = this.data
    if (submitting || submitted) return
    const pending = wx.getStorageSync(PENDING_KEY)
    if (pending && pending.submitKey) return this.sendOrder(pending)
    if (this.data.pending) {
      this.setData({ pending: false })
      return this.loadCheckout()
    }
    if (loading || error || !lines.length || !payable) return
    const contactPhone = this.data.phone.trim()
    if (!/^1\d{10}$/.test(contactPhone)) {
      wx.showToast({ title: '请输入正确的手机号', icon: 'none' })
      return
    }
    const command = {
      submitKey: 'mp' + Date.now() + Math.floor(Math.random() * 1000),
      mode,
      contactPhone,
      message: this.data.message.trim(),
      cartIds: lines.map((line) => line.cartId)
    }
    if (mode === 'delivery') {
      if (!address || !this.quote) return
      if (Date.parse(this.quote.expiresAt) <= Date.now()) {
        wx.showToast({ title: '配送报价已过期，请核对新报价', icon: 'none' })
        return this.loadCheckout()
      }
      command.addressId = address.id
      command.quoteId = this.quote.id
    }
    return this.sendOrder(command)
  },

  async sendOrder(command) {
    this.setData({ submitting: true })
    wx.setStorageSync(PENDING_KEY, command)
    try {
      const res = await api.post('/wx/order/submit', command)
      const stored = wx.getStorageSync(PENDING_KEY)
      if (stored && stored.submitKey === command.submitKey &&
          (res.errno === 0 || EXPLICIT_REJECTIONS.includes(res.errno))) {
        wx.removeStorageSync(PENDING_KEY)
      }
      if (this.unloaded) return
      if (res.errno === 0) {
        this.setData({ submitted: true, pending: false })
        wx.showModal({
          title: '订单已提交，待付款',
          content: '订单号 ' + ((res.data && res.data.orderSn) || '') + '\n请到订单页查看付款状态。',
          showCancel: false,
          confirmText: '查看订单',
          success: () => wx.switchTab({ url: '/pages/orders/index' })
        })
      } else if (EXPLICIT_REJECTIONS.includes(res.errno)) {
        this.setData({ pending: false })
        wx.showToast({ title: res.errmsg || '下单失败', icon: 'none' })
        if (!this.unloaded) this.loadCheckout()
      } else {
        this.showUnknown()
      }
    } catch (error) {
      this.showUnknown()
    } finally {
      if (!this.unloaded) this.setData({ submitting: false })
    }
  },

  showUnknown() {
    if (this.unloaded) return
    this.setData({ pending: true })
    wx.showModal({
      title: '提交结果待确认',
      content: '服务端可能已经建单。点「恢复订单结果」可使用原请求查询，也可以到订单页查看。',
      showCancel: false,
      confirmText: '知道了'
    })
  }
})
