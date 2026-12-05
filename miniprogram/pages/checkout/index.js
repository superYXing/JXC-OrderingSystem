const { syncTheme } = require('../../utils/jxc-theme')
const api = require('../../utils/jxc-api')
const { apiBaseUrl } = require('../../config.js')
const { DEFAULT_STORE, getStore } = require('../../utils/jxc-stores')
const { localizePreviewMedia } = require('../../utils/jxc-media')

const PENDING_KEY = 'jxc.pendingSubmit'
const EXPLICIT_REJECTIONS = [401, 402, 501, 9020, 9021, 9022, 9024, 9031, 9032, 9033]

function money(fen) {
  return Number.isInteger(fen) ? (fen / 100).toFixed(2) : ''
}

Page({
  data: {
    fuwang: false,
    shop: getStore(DEFAULT_STORE),
    storeHint: '',
    mode: 'pickup',
    address: null,
    addressText: '',
    savedAddresses: [],
    addressIndex: 0,
    authorizingPhone: false,
    phone: '',
    message: '',
    lines: [],
    itemImages: {},
    goodsTotal: '',
    freight: '',
    bicycleDistance: '',
    deliveryPricingVisible: false,
    payable: '',
    loading: false,
    error: '',
    quoteHint: '',
    pending: false,
    submitting: false,
    submitted: false
  },

  onShow() {
    syncTheme(this, wx, { native: true, title: ['津乡厨', '确认订单'], classic: '#F2F2F7' })
  },

  onLoad(query) {
    const pending = wx.getStorageSync(PENDING_KEY)
    const hasPending = !!(pending && pending.submitKey)
    const shop = getStore(hasPending ? pending.storeCode : query.storeCode)
    const mode = (hasPending ? pending.mode : query.mode) === 'delivery' ? 'delivery' : 'pickup'
    this.setData({ shop, mode, pending: hasPending })
    if (!hasPending) return this.loadSavedContacts()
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

  showDeliveryPricing() {
    this.setData({ deliveryPricingVisible: true })
  },

  hideDeliveryPricing() {
    this.setData({ deliveryPricingVisible: false })
  },

  async loadSavedContacts() {
    this.setData({ loading: true })
    try {
      await api.ensureLogin()
      const response = await api.get('/wx/address/list')
      const addresses = response.errno === 0 && response.data && response.data.list
      if (this.unloaded) return
      const savedAddresses = Array.isArray(addresses) ? addresses.map(address => this.withAddressLabel(address)) : []
      const address = savedAddresses.find(item => item.isDefault) || savedAddresses[0]
      this.setData({ savedAddresses })
      if (address && !this.data.address) this.applyAddress(address, false)
      if (!this.data.phone && !this.phoneEdited) {
        const profile = await api.get('/wx/auth/info')
        const mobile = profile.errno === 0 && profile.data && profile.data.mobile
        if (!this.unloaded && !this.data.phone && !this.phoneEdited && /^1\d{10}$/.test(mobile || '')) {
          this.setData({ phone: mobile })
        }
      }
    } catch (_) {
      // 联系方式可手填，地址簿也可单独打开。
    }
    if (!this.unloaded) return this.loadCheckout()
  },

  withAddressLabel(address) {
    const regions = [address.province, address.city, address.county]
    const addressText = regions.filter((name, index) => name && regions.indexOf(name) === index)
      .concat(address.addressDetail || '').join('')
    return { ...address, addressText, pickerLabel: [address.name, address.tel, addressText].filter(Boolean).join(' · ') }
  },

  openAddressBook() {
    if (this.data.submitting || this.data.submitted) return
    wx.navigateTo({
      url: '/packages/address/pages/jxc-address/index?mode=select',
      events: { select: (address) => { if (address) this.selectAddress(address) } },
      fail: () => wx.showToast({ title: '打不开地址簿', icon: 'none' })
    })
  },

  onSavedAddressChange(e) {
    const address = this.data.savedAddresses[Number(e.detail.value)]
    if (address) return this.selectAddress(address)
  },

  applyAddress(value, replacePhone) {
    const address = this.withAddressLabel(value)
    const savedAddresses = this.data.savedAddresses.slice()
    let addressIndex = savedAddresses.findIndex(item => item.id === address.id)
    if (addressIndex === -1) addressIndex = savedAddresses.length
    savedAddresses[addressIndex] = address
    const updates = { address, addressText: address.addressText, addressIndex, savedAddresses }
    if ((!this.phoneEdited || replacePhone) && /^1\d{10}$/.test(address.tel || '')) {
      updates.phone = address.tel
      this.phoneEdited = false
    }
    this.setData(updates)
  },

  selectAddress(address) {
    if (this.data.submitting || this.data.submitted) return
    this.applyAddress(address, true)
    if (this.data.mode === 'delivery') return this.loadCheckout()
  },

  async onWechatPhone(e) {
    if (this.data.authorizingPhone || this.data.submitting || this.data.submitted) return
    const code = e.detail && e.detail.code
    if (!code) {
      wx.showToast({ title: '可手动输入手机号', icon: 'none' })
      return
    }
    this.setData({ authorizingPhone: true })
    try {
      const res = await api.post('/wx/auth/bindPhone', { code })
      const mobile = res.errno === 0 && res.data && res.data.mobile
      if (this.unloaded) return
      if (!/^1\d{10}$/.test(mobile || '')) throw new Error(res.errmsg || '微信手机号暂不可用')
      this.phoneEdited = true
      this.setData({ phone: mobile })
    } catch (error) {
      if (!this.unloaded) wx.showToast({ title: error.message || '请手动输入手机号', icon: 'none' })
    } finally {
      if (!this.unloaded) this.setData({ authorizingPhone: false })
    }
  },

  async onModeChange(e) {
    const mode = e.currentTarget.dataset.mode
    if (mode !== 'pickup' && mode !== 'delivery') return
    if (this.unloaded || this.data.pending || this.data.submitting || this.data.submitted || mode === this.data.mode) return
    this.setData({ mode })
    return this.loadCheckout()
  },

  async loadCheckout() {
    const seq = this.sequence = (this.sequence || 0) + 1
    const { address } = this.data
    const delivery = this.data.mode === 'delivery'
    const current = () => !this.unloaded && seq === this.sequence
    this.quote = null
    this.setData({ loading: true, error: '', quoteHint: '', storeHint: '', freight: '', bicycleDistance: '', payable: '' })
    const storeCode = this.data.shop.code
    const request = (mode, addressId) => api.get('/wx/order/checkout', { mode, storeCode, ...(addressId ? { addressId } : {}) })
    const read = async (mode, addressId) => {
      const res = await request(mode, addressId)
      if (res.errno !== 0) throw new Error(res.errmsg || '结算信息加载失败')
      return res.data
    }
    try {
      await api.ensureLogin()
      if (this.data.fuwang) this.loadItemImages(current)
      let preview = await read(delivery && address ? 'delivery' : 'pickup', delivery && address ? address.id : null)
      if (!current()) return
      this.showItems(preview)
      if (storeCode !== DEFAULT_STORE) {
        const availability = await api.get('/wx/order/stores')
        if (!current()) return
        if (availability.errno !== 0 || availability.data?.haibinPickupEnabled !== true) {
          this.setData({ storeHint: '海滨店暂未开放线上接单，可返回切换门店。' })
          return
        }
      }
      if (!delivery) {
        this.setData({ payable: money(preview.payableFen) })
        return
      }
      if (!address) return
      if (preview.needLocation) {
        this.setData({ quoteHint: '请在管理地址中为收货地址选择地图位置。' })
        return
      }
      if (preview.needQuote) {
        const res = await api.post('/wx/order/delivery/quote', {
          addressId: address.id,
          storeCode,
          cartIds: preview.lines.map((line) => line.cartId)
        })
        if (!current()) return
        if (res.errno !== 0) {
          this.setData({ quoteHint: res.errmsg || '配送报价暂不可用，请重试或改为到店自取。' })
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
        const meters = preview.distanceMeters
        const bicycleDistance = Number.isInteger(meters) && meters >= 0
          ? (meters < 1000 ? meters + ' 米' : meters / 1000 + ' 公里')
          : ''
        this.setData({ freight, payable, bicycleDistance })
      } else {
        this.setData({ quoteHint: '配送费待确认，请重新获取。' })
      }
    } catch (error) {
      if (current()) this.setData({ error: error.message || '结算信息加载失败，请重试' })
    } finally {
      if (current()) this.setData({ loading: false })
    }
  },

  async loadItemImages(current) {
    try {
      const res = await api.get('/wx/cart/index', {}, { noRelogin: true })
      if (res.errno !== 0 || !current()) return
      const images = Object.fromEntries((res.data?.cartList || []).flatMap(item => item.picUrl ? [[item.id, item.picUrl]] : []))
      const itemImages = await localizePreviewMedia(images, apiBaseUrl)
      if (current()) this.setData({ itemImages })
    } catch (_) {
      // 商品图不影响报价、地址校验或提交。
    }
  },

  onItemImageError(e) {
    const id = Number(e.currentTarget.dataset.id)
    if (this.data.itemImages[id]) this.setData({ itemImages: { ...this.data.itemImages, [id]: '' } })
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
    if (submitting) return
    if (submitted) return this.openPayment()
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
      storeCode: this.data.shop.code,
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
    try {
      if (getStore(command.storeCode).code !== DEFAULT_STORE) {
        // A rolled-back backend would ignore the field. Confirm it supports store routing before posting.
        const availability = await api.get('/wx/order/stores')
        if (availability.errno !== 0 || typeof availability.data?.haibinPickupEnabled !== 'boolean') {
          wx.showToast({ title: '暂无法确认门店接单状态', icon: 'none' })
          return
        }
      }
      wx.setStorageSync(PENDING_KEY, command)
      const res = await api.post('/wx/order/submit', command)
      const orderId = Number(res.data && res.data.orderId)
      const accepted = res.errno === 0 && Number.isInteger(orderId) && orderId > 0
      const stored = wx.getStorageSync(PENDING_KEY)
      if (stored && stored.submitKey === command.submitKey &&
          (accepted || EXPLICIT_REJECTIONS.includes(res.errno))) {
        wx.removeStorageSync(PENDING_KEY)
      }
      if (this.unloaded) return
      if (accepted) {
        this.orderId = orderId
        this.setData({ submitted: true, pending: false })
        this.openPayment()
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

  openPayment() {
    if (!this.orderId || this.openingPayment) return
    this.openingPayment = true
    wx.redirectTo({
      url: '/pages/order-detail/index?orderId=' + this.orderId + '&payment=1',
      complete: () => { this.openingPayment = false },
      fail: () => wx.showToast({ title: '支付页面打开失败，请重试', icon: 'none' })
    })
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
