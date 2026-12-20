<template>
  <div class="page-card">
    <div class="page-head">
      <div>
        <h2>契约来源</h2>
        <div class="sub">登记业务系统的 OpenAPI 契约地址，平台按来源持续对账出工具。契约新增/修改/删除自动收敛，人工启停（工具目录页）不会被覆盖。</div>
      </div>
      <div>
        <el-button @click="load">刷新</el-button>
        <el-button :loading="syncingAll" @click="syncAll">全部对账</el-button>
        <el-button type="primary" @click="openForm()">新增来源</el-button>
      </div>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" show-icon :closable="false" style="margin-bottom:12px" />

    <div class="toolbar">
      <el-input v-model="keyword" placeholder="按 sourceKey / contractUrl 过滤" clearable style="width:280px" />
      <span class="hint">共 {{ filtered.length }} 个来源</span>
    </div>

    <el-table v-loading="loading" :data="filtered" border stripe row-key="sourceKey">
      <el-table-column type="expand">
        <template #default="{ row }">
          <div style="padding:4px 8px">
            <div class="hint">契约地址：<span class="mono">{{ row.contractUrl }}</span></div>
            <div class="hint">调用基地址：<span class="mono">{{ row.baseUrl || '（未配置）' }}</span></div>
            <div class="hint">
              服务凭证：{{ row.serviceKeyConfigured ? '已配置' : '未配置' }}
              <span v-if="row.contractHash" style="margin-left:10px">契约指纹：<span class="mono">{{ row.contractHash }}</span></span>
            </div>
            <div class="hint">最近尝试：{{ formatWhen(row.lastAttemptAt) }} · 最近成功：{{ formatWhen(row.lastSuccessAt) }}</div>
            <div v-if="row.lastError" style="color:#dc2626;margin-top:6px;font-size:13px">
              最近错误：{{ row.lastError }}
            </div>
            <div v-if="row.staleTools?.length" style="margin-top:6px">
              <span class="hint">契约已移除（软下线）：</span>
              <el-tag v-for="t in row.staleTools" :key="t" size="small" type="warning" style="margin:2px 4px 2px 0">{{ t }}</el-tag>
            </div>
            <div v-if="row.breakingChanges?.length" style="margin-top:6px">
              <span class="hint">破坏性变更：</span>
              <ul class="hint" style="margin:4px 0 0 18px">
                <li v-for="(b, i) in row.breakingChanges" :key="i">{{ formatBreaking(b) }}</li>
              </ul>
            </div>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="来源标识" min-width="150">
        <template #default="{ row }">
          <span class="mono">{{ row.sourceKey }}</span>
          <el-tag size="small" type="info" style="margin-left:6px">{{ row.origin === 'ADMIN' ? '管理端' : '配置文件' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType(row.status)">{{ row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="启用" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="工具数" width="90">
        <template #default="{ row }">{{ row.toolCount }}</template>
      </el-table-column>
      <el-table-column label="最近对账变化" min-width="200">
        <template #default="{ row }">
          <span class="hint">新增 {{ row.lastAdded }} · 更新 {{ row.lastUpdated }} · 下线 {{ row.lastStale }} · 破坏 {{ row.lastBreaking }}</span>
        </template>
      </el-table-column>
      <el-table-column label="最近成功" width="160">
        <template #default="{ row }">{{ formatWhen(row.lastSuccessAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="200" fixed="right">
        <template #default="{ row }">
          <el-button text type="primary" size="small" :loading="row._syncing" @click="syncOne(row)">对账</el-button>
          <el-button text type="primary" size="small" @click="openForm(row)">编辑</el-button>
          <el-button v-if="row.status !== 'RETIRED'" text type="danger" size="small" @click="retire(row)">下线</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="form.open" :title="form.editing ? `编辑来源 · ${form.sourceKey}` : '新增来源'" width="560px">
      <el-form label-width="110px">
        <el-form-item label="来源标识" required>
          <el-input v-model="form.sourceKey" :disabled="form.editing" placeholder="如 meeting-booking" />
        </el-form-item>
        <el-form-item label="契约地址" required>
          <el-input v-model="form.contractUrl" placeholder="http://host.docker.internal:8090/v3/api-docs" />
        </el-form-item>
        <el-form-item label="调用基地址">
          <el-input v-model="form.baseUrl" placeholder="留空时使用契约地址推导的源站" />
        </el-form-item>
        <el-form-item label="凭证头名称">
          <el-input v-model="form.serviceKeyName" placeholder="如 X-Service-Key" />
        </el-form-item>
        <el-form-item label="凭证值">
          <el-input v-model="form.serviceKeyValue" type="password" show-password
                    :placeholder="form.editing ? '留空表示保持原凭证不变' : '业务系统要求的服务凭证'" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
        </el-form-item>
      </el-form>
      <div class="hint">凭证只入不出：查询接口只显示是否已配置，不回显任何片段。</div>
      <template #footer>
        <el-button @click="form.open = false">取消</el-button>
        <el-button type="primary" :loading="form.submitting" @click="submitForm">保存并立即对账</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="result.open" title="对账结果" width="720px">
      <el-table :data="result.reports" border stripe max-height="420">
        <el-table-column prop="sourceKey" label="来源" min-width="130" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="statusType(row.status)">{{ row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="新增/更新/未变/下线/破坏" min-width="190">
          <template #default="{ row }">
            {{ row.added }} / {{ row.updated }} / {{ row.unchanged }} / {{ row.stale }} / {{ row.breaking }}
          </template>
        </el-table-column>
        <el-table-column label="错误" min-width="160">
          <template #default="{ row }"><span :style="{ color: row.error ? '#dc2626' : '' }">{{ row.error || '—' }}</span></template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request, formatWhen } from '../api/http'

const sources = ref([])
const keyword = ref('')
const loading = ref(false)
const loadError = ref('')
const syncingAll = ref(false)
const form = reactive({
  open: false, editing: false, sourceKey: '', contractUrl: '', baseUrl: '',
  serviceKeyName: '', serviceKeyValue: '', enabled: true, submitting: false
})
const result = reactive({ open: false, reports: [] })

const filtered = computed(() => {
  const k = keyword.value.trim().toLowerCase()
  if (!k) return sources.value
  return sources.value.filter(s =>
    (s.sourceKey || '').toLowerCase().includes(k) ||
    (s.contractUrl || '').toLowerCase().includes(k))
})

function statusType(status) {
  switch (status) {
    case 'OK': return 'success'
    case 'FAILED': return 'danger'
    case 'CONFLICT':
    case 'BUSY': return 'warning'
    default: return 'info'
  }
}

function formatBreaking(item) {
  if (item == null) return ''
  if (typeof item === 'string') return item
  return JSON.stringify(item)
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const data = await request('/admin/sources')
    sources.value = (data || []).map(s => ({ ...s, _syncing: false }))
  } catch (e) {
    loadError.value = e.message || '加载来源失败'
  } finally {
    loading.value = false
  }
}

async function syncAll() {
  syncingAll.value = true
  try {
    const reports = await request('/admin/sources/sync', { method: 'POST' })
    result.reports = reports || []
    result.open = true
    await load()
  } catch (e) {
    ElMessage.error(e.message || '对账失败')
  } finally {
    syncingAll.value = false
  }
}

async function syncOne(row) {
  row._syncing = true
  try {
    const report = await request(`/admin/sources/${encodeURIComponent(row.sourceKey)}/sync`, { method: 'POST' })
    result.reports = report ? [report] : []
    result.open = true
    await load()
  } catch (e) {
    ElMessage.error(e.message || '对账失败')
  } finally {
    row._syncing = false
  }
}

function openForm(row) {
  form.editing = !!row
  form.sourceKey = row?.sourceKey || ''
  form.contractUrl = row?.contractUrl || ''
  form.baseUrl = row?.baseUrl || ''
  form.serviceKeyName = ''
  form.serviceKeyValue = ''
  form.enabled = row ? !!row.enabled : true
  form.open = true
  // 编辑时凭证不回显；名称也不在 SourceView 中，保持为空即可，仅在新填时更新
}

async function submitForm() {
  const contractUrl = form.contractUrl.trim()
  if (!form.sourceKey.trim() || !contractUrl) {
    return ElMessage.warning('请填写来源标识与契约地址')
  }
  const payload = {
    contractUrl,
    baseUrl: form.baseUrl.trim() || null,
    serviceKeyName: form.serviceKeyName.trim() || null,
    serviceKeyValue: form.serviceKeyValue || null,
    enabled: form.enabled
  }
  form.submitting = true
  try {
    if (form.editing) {
      await request(`/admin/sources/${encodeURIComponent(form.sourceKey)}`, { method: 'PUT', body: payload })
    } else {
      await request('/admin/sources', {
        method: 'POST',
        body: { ...payload, sourceKey: form.sourceKey.trim() }
      })
    }
    ElMessage.success(form.editing ? '来源已更新并触发对账' : '来源已创建并触发对账')
    form.open = false
    await load()
  } catch (e) {
    ElMessage.error(e.message || '保存失败')
  } finally {
    form.submitting = false
  }
}

async function retire(row) {
  try {
    await ElMessageBox.confirm(
      `下线来源 ${row.sourceKey}？名下工具会立即软下线（不删行，来源恢复后可重新对账）。`,
      '下线来源', { type: 'warning', confirmButtonText: '下线', cancelButtonText: '取消' }
    )
  } catch (_) {
    return
  }
  try {
    await request(`/admin/sources/${encodeURIComponent(row.sourceKey)}`, { method: 'DELETE' })
    ElMessage.success('来源已下线')
    await load()
  } catch (e) {
    ElMessage.error(e.message || '下线失败')
  }
}

onMounted(load)
</script>
