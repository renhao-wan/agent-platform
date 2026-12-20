<template>
  <div class="page-card">
    <div class="page-head">
      <div>
        <h2>入站身份绑定</h2>
        <div class="sub">外部身份（provider + 外部用户标识）↔ 平台用户。飞书用户首次对话时按 open_id 查找绑定，未绑定会被拒绝并提示联系管理员。</div>
      </div>
      <div>
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="openBind">新增绑定</el-button>
      </div>
    </div>

    <div class="toolbar">
      <el-select v-model="filter.provider" placeholder="全部 provider" clearable style="width:200px" @change="load">
        <el-option label="全部" value="" />
        <el-option label="feishu" value="feishu" />
        <el-option label="local" value="local" />
      </el-select>
      <span class="hint">共 {{ identities.length }} 条</span>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" show-icon :closable="false" style="margin-bottom:12px" />

    <el-table v-loading="loading" :data="identities" border stripe>
      <el-table-column prop="provider" label="Provider" width="120" />
      <el-table-column prop="externalUserId" label="外部用户标识" min-width="220" />
      <el-table-column label="平台用户" min-width="180">
        <template #default="{ row }">
          <span>#{{ row.userId }}</span>
          <span v-if="userLabel(row.userId)" class="hint" style="margin-left:6px">{{ userLabel(row.userId) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="更新时间" width="170">
        <template #default="{ row }">{{ formatWhen(row.updatedAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="100" fixed="right">
        <template #default="{ row }">
          <el-button text type="danger" size="small" @click="unbind(row)">解绑</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="bind.open" title="新增/覆盖身份绑定" width="480px">
      <el-form label-width="110px">
        <el-form-item label="Provider" required>
          <el-select v-model="bind.provider" filterable allow-create default-first-option style="width:100%">
            <el-option label="feishu" value="feishu" />
            <el-option label="local" value="local" />
          </el-select>
        </el-form-item>
        <el-form-item label="外部用户标识" required>
          <el-input v-model="bind.externalUserId" placeholder="飞书用户填 open_id（ou_ 开头）" />
        </el-form-item>
        <el-form-item label="平台用户" required>
          <el-select v-model="bind.userId" filterable placeholder="选择平台用户" style="width:100%">
            <el-option v-for="u in users" :key="u.id"
                       :label="`#${u.id} ${u.username}（${u.role}${u.enabled ? '' : '，已停用'}）`" :value="u.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="bind.open = false">取消</el-button>
        <el-button type="primary" :loading="bind.submitting" @click="submitBind">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request, formatWhen } from '../api/http'

const identities = ref([])
const users = ref([])
const loading = ref(false)
const loadError = ref('')
const filter = reactive({ provider: '' })
const bind = reactive({ open: false, provider: 'feishu', externalUserId: '', userId: null, submitting: false })

function userLabel(id) {
  const user = users.value.find(u => u.id === id)
  return user ? `@${user.username}` : ''
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const q = filter.provider ? `?provider=${encodeURIComponent(filter.provider)}` : ''
    identities.value = (await request(`/admin/identities${q}`)) || []
  } catch (e) {
    loadError.value = e.message || '加载身份绑定失败'
  } finally {
    loading.value = false
  }
}

async function loadUsers() {
  try {
    users.value = (await request('/admin/users')) || []
  } catch (_) {
    users.value = []
  }
}

function openBind() {
  bind.provider = filter.provider || 'feishu'
  bind.externalUserId = ''
  bind.userId = null
  bind.open = true
}

async function submitBind() {
  const provider = bind.provider.trim()
  const externalUserId = bind.externalUserId.trim()
  if (!provider || !externalUserId || bind.userId == null) {
    return ElMessage.warning('请填写 provider、外部用户标识并选择平台用户')
  }
  bind.submitting = true
  try {
    await request(`/admin/identities/${encodeURIComponent(provider)}/${encodeURIComponent(externalUserId)}`, {
      method: 'PUT',
      body: { userId: bind.userId }
    })
    ElMessage.success('绑定已保存')
    bind.open = false
    await load()
  } catch (e) {
    ElMessage.error(e.message || '保存失败')
  } finally {
    bind.submitting = false
  }
}

async function unbind(row) {
  try {
    await ElMessageBox.confirm(
      `解绑 ${row.provider} / ${row.externalUserId}？解绑后该外部用户将无法通过该身份进入平台。`,
      '解绑身份', { type: 'warning', confirmButtonText: '解绑', cancelButtonText: '取消' }
    )
  } catch (_) {
    return
  }
  try {
    await request(`/admin/identities/${encodeURIComponent(row.provider)}/${encodeURIComponent(row.externalUserId)}`, {
      method: 'DELETE'
    })
    ElMessage.success('已解绑')
    await load()
  } catch (e) {
    ElMessage.error(e.message || '解绑失败')
  }
}

onMounted(async () => {
  await Promise.all([load(), loadUsers()])
})
</script>
