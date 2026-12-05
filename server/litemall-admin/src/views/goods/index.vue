<template>
  <div>
    <div class="page-heading">
      <div>
        <div class="eyebrow">政远路店</div>
        <h1>商品</h1>
      </div>
      <div class="heading-note"><span>{{ total }}</span> 件商品</div>
    </div>

    <section class="surface secondary-surface catalog-surface">
      <div class="section-toolbar">
        <h2>商品列表 <small>{{ total }}</small></h2>
        <div class="catalog-toolbar-actions">
          <el-button :loading="loading" @click="load">刷新商品</el-button>
          <el-button icon="el-icon-folder-opened" @click="openCategories">分类管理</el-button>
          <el-button class="primary" icon="el-icon-plus" @click="openEditor(null)">新增商品</el-button>
        </div>
      </div>

      <div class="filters catalog-filters">
        <el-input
          v-model="query"
          clearable
          :prefix-icon="Search"
          placeholder="搜索商品名称或货号"
          class="search-input"
          aria-label="搜索商品"
          @keyup.enter="reload"
          @clear="reload"
        />
        <div class="filter-right">
          <el-select v-model="categoryId" class="category-filter" aria-label="商品分类" @change="reload">
            <el-option label="全部分类" :value="0" />
            <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
          <el-select v-model="saleState" class="mode-filter" aria-label="上架状态" @change="reload">
            <el-option label="全部状态" value="all" />
            <el-option label="已上架" value="on" />
            <el-option label="已下架" value="off" />
          </el-select>
        </div>
      </div>

      <SystemError v-if="pageError" :message="pageError" @retry="load" />
      <el-table v-else v-loading="loading" :data="rows" row-key="id" class="catalog-table" empty-text="暂无符合条件的商品">
        <el-table-column label="商品" min-width="245">
          <template #default="{ row }">
            <div class="goods-cell">
              <el-image :src="row.picUrl || '/poster.jpg'" fit="cover" class="food-thumb">
                <template #error><i class="el-icon-picture-outline" /></template>
              </el-image>
              <div>
                <div class="goods-name">{{ row.name }}</div>
                <div class="row-meta" :title="row.specs">{{ row.specs || '暂无规格' }}</div>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="分类" width="120">
          <template #default="{ row }">{{ (row.assignedCategoryIds || [row.categoryId]).map(categoryLabel).join('、') || '未分类' }}</template>
        </el-table-column>

        <el-table-column label="普通价" min-width="120">
          <template #default="{ row }"><span class="catalog-price">{{ row.priceRange }}</span></template>
        </el-table-column>

        <el-table-column label="会员价" min-width="120">
          <template #default="{ row }"><span class="catalog-price">{{ row.memberRange }}</span></template>
        </el-table-column>

        <el-table-column label="库存" width="80">
          <template #default="{ row }">{{ row.stock }}</template>
        </el-table-column>

        <el-table-column label="上架" width="84">
          <template #default="{ row }">
            <el-switch :model-value="row.isOnSale" :loading="saleChanges.has(row.id)" @change="toggleSale(row)" />
          </template>
        </el-table-column>

        <el-table-column label="操作" width="212" align="right">
          <template #default="{ row }">
            <el-button type="text" @click="openStock(row)">调整库存</el-button>
            <el-button type="text" @click="openEditor(row)">编辑</el-button>
            <el-button type="text" class="delete-link" @click="removeGoods(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="!pageError" v-loading="loading" class="catalog-cards">
        <article v-for="row in rows" :key="row.id" class="catalog-card">
          <div class="catalog-card-header">
            <el-image :src="row.picUrl || '/poster.jpg'" fit="cover" class="food-thumb" lazy>
              <template #error><i class="el-icon-picture-outline" /></template>
            </el-image>
            <div>
              <h3>{{ row.name }}</h3>
              <div>{{ (row.assignedCategoryIds || [row.categoryId]).map(categoryLabel).join('、') || '未分类' }}</div>
            </div>
            <label class="catalog-card-sale">
              {{ row.isOnSale ? '已上架' : '已下架' }}
              <el-switch :aria-label="row.name + '上架状态'" :model-value="row.isOnSale" :loading="saleChanges.has(row.id)" @change="toggleSale(row)" />
            </label>
          </div>
          <p class="catalog-card-specs">{{ row.specs || '暂无规格' }}</p>
          <dl class="catalog-card-prices">
            <div><dt>普通价</dt><dd>{{ row.priceRange }}</dd></div>
            <div><dt>会员价</dt><dd>{{ row.memberRange }}</dd></div>
            <div><dt>库存</dt><dd>{{ row.stock }}</dd></div>
          </dl>
          <div class="catalog-card-actions">
            <el-button @click="openStock(row)">调整库存</el-button>
            <el-button @click="openEditor(row)">编辑</el-button>
            <el-button class="delete-link" text @click="removeGoods(row)">删除</el-button>
          </div>
        </article>
        <el-empty v-if="!loading && !rows.length" description="暂无符合条件的商品" />
      </div>

      <div v-if="!pageError" class="table-footer">
        <span>{{ rows.length }} 件商品<span class="footer-divider">·</span>{{ categories.length }} 个分类</span>
        <el-pagination
          v-model:current-page="page"
          :page-size="limit"
          :total="total"
          layout="prev, pager, next"
          background
          @current-change="load"
        />
      </div>
    </section>

    <!-- 分类管理 -->
    <el-dialog v-model="categoryDialog" title="商品分类" width="540px" class="catalog-dialog" :close-on-click-modal="false">
      <div class="category-create">
        <el-input v-model="categoryName" maxlength="20" placeholder="输入新分类名称" aria-label="新分类名称" />
        <el-button class="primary" icon="el-icon-plus" @click="addCategory">添加分类</el-button>
      </div>
      <el-table :data="categories" class="category-table" empty-text="还没有商品分类">
        <el-table-column prop="name" label="分类" min-width="160" />
        <el-table-column label="操作" width="140" align="right">
          <template #default="{ row }">
            <el-button type="text" @click="renameCategory(row)">改名</el-button>
            <el-button type="text" class="delete-link" @click="removeCategory(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="categoryDialog = false">完成</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="stockVisible"
      title="调整库存"
      width="min(480px, 94vw)"
      class="catalog-dialog"
      :show-close="!stockSaving"
      :close-on-click-modal="false"
      :close-on-press-escape="!stockSaving"
    >
      <p>{{ stockName }}</p>
      <div v-loading="stockLoading">
        <el-form label-position="top">
          <el-form-item v-for="(sku, index) in stockSkus" :key="sku.id"
            :label="sku.specifications?.join(' / ') || '规格 ' + (index + 1)">
            <el-input-number v-model="sku.number" :min="0" :max="999999" :precision="0"
              :disabled="stockSaving" :aria-label="'规格 ' + (index + 1) + ' 库存'" />
            <span class="stock-current">当前库存 {{ sku.expectedNumber }}</span>
          </el-form-item>
        </el-form>
      </div>
      <el-alert v-if="stockError" :title="stockError" type="error" :closable="false" show-icon />
      <template #footer>
        <el-button v-if="stockError" :disabled="stockLoading || stockSaving" @click="loadStock">重新读取库存</el-button>
        <el-button :disabled="stockSaving" @click="stockVisible = false">取消</el-button>
        <el-button type="primary" :loading="stockSaving" :disabled="stockLoading || !stockChanged"
          @click="saveStock">保存库存</el-button>
      </template>
    </el-dialog>

    <!-- 商品编辑 -->
    <el-dialog
      :model-value="editorVisible"
      :title="editorRow ? '编辑商品' : '新增商品'"
      width="800px"
      top="8vh"
      class="catalog-dialog product-dialog"
      :close-on-click-modal="false"
      @close="closeEditor"
    >
      <div v-if="editorVisible">
        <SystemError v-if="editorError" @retry="openEditor(editorRow)" />

        <el-form v-if="!editorError" label-position="top" class="product-form">
          <div class="product-basic">
            <el-form-item label="商品名称" required>
              <el-input v-model="form.name" maxlength="40" placeholder="请输入商品名称" />
            </el-form-item>
            <el-form-item label="商品分类" required>
              <el-select v-model="form.categoryIds" multiple placeholder="请选择一个或多个分类">
                <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
              </el-select>
            </el-form-item>
          </div>

          <div class="product-basic">
            <el-form-item label="货号">
              <el-input v-model="form.goodsSn" maxlength="63" placeholder="商品货号" />
            </el-form-item>
            <el-form-item label="上架销售">
              <el-switch v-model="form.isOnSale" />
            </el-form-item>
            <el-form-item label="支持免费切开">
              <el-switch v-model="form.cutEnabled" :disabled="form.goodsSn === 'JXC-COND-CHILI'" />
            </el-form-item>
          </div>

          <div class="media-editor">
            <h3>商品封面</h3>
            <div class="media-grid">
              <el-image v-if="form.picUrl" :src="form.picUrl" fit="cover">
                <template #error><i class="el-icon-picture-outline" /></template>
              </el-image>
              <el-upload :show-file-list="false" :http-request="uploadCover" accept="image/*">
                <div class="image-upload">
                  <i class="el-icon-plus" />
                  <span>选择封面</span>
                </div>
              </el-upload>
            </div>
            <el-form-item label="封面地址（也可直接粘贴图片链接）">
              <el-input v-model="form.picUrl" placeholder="https://…" />
            </el-form-item>
          </div>

          <el-form-item label="商品简介">
            <el-input v-model="form.brief" type="textarea" :rows="2" maxlength="255" show-word-limit placeholder="一句话说明" />
          </el-form-item>

          <el-form-item label="商品详情">
            <GoodsDetailEditor v-if="editorVisible" v-model="form.detail" v-model:uploading="detailUploading" />
          </el-form-item>

          <div class="sku-heading">
            <h3>规格与价格</h3>
            <el-button type="text" icon="el-icon-plus" @click="addSku">添加规格</el-button>
          </div>
          <div ref="skuTable" class="sku-table">
            <div class="sku-grid sku-labels">
              <span>规格</span><span>普通价 / 元</span><span>会员价 / 元</span><span>库存</span><span />
            </div>
            <div v-for="(sku, index) in form.skus" :key="index" class="sku-grid">
              <el-input v-model="sku.label" maxlength="20" :disabled="!!sku.id" placeholder="如 500g"
                :class="{ 'sku-input-invalid': showSkuErrors && !String(sku.label || '').trim() }"
                :aria-invalid="showSkuErrors && !String(sku.label || '').trim()" :aria-label="'规格' + (index + 1)" />
              <el-input-number v-model="sku.price" :min="0" :max="99999.99" :precision="2" :controls="false" :aria-label="'普通价' + (index + 1)" />
              <el-input-number :model-value="memberPriceOf(sku.price)" disabled :precision="2" :controls="false" :aria-label="'会员价' + (index + 1)" />
              <el-input-number v-model="sku.number" :min="0" :max="999999" :precision="0" :controls="false" :aria-label="'库存' + (index + 1)" />
              <el-button type="text" icon="el-icon-delete" :disabled="form.skus.length === 1" :aria-label="'删除规格' + (index + 1)" @click="removeSku(index)" />
            </div>
          </div>
          <p class="row-meta"></p>
        </el-form>
      </div>

      <template #footer>
        <el-alert
          v-if="saveError && !editorError"
          :title="saveError"
          type="error"
          :closable="false"
          show-icon
          class="product-save-error"
        />
        <el-button @click="closeEditor">取消</el-button>
        <el-button v-if="!editorError" class="primary" :loading="saving" :disabled="detailUploading" @click="save">保存商品</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script>
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Search } from '@element-plus/icons-vue'
import { catAndBrand, createGoods, deleteGoods, goodsDetail, listGoods, updateGoods } from '@/api/goods'
import { createCategory, deleteCategory, listCategories, updateCategory } from '@/api/category'
import { money } from '@/utils/format'
import request from '@/utils/request'
import GoodsDetailEditor from './GoodsDetailEditor.vue'

function memberPriceOf(price) {
  const value = Number(price)
  if (!isFinite(value)) return 0
  return Math.round(value * 88) / 100
}

export default {
  components: { GoodsDetailEditor },
  name: 'GoodsView',
  setup() {
    const query = ref('')
    const categoryId = ref(0)
    const saleState = ref('all')
    const saleChanges = reactive(new Set())
    const page = ref(1)
    const limit = ref(10)
    const total = ref(0)
    const rows = ref([])
    const pageError = ref('')
    let listRequest = 0
    const loading = ref(false)
    const categories = ref([])

    const stockVisible = ref(false)
    const stockLoading = ref(false)
    const stockSaving = ref(false)
    const stockError = ref('')
    const stockName = ref('')
    const stockSkus = ref([])
    let stockGoodsId
    let stockDetail
    let stockRequest = 0
    const stockChanged = computed(() => stockSkus.value.some((sku) => sku.number !== sku.expectedNumber))

    function openStock(row) {
      stockGoodsId = row.id
      stockName.value = row.name
      stockVisible.value = true
      loadStock()
    }

    async function loadStock() {
      const requestId = ++stockRequest
      stockDetail = null
      stockSkus.value = []
      stockError.value = ''
      stockLoading.value = true
      try {
        const detail = await goodsDetail(stockGoodsId)
        if (requestId !== stockRequest) return
        stockDetail = detail
        stockSkus.value = (detail.products || []).map((sku) => ({ ...sku }))
        if (!stockSkus.value.length) stockError.value = '该商品暂无可调整的规格'
      } catch (e) {
        if (requestId === stockRequest) stockError.value = e.message || '读取库存失败'
      } finally {
        if (requestId === stockRequest) stockLoading.value = false
      }
    }

    async function saveStock() {
      if (!stockDetail || stockLoading.value || stockSaving.value || !stockChanged.value) return
      if (stockSkus.value.some(({ number }) => !Number.isInteger(number) || number < 0 || number > 999999)) {
        stockError.value = '请输入 0 至 999999 的整数库存'
        return
      }
      stockError.value = ''
      stockSaving.value = true
      try {
        await updateGoods({
          goods: stockDetail.goods,
          categoryIds: stockDetail.assignedCategoryIds?.length ? stockDetail.assignedCategoryIds : undefined,
          specifications: stockDetail.specifications || [],
          products: stockSkus.value.map(({ id, specifications, price, number, expectedNumber, url }) => ({
            id, specifications, price, number, expectedNumber, url
          })),
          attributes: stockDetail.attributes || [],
          version: stockDetail.version
        })
        stockVisible.value = false
        ElMessage.success('库存已更新')
        load()
      } catch (e) {
        stockError.value = e.message || '保存库存失败'
      } finally {
        stockSaving.value = false
      }
    }

    const editorError = ref(false)
    const editorRow = ref(null)
    const editorVisible = ref(false)
    const saving = ref(false)
    const detailUploading = ref(false)
    const formError = ref('')
    const skuTable = ref(null)
    const showSkuErrors = ref(false)
    const form = reactive({ id: null, goodsSn: '', name: '', categoryIds: [], picUrl: '', brief: '', detail: '', isOnSale: true, cutEnabled: false, version: 0, skus: [], specValues: [] })

    const missingSkuIndex = computed(() => form.skus.findIndex((sku) => !String(sku.label || '').trim()))
    const saveError = computed(() => {
      const index = missingSkuIndex.value
      return showSkuErrors.value && index !== -1
        ? `请填写第 ${index + 1} 行的规格名称（例如 500g）`
        : formError.value
    })

    const categoryDialog = ref(false)
    const categoryName = ref('')

    const categoryLabel = (id) => {
      const hit = categories.value.find((c) => c.id === id)
      return hit ? hit.name : '未分类'
    }

    function rangeText(values) {
      if (!values.length) return '—'
      const min = Math.min(...values)
      const max = Math.max(...values)
      return min === max ? `¥${money(min)}` : `¥${money(min)} – ¥${money(max)}`
    }

    // 已上线的接口支持按分类和名称查询，按上下架分组后再切分界面页码。
    async function readGoods(params, state, requestId) {
      const onSale = []
      const offSale = []
      const batch = 50
      let result
      let requestedPage = 1
      do {
        result = await listGoods({ ...params, page: requestedPage, limit: batch, sort: 'id', order: 'desc' })
        if (requestId !== listRequest) return
        for (const goods of result.list) {
          (goods.isOnSale ? onSale : offSale).push(goods)
        }
      } while (requestedPage++ * batch < result.total)
      const matches = state === 'all' ? onSale.concat(offSale) : state === 'on' ? onSale : offSale
      const offset = (params.page - 1) * params.limit
      return { list: matches.slice(offset, offset + params.limit), total: matches.length }
    }

    async function load() {
      const requestId = ++listRequest
      pageError.value = ''
      loading.value = true
      try {
        const params = { page: page.value, limit: limit.value }
        if (query.value.trim()) params.name = query.value.trim()
        if (categoryId.value) params.categoryId = categoryId.value
        const data = await readGoods(params, saleState.value, requestId)
        if (requestId !== listRequest) return
        const list = data.list || []
        if (page.value > 1 && !list.length) {
          page.value = Math.max(1, Math.ceil(data.total / limit.value))
          return load()
        }
        // 列表接口只给商品主体，价格/库存/规格在详情里，逐行补齐（每页最多 10 行）
        const productsWithDetails = await Promise.all(list.map(async (g) => {
          try {
            const detail = await goodsDetail(g.id)
            const products = detail.products || []
            const prices = products.map((p) => Number(p.price))
            return {
              ...g,
              assignedCategoryIds: detail.assignedCategoryIds,
              specs: products.map((p) => (p.specifications || []).join('/')).filter(Boolean).join('、'),
              priceRange: rangeText(prices),
              memberRange: rangeText(prices.map(memberPriceOf)),
              stock: products.reduce((sum, p) => sum + Number(p.number || 0), 0)
            }
          } catch (e) {
            return { ...g, specs: '规格读取失败', priceRange: '—', memberRange: '—', stock: '—' }
          }
        }))
        if (requestId !== listRequest) return
        rows.value = productsWithDetails
        total.value = data.total
      } catch (e) {
        if (requestId === listRequest) pageError.value = '商品读取失败 · ' + e.message
      } finally {
        if (requestId === listRequest) loading.value = false
      }
    }

    function reload() {
      page.value = 1
      load()
    }

    async function loadCategories() {
      try {
        const data = await catAndBrand()
        // 接口给的是 {categoryList:[{value,label,children}]}，兼容更早的 {categories:[{id,name,...}]}
        const raw = data.categoryList || data.categories || []
        categories.value = raw.map((item) => ({
          id: item.value !== undefined ? item.value : item.id,
          name: item.label !== undefined ? item.label : item.name,
          level: item.level,
          pid: item.pid
        }))
      } catch (e) {
        const data = await listCategories().catch(() => [])
        const raw = Array.isArray(data) ? data : (data && data.list) || []
        categories.value = raw
          .filter((c) => c.level === 'L1')
          .map((c) => ({ id: c.id, name: c.name, level: c.level, pid: c.pid }))
      }
    }

    // ---------------------------------------------------------------- 分类
    function openCategories() {
      categoryDialog.value = true
    }

    async function addCategory() {
      const name = categoryName.value.trim()
      if (!name) return
      try {
        await createCategory({ name, pid: 0, level: 'L1', sortOrder: 10, keywords: '', desc: '', iconUrl: '', picUrl: '' })
        categoryName.value = ''
        await loadCategories()
        ElMessage.success('分类已添加')
      } catch (e) {
        ElMessage.error(e.message || '添加失败')
      }
    }

    async function renameCategory(row) {
      try {
        const { value } = await ElMessageBox.prompt('新的分类名称', '分类改名', { inputValue: row.name })
        if (!value) return
        await updateCategory({ ...row, name: value.trim() })
        await loadCategories()
        ElMessage.success('已改名')
      } catch (e) {
        if (e !== 'cancel') ElMessage.error(e.message || '改名失败')
      }
    }

    async function removeCategory(row) {
      try {
        await ElMessageBox.confirm(`删除分类「${row.name}」？分类下还有商品时服务端会拒绝。`, '删除分类', { type: 'warning' })
      } catch (e) {
        return
      }
      try {
        await deleteCategory(row)
        await loadCategories()
        ElMessage.success('已删除')
      } catch (e) {
        ElMessage.error(e.message || '删除失败')
      }
    }

    // ---------------------------------------------------------------- 商品编辑
    async function openEditor(row) {
      editorRow.value = row
      editorError.value = false
      formError.value = ''
      if (!row) {
        Object.assign(form, {
          id: null,
          goodsSn: 'JXC-' + String(Date.now()).slice(-8),
          name: '',
          categoryIds: categories.value.length ? [categories.value[0].id] : [],
          picUrl: '',
          brief: '',
          detail: '',
          isOnSale: true,
          cutEnabled: false,
          version: 0,
          specValues: [],
          skus: [{ id: null, label: '', price: 0, number: 0, url: '', deleted: false }]
        })
        formError.value = ''
        editorVisible.value = true
        return
      }
      try {
        const data = await goodsDetail(row.id)
        const goods = data.goods || {}
        Object.assign(form, {
          id: goods.id,
          goodsSn: goods.goodsSn || '',
          name: goods.name || '',
          categoryIds: data.assignedCategoryIds || (goods.categoryId ? [goods.categoryId] : []),
          picUrl: goods.picUrl || '',
          brief: goods.brief || '',
          detail: goods.detail || '',
          isOnSale: !!goods.isOnSale,
          cutEnabled: !!goods.cutEnabled && goods.goodsSn !== 'JXC-COND-CHILI',
          version: data.version || 0,
          specValues: (data.specifications || []).map((s) => ({ id: s.id, specification: s.specification, value: s.value, picUrl: s.picUrl })),
          skus: (data.products || []).map((p) => ({
            id: p.id,
            label: (p.specifications || []).join(' / '),
            price: Number(p.price),
            number: Number(p.number),
            expectedNumber: p.expectedNumber,
            url: p.url || '',
            deleted: false
          }))
        })
        editorVisible.value = true
      } catch (e) {
        editorError.value = true
        editorVisible.value = true
      }
    }

    function closeEditor() {
      editorVisible.value = false
      showSkuErrors.value = false
      formError.value = ''
    }

    function addSku() {
      form.skus.push({ id: null, label: '', price: 0, number: 0, url: '', deleted: false })
    }

    function removeSku(index) {
      const sku = form.skus[index]
      if (sku.id) {
        // 老规格走逻辑删除，保留行以便服务端校验库存与归属
        sku.deleted = true
      }
      form.skus.splice(index, 1)
    }

    function buildPayload() {
      const specs = form.specValues.map((s) => ({ id: s.id, specification: s.specification, value: s.value, picUrl: s.picUrl || '' }))
      const products = []
      for (const sku of form.skus) {
        const label = String(sku.label || '').trim()
        if (sku.id) {
          products.push({
            id: sku.id,
            specifications: label.split(' / ').map((v) => v.trim()),
            price: sku.price,
            number: sku.number,
            expectedNumber: sku.expectedNumber,
            url: sku.url || '',
            deleted: !!sku.deleted
          })
        } else {
          // 新规格：先登记规格值，再建 SKU
          if (!specs.some((s) => s.value === label)) {
            specs.push({ specification: '规格', value: label, picUrl: '' })
          }
          products.push({ specifications: [label], price: sku.price, number: sku.number, url: '' })
        }
      }
      return {
        categoryIds: form.categoryIds,
        goods: {
          id: form.id || undefined,
          goodsSn: form.goodsSn,
          name: form.name,
          categoryId: form.categoryIds[0],
          picUrl: form.picUrl,
          brief: form.brief,
          detail: form.detail,
          isOnSale: form.isOnSale,
          cutEnabled: form.cutEnabled && form.goodsSn !== 'JXC-COND-CHILI',
          isNew: false,
          isHot: false
        },
        specifications: specs,
        products,
        attributes: [],
        version: form.version
      }
    }

    async function save() {
      if (saving.value || detailUploading.value) return
      formError.value = ''
      if (missingSkuIndex.value !== -1) {
        showSkuErrors.value = true
        await nextTick()
        skuTable.value?.querySelector('.sku-input-invalid input')?.focus()
        return
      }
      if (!form.categoryIds.length) {
        formError.value = '请至少选择一个商品分类'
        return
      }
      if (form.detail.length > 4000) {
        formError.value = '商品详情过长，请减少文字或图片后保存'
        return
      }
      saving.value = true
      try {
        const payload = buildPayload()
        if (form.id) {
          await updateGoods(payload)
        } else {
          delete payload.version
          delete payload.goods.id
          await createGoods(payload)
        }
        ElMessage.success(form.id ? '商品已保存' : '商品已创建')
        closeEditor()
        load()
      } catch (e) {
        formError.value = e.message || '保存失败'
      } finally {
        saving.value = false
      }
    }

    async function toggleSale(row) {
      if (saleChanges.has(row.id)) return
      saleChanges.add(row.id)
      const nextSaleState = !row.isOnSale
      try {
        const data = await goodsDetail(row.id)
        const goods = data.goods
        await updateGoods({
          goods: { ...goods, isOnSale: nextSaleState },
          specifications: data.specifications || [],
          products: (data.products || []).map((p) => ({
            id: p.id,
            specifications: p.specifications,
            price: p.price,
            number: p.number,
            expectedNumber: p.expectedNumber,
            url: p.url,
            deleted: false
          })),
          attributes: data.attributes || [],
          version: data.version
        })
        ElMessage.success(nextSaleState ? '已上架' : '已下架')
        await load()
      } catch (e) {
        ElMessage.error(e.message || '上下架失败')
      } finally {
        saleChanges.delete(row.id)
      }
    }

    async function removeGoods(row) {
      try {
        await ElMessageBox.confirm(`删除商品「${row.name}」？`, '删除商品', { type: 'warning' })
      } catch (e) {
        return
      }
      try {
        await deleteGoods({ id: row.id })
        ElMessage.success('已删除')
        load()
      } catch (e) {
        ElMessage.error(e.message || '删除失败')
      }
    }

    async function uploadCover(options) {
      const data = new FormData()
      data.append('file', options.file)
      try {
        const res = await request({ url: '/storage/create', method: 'post', data, headers: { 'Content-Type': 'multipart/form-data' } })
        form.picUrl = res.url
        ElMessage.success('封面已上传')
      } catch (e) {
        ElMessage.error(e.message || '上传失败：请检查对象存储配置')
      }
    }

    onMounted(async () => {
      await loadCategories()
      load()
    })

    return {
      Search, stockVisible, stockName, stockSkus, stockLoading, stockSaving, stockError, stockChanged, openStock, loadStock, saveStock,
      pageError, editorError, editorRow,
      query, categoryId, saleState, saleChanges, page, limit, total, rows, loading, categories,
      editorVisible, saving, detailUploading, saveError, skuTable, showSkuErrors, form, categoryDialog, categoryName,
      categoryLabel, reload, load, openCategories, addCategory, renameCategory, removeCategory,
      openEditor, closeEditor, addSku, removeSku, save, toggleSale, removeGoods, uploadCover, memberPriceOf
    }
  }
}
</script>

<style scoped>
.stock-current {
  margin-left: 12px;
  color: var(--el-text-color-secondary);
}

.product-save-error {
  margin-bottom: 12px;
  text-align: left;
  --el-alert-title-font-size: 15px;
  --el-alert-padding: 12px 16px;
}
.sku-input-invalid :deep(.el-input__wrapper) {
  box-shadow: 0 0 0 2px var(--el-color-danger) inset;
}
</style>
