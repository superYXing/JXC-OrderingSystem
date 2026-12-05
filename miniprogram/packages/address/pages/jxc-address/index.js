const { syncTheme } = require('../../../../utils/jxc-theme')
const api = require('../../../../utils/jxc-api')
const parseHelper = require('../../libs/jxc-address-parse')
const { fromLocation } = require('../../libs/jxc-map-address')
let createParser = null
try {
  // M3：SDK 在分包内，加载失败不阻塞页面，只降级为手填（Q6 方案 A）
  createParser = require('../../libs/smart-parse/index.js').createParser
} catch (error) {
  createParser = null
}

const blank = () => ({
  name: '', tel: '', province: '', city: '', county: '', areaCode: '',
  addressDetail: '', isDefault: false,
  locationName: '', locationAddress: '', latitude: null, longitude: null
})

function requireSuccess(response) {
  if (response.errno !== 0) throw new Error(response.errmsg || '操作失败')
  return response.data
}

Page({
  data: {
    fuwang: false,
    addresses: [], form: null, loading: false, error: false, saving: false,
    // 结算进来时为 select：点地址即选中并返回，仍然可以新增/编辑/删除
    mode: 'manage',
    // 字段级校验提示：显示在对应字段旁，不再用一条笼统的 Toast
    errors: {},
    // M3 智能粘贴
    pasteText: '', parsing: false, candidates: [], candidateVisible: false,
    // M2 地图选址
    locationDirty: false
  },
  onLoad(query) {
    const mode = query && query.mode === 'select' ? 'select' : 'manage'
    this.setData({ mode })
    if (mode === 'select' && wx.setNavigationBarTitle) {
      wx.setNavigationBarTitle({ title: '选择收货地址' })
    }
  },
  onShow() {
    syncTheme(this, wx, { native: true, lightNavigation: true })
    this.load()
  },
  async load() {
    this.setData({ loading: true, error: false })
    try {
      const data = requireSuccess(await api.get('/wx/address/list'))
      const addresses = data.list.map(item => ({
        ...item,
        maskedTel: String(item.tel || '').replace(/^(\d{3})\d{4}(\d{4})$/, '$1****$2')
      }))
      this.setData({ addresses })
    } catch {
      this.setData({ error: true })
    } finally {
      this.setData({ loading: false })
    }
  },
  add() { this.setData({ form: blank(), errors: {}, pasteText: '', candidates: [], candidateVisible: false, locationDirty: false }) },
  importWechatAddress() {
    if (this.data.saving || this.importingAddress) return
    if (typeof wx.chooseAddress !== 'function') {
      wx.showToast({ title: '微信地址暂不可用，可手动新增', icon: 'none' })
      return
    }
    this.importingAddress = true
    wx.chooseAddress({
      success: (res) => {
        const prefix = [res.provinceName, res.cityName, res.countyName]
          .filter((item, index, values) => item && values.indexOf(item) === index).join('')
        const street = String(res.streetName || '').trim()
        const detail = String(res.detailInfoNew || res.detailInfo || '').trim()
        const fullDetail = street && !detail.startsWith(street) ? street + detail : detail
        const district = fromLocation({ address: prefix + fullDetail })
        this.add()
        this.setData({ form: Object.assign(blank(), district, {
          name: String(res.userName || '').trim().slice(0, 32),
          tel: String(res.telNumber || '').replace(/^\+?86[\s-]*/, '').replace(/[\s-]/g, ''),
          addressDetail: (district.areaCode ? district.addressDetail : fullDetail).slice(0, 127)
        }) })
      },
      fail: (err) => {
        if (!/cancel/i.test(err && err.errMsg || '')) {
          wx.showToast({ title: '无法导入，可手动新增地址', icon: 'none' })
        }
      },
      complete: () => { this.importingAddress = false }
    })
  },
  edit(e) {
    const item = this.data.addresses[e.currentTarget.dataset.index]
    this.setData({
      form: Object.assign(blank(), item, {
        latitude: item.latitude == null ? null : Number(item.latitude),
        longitude: item.longitude == null ? null : Number(item.longitude)
      }),
      errors: {}, pasteText: '', candidates: [], candidateVisible: false, locationDirty: false
    })
  },
  cancel() { if (!this.data.saving) this.setData({ form: null, errors: {} }) },
  input(e) {
    const field = e.currentTarget.dataset.field
    const patch = { ['form.' + field]: e.detail.value }
    // 边改边清掉该字段的旧提示，用户改完不用再等一次保存
    if (this.data.errors && this.data.errors[field]) patch['errors.' + field] = ''
    // M2/Q1-B：已选点后人工改详细地址 → 保存时触发坐标重确认
    if (field === 'addressDetail' && this.data.form && this.data.form.latitude != null) {
      patch.locationDirty = true
    }
    this.setData(patch)
  },
  region(e) {
    const values = e.detail.value
    const patch = {
      'form.province': values[0], 'form.city': values[1], 'form.county': values[2],
      'form.areaCode': (e.detail.code || [])[2] || ''
    }
    if (this.data.errors && this.data.errors.region) patch['errors.region'] = ''
    if (this.data.form && this.data.form.latitude != null) patch.locationDirty = true
    this.setData(patch)
  },
  setDefault(e) { this.setData({ 'form.isDefault': e.detail.value }) },

  // ---------------- M2 地图选址 ----------------
  chooseLocation() {
    const that = this
    const form = this.data.form
    if (!form) return
    const point = form.latitude != null && form.longitude != null
      ? { latitude: form.latitude, longitude: form.longitude }
      : api.recentPosition()
    wx.chooseLocation({
      ...point,
      success(res) {
        if (that.data.form !== form) return
        const address = fromLocation(res)
        const sameSelection = form.latitude === res.latitude && form.longitude === res.longitude &&
          form.areaCode === address.areaCode
        if (sameSelection && form.addressDetail) address.addressDetail = form.addressDetail
        that.setData({
          form: Object.assign({}, form, address, {
            locationName: res.name || '',
            locationAddress: res.address || '',
            latitude: res.latitude,
            longitude: res.longitude
          }),
          locationDirty: sameSelection && that.data.locationDirty
        })
      },
      fail(res) {
        const msg = (res && res.errMsg) || ''
        if (msg.indexOf('cancel') >= 0) {
          // 主动取消：直接回到表单，保留已填内容
          return
        }
        if (msg.indexOf('auth') >= 0 || msg.indexOf('denied') >= 0 || msg.indexOf('permission') >= 0) {
          wx.showModal({
            title: '需要位置权限', content: '用于在地图上选择收货地址位置，拒绝后仍可手动填写地址保存。',
            confirmText: '去设置', cancelText: '继续手填',
            success(r) { if (r.confirm) wx.openSetting({}) }
          })
        } else {
          wx.showToast({ title: '选址不可用，可继续手填', icon: 'none' })
        }
        // 表单原样保留，可继续手填保存
      }
    })
  },
  clearLocation() {
    this.setData({
      'form.locationName': '', 'form.locationAddress': '',
      'form.latitude': null, 'form.longitude': null, locationDirty: false
    })
  },

  // ---------------- M3 智能粘贴 ----------------
  onPasteInput(e) { this.setData({ pasteText: e.detail.value }) },
  recognize() {
    if (this.data.parsing) return
    const text = (this.data.pasteText || '').trim()
    if (!text) { wx.showToast({ title: '请先粘贴地址文字', icon: 'none' }); return }
    if (!createParser) {
      wx.showToast({ title: '识别组件不可用，请手动填写', icon: 'none' })
      return
    }
    this.setData({ parsing: true })
    try {
      // 本地同步解析（纯计算，毫秒级）；原文不上传、不写日志
      const compact = parseHelper.splitCompactContact(text)
      // 复用本地区划匹配，保留汉沽等区县下的地名和门牌原文。
      const candidates = compact
        ? [Object.assign(fromLocation({ address: compact.address }), { name: compact.name, tel: compact.tel })]
        : parseHelper.normalizeCandidates(createParser().parseAddress(text, { maxCandidates: 5 }), text)
      if (!candidates.length) {
        wx.showToast({ title: '未识别出收货信息，请手动填写', icon: 'none' })
        this.setData({ parsing: false })
        return
      }
      if (candidates.length === 1) {
        this.applyWithConfirm(candidates[0])
        this.setData({ parsing: false })
        return
      }
      this.setData({ candidates, candidateVisible: true, parsing: false })
    } catch (error) {
      wx.showToast({ title: '识别失败，请手动填写', icon: 'none' })
      this.setData({ parsing: false })
    }
  },
  chooseCandidate(e) {
    const index = e.currentTarget.dataset.index
    const cand = this.data.candidates[index]
    this.setData({ candidateVisible: false })
    if (cand) this.applyWithConfirm(cand)
  },
  closeCandidates() { this.setData({ candidateVisible: false }) },
  // 阻止弹层内容点击冒泡关闭
  noopBlock() {},
  applyWithConfirm(cand) {
    const form = this.data.form
    if (!form) return
    const labels = parseHelper.overwriteLabels(form, cand)
    if (labels.length) {
      const that = this
      wx.showModal({
        title: '确认覆盖', content: '将覆盖：' + labels.join('、'),
        success(r) { if (r.confirm) that.setData({ form: parseHelper.applyCandidate(form, cand) }) }
      })
    } else {
      this.setData({ form: parseHelper.applyCandidate(form, cand) })
    }
  },

  // ---------------- 保存 ----------------
  /** 逐字段校验：提示挂在对应字段旁，一次把问题都标出来。 */
  validateForm(form) {
    const errors = {}
    if (!form.name.trim()) errors.name = '请填写收货人姓名'
    if (!/^1\d{10}$/.test(form.tel.trim())) errors.tel = '请填写 11 位手机号'
    if (!form.areaCode) errors.region = '请选择省市区'
    if (!form.addressDetail.trim()) errors.addressDetail = '请填写楼栋门牌等详细地址'
    return errors
  },

  save() {
    if (this.data.saving) return
    const form = this.data.form
    if (!form) return
    const errors = this.validateForm(form)
    this.setData({ errors })
    if (Object.keys(errors).length) return
    const hasSelection = form.latitude != null && form.longitude != null
    const location = hasSelection ? {
      locationName: form.locationName, locationAddress: form.locationAddress,
      latitude: form.latitude, longitude: form.longitude
    } : null
    if (this.data.locationDirty && hasSelection) {
      // Q1-B 方案 B：保存时确认保留或清除坐标
      const that = this
      wx.showModal({
        title: '地址已修改',
        content: '详细地址与已选地图位置可能不一致，保留坐标还是清除？',
        cancelText: '清除坐标', confirmText: '保留坐标',
        success(r) {
          if (r.confirm) {
            that.persist(location)
          } else {
            that.setData({ 'form.latitude': null, 'form.longitude': null, 'form.locationName': '', 'form.locationAddress': '', locationDirty: false })
            that.persist(null)
          }
        }
      })
      return
    }
    this.persist(location)
  },

  async persist(location) {
    const form = this.data.form
    if (!form || this.data.saving) return
    this.setData({ saving: true })
    try {
      requireSuccess(await api.post('/wx/address/save', {
        id: form.id, name: form.name.trim(), tel: form.tel.trim(),
        province: form.province, city: form.city, county: form.county, areaCode: form.areaCode,
        addressDetail: form.addressDetail.trim(), isDefault: form.isDefault,
        location
      }))
      this.setData({ form: null, errors: {} })
      // 选地址模式下保存后回到列表，可直接点这条新地址继续结算
      await this.load()
    } catch (error) {
      wx.showToast({ title: error.message || '地址保存失败', icon: 'none' })
    } finally {
      this.setData({ saving: false })
    }
  },
  remove(e) {
    const id = e.currentTarget.dataset.id
    wx.showModal({ title: '删除地址', content: '确定删除这个收货地址？', success: async result => {
      if (!result.confirm || this.data.saving) return
      this.setData({ saving: true })
      try {
        requireSuccess(await api.post('/wx/address/delete', { id }))
        if (this.data.form?.id === id) this.setData({ form: null, errors: {} })
        await this.load()
      } catch (error) {
        wx.showToast({ title: error.message || '地址删除失败', icon: 'none' })
      } finally {
        this.setData({ saving: false })
      }
    } })
  },

  // ---------------- 选择模式（配送结算进来） ----------------
  /** 列表卡片：只在选择模式下响应，管理模式下点卡片不做任何事。 */
  onCardTap(e) {
    if (this.data.mode !== 'select') return
    const item = this.data.addresses[e.currentTarget.dataset.index]
    if (!item) return
    this.selectAddress(item)
  },

  /** 把选中的地址交回结算页，然后返回；取消（返回键）不会回传任何数据。 */
  selectAddress(address) {
    const channel = this.getOpenerEventChannel ? this.getOpenerEventChannel() : null
    const emit = () => {
      if (channel && channel.emit) channel.emit('select', address)
    }
    // 先退出本页再回传：结算页可能紧接着拉起地图选点，不能压在本页上面
    wx.navigateBack({ delta: 1, complete: emit })
  }
})
