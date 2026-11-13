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
          <el-button icon="el-icon-folder-opened" @click="openCategories">分类管理</el-button>
          <el-button class="primary" icon="el-icon-plus" @click="openEditor(null)">新增商品</el-button>
        </div>
      </div>

      <div class="filters catalog-filters">
        <el-input
          v-model="query"
          clearable
          prefix-icon="el-icon-search"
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

      <SystemError v-if="pageError" @retry="reload" />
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
          <template #default="{ row }">{{ categoryLabel(row.categoryId) }}</template>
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
            <el-switch :model-value="row.isOnSale" @change="toggleSale(row)" />
          </template>
        </el-table-column>

        <el-table-column label="操作" width="136" align="right">
          <template #default="{ row }">
            <el-button type="text" @click="openEditor(row)">编辑</el-button>
            <el-button type="text" class="delete-link" @click="removeGoods(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="table-footer">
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
        <el-alert v-if="formError && !editorError" :title="formError" type="error" :closable="false" show-icon class="product-error" />

        <el-form v-if="!editorError" label-position="top" class="product-form">
          <div class="product-basic">
            <el-form-item label="商品名称" required>
              <el-input v-model="form.name" maxlength="40" placeholder="请输入商品名称" />
            </el-form-item>
            <el-form-item label="商品分类" required>
              <el-select v-model="form.categoryId" placeholder="请选择分类">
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

          <el-form-item label="商品详情（支持 HTML）">
            <el-input v-model="form.detail" type="textarea" :rows="5" maxlength="4000" show-word-limit placeholder="食材、口味、保存方式" />
          </el-form-item>

          <div class="sku-heading">
            <h3>规格与价格</h3>
            <el-button type="text" icon="el-icon-plus" @click="addSku">添加规格</el-button>
          </div>
          <div class="sku-table">
            <div class="sku-grid sku-labels">
              <span>规格</span><span>普通价 / 元</span><span>会员价 / 元</span><span>库存</span><span />
            </div>
            <div v-for="(sku, index) in form.skus" :key="index" class="sku-grid">
              <el-input v-model="sku.label" maxlength="20" :disabled="!!sku.id" placeholder="如 500g" :aria-label="'规格' + (index + 1)" />
              <el-input-number v-model="sku.price" :min="0" :max="99999.99" :precision="2" :controls="false" :aria-label="'普通价' + (index + 1)" />
              <el-input-number :model-value="memberPriceOf(sku.price)" disabled :precision="2" :controls="false" :aria-label="'会员价' + (index + 1)" />
              <el-input-number v-model="sku.number" :min="0" :max="999999" :precision="0" :controls="false" :aria-label="'库存' + (index + 1)" />
              <el-button type="text" icon="el-icon-delete" :disabled="form.skus.length === 1" :aria-label="'删除规格' + (index + 1)" @click="removeSku(index)" />
            </div>
          </div>
          <p class="row-meta">会员价按普通价 × 0.88 实时派生，后台不可直接改；已有规格的名称不能改，只能改价格与库存。</p>
        </el-form>
      </div>

      <template #footer>
        <el-button @click="closeEditor">取消</el-button>
        <el-button v-if="!editorError" class="primary" :loading="saving" @click="save">保存商品</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { catAndBrand, createGoods, deleteGoods, goodsDetail, listGoods, updateGoods } from '@/api/goods'
import { createCategory, deleteCategory, listCategories, updateCategory } from '@/api/category'
import { money } from '@/utils/format'
import request from '@/utils/request'

function memberPriceOf(price) {
  const value = Number(price)
  if (!isFinite(value)) return 0
  return Math.round(value * 88) / 100
}

export default {
  name: 'GoodsView',
  setup() {
    const query = ref('')
    const categoryId = ref(0)
    const saleState = ref('all')
    const page = ref(1)
    const limit = ref(10)
    const total = ref(0)
    const rows = ref([])
    const pageError = ref(false)
    const loading = ref(false)
    const categories = ref([])

    const editorError = ref(false)
    const editorRow = ref(null)
    const editorVisible = ref(false)
    const saving = ref(false)
    const formError = ref('')
    const form = reactive({ id: null, goodsSn: '', name: '', categoryId: null, picUrl: '', brief: '', detail: '', isOnSale: true, version: 0, skus: [], specValues: [] })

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

    async function load() {
      pageError.value = false
      loading.value = true
      try {
        const params = { page: page.value, limit: limit.value, sort: 'add_time', order: 'desc' }
        if (query.value.trim()) params.name = query.value.trim()
        // 分类筛选在列表接口没有对应参数，取回当前页后本地过滤
        const data = await listGoods(params)
        let list = data.list || []
        if (categoryId.value) list = list.filter((g) => g.categoryId === categoryId.value)
        if (saleState.value !== 'all') {
          const want = saleState.value === 'on'
          list = list.filter((g) => !!g.isOnSale === want)
        }
        total.value = data.total || list.length
        // 列表接口只给商品主体，价格/库存/规格在详情里，逐行补齐（每页最多 10 行）
        rows.value = await Promise.all(list.map(async (g) => {
          try {
            const detail = await goodsDetail(g.id)
            const products = detail.products || []
            const prices = products.map((p) => Number(p.price))
            return {
              ...g,
              specs: products.map((p) => (p.specifications || []).join('/')).filter(Boolean).join('、'),
              priceRange: rangeText(prices),
              memberRange: rangeText(prices.map(memberPriceOf)),
              stock: products.reduce((sum, p) => sum + Number(p.number || 0), 0)
            }
          } catch (e) {
            return { ...g, specs: '', priceRange: `¥${money(g.retailPrice)}`, memberRange: `¥${money(memberPriceOf(g.retailPrice))}`, stock: '—' }
          }
        }))
      } catch (e) {
        pageError.value = true
        rows.value = []

      } finally {
        loading.value = false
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
          categoryId: categories.value.length ? categories.value[0].id : null,
          picUrl: '',
          brief: '',
          detail: '',
          isOnSale: true,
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
          categoryId: goods.categoryId || null,
          picUrl: goods.picUrl || '',
          brief: goods.brief || '',
          detail: goods.detail || '',
          isOnSale: !!goods.isOnSale,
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
        if (!label) throw new Error('规格名称不能为空')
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
        goods: {
          id: form.id || undefined,
          goodsSn: form.goodsSn,
          name: form.name,
          categoryId: form.categoryId,
          picUrl: form.picUrl,
          brief: form.brief,
          detail: form.detail,
          isOnSale: form.isOnSale,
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
      formError.value = ''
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
      try {
        const data = await goodsDetail(row.id)
        const goods = data.goods
        await updateGoods({
          goods: { ...goods, isOnSale: !row.isOnSale },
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
        row.isOnSale = !row.isOnSale
        ElMessage.success(row.isOnSale ? '已上架' : '已下架')
      } catch (e) {
        ElMessage.error(e.message || '上下架失败')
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
      pageError, editorError, editorRow,
      query, categoryId, saleState, page, limit, total, rows, loading, categories,
      editorVisible, saving, formError, form, categoryDialog, categoryName,
      categoryLabel, reload, load, openCategories, addCategory, renameCategory, removeCategory,
      openEditor, closeEditor, addSku, removeSku, save, toggleSale, removeGoods, uploadCover, memberPriceOf
    }
  }
}
</script>
