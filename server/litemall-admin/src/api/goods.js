import request from '@/utils/request'

export function listGoods(params) {
  return request({ url: '/goods/list', method: 'get', params })
}

export function goodsDetail(id) {
  return request({ url: '/goods/detail', method: 'get', params: { id } })
}

export function catAndBrand() {
  return request({ url: '/goods/catAndBrand', method: 'get' })
}

export function updateGoods(data) {
  return request({ url: '/goods/update', method: 'post', data })
}

export function createGoods(data) {
  return request({ url: '/goods/create', method: 'post', data })
}

export function deleteGoods(data) {
  return request({ url: '/goods/delete', method: 'post', data })
}
