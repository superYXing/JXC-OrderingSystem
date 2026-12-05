<template>
  <div>
    <div class="page-heading">
      <div><div class="eyebrow">政远路店</div><h1>数据看板</h1></div>
      <div>
        <el-button :loading="loading" @click="load">刷新数据</el-button>
        <el-button v-if="canReadOrders" type="primary" @click="router.push('/orders')">查看订单</el-button>
      </div>
    </div>
    <SystemError v-if="error" :message="error" @retry="load" />
    <div v-else class="dashboard-content" :aria-busy="loading">
      <div v-if="initialLoading" class="dashboard-loading" role="status" aria-label="正在加载经营数据">
        <span class="loading-dial" aria-hidden="true"></span>
      </div>
      <template v-else-if="days.length">
        <section class="overview" aria-label="今日经营数据">
          <div v-for="metric in metrics" :key="metric.label" class="surface metric">
            <span>{{ metric.label }}</span>
            <strong>{{ metric.value }}</strong>
          </div>
        </section>
        <section class="surface trend">
          <header class="trend-heading">
            <h2>近 7 天经营趋势</h2>
            <el-radio-group v-model="series" aria-label="经营趋势指标">
              <el-radio-button value="amount">收款</el-radio-button>
              <el-radio-button value="orders">订单量</el-radio-button>
            </el-radio-group>
          </header>
          <div ref="chartHost" class="trend-chart" role="img" :aria-label="chartDescription" />
        </section>
      </template>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { init, use } from 'echarts/core'
import { BarChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { useRouter } from 'vue-router'
import { useStore } from 'vuex'
import request from '@/utils/request'

use([BarChart, GridComponent, TooltipComponent, CanvasRenderer])

const router = useRouter()
const store = useStore()
const canReadOrders = computed(() => store.getters.can('GET /admin/order/list'))
const currency = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' })
const series = ref('amount')
const days = ref([])
const today = computed(() => days.value[days.value.length - 1])
const metrics = computed(() => {
  const { orders, amount } = today.value
  return [
    { label: '今日收款', value: currency.format(amount) },
    { label: '今日已付款订单', value: orders + ' 单' },
    { label: '今日平均单额', value: currency.format(orders ? amount / orders : 0) }
  ]
})
const loading = ref(true)
const initialLoading = ref(true)
const error = ref('')
const chartHost = ref(null)
const formatMetric = (value) => series.value === 'amount' ? currency.format(value) : value + ' 单'
const chartDescription = computed(() =>
  (series.value === 'amount' ? '每天收款。' : '每天已付款订单。') +
  days.value.map((day) => day.label + ' ' + formatMetric(day[series.value])).join('，')
)

watch(chartHost, (host, _, onCleanup) => {
  if (!host) return
  const chart = init(host)
  const motion = window.matchMedia('(prefers-reduced-motion: reduce)')
  const stop = watch([days, series], () => {
    const amounts = series.value === 'amount'
    chart.setOption({
      animation: !motion.matches,
      animationDuration: 400,
      animationDurationUpdate: 280,
      grid: { left: 4, right: 8, top: 16, bottom: 8, containLabel: true },
      xAxis: {
        type: 'category',
        data: days.value.map((day) => day.date === today.value.date ? '今天' : day.label),
        axisTick: { show: false },
        axisLine: { lineStyle: { color: '#e7e8ed' } },
        axisLabel: { color: '#666a76', interval: 0 }
      },
      yAxis: {
        type: 'value',
        minInterval: amounts ? 0.01 : 1,
        splitNumber: 4,
        axisLabel: { color: '#666a76', formatter: amounts ? '¥{value}' : '{value}', hideOverlap: true },
        splitLine: { lineStyle: { color: '#eef0f4' } }
      },
      tooltip: {
        trigger: 'axis', triggerOn: 'mousemove|click', confine: true, renderMode: 'richText',
        valueFormatter: formatMetric,
        axisPointer: { type: 'shadow' }
      },
      series: [{
        type: 'bar',
        name: amounts ? '收款' : '订单量',
        barMaxWidth: 46,
        itemStyle: { borderRadius: [5, 5, 0, 0] },
        data: days.value.map((day) => ({
          value: day[series.value],
          itemStyle: { color: day.date === today.value.date ? '#275793' : '#a8bcda' }
        }))
      }]
    })
  }, { immediate: true })
  const observer = new ResizeObserver(() => chart.resize())
  observer.observe(host)
  onCleanup(() => {
    observer.disconnect()
    stop()
    chart.dispose()
  })
}, { flush: 'post' })

async function load() {
  loading.value = true
  error.value = ''
  const entrance = initialLoading.value && !window.matchMedia('(prefers-reduced-motion: reduce)').matches
    ? new Promise((resolve) => window.setTimeout(resolve, 520))
    : Promise.resolve()
  try {
    const data = await request.get('/stat/dashboard')
    const byDate = new Map(data.days.map((row) => [row.day, row]))
    const date = new Date(data.firstDay + 'T00:00:00Z')
    days.value = Array.from({ length: 7 }, () => {
      const key = date.toISOString().slice(0, 10)
      date.setUTCDate(date.getUTCDate() + 1)
      const row = byDate.get(key)
      return { date: key, label: key.slice(5).replace('-', '/'), orders: Number(row?.orders || 0), amount: Number(row?.amount || 0) }
    })
  } catch (failure) {
    error.value = '经营数据读取失败 · ' + failure.message
  } finally {
    await entrance
    initialLoading.value = false
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.dashboard-content { min-height: 440px; }
.dashboard-loading {
  min-height: 440px;
  display: grid;
  place-items: center;
}
.loading-dial {
  display: grid;
  place-items: center;
  width: 66px;
  height: 66px;
  border-radius: 50%;
  background: conic-gradient(from 0deg, #e8edf4 0deg, #d3e0ef 180deg, #275793 360deg);
  box-shadow: 0 8px 24px #183a6820;
  animation: dial-rotate .9s linear infinite;
}
.loading-dial::after {
  content: '';
  width: 56px;
  height: 56px;
  border: 1px solid #e4eaf3;
  border-radius: inherit;
  background: radial-gradient(circle, #275793 0 3px, #fff 4px 17px, #eef3f9 18px 19px, #fff 20px);
}
.overview { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 16px; margin-bottom: 18px; }
.metric { display: grid; gap: 10px; padding: 22px 24px; animation: dashboard-enter .36s ease-out both; }
.metric:nth-child(2) { animation-delay: 45ms; }
.metric:nth-child(3) { animation-delay: 90ms; }
.metric span { font-size: 13px; color: #545762; }
.metric strong { font-size: clamp(20px, 2.35vw, 34px); line-height: 1.15; letter-spacing: -.045em; font-variant-numeric: tabular-nums; }
.trend { padding: 24px; animation: dashboard-enter .4s 120ms ease-out both; }
.trend-heading { display: flex; justify-content: space-between; align-items: center; gap: 16px; }
.trend-heading h2 { margin: 0; font-size: 19px; font-weight: 650; }
.trend-chart { width: 100%; height: 265px; margin-top: 16px; }
@keyframes dial-rotate { to { transform: rotate(360deg); } }
@keyframes dashboard-enter { from { opacity: 0; transform: translateY(10px); } }
@media (prefers-reduced-motion: reduce) {
  .loading-dial, .metric, .trend { animation: none; }
}
</style>
