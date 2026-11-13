const { test } = require('node:test')
const assert = require('node:assert/strict')
const { normalizeMedia } = require('../utils/jxc-media')
const base = 'http://192.168.1.103:18080'
test('phone preview rewrites cover, gallery, SKU and rich-text local storage hosts', () => {
  const input = { picUrl: 'http://127.0.0.1:18080/wx/storage/fetch/a.jpg', gallery: ['http://localhost:8080/wx/storage/fetch/b.jpg'], products: [{url:'http://192.168.1.99:18080/wx/storage/fetch/c.jpg'}], detail: '<p><img src="http://127.0.0.1:18080/wx/storage/fetch/d.jpg" /></p>' }
  const out = normalizeMedia(input, base)
  assert.equal(out.picUrl, base+'/wx/storage/fetch/a.jpg')
  assert.equal(out.gallery[0], base+'/wx/storage/fetch/b.jpg')
  assert.equal(out.products[0].url, base+'/wx/storage/fetch/c.jpg')
  assert.equal(out.detail, '<p><img src="'+base+'/wx/storage/fetch/d.jpg" /></p>')
  assert.match(input.picUrl, /127\.0\.0\.1/)
})
test('CDN, packaged images and unrelated URLs are preserved', () => {
  for (const url of ['https://cdn.example.test/wx/storage/fetch/a.jpg','/images/goods-placeholder.png','http://127.0.0.1:18080/wx/order/list','http://192.168.1.103.evil.test/wx/storage/fetch/a.jpg']) assert.equal(normalizeMedia(url, base),url)
  assert.equal(normalizeMedia(null,base),null)
})
const { localizePreviewMedia } = require('../utils/jxc-media')
test('LAN preview downloads public image bytes once and uses local files in cover and rich text', async () => {
  let calls = 0
  global.wx = { env: { USER_DATA_PATH: 'wxfile://usr' }, getFileSystemManager: () => ({ writeFile: o => o.success() }), request: o => { calls++; setImmediate(() => o.success({ statusCode: 200, header: { 'Content-Type': 'image/jpeg' }, data: new ArrayBuffer(4) })) } }
  try {
    const url = base+'/wx/storage/fetch/cache-test.jpg'
    const result = await localizePreviewMedia({picUrl:url,detail:'<img src="'+url+'" />'},base)
    assert.equal(result.picUrl,'wxfile://usr/jxc-preview-cache-test.jpg')
    assert.equal(result.detail,'<img src="wxfile://usr/jxc-preview-cache-test.jpg" />')
    await localizePreviewMedia({picUrl:url},base)
    assert.equal(calls,1)
    assert.equal(await localizePreviewMedia('https://cdn.example.test/a.jpg','https://shop.example.test'),'https://cdn.example.test/a.jpg')
  } finally { delete global.wx }
})
test('failed LAN image retrieval retains original URL without caching an error body', async () => {
  let writes = 0
  global.wx = { env: { USER_DATA_PATH: 'wxfile://usr' }, getFileSystemManager: () => ({writeFile:()=>{writes++}}),request:o=>setImmediate(()=>o.success({statusCode:404,data:new ArrayBuffer(4)})) }
  try {
    const url=base+'/wx/storage/fetch/missing-test.jpg'
    assert.equal(await localizePreviewMedia(url,base),url)
    assert.equal(writes,0)
  } finally { delete global.wx }
})
