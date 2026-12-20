<template>
  <div class="page-card">
    <div class="page-head">
      <div>
        <h2>角色权限</h2>
        <div class="sub">平台内置权限码与业务契约声明的权限码汇总在这里；按角色勾选后保存，下一个请求生效。</div>
      </div>
      <el-button @click="load">刷新</el-button>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" show-icon :closable="false" style="margin-bottom:12px" />
    <el-alert v-if="!loadError" type="info" :closable="false" style="margin-bottom:12px"
              title="「*」表示该角色拥有全部权限；自定义权限可手动追加到下方输入框。" />

    <div v-loading="loading" class="role-grid">
      <div v-for="role in roles" :key="role.code" class="role-card">
        <div class="role-head">
          <div>
            <b>{{ role.name }}</b>
            <span class="mono hint" style="margin-left:6px">{{ role.code }}</span>
            <el-tag v-if="role.builtin" size="small" type="info" style="margin-left:6px">内置</el-tag>
          </div>
          <el-button type="primary" size="small" :loading="saving[role.code]"
                     :disabled="!dirty(role)" @click="save(role.code)">保存</el-button>
        </div>
        <div v-if="role.description" class="hint" style="margin-bottom:10px">{{ role.description }}</div>

        <el-checkbox-group v-model="draft[role.code]" class="perm-group">
          <el-checkbox v-for="p in allPermissions" :key="p" :value="p">
            <span class="mono">{{ p }}</span>
            <span v-if="PERM_DESC[p]" class="hint" style="margin-left:4px">（{{ PERM_DESC[p] }}）</span>
          </el-checkbox>
        </el-checkbox-group>

        <div class="add-row">
          <el-input v-model="custom[role.code]" size="small" placeholder="追加自定义权限码，如 booking:list"
                    @keyup.enter="addCustom(role.code)" />
          <el-button size="small" @click="addCustom(role.code)">追加</el-button>
        </div>
        <div v-if="draft[role.code]?.some(p => !allPermissions.includes(p))" class="hint" style="margin-top:8px">
          已包含集合外权限：{{ draft[role.code].filter(p => !allPermissions.includes(p)).join('、') }}
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { request } from '../api/http'

const PERM_DESC = {
  '*': '全部权限',
  'admin:console': '用户/映射/身份/调用方管理',
  'admin:rbac': '角色权限配置',
  'admin:source': '契约来源管理',
  'admin:tool': '工具启停',
  'admin:knowledge': '知识库管理'
}

const roles = ref([])
const knownPermissions = ref([])
const loading = ref(false)
const loadError = ref('')
const draft = reactive({})
const original = reactive({})
const saving = reactive({})
const custom = reactive({})

const allPermissions = computed(() => {
  const set = new Set([...knownPermissions.value])
  for (const list of Object.values(draft)) {
    for (const p of list || []) set.add(p)
  }
  return Array.from(set).sort()
})

function dirty(code) {
  const a = [...(draft[code] || [])].sort().join('|')
  const b = [...(original[code] || [])].sort().join('|')
  return a !== b
}

function addCustom(code) {
  const value = (custom[code] || '').trim()
  if (!value) return
  if (!draft[code]) draft[code] = []
  if (!draft[code].includes(value)) draft[code].push(value)
  custom[code] = ''
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const [roleList, permList] = await Promise.all([
      request('/admin/rbac/roles'),
      request('/admin/rbac/permissions')
    ])
    roles.value = roleList || []
    knownPermissions.value = permList || []
    for (const role of roles.value) {
      const perms = Array.isArray(role.permissions) ? [...role.permissions] : []
      draft[role.code] = perms
      original[role.code] = [...perms]
      custom[role.code] = ''
    }
  } catch (e) {
    loadError.value = e.message || '加载 RBAC 失败'
  } finally {
    loading.value = false
  }
}

async function save(code) {
  saving[code] = true
  try {
    await request(`/admin/rbac/roles/${encodeURIComponent(code)}/permissions`, {
      method: 'PUT',
      body: { permissions: draft[code] || [] }
    })
    original[code] = [...(draft[code] || [])]
    ElMessage.success('权限已保存')
  } catch (e) {
    ElMessage.error(e.message || '保存失败')
  } finally {
    saving[code] = false
  }
}

onMounted(load)
</script>

<style scoped>
.role-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(320px, 1fr));
  gap: 14px;
}
.role-card {
  border: 1px solid var(--border);
  border-radius: 10px;
  padding: 14px 16px;
  background: #fafbfd;
}
.role-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
}
.perm-group {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-bottom: 10px;
}
.add-row {
  display: flex;
  gap: 8px;
}
</style>
