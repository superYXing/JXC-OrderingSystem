const api = require('../../utils/jxc-api')
const CONFIG = require('../../config.js')

const STATUS_TEXT = {
  NORMAL: '普通会员',
  ACTIVE: '有效会员',
  DISABLED: '已停用',
  EXPIRED: '已到期'
}

/** 会员卡右侧提示语：不同状态下点击后的动作不同。 */
const ACTION_TEXT = {
  NORMAL: '会员激活',
  ACTIVE: '已享 88 折',
  DISABLED: '联系店家',
  EXPIRED: '联系店家'
}

Page({
  data: {
    shop: CONFIG.shop,
    loaded: false,
    needLogin: false,
    error: '',
    status: 'NORMAL',
    statusText: '普通会员',
    actionText: '会员激活',
    member: false,
    discountRate: '',
    expiresOn: '',
    nickname: '微信用户',
    modalVisible: false,
    code: '',
    codeError: '',
    submitting: false
  },

  onShow() {
    wx.nextTick(() => this.loadProfile())
  },

  loadProfile() {
    api.get('/wx/member/profile')
      .then((res) => {
        if (res.errno === 501) {
          this.setData({
            error: '',
            loaded: true,
            needLogin: true,
            status: 'NORMAL',
            statusText: '未登录',
            actionText: '登录后查看',
            member: false,
            discountRate: '',
            expiresOn: ''
          })
          return
        }
        if (res.errno !== 0) {
          this.setData({ loaded: true, error: res.errmsg || '会员信息加载失败' })
          return
        }
        const p = res.data || {}
        const status = p.status || 'NORMAL'
        this.setData({
          loaded: true,
          needLogin: false,
          error: '',
          status,
          statusText: STATUS_TEXT[status] || '会员状态未知',
          actionText: ACTION_TEXT[status] || '会员激活',
          member: !!p.member,
          discountRate: p.discountRate ? String(p.discountRate) : '',
          expiresOn: p.expiresOn || ''
        })
      })
      .catch(() => {
        this.setData({ loaded: true, error: '连不上后端，请确认服务已启动' })
      })
  },

  // ------------------------------------------------------------------ 会员激活弹窗

  openActivate() {
    if (this.data.member) {
      wx.showToast({ title: '已是会员，无需重复激活', icon: 'none' })
      return
    }
    if (this.data.needLogin) {
      wx.showToast({ title: '请先在小程序内登录', icon: 'none' })
      return
    }
    if (this.data.status === 'DISABLED' || this.data.status === 'EXPIRED') {
      wx.showModal({
        title: '无法自助恢复',
        content: '会员已停用或已到期，请联系店家处理',
        showCancel: false
      })
      return
    }
    this.setData({ modalVisible: true, code: '', codeError: '' })
  },

  closeActivate() {
    this.setData({ modalVisible: false, submitting: false })
  },

  onCodeInput(e) {
    // Vant field 的 change 事件 detail 直接是输入值；原生 input 才是 { value }
    const detail = e.detail
    const value = typeof detail === 'string' ? detail : ((detail && detail.value) || '')
    this.setData({ code: value, codeError: '' })
  },

  activate() {
    const code = (this.data.code || '').trim()
    if (!code) {
      this.setData({ codeError: '请输入激活码' })
      return
    }
    if (this.data.submitting) return

    this.setData({ submitting: true })
    const requestId = 'mini-' + Date.now() + '-' + Math.floor(Math.random() * 100000)
    api.post('/wx/member/activate', { activationCode: code, requestId })
      .then((res) => {
        this.setData({ submitting: false })
        if (res.errno === 0) {
          this.setData({ modalVisible: false })
          wx.showToast({ title: '会员已开通', icon: 'success' })
          this.loadProfile()
          return
        }
        if (res.errno === 9001) {
          this.setData({ codeError: '会员已停用或已到期，请联系店家' })
          return
        }
        if (res.errno === 9002) {
          this.setData({ codeError: '激活码不正确' })
          return
        }
        if (res.errno === 501) {
          this.setData({ codeError: '请先在小程序内登录' })
          return
        }
        this.setData({ codeError: res.errmsg || '激活失败' })
      })
      .catch(() => {
        this.setData({ submitting: false, codeError: '连不上后端' })
      })
  },

  // ------------------------------------------------------------------ 功能入口

  onAddress() {
    wx.navigateTo({ url: '/packages/address/pages/jxc-address/index' })
  },

  onOrders() {
    wx.switchTab({ url: '/pages/orders/index' })
  },

  onService() {
    wx.showModal({
      title: '联系门店',
      content: CONFIG.shop.name + '\n' + CONFIG.shop.address + '\n营业 ' + CONFIG.shop.hours,
      showCancel: false,
      confirmText: '知道了'
    })
  }
})
