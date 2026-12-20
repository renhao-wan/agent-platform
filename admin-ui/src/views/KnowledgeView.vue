<template>
  <div class="page-card">
    <div class="page-head">
      <div>
        <h2>知识检索</h2>
        <div class="sub">用指定角色跑一次真实检索，观察命中片段与 SQL 级权限过滤效果（例如切换 STAFF 验证受限文档不可见）。</div>
      </div>
      <div>
        <el-button :loading="reindexing" @click="reindex(false)">增量重建索引</el-button>
        <el-button :loading="reindexing" @click="reindex(true)">强制全量重建</el-button>
      </div>
    </div>

    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" style="margin-bottom:12px" />

    <div class="toolbar">
      <el-input v-model="query" placeholder="输入检索问题，如：请假制度怎么规定？" clearable style="width:380px"
                @keyup.enter="search" />
      <el-select v-model="role" clearable placeholder="指定角色（留空按当前角色）" style="width:220px">
        <el-option label="管理员 ADMIN" value="ADMIN" />
        <el-option label="员工 STAFF" value="STAFF" />
      </el-select>
      <el-input-number v-model="topK" :min="1" :max="10" style="width:110px" />
      <el-button type="primary" :loading="searching" @click="search">检索</el-button>
    </div>

    <div v-if="result" class="stats-row">
      <div class="stat-chip"><b>模式</b>{{ result.mode || '—' }}</div>
      <div class="stat-chip"><b>耗时</b>{{ result.elapsedMs ?? '—' }} ms</div>
      <div class="stat-chip"><b>命中</b>{{ result.hits?.length || 0 }} 条</div>
    </div>

    <div v-if="result && !result.hits?.length" class="hint">没有命中任何知识片段。</div>
    <div v-for="(hit, i) in result?.hits || []" :key="i" class="kb-hit">
      <div class="kb-head">
        <span class="kb-title">{{ hit.title || '未命名文档' }}</span>
        <el-tag v-if="hit.section" size="small" type="info">{{ hit.section }}</el-tag>
        <span class="kb-score">score {{ formatScore(hit.score) }}</span>
      </div>
      <div class="node-content">{{ hit.text }}</div>
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request } from '../api/http'
import { auth } from '../stores/auth'

const query = ref('')
const role = ref('')
const topK = ref(4)
const searching = ref(false)
const reindexing = ref(false)
const error = ref('')
const result = ref(null)

function formatScore(score) {
  if (score == null) return '—'
  return Number(score).toFixed(4)
}

async function search() {
  const q = query.value.trim()
  if (!q) return ElMessage.warning('请输入检索问题')
  searching.value = true
  error.value = ''
  try {
    result.value = await request('/admin/knowledge/search', {
      method: 'POST',
      body: { query: q, role: role.value || auth.role || null, topK: topK.value }
    })
  } catch (e) {
    error.value = e.message || '检索失败'
    result.value = null
  } finally {
    searching.value = false
  }
}

async function reindex(force) {
  if (force) {
    try {
      await ElMessageBox.confirm('强制全量重建会重算全部文档向量并消耗 embedding 额度，确认继续？', '强制重建索引', {
        type: 'warning', confirmButtonText: '开始重建', cancelButtonText: '取消'
      })
    } catch (_) {
      return
    }
  }
  reindexing.value = true
  error.value = ''
  try {
    const res = await request(`/admin/knowledge/reindex?force=${force}`, { method: 'POST' })
    ElMessage.success(`索引任务已提交（jobId: ${res?.jobId ?? '—'}）`)
  } catch (e) {
    error.value = e.message || '提交索引任务失败'
  } finally {
    reindexing.value = false
  }
}

onMounted(() => {
  role.value = auth.role || ''
})
</script>
