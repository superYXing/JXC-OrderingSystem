const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')
const path = require('node:path')

function fixture() {
  const storage = new Map()
  const calls = []
  let page
  let result = () => Promise.reject(new Error('response lost'))
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../pages/checkout/index.js'), 'utf8'), {
    require: name => name.includes('jxc-stores') ? require('../utils/jxc-stores') : ({ ensureLogin: () => Promise.resolve(), get: () => Promise.resolve({ errno: 0, data: { haibinPickupEnabled: true } }), post: (_url, command) => { calls.push(JSON.parse(JSON.stringify(command))); return result() } }),
    Page: value => { page = value },
    wx: {
      getStorageSync: key => storage.get(key),
      setStorageSync: (key, value) => storage.set(key, value),
      removeStorageSync: key => storage.delete(key),
      showLoading() {}, hideLoading() {}, showModal() {}, showToast() {}
    }, Date, Math, console
  })
  page.setData = value => Object.assign(page.data, value)
  Object.assign(page.data, { lines: [{ cartId: 17 }], payable: '8.71', phone: '13800000000' })
  return { page, storage, calls, respond: value => { result = () => Promise.resolve(value) } }
}
const settle = () => new Promise(setImmediate)

test('lost response replays original payload even after cart, phone and remark changed', async () => {
  const f = fixture()
  f.page.onMessage({ detail: { value: '  切片，分开装  ' } })
  f.page.submit()
  await settle()
  f.page.data.lines = []
  f.page.data.phone = '13900000000'
  f.page.onMessage({ detail: { value: '新备注' } })
  f.page.onLoad({ mode: 'delivery' })
  assert.equal(f.page.data.mode, 'pickup')
  f.page.submit()
  await settle()
  assert.deepEqual(f.calls[1], f.calls[0])
  assert.equal(f.calls[0].message, '切片，分开装')
  assert.equal(f.storage.get('jxc.pendingSubmit').contactPhone, '13800000000')
})

test('server failure retains pending request; explicit rejection clears it', async () => {
  const f = fixture()
  f.respond({ errno: 500, errmsg: 'server error' })
  f.page.submit()
  await settle()
  assert.ok(f.storage.get('jxc.pendingSubmit'))
  f.respond({ errno: 401, errmsg: 'invalid input' })
  f.page.submit()
  await settle()
  assert.deepEqual(f.calls[1], f.calls[0])
  assert.equal(f.storage.has('jxc.pendingSubmit'), false)
})

test('pending Haibin order replays with its original store', async () => {
  const f = fixture()
  f.page.data.shop = require('../utils/jxc-stores').getStore('haibin')
  f.page.submit()
  await settle()
  f.page.onLoad({ storeCode: 'zhengyuan', mode: 'delivery' })
  assert.equal(f.page.data.shop.code, 'haibin')
  await f.page.submit()
  assert.equal(f.calls[0].storeCode, 'haibin')
  assert.deepEqual(f.calls[1], f.calls[0])
})
