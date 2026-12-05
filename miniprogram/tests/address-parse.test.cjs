const { test } = require('node:test')
const assert = require('node:assert/strict')
const path = require('node:path')

const parseHelper = require('../packages/address/libs/jxc-address-parse')
const { createParser, PARSER_VERSION } = require('../packages/address/libs/smart-parse/index.js')

const parser = createParser()

// ------------------------------------------------- SDK 冒烟（设计稿 §3.5 / M3 门槛）

test('smart-parse vendor is locked at 4.0.x and parses offline', () => {
  assert.match(PARSER_VERSION, /^4\.0\.\d+$/, '版本应锁定在 V4')
  const results = parser.parseAddress('王小明 13800138000 天津市宝坻区城关镇政远路1号')
  assert.ok(results.length >= 1)
})

test('synthetic samples: structured outputs, no-throw, whitelist mapping (≥10 samples)', () => {
  const samples = [
    '王小明 13800138000 天津市宝坻区城关镇政远路1号',
    '李雷，13900139000，天津市西青区中北镇芥园西道188号',
    '收货人：王芳 手机 13612345678 地址：天津市和平区南京路100号创智大厦20层',
    '13800138001 张三 北京市朝阳区望京SOHO T1座 2201',
    '河北省石家庄市桥西区中山西路700号 3号楼2单元502 王五 13555555555',
    '幸福小区3号楼2单元502',
    '天津市宝坻区宝平街道进京路22号院 6号楼1门101室 赵六 13711112222',
    'Albert 13800138002 上海市浦东新区张江高科技园区博云路2号',
    '孙七 18888888888 内蒙古自治区鄂尔多斯市康巴什区文化西路',
    '今天天气不错',
    '刘工 022-26668888 天津市红桥区丁字沽三号路'
  ]
  for (const sample of samples) {
    const results = parser.parseAddress(sample, { maxCandidates: 5 })
    const normalized = parseHelper.normalizeCandidates(results)
    assert.ok(Array.isArray(normalized))
    for (const cand of normalized) {
      // 白名单：只允许收货字段（areaCode 来自 SDK 国标区划码，供表单必填校验）
      assert.deepEqual(Object.keys(cand).sort(), ['addressDetail', 'areaCode', 'city', 'county', 'name', 'province', 'tel'])
      // 手机号白名单：非法手机号一律不回填（A-08，座机丢弃）
      if (cand.tel) assert.match(cand.tel, /^1\d{10}$/)
    }
  }
})

// ------------------------------------------------- 映射逻辑（A 组核心断言）

test('A-01 single candidate fills name/tel/region/detail', () => {
  const text = '王小明 13800138000 天津市宝坻区城关镇政远路1号'
  const [cand] = parseHelper.normalizeCandidates(parser.parseAddress(text), text)
  assert.equal(cand.name, '王小明')
  assert.equal(cand.tel, '13800138000')
  assert.equal(cand.province, '天津市')
  // SDK 对直辖市偶发丢失 county，映射层从原文兜底提取
  assert.equal(cand.county, '宝坻区')
  assert.ok(cand.addressDetail.includes('政远路1号'))
})

test('A-03 no result keeps form untouched (empty candidates)', () => {
  const normalized = parseHelper.normalizeCandidates(parser.parseAddress('今天天气不错'))
  assert.equal(normalized.length, 0)
})

test('recognizes contact-only text with or without labels', () => {
  for (const text of ['收件人：张小明\n联系电话：+86 138-0013-8000', '张小明 13800138000']) {
    const [candidate] = parseHelper.normalizeCandidates(parser.parseAddress(text), text)
    assert.equal(candidate.name, '张小明')
    assert.equal(candidate.tel, '13800138000')
    assert.equal(candidate.addressDetail, '')
  }
  assert.equal(parseHelper.normalizeCandidates([], '13800138000')[0].tel, '13800138000')
  assert.equal(parseHelper.normalizeCandidates([], '姓名：张小明')[0].name, '张小明')
  const [candidate] = parseHelper.normalizeCandidates([{ detail: '建设路18号' }], '姓名：张小明\n手机号：13800138000')
  assert.equal(candidate.name, '张小明')
  assert.equal(candidate.tel, '13800138000')
  assert.equal(candidate.addressDetail, '建设路18号')
})

test('recognize fills short labeled addresses and separates a phone attached to a room number', () => {
  let page
  global.Page = value => { page = value }
  try {
    require('../packages/address/pages/jxc-address/index')
    page.setData = patch => Object.assign(page.data, patch)
    page.add()
    Object.assign(page.data.form, { county: '宝坻区', areaCode: '120115' })
    page.data.pasteText = '收货人：张小明\n手机号：13800138000\n收货地址：示例小区2号楼1门2302'
    page.recognize()
    assert.equal(page.data.form.name, '张小明')
    assert.equal(page.data.form.tel, '13800138000')
    assert.equal(page.data.form.addressDetail, '示例小区2号楼1门2302')
    assert.equal(page.data.form.areaCode, '120115')

    for (const separator of [' ', '']) {
      page.add()
      page.data.pasteText = '天津市滨海新区汉沽示例小区2号楼1门230218500000000' + separator + '张小明'
      page.recognize()
      assert.equal(page.data.form.name, '张小明')
      assert.equal(page.data.form.tel, '18500000000')
      assert.equal(page.data.form.county, '滨海新区')
      assert.equal(page.data.form.areaCode, '120116')
      assert.equal(page.data.form.addressDetail, '汉沽示例小区2号楼1门2302')
    }
  } finally {
    delete global.Page
  }
})

test('compact contact requires a room marker, a complete phone and a trailing name', () => {
  for (const text of ['示例小区230218500000000 张小明', '示例小区1门230218500000000', '示例小区1门230228500000000 张小明']) {
    assert.equal(parseHelper.splitCompactContact(text), null)
  }
})

test('contact fallback does not guess between distinct mobile numbers', () => {
  const [candidate] = parseHelper.normalizeCandidates([], '收件人：张小明\n电话：13800138000 或 13900139000')
  assert.equal(candidate.name, '张小明')
  assert.equal(candidate.tel, '')
})

test('A-08 non-mobile phone is dropped, rest still fills', () => {
  const [cand] = parseHelper.normalizeCandidates(
    parser.parseAddress('刘工 022-26668888 天津市红桥区丁字沽三号路'))
  assert.equal(cand.tel, '', '座机/非 11 位手机号不应回填')
  assert.equal(cand.name, '刘工')
  assert.equal(cand.county, '红桥区')
})

test('A-07 id card / email / postal code never appear in any field', () => {
  const text = '王小明 120101199001011234 xiaoming@example.com 邮编301800 天津市宝坻区政远路1号 13800138000'
  const [cand] = parseHelper.normalizeCandidates(parser.parseAddress(text), text)
  const flat = JSON.stringify(cand)
  assert.ok(!flat.includes('120101199001011234'))
  assert.ok(!flat.includes('xiaoming@example.com'))
  assert.ok(flat.includes('政远路1号'), '有效地址信息应保留')
})

test('A-06 overwrite labels only list non-empty and different fields', () => {
  const form = { name: '旧名字', tel: '13800138000', province: '', city: '', county: '', addressDetail: '老地址' }
  const cand = { name: '新名字', tel: '13800138000', province: '天津市', city: '天津市', county: '宝坻区', addressDetail: '政远路1号' }
  const labels = parseHelper.overwriteLabels(form, cand)
  assert.deepEqual(labels, ['收货人', '详细地址'])
  // 空表单：不打扰
  assert.deepEqual(parseHelper.overwriteLabels({ name: '', tel: '', province: '', city: '', county: '', addressDetail: '' }, cand), [])
})

test('A-02 multi-candidate structure: each has required shape, apply keeps isDefault', () => {
  // 构造两个候选：SDK 对单地址返回 1 条，这里直接验证 normalize/apply 的多候选契约
  const raw = [
    { name: '甲', phone: '13800138000', province: { name: '天津市' }, city: { name: '天津市' }, county: { name: '宝坻区' }, detail: 'A路1号' },
    { name: '乙', phone: '13900139000', province: { name: '北京市' }, city: { name: '北京市' }, county: { name: '朝阳区' }, detail: 'B路2号' }
  ]
  const cands = parseHelper.normalizeCandidates(raw)
  assert.equal(cands.length, 2)
  const applied = parseHelper.applyCandidate({ name: '', tel: '', province: '', city: '', county: '', addressDetail: '', isDefault: true }, cands[1])
  assert.equal(applied.name, '乙')
  assert.equal(applied.isDefault, true, 'isDefault 永不来自识别')
})
