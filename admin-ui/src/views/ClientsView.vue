<template>
  <div class="page-card">
    <div class="page-head">
      <div>
        <h2>调用方</h2>
        <div class="sub">API 客户端隔离不同入口（console / feishu 等）。客户端密钥只在创建成功时展示一次明文，库内只存摘要。</div>
      </div>
      <div>
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="openCreate">新建调用方</el-button>
      </div>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" show-icon :closable="false" style="margin-bottom:12px" />

    <el-table v-loading="loading" :data="clients" border stripe>
      <el-table-column prop="clientId" label="clientId" min-width="140" />
      <el-table-column prop="name" label="名称" min-width="150" />
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-switch :model-value="row.enabled" :loading="row._busy" @change="val => toggle(row, val)" />
        </template>
      </el-table-column>
      <el-table-column label="密钥" width="110">
        <template #default="{ row }">
          <el-tag size="small" :type="row.secretConfigured ? 'success' : 'info'">
            {{ row.secretConfigured ? '已配置' : '未配置' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="创建时间" width="170">
        <template #default="{ row }">{{ formatWhen(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <el-button text type="primary" size="small" @click="openDetail(row)">会话与用量</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="create.open" title="新建调用方" width="460px">
      <el-form label-width="90px">
        <el-form-item label="clientId" required>
          <el-input v-model="create.clientId" placeholder="字母、数字、点、下划线、连字符，最长 64" />
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="create.name" placeholder="如 飞书机器人 / 测试客户端" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="create.open = false">取消</el-button>
        <el-button type="primary" :loading="create.submitting" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="secret.open" title="客户端密钥（仅展示一次）" width="560px">
      <el-alert type="warning" :closable="false" show-icon
                title="请立即复制保存。关闭后无法再次查看，只能重新创建调用方。" style="margin-bottom:12px" />
      <el-descriptions :column="1" border>
        <el-descriptions-item label="clientId"><span class="mono">{{ secret.client?.clientId }}</span></el-descriptions-item>
        <el-descriptions-item label="名称">{{ secret.client?.name }}</el-descriptions-item>
        <el-descriptions-item label="clientSecret">
          <span class="mono" style="word-break:break-all">{{ secret.value }}</span>
        </el-descriptions-item>
      </el-descriptions>
      <template #footer>
        <el-button @click="secret.open = false">我已保存</el-button>
        <el-button type="primary" @click="copySecret">复制密钥</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="detail.open" :title="`调用方 ${detail.clientId} · 会话与用量`" width="760px">
      <div v-loading="detail.loading">
        <div v-if="detail.usage" class="stats-row">
          <div class="stat-chip"><b>{{ detail.usage.totalTokens }}</b>总 tokens</div>
          <div class="stat-chip"><b>{{ detail.usage.promptTokens }}</b>prompt</div>
          <div class="stat-chip"><b>{{ detail.usage.completionTokens }}</b>completion</div>
          <div class="stat-chip"><b>{{ detail.usage.calls }}</b>调用次数</div>
        </div>
        <el-table :data="detail.sessions" border stripe max-height="360">
          <el-table-column prop="sessionKey" label="会话标识" min-width="220" />
          <el-table-column prop="userId" label="用户 ID" width="100" />
          <el-table-column prop="clientId" label="调用方" width="120" />
          <el-table-column label="创建时间" width="170">
            <template #default="{ row }">{{ formatWhen(row.createdAt) }}</template>
          </el-table-column>
        </el-table>
      </div>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request, formatWhen } from '../api/http'

const clients = ref([])
const loading = ref(false)
const loadError = ref('')
const create = reactive({ open: false, clientId: '', name: '', submitting: false })
const secret = reactive({ open: false, client: null, value: '' })
const detail = reactive({ open: false, clientId: '', loading: false, usage: null, sessions: [] })

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const data = await request('/admin/clients')
    clients.value = (data || []).map(c => ({ ...c, _busy: false }))
  } catch (e) {
    loadError.value = e.message || '加载调用方失败'
  } finally {
    loading.value = false
  }
}

function openCreate() {
  create.clientId = ''
  create.name = ''
  create.open = true
}

async function submitCreate() {
  const clientId = create.clientId.trim()
  const name = create.name.trim()
  if (!clientId || !name) return ElMessage.warning('请填写 clientId 与名称')
  create.submitting = true
  try {
    const result = await request('/admin/clients', { method: 'POST', body: { clientId, name } })
    create.open = false
    secret.client = result.client
    secret.value = result.secret
    secret.open = true
    await load()
  } catch (e) {
    ElMessage.error(e.message || '创建失败')
  } finally {
    create.submitting = false
  }
}

async function copySecret() {
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(secret.value)
    } else {
      const ta = document.createElement('textarea')
      ta.value = secret.value
      ta.style.position = 'fixed'
      ta.style.opacity = '0'
      document.body.appendChild(ta)
      ta.select()
      document.execCommand('copy')
      ta.remove()
    }
    ElMessage.success('已复制')
  } catch (_) {
    ElMessage.warning('复制失败，请手动选中复制')
  }
}

async function toggle(row, enabled) {
  if (row.clientId === 'console' && !enabled) {
    ElMessage.warning('内置 console 调用方不允许停用')
    return
  }
  if (!enabled) {
    try {
      await ElMessageBox.confirm(`停用后使用 ${row.clientId} 的入口将无法通过身份交换，确认停用？`, '停用调用方', {
        type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消'
      })
    } catch (_) {
      return
    }
  }
  row._busy = true
  try {
    await request(`/admin/clients/${encodeURIComponent(row.clientId)}/enabled?enabled=${enabled}`, { method: 'PUT' })
    row.enabled = enabled
    ElMessage.success(enabled ? '已启用' : '已停用')
  } catch (e) {
    ElMessage.error(e.message || '操作失败')
  } finally {
    row._busy = false
  }
}

async function openDetail(row) {
  detail.open = true
  detail.clientId = row.clientId
  detail.loading = true
  detail.usage = null
  detail.sessions = []
  try {
    const [usage, sessions] = await Promise.all([
      request(`/admin/clients/${encodeURIComponent(row.clientId)}/usage`),
      request(`/admin/clients/${encodeURIComponent(row.clientId)}/sessions`)
    ])
    detail.usage = usage
    detail.sessions = sessions || []
  } catch (e) {
    ElMessage.error(e.message || '加载失败')
  } finally {
    detail.loading = false
  }
}

onMounted(load)
</script>
