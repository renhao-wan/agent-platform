<template>
  <div class="page-card">
    <div class="page-head">
      <div>
        <h2>用户管理</h2>
        <div class="sub">创建账号、停用/启用、调整角色。停用会立即在下一个请求生效；密码只在创建时设置。</div>
      </div>
      <div>
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="openCreate">新建用户</el-button>
      </div>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" show-icon :closable="false" style="margin-bottom:12px" />

    <el-table v-loading="loading" :data="users" border stripe>
      <el-table-column prop="id" label="ID" width="80" />
      <el-table-column prop="username" label="用户名" min-width="140" />
      <el-table-column label="角色" min-width="210">
        <template #default="{ row }">
          <el-select :model-value="row.role" size="small" style="width:190px" @change="val => changeRole(row, val)">
            <el-option v-for="r in roleOptions" :key="r.code" :label="`${r.name}（${r.code}）`" :value="r.code" />
          </el-select>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-switch :model-value="row.enabled" :loading="row._busy"
                     @change="val => toggleEnabled(row, val)" />
        </template>
      </el-table-column>
      <el-table-column label="创建时间" width="170">
        <template #default="{ row }">{{ formatWhen(row.createdAt) }}</template>
      </el-table-column>
    </el-table>

    <div class="hint" style="margin-top:12px">
      服务端保护：不能停用自己、不能修改自己的角色，且始终保持至少一个启用中的管理员。
    </div>

    <el-dialog v-model="create.open" title="新建用户" width="460px">
      <el-form label-width="84px">
        <el-form-item label="用户名" required>
          <el-input v-model="create.username" placeholder="3-32 位字母、数字、点、下划线或连字符" />
        </el-form-item>
        <el-form-item label="初始密码" required>
          <el-input v-model="create.password" type="password" show-password placeholder="8-128 位" />
        </el-form-item>
        <el-form-item label="角色" required>
          <el-select v-model="create.role" style="width:100%">
            <el-option v-for="r in roleOptions" :key="r.code" :label="`${r.name}（${r.code}）`" :value="r.code" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="create.open = false">取消</el-button>
        <el-button type="primary" :loading="create.submitting" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request, formatWhen } from '../api/http'
import { hasPerm } from '../stores/auth'

const users = ref([])
const roles = ref([])
const roleOptions = ref([])
const loading = ref(false)
const loadError = ref('')
const create = reactive({ open: false, username: '', password: '', role: 'STAFF', submitting: false })

async function loadRoles() {
  try {
    roles.value = await request('/admin/rbac/roles')
    roleOptions.value = roles.value.map(r => ({ code: r.code, name: r.name }))
  } catch (_) {
    roleOptions.value = [
      { code: 'ADMIN', name: '管理员' },
      { code: 'STAFF', name: '员工' }
    ]
  }
  if (!roleOptions.value.some(r => r.code === create.role)) {
    create.role = roleOptions.value.length ? roleOptions.value[roleOptions.value.length - 1].code : 'STAFF'
  }
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const data = await request('/admin/users')
    users.value = (data || []).map(u => ({ ...u, _busy: false }))
  } catch (e) {
    loadError.value = e.message || '加载用户失败'
  } finally {
    loading.value = false
  }
}

function openCreate() {
  create.username = ''
  create.password = ''
  create.open = true
}

async function submitCreate() {
  if (!create.username.trim()) return ElMessage.warning('请输入用户名')
  if (create.password.length < 8) return ElMessage.warning('密码至少 8 位')
  create.submitting = true
  try {
    await request('/admin/users', {
      method: 'POST',
      body: { username: create.username.trim(), password: create.password, role: create.role }
    })
    ElMessage.success('用户已创建')
    create.open = false
    await load()
  } catch (e) {
    ElMessage.error(e.message || '创建失败')
  } finally {
    create.submitting = false
  }
}

async function toggleEnabled(row, enabled) {
  if (!enabled) {
    try {
      await ElMessageBox.confirm(`停用后「${row.username}」将无法登录，确认停用？`, '停用用户', {
        type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消'
      })
    } catch (_) {
      return
    }
  }
  row._busy = true
  try {
    await request(`/admin/users/${row.id}/enabled?enabled=${enabled}`, { method: 'PUT' })
    row.enabled = enabled
    ElMessage.success(enabled ? '已启用' : '已停用')
  } catch (e) {
    ElMessage.error(e.message || '操作失败')
  } finally {
    row._busy = false
  }
}

async function changeRole(row, role) {
  if (role === row.role) return
  try {
    await ElMessageBox.confirm(`确认把「${row.username}」的角色改为 ${role}？`, '修改角色', {
      type: 'warning', confirmButtonText: '确认修改', cancelButtonText: '取消'
    })
  } catch (_) {
    return
  }
  row._busy = true
  try {
    await request(`/admin/users/${row.id}/role`, { method: 'PUT', body: { role } })
    row.role = role
    ElMessage.success('角色已更新')
    await load()
  } catch (e) {
    ElMessage.error(e.message || '修改角色失败')
  } finally {
    row._busy = false
  }
}

onMounted(async () => {
  // 有 RBAC 权限时取真实角色列表，否则用内置角色兜底
  if (hasPerm('admin:rbac')) await loadRoles()
  else roleOptions.value = [{ code: 'ADMIN', name: '管理员' }, { code: 'STAFF', name: '员工' }]
  await load()
})
</script>
