<template>
  <div class="chat-layout">
    <aside class="chat-side">
      <el-button type="primary" :disabled="busy" @click="newChat">新建对话</el-button>

      <h4>历史会话</h4>
      <div v-if="!sessions.length" class="hint">暂无历史会话</div>
      <div v-for="s in sessions" :key="s.sessionKey" class="session-item"
           :class="{ active: s.sessionKey === sessionKey }" @click="openSession(s.sessionKey)">
        <div style="min-width:0;flex:1">
          <div class="t">{{ s.title || '新对话' }}</div>
          <div class="d">{{ formatWhen(s.createdAt) }}</div>
        </div>
        <el-button text size="small" :disabled="busy" @click.stop="removeSession(s.sessionKey)">删</el-button>
      </div>

      <h4>当前会话</h4>
      <div class="hint mono" style="word-break:break-all">{{ sessionKey || '（发送首条消息后建立）' }}</div>
      <div v-if="usage" class="hint">
        累计 {{ usage.totalTokens }} tokens（prompt {{ usage.promptTokens }} / completion {{ usage.completionTokens }}，{{ usage.calls }} 次）
      </div>

      <h4>可用工具（{{ tools.length }}）</h4>
      <div v-if="!tools.length" class="hint">暂无启用工具</div>
      <div v-for="t in tools" :key="t.name" class="hint" style="margin-bottom:6px">
        <span class="mono" style="color:#303133">{{ t.name }}</span>
        <el-tag v-if="t.requiredPermission" size="small" type="info" style="margin-left:4px">
          {{ t.requiredPermission }}
        </el-tag>
        <div>{{ t.description }}</div>
      </div>
    </aside>

    <section class="chat-main">
      <div class="chat-meta">
        <span>traceId：<span class="mono">{{ traceId || '—' }}</span></span>
        <el-tag size="small" :type="statusType">{{ statusText }}</el-tag>
        <span>工具调用 {{ toolSteps }} 次</span>
        <span v-if="errorHint" style="color:#dc2626">{{ errorHint }}</span>
      </div>

      <div ref="traceEl" class="chat-trace">
        <div v-if="!nodes.length" class="chat-empty">
          输入问题开始调试。SSE 事件会按阶段展示决策计划、工具调用、确认请求与最终回答。
        </div>
        <div v-for="(node, idx) in nodes" :key="idx" class="trace-node" :class="node.type">
          <div class="node-head">
            <el-tag size="small" :type="node.tagType || 'info'">{{ node.label }}</el-tag>
            <span>{{ node.time }}</span>
            <span v-if="node.meta">{{ node.meta }}</span>
          </div>
          <div v-if="node.type === 'answer'" class="node-content" v-html="renderMarkdown(node.content)" />
          <div v-else class="node-content" :class="{ 'tool-error': node.error }">{{ node.content }}</div>
        </div>
      </div>

      <div v-if="confirm.open" class="confirm-box">
        <div class="msg">敏感操作需要人工确认：<b>{{ confirm.message }}</b></div>
        <el-button type="primary" :loading="confirm.submitting" @click="confirmAction(true)">允许执行</el-button>
        <el-button :loading="confirm.submitting" @click="confirmAction(false)">拒绝</el-button>
      </div>

      <div class="chat-composer">
        <el-input v-model="input" type="textarea" :rows="2" resize="none" :disabled="busy"
                  placeholder="输入问题，Ctrl + Enter 发送" @keydown.ctrl.enter.prevent="send" />
        <el-button type="primary" :loading="busy" :disabled="busy || !input.trim()" @click="send">发送</el-button>
      </div>
    </section>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref, nextTick } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { request, formatWhen } from '../api/http'
import { auth, clearAuth } from '../stores/auth'
import { renderMarkdown } from '../utils/markdown'

const SESSION_STORAGE_KEY = 'idt_admin_chat_session'

const router = useRouter()
const traceEl = ref(null)
const sessions = ref([])
const tools = ref([])
const sessionKey = ref(sessionStorage.getItem(SESSION_STORAGE_KEY) || null)
const traceId = ref('')
const nodes = ref([])
const usage = ref(null)
const input = ref('')
const busy = ref(false)
const toolSteps = ref(0)
const statusText = ref('空闲')
const statusType = ref('info')
const errorHint = ref('')
const confirm = reactive({ open: false, token: '', message: '', submitting: false })

let pendingToolAt = null

function nowTime() {
  const d = new Date()
  const p = n => String(n).padStart(2, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

function makeNode(type, label, content, { tagType = 'info', meta = '', error = false } = {}) {
  return { type, label, content: content == null ? '' : String(content), tagType, meta, time: nowTime(), error }
}

function setStatus(text, type = 'info') {
  statusText.value = text
  statusType.value = type
}

function scrollToBottom() {
  nextTick(() => {
    if (traceEl.value) traceEl.value.scrollTop = traceEl.value.scrollHeight
  })
}

function prettyArguments(raw) {
  if (raw == null || raw === '') return '{}'
  if (typeof raw === 'object') return JSON.stringify(raw, null, 2)
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch (_) {
    return String(raw)
  }
}

function summarizeToolResult(raw) {
  const text = String(raw == null ? '' : raw)
  let summary = ''
  let bad = false
  try {
    const j = JSON.parse(text)
    if (j && typeof j.code === 'number') bad = j.code !== 0
    if (j && Array.isArray(j.data)) summary = `返回 ${j.data.length} 条记录`
    else if (j && j.data && typeof j.data === 'object') summary = JSON.stringify(j.data)
    else if (j && j.message) summary = j.message
    else if (j && typeof j === 'object') summary = JSON.stringify(j)
  } catch (_) {
    summary = text
    bad = /权限不足|失败|未配置|error/i.test(text)
  }
  return { summary: summary.slice(0, 300), bad }
}

function applyEvent(name, data) {
  data = data || {}
  switch (name) {
    case 'session':
      if (data.sessionKey) {
        sessionKey.value = data.sessionKey
        sessionStorage.setItem(SESSION_STORAGE_KEY, data.sessionKey)
      }
      if (data.traceId) traceId.value = data.traceId
      loadSessions()
      break
    case 'plan': {
      const steps = Array.isArray(data.steps) ? data.steps : []
      nodes.value.push(makeNode('plan', '决策计划',
        steps.map((s, i) => `${i + 1}. ${typeof s === 'string' ? s : JSON.stringify(s)}`).join('\n')))
      break
    }
    case 'tool_call':
      toolSteps.value += 1
      pendingToolAt = performance.now()
      setStatus(`调用 ${data.tool || '工具'}…`, 'warning')
      nodes.value.push(makeNode('tool_call', `调用工具 · ${data.tool || ''}`,
        prettyArguments(data.arguments), { tagType: 'warning' }))
      break
    case 'tool_result': {
      const duration = pendingToolAt == null ? null : Math.max(0, Math.round(performance.now() - pendingToolAt))
      pendingToolAt = null
      const { summary, bad } = summarizeToolResult(data.summary)
      if (/权限不足/.test(String(data.summary || ''))) errorHint.value = '本次工具调用被权限闸门 2 拒绝'
      nodes.value.push(makeNode('tool_result', `工具结果 · ${data.tool || ''}`, `→ ${summary}`, {
        tagType: bad ? 'danger' : 'success',
        meta: duration == null ? '' : `${duration} ms`,
        error: bad
      }))
      setStatus('推理中…', 'warning')
      break
    }
    case 'confirm_request':
      confirm.open = true
      confirm.token = data.confirmToken || ''
      confirm.message = data.message || '是否允许执行该操作？'
      confirm.submitting = false
      setStatus('等待人工确认', 'warning')
      nodes.value.push(makeNode('confirm_request', '等待人工确认', data.message || '', { tagType: 'warning' }))
      break
    case 'answer': {
      const content = data.content || ''
      const last = nodes.value[nodes.value.length - 1]
      if (last && last.type === 'answer' && last.streaming) {
        last.content += content
      } else {
        nodes.value.push({ ...makeNode('answer', '最终回答', content, { tagType: 'success' }), streaming: true })
      }
      setStatus('已生成回答', 'success')
      break
    }
    case 'error':
      if (data.traceId) traceId.value = data.traceId
      confirm.open = false
      setStatus('空闲')
      nodes.value.push(makeNode('error', '平台错误',
        (data.message || '未知错误') + (data.traceId ? `（traceId ${data.traceId}）` : ''),
        { tagType: 'danger', error: true }))
      break
    case 'done': {
      confirm.open = false
      setStatus('空闲')
      const parts = []
      if (data.steps != null) parts.push(`${data.steps} 步`)
      if (data.elapsedMs != null) parts.push(`${(data.elapsedMs / 1000).toFixed(1)} 秒`)
      if (data.totalTokens != null) parts.push(`${Number(data.totalTokens).toLocaleString('zh-CN')} tokens`)
      nodes.value.push(makeNode('done', '本轮完成', parts.length ? `本轮完成 · ${parts.join(' · ')}` : '本轮执行结束'))
      break
    }
    default:
      break
  }
  scrollToBottom()
}

async function loadSessions() {
  try {
    sessions.value = await request('/api/v1/sessions')
  } catch (_) {
    // 历史列表失败不打断对话
  }
}

async function refreshUsage() {
  if (!sessionKey.value) {
    usage.value = null
    return
  }
  try {
    usage.value = await request(`/api/v1/sessions/${encodeURIComponent(sessionKey.value)}/usage`)
  } catch (_) {
    usage.value = null
  }
}

async function loadTools() {
  try {
    tools.value = await request('/api/v1/tools')
  } catch (_) {
    tools.value = []
  }
}

function resetTrace() {
  nodes.value = []
  toolSteps.value = 0
  pendingToolAt = null
  traceId.value = ''
  errorHint.value = ''
  confirm.open = false
  setStatus('空闲')
}

function newChat() {
  if (busy.value) return
  sessionKey.value = null
  sessionStorage.removeItem(SESSION_STORAGE_KEY)
  usage.value = null
  input.value = ''
  resetTrace()
}

async function openSession(key) {
  if (busy.value || key === sessionKey.value) return
  try {
    const messages = await request(`/api/v1/sessions/${encodeURIComponent(key)}/messages`)
    resetTrace()
    sessionKey.value = key
    sessionStorage.setItem(SESSION_STORAGE_KEY, key)
    for (const m of messages || []) {
      if (m.role === 'USER') {
        nodes.value.push(makeNode('user', `用户 · ${formatWhen(m.createdAt)}`, m.content || '', { tagType: 'primary' }))
      } else if (m.role === 'ASSISTANT') {
        nodes.value.push(makeNode('answer', `历史回答 · ${formatWhen(m.createdAt)}`, m.content || '', { tagType: 'success' }))
      }
    }
    await refreshUsage()
    scrollToBottom()
  } catch (e) {
    ElMessage.error(e.message || '打开会话失败')
  }
}

async function removeSession(key) {
  if (busy.value) return
  try {
    await ElMessageBox.confirm('删除后该会话的历史消息不可恢复，确认删除？', '删除会话', {
      type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消'
    })
  } catch (_) {
    return
  }
  try {
    await request(`/api/v1/sessions/${encodeURIComponent(key)}`, { method: 'DELETE' })
    if (key === sessionKey.value) newChat()
    await loadSessions()
    ElMessage.success('会话已删除')
  } catch (e) {
    ElMessage.error(e.message || '删除会话失败')
  }
}

async function confirmAction(approved) {
  const token = confirm.token
  if (!token || confirm.submitting) return
  confirm.submitting = true
  try {
    const result = await request('/api/v1/confirm', {
      method: 'POST',
      body: { confirmToken: token, approved }
    })
    confirm.open = false
    nodes.value.push(makeNode('user', '人工确认',
      approved ? '已授权执行' : '已拒绝执行', { tagType: approved ? 'primary' : 'info' }))
    if (result && result.completed === false) {
      ElMessage.warning('确认项已超时或已被处理，请重新发起')
    } else {
      setStatus(approved ? '正在执行…' : '正在收尾…', 'warning')
    }
    scrollToBottom()
  } catch (e) {
    ElMessage.error(e.message || '确认请求失败')
  } finally {
    confirm.submitting = false
  }
}

function parseFrame(block) {
  let event = 'message'
  const dataLines = []
  for (const line of block.split('\n')) {
    if (!line || line.startsWith(':')) continue
    if (line.startsWith('event:')) event = line.slice(6).trim()
    else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart())
  }
  if (!dataLines.length) return null
  const raw = dataLines.join('\n')
  let data = raw
  try {
    data = JSON.parse(raw)
  } catch (_) {
    // 保留原始文本
  }
  return { event, data }
}

async function send() {
  const text = input.value.trim()
  if (!text || busy.value) return
  input.value = ''
  busy.value = true
  toolSteps.value = 0
  pendingToolAt = null
  errorHint.value = ''
  nodes.value.push(makeNode('user', '用户', text, { tagType: 'primary' }))
  setStatus('推理中…', 'warning')
  scrollToBottom()

  try {
    const resp = await fetch('/api/v1/chat', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${auth.token}`
      },
      body: JSON.stringify({ sessionKey: sessionKey.value, message: text })
    })
    if (resp.status === 401) {
      clearAuth()
      router.replace('/login')
      return
    }
    if (!resp.ok || !resp.body) {
      let message = `请求失败（HTTP ${resp.status}）`
      try {
        const payload = await resp.json()
        if (payload && payload.message) message = payload.message
      } catch (_) {
        // 保留状态码提示
      }
      throw new Error(message)
    }

    const reader = resp.body.getReader()
    const decoder = new TextDecoder('utf-8')
    let buffer = ''
    for (;;) {
      const { done, value } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n')
      let sep
      while ((sep = buffer.indexOf('\n\n')) >= 0) {
        const block = buffer.slice(0, sep)
        buffer = buffer.slice(sep + 2)
        const frame = parseFrame(block)
        if (frame) applyEvent(frame.event, frame.data)
      }
    }
    const tail = parseFrame(buffer.trim())
    if (tail) applyEvent(tail.event, tail.data)
  } catch (e) {
    setStatus('空闲')
    confirm.open = false
    nodes.value.push(makeNode('error', '连接异常', e.message || String(e), { tagType: 'danger', error: true }))
    scrollToBottom()
  } finally {
    busy.value = false
    if (!confirm.open && statusText.value !== '空闲') setStatus('空闲')
    await loadSessions()
    await refreshUsage()
  }
}

onMounted(async () => {
  await Promise.all([loadSessions(), loadTools()])
  if (sessionKey.value) await refreshUsage()
})
</script>
