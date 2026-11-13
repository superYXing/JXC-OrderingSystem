const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')
const path = require('node:path')

function fixture(localizePreviewMedia = async (src) => src) {
  let page
  const context = vm.createContext({ require: () => ({ localizePreviewMedia, baseUrl: () => 'http://127.0.0.1:8080' }), Page: value => { page = value } })
  vm.runInContext(fs.readFileSync(path.join(__dirname, '../pages/product/index.js'), 'utf8') + '\nthis.helpers={specLabel,galleryOf}', context)
  page.setData = value => Object.assign(page.data, value)
  return { page, helpers: context.helpers }
}

test('API array gallery uses cover first, removes duplicates and preserves commas within URLs', () => {
  const { helpers } = fixture()
  assert.deepEqual(Array.from(helpers.galleryOf({ gallery: ['https://example.test/image?a=1,2', 'cover'], picUrl: 'cover' }, [])), ['cover', 'https://example.test/image?a=1,2'])
})

test('specification arrays and legacy JSON produce the same readable label', () => {
  const { helpers } = fixture()
  assert.equal(helpers.specLabel({ specifications: ['500g', '一份'] }), '500g / 一份')
  assert.equal(helpers.specLabel({ specifications: '["500g","一份"]' }), '500g / 一份')
  assert.equal(helpers.specLabel({ specifications: [] }), '默认规格')
})

test('failed single product image changes to placeholder and other images stay unchanged', async () => {
  const { page } = fixture()
  page.data.gallery = ['bad-image', 'good-image']
  await page.onImageError({ currentTarget: { dataset: { index: 0, src: 'bad-image' } } })
  assert.deepEqual(Array.from(page.data.gallery), ['/images/goods-placeholder.png', 'good-image'])
  const wxml = fs.readFileSync(path.join(__dirname, '../pages/product/index.wxml'), 'utf8')
  assert.match(wxml, /wx:else[^>]*data-src="\{\{gallery\[0\]\}\}"/)
})

test('retries the selected cover through the existing LAN media adapter', async () => {
  const { page } = fixture(async () => 'wxfile://cover')
  page.data.gallery = ['cover', 'gallery']
  await page.onImageError({ currentTarget: { dataset: { index: 0, src: 'cover' } } })
  assert.deepEqual(Array.from(page.data.gallery), ['wxfile://cover', 'gallery'])
})
