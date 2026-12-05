import http from 'k6/http'
import { check, sleep } from 'k6'
import { Rate } from 'k6/metrics'
import exec from 'k6/execution'
import { textSummary } from 'https://jslib.k6.io/k6-summary/0.1.0/index.js'

const targets = (__ENV.BASE_URLS || '').split(',')
if (targets.some((url) => !/^http:\/\/jxc-k6-[ab]-1119:18080$/.test(url))) {
  throw new Error('Use the isolated jxc-k6 Docker containers for this test.')
}

const vus = Number(__ENV.USERS || 50)
const duration = __ENV.DURATION || '30s'
const businessErrors = new Rate('business_errors')

export const options = {
  scenarios: {
    browsing: { executor: 'constant-vus', vus, duration, gracefulStop: '5s' }
  },
  thresholds: {
    business_errors: ['rate<0.01'],
    http_req_duration: ['p(95)<500'],
    'http_req_duration{endpoint:categories}': ['p(95)<500'],
    'http_req_duration{endpoint:menu}': ['p(95)<500'],
    'http_req_duration{endpoint:product}': ['p(95)<500']
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
  summaryTimeUnit: 'ms'
}

function read(base, path, endpoint, valid) {
  const response = http.get(base + path, { tags: { endpoint }, timeout: '4s' })
  let passed = false
  try {
    const body = response.json()
    passed = response.status === 200 && body.errno === 0 && valid(body.data)
  } catch (_) {
    // A timeout or an invalid response is a failed visit.
  }
  businessErrors.add(!passed)
  check(passed, { [endpoint + ' returns the expected data']: (ok) => ok })
}

export default function () {
  const user = exec.vu.idInTest
  const base = targets[(user - 1) % targets.length]
  const product = 2100001 + (user + exec.vu.iterationInScenario) % 4
  read(base, '/wx/catalog/getfirstcategory', 'categories', (data) => Array.isArray(data) && data.length > 0)
  read(base, '/wx/goods/list?page=1&limit=50', 'menu', (data) => Array.isArray(data.list) && data.list.length > 0)
  sleep(1)
  read(base, '/wx/goods/detail?id=' + product, 'product', (data) => data.info.id === product)
  sleep(1 + (user % 5) / 5)
}

export function handleSummary(data) {
  return {
    stdout: textSummary(data, { enableColors: false }),
    ['/results/' + __ENV.RESULT + '.json']: JSON.stringify(data, null, 2)
  }
}
