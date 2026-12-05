const { test } = require('node:test')
const assert = require('node:assert/strict')
const api = require('../utils/jxc-api')
const { assignPath } = require('./helpers/menu-page.cjs')

const PAGE_PATH = '../packages/address/pages/jxc-address/index'
const settle = () => new Promise(setImmediate)

function blankForm(overrides) {
  return Object.assign({
    name: '', tel: '', province: '', city: '', county: '', areaCode: '',
    addressDetail: '', isDefault: false,
    locationName: '', locationAddress: '', latitude: null, longitude: null
  }, overrides || {})
}

function setup(mode) {
  let page
  const log = { toast: [], modal: [], back: 0, emit: [], title: [], choose: null }
  global.Page = (value) => { page = value }
  global.wx = {
    showToast: (options) => log.toast.push(options),
    showModal: (options) => log.modal.push(options),
    navigateBack: (options) => { log.back++; if (options && options.complete) options.complete() },
    setNavigationBarTitle: (options) => log.title.push(options.title),
    openSetting: () => {},
    chooseLocation: (options) => { log.choose = options }
  }
  delete require.cache[require.resolve(PAGE_PATH)]
  require(PAGE_PATH)
  page.setData = (patch) => {
    Object.keys(patch || {}).forEach((key) => assignPath(page.data, key, patch[key]))
  }
  page.getOpenerEventChannel = () => ({ emit: (name, payload) => log.emit.push({ name, payload }) })
  if (mode) page.onLoad({ mode })
  return { page, log }
}

function teardown() {
  delete global.Page
  delete global.wx
}

test('选择模式下点地址把地址交回结算并返回', () => {
  try {
    const { page, log } = setup('select')
    assert.deepEqual(log.title, ['选择收货地址'])
    page.data.addresses = [
      { id: 5, name: '张三', tel: '13800000000', addressDetail: '建设路1号' },
      { id: 6, name: '李四', tel: '13900000000', addressDetail: '建设路2号' }
    ]
    page.onCardTap({ currentTarget: { dataset: { index: 1 } } })
    assert.equal(log.emit.length, 1)
    assert.equal(log.emit[0].name, 'select')
    assert.equal(log.emit[0].payload.id, 6)
    assert.equal(log.back, 1)
  } finally {
    teardown()
  }
})

test('管理模式点卡片不触发选择，避免误触返回', () => {
  try {
    const { page, log } = setup()
    page.data.addresses = [{ id: 5, name: '张三', tel: '13800000000', addressDetail: '建设路1号' }]
    page.onCardTap({ currentTarget: { dataset: { index: 0 } } })
    assert.equal(log.emit.length, 0)
    assert.equal(log.back, 0)
    assert.deepEqual(log.title, [])
  } finally {
    teardown()
  }
})

test('缺姓名/手机号/地区/详细地址时把提示挂在字段旁，且不提交', () => {
  try {
    const { page, log } = setup()
    let posts = 0
    api.post = () => { posts++; return Promise.resolve({ errno: 0, data: {} }) }
    page.data.form = blankForm()
    page.save()
    assert.deepEqual(Object.keys(page.data.errors).sort(), ['addressDetail', 'name', 'region', 'tel'])
    assert.equal(posts, 0, '校验不通过不发保存请求')
    assert.equal(log.toast.length, 0, '不再用一条笼统 Toast 代替字段提示')
  } finally {
    teardown()
  }
})

test('重新输入或选择省市区后，对应字段提示消失', () => {
  try {
    const { page } = setup()
    page.data.form = blankForm()
    page.data.errors = { name: '请填写收货人姓名', region: '请选择省市区' }
    page.input({ currentTarget: { dataset: { field: 'name' } }, detail: { value: '张三' } })
    assert.equal(page.data.errors.name, '')
    assert.equal(page.data.form.name, '张三')
    page.region({ detail: { value: ['天津市', '市辖区', '宝坻区'], code: ['120000', '120100', '120115'] } })
    assert.equal(page.data.errors.region, '')
    assert.equal(page.data.form.areaCode, '120115')
  } finally {
    teardown()
  }
})

test('取消地图选址直接回表单，不弹提示也不改已填内容', () => {
  try {
    const { page, log } = setup()
    page.data.form = blankForm({ name: '张三', tel: '13800000000' })
    page.chooseLocation()
    log.choose.fail({ errMsg: 'chooseLocation:fail cancel' })
    assert.equal(log.toast.length, 0)
    assert.equal(log.modal.length, 0)
    assert.equal(page.data.form.name, '张三')
  } finally {
    teardown()
  }
})

test('拒绝位置授权后仍可手动填写，弹窗给出继续手填', () => {
  try {
    const { page, log } = setup()
    page.data.form = blankForm({ name: '张三', tel: '13800000000' })
    page.chooseLocation()
    log.choose.fail({ errMsg: 'chooseLocation:fail auth deny' })
    assert.equal(log.modal.length, 1)
    assert.equal(log.modal[0].cancelText, '继续手填')
    assert.equal(page.data.form.tel, '13800000000')
  } finally {
    teardown()
  }
})

test('智能粘贴只有在会覆盖已填内容时才确认', () => {
  try {
    const { page, log } = setup()
    const candidate = { name: '李四', tel: '13900000000', province: '', city: '', county: '', areaCode: '', addressDetail: '建设路2号' }

    page.data.form = blankForm({ name: '张三' })
    page.applyWithConfirm(candidate)
    assert.equal(log.modal.length, 1)
    assert.equal(log.modal[0].title, '确认覆盖')
    assert.match(log.modal[0].content, /收货人/)
    log.modal[0].success({ confirm: false })
    assert.equal(page.data.form.name, '张三', '取消后保留原值')
    assert.equal(page.data.form.tel, '', '未确认不写入')

    const empty = setup()
    empty.page.data.form = blankForm()
    empty.page.applyWithConfirm(candidate)
    assert.equal(empty.log.modal.length, 0, '空表单直接回填，不打扰')
    assert.equal(empty.page.data.form.name, '李四')
    assert.equal(empty.page.data.form.addressDetail, '建设路2号')
    teardown()
  } finally {
    teardown()
  }
})

test('校验通过后按原契约保存并回到地址列表', async () => {
  try {
    const { page } = setup()
    const posted = []
    api.post = (requestPath, body) => { posted.push({ requestPath, body }); return Promise.resolve({ errno: 0, data: {} }) }
    api.get = () => Promise.resolve({ errno: 0, data: { list: [{ id: 9, name: '张三' }] } })
    page.data.form = blankForm({
      name: '张三', tel: '13800000000', province: '天津市', city: '市辖区',
      county: '宝坻区', areaCode: '120115', addressDetail: '建设路1号'
    })
    page.save()
    await settle()
    assert.equal(posted.length, 1)
    assert.equal(posted[0].requestPath, '/wx/address/save')
    assert.equal(posted[0].body.location, null, '没有选点就显式不带坐标')
    assert.equal(page.data.form, null)
    assert.equal(page.data.addresses.length, 1)
  } finally {
    teardown()
  }
})

test('从微信导入填写新地址草稿，取消导入保留原页面', () => {
  const { page, log } = setup('select')
  try {
    let options
    global.wx.chooseAddress = value => { options = value }
    page.data.form = null
    page.importWechatAddress()
    options.fail({ errMsg: 'chooseAddress:fail cancel' })
    options.complete()
    assert.equal(page.data.form, null)
    assert.equal(log.toast.length, 0)
    page.importWechatAddress()
    options.success({ userName: '张三', telNumber: '+86 13800000000',
      provinceName: '天津市', cityName: '天津市', countyName: '宝坻区',
      streetName: '海滨街道', detailInfoNew: '建设路1号' })
    options.complete()
    assert.equal(page.data.form.name, '张三')
    assert.equal(page.data.form.tel, '13800000000')
    assert.equal(page.data.form.areaCode, '120115')
    assert.equal(page.data.form.addressDetail, '海滨街道建设路1号')
    assert.equal(page.data.form.latitude, null)
    assert.equal(page.data.addresses.length, 0)
  } finally {
    teardown()
  }
})
