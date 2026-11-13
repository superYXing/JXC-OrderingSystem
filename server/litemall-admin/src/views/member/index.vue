<template>
  <div>
    <div class="page-heading">
      <div>
        <div class="eyebrow">政远路店</div>
        <h1>会员</h1>
      </div>
      <div class="heading-note"><span>{{ total }}</span> 位会员资料</div>
    </div>

    <section class="surface secondary-surface">
      <div class="section-toolbar">
        <h2>会员资料 <small>{{ total }}</small></h2>
        <el-button class="primary" icon="el-icon-refresh" @click="load">刷新</el-button>
      </div>

      <div class="filters">
        <el-input
          v-model="query"
          clearable
          prefix-icon="el-icon-search"
          placeholder="搜索昵称、手机号或用户编号"
          class="search-input"
          aria-label="搜索会员"
          @keyup.enter="reload"
          @clear="reload"
        />
        <div class="filter-right">
          <el-select v-model="status" class="mode-filter" aria-label="会员状态" @change="reload">
            <el-option label="全部状态" value="all" />
            <el-option v-for="(label, key) in MEMBER_STATUS" :key="key" :label="label" :value="key" />
          </el-select>
        </div>
      </div>

      <SystemError v-if="pageError" @retry="reload" />
      <el-table v-else v-loading="loading" :data="rows" row-key="userId" empty-text="暂无会员资料">
        <el-table-column label="会员" min-width="180">
          <template #default="{ row }">
            <div class="member-cell">
              <span class="member-avatar"><i class="el-icon-user" /></span>
              <div>
                <strong>{{ row.nickname || '微信用户' }}</strong>
                <small class="row-meta">用户 #{{ row.userId }}</small>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column prop="mobile" label="联系电话" min-width="140">
          <template #default="{ row }">{{ row.mobile || '—' }}</template>
        </el-table-column>

        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <span :class="['status-text', row.member ? '' : 'warning']">
              <span :class="['status-dot', row.member ? 'done' : 'cancel']" />
              {{ MEMBER_STATUS[row.status] || row.status }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="开通方式" width="110">
          <template #default="{ row }">{{ sourceLabel(row.source) }}</template>
        </el-table-column>

        <el-table-column label="开通时间" width="130">
          <template #default="{ row }">{{ row.activatedAt || '—' }}</template>
        </el-table-column>

        <el-table-column label="有效期" width="130">
          <template #default="{ row }">{{ row.expiresOn || '长期' }}</template>
        </el-table-column>

        <el-table-column label="操作" width="170" align="right">
          <template #default="{ row }">
            <el-button type="text" @click="openProfile(row)">资料</el-button>
            <el-button v-if="row.member" type="text" class="delete-link" @click="disable(row)">停用</el-button>
            <el-button v-else type="text" @click="enable(row)">{{ row.status === 'NORMAL' ? '开通' : '恢复' }}</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="table-footer">
        <span>会员资料管理 · 无到店收银核验</span>
        <span>有效会员小程序商品 88 折，运费不折扣</span>
      </div>
    </section>

    <el-dialog v-model="profileVisible" title="会员资料" width="520px" :close-on-click-modal="false">
      <el-form v-if="profile" label-position="top">
        <el-form-item label="会员">
          <span>{{ profile.nickname || '微信用户' }}（用户 #{{ profile.userId }}）</span>
        </el-form-item>
        <el-form-item label="有效期">
          <el-date-picker
            v-model="profileForm.expiresOn"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="留空表示长期有效"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="profileForm.note" type="textarea" :rows="3" maxlength="300" show-word-limit />
        </el-form-item>
        <p class="row-meta">会员价只读派生自普通价，这里不设置折扣率。</p>
      </el-form>
      <template #footer>
        <el-button @click="profileVisible = false">取消</el-button>
        <el-button class="primary" :loading="saving" @click="saveProfile">保存资料</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { activateMember, disableMember, listMembers, restoreMember, updateMember } from '@/api/member'
import { MEMBER_STATUS } from '@/utils/format'

const SOURCE = { ADMIN: '后台开通', CODE: '激活码' }

function requestId() {
  return 'admin-' + Date.now() + '-' + Math.floor(Math.random() * 100000)
}

export default {
  name: 'MemberView',
  setup() {
    const query = ref('')
    const status = ref('all')
    const page = ref(1)
    const limit = ref(10)
    const rows = ref([])
    const total = ref(0)
    const pageError = ref(false)
    const loading = ref(false)

    const profileVisible = ref(false)
    const profile = ref(null)
    const profileForm = reactive({ expiresOn: '', note: '' })
    const saving = ref(false)

    const sourceLabel = (value) => SOURCE[value] || value || '—'

    async function load() {
      pageError.value = false
      loading.value = true
      try {
        const data = await listMembers({
          query: query.value.trim() || undefined,
          status: status.value === 'all' ? undefined : status.value,
          page: page.value,
          limit: limit.value
        })
        rows.value = data.list || []
        total.value = data.total || 0
      } catch (e) {
        pageError.value = true
        rows.value = []
        total.value = 0

      } finally {
        loading.value = false
      }
    }

    function reload() {
      page.value = 1
      load()
    }

    function openProfile(row) {
      profile.value = row
      profileForm.expiresOn = row.expiresOn || ''
      profileForm.note = row.note || ''
      profileVisible.value = true
    }

    async function saveProfile() {
      if (!profile.value) return
      saving.value = true
      try {
        await updateMember({
          userId: profile.value.userId,
          version: profile.value.version,
          expiresOn: profileForm.expiresOn || null,
          note: profileForm.note,
          requestId: requestId()
        })
        ElMessage.success('资料已保存')
        profileVisible.value = false
        load()
      } catch (e) {
        ElMessage.error(e.message || '保存失败')
      } finally {
        saving.value = false
      }
    }

    async function enable(row) {
      try {
        await ElMessageBox.confirm(`为「${row.nickname || row.userId}」开通/恢复会员？`, '会员开通', { type: 'info' })
      } catch (e) {
        return
      }
      try {
        const payload = { userId: row.userId, requestId: requestId(), note: '' }
        if (row.status === 'NORMAL') {
          payload.expiresOn = null
          await activateMember(payload)
        } else {
          payload.version = row.version
          await restoreMember(payload)
        }
        ElMessage.success('会员状态已更新')
        load()
      } catch (e) {
        ElMessage.error(e.message || '操作失败')
      }
    }

    async function disable(row) {
      try {
        await ElMessageBox.confirm(`停用「${row.nickname || row.userId}」的会员？停用后顾客需联系门店恢复。`, '停用会员', { type: 'warning' })
      } catch (e) {
        return
      }
      try {
        await disableMember({ userId: row.userId, version: row.version, requestId: requestId(), note: '' })
        ElMessage.success('已停用')
        load()
      } catch (e) {
        ElMessage.error(e.message || '停用失败')
      }
    }

    onMounted(load)

    return {
      pageError,
      query, status, page, limit, rows, total, loading, MEMBER_STATUS,
      profileVisible, profile, profileForm, saving,
      sourceLabel, reload, load, openProfile, saveProfile, enable, disable
    }
  }
}
</script>
