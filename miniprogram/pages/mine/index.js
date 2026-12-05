const { syncTheme } = require('../../utils/jxc-theme')
const api = require('../../utils/jxc-api')
const { localizePreviewMedia } = require('../../utils/jxc-media')

const DEFAULT_NICKNAME = '微信用户'
const MAX_AVATAR_BYTES = 512 * 1024

const STATUS_TEXT = {
  NORMAL: '会员权益待同步',
  ACTIVE: '有效会员',
  DISABLED: '已停用',
  EXPIRED: '已到期'
}

Page({
  data: {
    fuwang: false,
    error: '',
    statusText: '正在加载会员信息',
    member: false,
    expiresOn: '',
    nickname: DEFAULT_NICKNAME,
    avatarUrl: '',
    draftAvatar: '',
    editingProfile: false,
    savingProfile: false,
    profileError: ''
  },

  onShow() {
    syncTheme(this, wx, { tab: true, native: true, lightNavigation: true, title: ['我的', '个人中心'], classic: '#F7F7F7' })
    this.loadProfile()
    this.loadIdentity()
  },

  loadProfile() {
    return api.get('/wx/member/profile')
      .then((res) => {
        if (res.errno === 501) {
          this.setData({
            error: '',
            statusText: '未登录',
            member: false,
            expiresOn: ''
          })
          return
        }
        if (res.errno !== 0) {
          this.setData({ error: res.errmsg || '会员信息加载失败' })
          return
        }
        const p = res.data || {}
        const status = p.status || 'NORMAL'
        this.setData({
          error: '',
          statusText: STATUS_TEXT[status] || '会员状态未知',
          member: !!p.member,
          expiresOn: p.expiresOn || ''
        })
      })
      .catch(() => {
        this.setData({ error: '连不上后端，请确认服务已启动' })
      })
  },

  async loadIdentity() {
    const revision = this.profileRevision
    try {
      const res = await api.get('/wx/user/profile')
      if (res.errno === 0 && this.profileRevision === revision) this.showIdentity(res.data)
    } catch (_) {
      // A network error must not prevent access to orders or addresses.
    }
  },

  showIdentity(profile) {
    const avatarUrl = profile.avatarUrl || ''
    this.setData({ nickname: profile.nickName || DEFAULT_NICKNAME, avatarUrl })
    if (avatarUrl) {
      localizePreviewMedia(avatarUrl, api.baseUrl()).then(path => {
        if (this.data.avatarUrl === avatarUrl && path) this.setData({ avatarUrl: path })
      }).catch(() => {})
    }
  },

  openProfileEditor() {
    this.setData({ editingProfile: true, draftAvatar: '', profileError: '' })
  },

  closeProfileEditor() {
    if (!this.data.savingProfile) this.setData({ editingProfile: false, draftAvatar: '', profileError: '' })
  },

  onChooseAvatar(event) {
    const avatar = event.detail.avatarUrl
    if (avatar) this.setData({ draftAvatar: avatar, profileError: '' })
  },

  async saveIdentity(event) {
    if (this.data.savingProfile) return
    const nickName = String(event.detail.value.nickname || '').trim()
    if (!nickName) {
      this.setData({ profileError: '请选择或填写昵称' })
      return
    }

    this.setData({ savingProfile: true, profileError: '' })
    try {
      const data = { nickName }
      if (this.data.draftAvatar) {
        const fs = wx.getFileSystemManager()
        const path = this.data.draftAvatar
        if (fs.statSync(path).size > MAX_AVATAR_BYTES) {
          throw new Error('头像超过 512 KB，请选择较小的图片')
        }
        data.avatarBase64 = await new Promise((resolve, reject) => {
          fs.readFile({ filePath: path, encoding: 'base64',
            success: result => resolve(result.data), fail: reject })
        })
      }
      const res = await api.post('/wx/user/profile', data)
      if (res.errno !== 0) throw new Error(res.errmsg || '保存失败')
      this.profileRevision = (this.profileRevision || 0) + 1
      this.showIdentity(res.data)
      this.setData({ editingProfile: false, draftAvatar: '' })
      wx.showToast({ title: '已保存', icon: 'success' })
    } catch (error) {
      this.setData({ profileError: error.message || '保存失败，请重试' })
    } finally {
      this.setData({ savingProfile: false })
    }
  },

  onAvatarError(event) {
    if (this.data.avatarUrl === event.currentTarget.dataset.url) this.setData({ avatarUrl: '' })
  },

  // ------------------------------------------------------------------ 功能入口

  onAddress() {
    wx.navigateTo({ url: '/packages/address/pages/jxc-address/index' })
  },

  onOrders() {
    wx.switchTab({ url: '/pages/orders/index' })
  },

  onService() {
    wx.navigateTo({ url: '/pages/service/index' })
  }
})
