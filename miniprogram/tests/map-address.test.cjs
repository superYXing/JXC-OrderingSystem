const test = require('node:test')
const assert = require('node:assert/strict')
const { fromLocation } = require('../packages/address/libs/jxc-map-address')

test('native municipality address fills the district code and strips its region prefix', () => {
  const expected = {
    province: '天津市', city: '市辖区', county: '宝坻区',
    areaCode: '120115', addressDetail: '建设路18号'
  }
  assert.deepEqual(fromLocation({ address: '天津市宝坻区建设路18号' }), expected)
  assert.deepEqual(fromLocation({ address: '天津市市辖区宝坻区建设路18号' }), expected)
})

test('city scopes the county when the native result omits the province', () => {
  assert.deepEqual(fromLocation({ address: '长春市朝阳区人民大街' }), {
    province: '吉林省', city: '长春市', county: '朝阳区',
    areaCode: '220104', addressDetail: '人民大街'
  })
})

test('ambiguous or partial selection clears region fields and keeps raw detail', () => {
  for (const address of ['朝阳区人民大街', '天津市建设路18号']) {
    assert.deepEqual(fromLocation({ address }), {
      province: '', city: '', county: '', areaCode: '', addressDetail: address
    })
  }
})

test('uses the selected POI name when the address ends at the county', () => {
  assert.equal(fromLocation({ address: '天津市宝坻区', name: '津乡厨' }).addressDetail, '津乡厨')
})

test('chooseLocation success fills the address form without replacing contact or default', () => {
  let page
  global.Page = value => { page = value }
  const centers = []
  const api = require('../utils/jxc-api')
  const originalPosition = api.recentPosition
  api.recentPosition = () => ({ latitude: 39.6, longitude: 117.2 })
  global.wx = { chooseLocation: ({ latitude, longitude, success }) => {
    centers.push({ latitude, longitude })
    success({
    name: '测试地点', address: '天津市宝坻区建设路18号', latitude: 39.7, longitude: 117.3
    })
  } }
  try {
    require('../packages/address/pages/jxc-address/index')
    page.setData = patch => Object.assign(page.data, patch)
    page.add()
    Object.assign(page.data.form, { name: '收货人', tel: '13800138000', isDefault: true })
    page.chooseLocation()
    assert.equal(page.data.form.areaCode, '120115')
    assert.equal(page.data.form.addressDetail, '建设路18号')
    assert.equal(page.data.form.latitude, 39.7)
    assert.equal(page.data.form.name, '收货人')
    assert.equal(page.data.form.tel, '13800138000')
    assert.equal(page.data.form.isDefault, true)
    page.chooseLocation()
    assert.deepEqual(centers, [
      { latitude: 39.6, longitude: 117.2 },
      { latitude: 39.7, longitude: 117.3 }
    ])
  } finally {
    api.recentPosition = originalPosition
    delete global.Page
    delete global.wx
  }
})
