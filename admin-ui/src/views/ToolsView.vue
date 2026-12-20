<template>
  <div class="page-card">
    <div class="page-head">
      <div>
        <h2>工具目录</h2>
        <div class="sub">工具定义由业务系统契约对账写入，这里只读并做人工启停；契约状态（是否仍存在）与人工状态（是否启用）相互独立。</div>
      </div>
      <el-button @click="load">刷新</el-button>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" show-icon :closable="false" style="margin-bottom:12px" />

    <div class="toolbar">
      <el-input v-model="keyword" placeholder="按工具名 / 描述 / 来源过滤" clearable style="width:280px" />
      <el-select v-model="sourceFilter" placeholder="全部来源" clearable style="width:200px">
        <el-option label="全部来源" value="" />
        <el-option v-for="s in sourceKeys" :key="s" :label="s" :value="s" />
      </el-select>
      <span class="hint">共 {{ filtered.length }} / {{ tools.length }} 个工具</span>
    </div>

    <el-table v-loading="loading" :data="filtered" border stripe>
      <el-table-column label="工具名" min-width="200">
        <template #default="{ row }">
          <span class="mono">{{ row.name }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="description" label="描述（模型据此选工具）" min-width="260" show-overflow-tooltip />
      <el-table-column label="HTTP" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <el-tag size="small" type="info" style="margin-right:6px">{{ row.httpMethod }}</el-tag>
          <span class="mono" style="font-size:12px">{{ row.urlTemplate }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="sourceKey" label="来源" width="140" />
      <el-table-column label="权限要求" min-width="150">
        <template #default="{ row }">
          <el-tag v-if="row.requiredPermission" size="small" type="warning">{{ row.requiredPermission }}</el-tag>
          <span v-else class="hint">无</span>
        </template>
      </el-table-column>
      <el-table-column label="标记" width="150">
        <template #default="{ row }">
          <el-tag v-if="row.requireConfirm" size="small" type="danger">敏感确认</el-tag>
          <el-tag v-if="!row.present" size="small" type="info">契约已移除</el-tag>
          <span v-if="row.requireConfirm && row.present" class="hint"> </span>
        </template>
      </el-table-column>
      <el-table-column label="人工启用" width="110">
        <template #default="{ row }">
          <el-switch :model-value="row.enabled" :loading="row._busy" :disabled="!row.present"
                     @change="val => toggle(row, val)" />
        </template>
      </el-table-column>
      <el-table-column label="更新时间" width="160">
        <template #default="{ row }">{{ formatWhen(row.updatedAt) }}</template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request, formatWhen } from '../api/http'

const tools = ref([])
const loading = ref(false)
const loadError = ref('')
const keyword = ref('')
const sourceFilter = ref('')

const sourceKeys = computed(() => {
  const set = new Set()
  for (const t of tools.value) if (t.sourceKey) set.add(t.sourceKey)
  return Array.from(set).sort()
})

const filtered = computed(() => {
  const k = keyword.value.trim().toLowerCase()
  return tools.value.filter(t => {
    if (sourceFilter.value && t.sourceKey !== sourceFilter.value) return false
    if (!k) return true
    return (t.name || '').toLowerCase().includes(k) ||
      (t.description || '').toLowerCase().includes(k) ||
      (t.sourceKey || '').toLowerCase().includes(k)
  })
})

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const data = await request('/admin/tools')
    tools.value = (data || []).map(t => ({ ...t, _busy: false }))
  } catch (e) {
    loadError.value = e.message || '加载工具失败'
  } finally {
    loading.value = false
  }
}

async function toggle(row, enabled) {
  if (!enabled) {
    try {
      await ElMessageBox.confirm(
        `停用工具 ${row.name} 后，模型清单与调用都会立即移除它。确认停用？`,
        '停用工具', { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' }
      )
    } catch (_) {
      return
    }
  }
  row._busy = true
  try {
    await request(`/admin/tools/${row.id}/enabled?enabled=${enabled}`, { method: 'PUT' })
    row.enabled = enabled
    ElMessage.success(enabled ? '工具已启用' : '工具已停用')
  } catch (e) {
    ElMessage.error(e.message || '操作失败')
  } finally {
    row._busy = false
  }
}

onMounted(load)
</script>
