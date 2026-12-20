<template>
  <div class="login-wrap">
    <div class="login-card">
      <h1>AI 助手平台</h1>
      <div class="sub">管理后台 · 登录后进入对话调试与平台治理</div>
      <el-form :model="form" label-position="top" @submit.prevent="submit">
        <el-form-item label="用户名">
          <el-input v-model="form.username" autocomplete="username" placeholder="请输入用户名" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="form.password" type="password" show-password autocomplete="current-password"
                    placeholder="请输入密码" @keyup.enter="submit" />
        </el-form-item>
        <div v-if="error" class="hint" style="color:#dc2626; margin-bottom:10px">{{ error }}</div>
        <el-button type="primary" style="width:100%" :loading="loading" @click="submit">登录</el-button>
      </el-form>
      <div class="hint" style="margin-top:16px">
        用户侧入口为飞书机器人；本页仅用于管理员、运维与本地对话调试。
      </div>
    </div>
  </div>
</template>

<script setup>
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { request } from '../api/http'
import { setAuth } from '../stores/auth'

const route = useRoute()
const router = useRouter()
const form = reactive({ username: '', password: '' })
const loading = ref(false)
const error = ref('')

async function submit() {
  if (!form.username.trim() || !form.password) {
    error.value = '请输入用户名和密码'
    return
  }
  loading.value = true
  error.value = ''
  try {
    const result = await request('/api/v1/auth/login', {
      method: 'POST',
      body: { username: form.username.trim(), password: form.password }
    })
    setAuth({
      token: result.token,
      name: form.username.trim(),
      role: result.role,
      permissions: result.permissions
    })
    const redirect = typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/')
      ? route.query.redirect : '/chat'
    router.replace(redirect)
  } catch (e) {
    error.value = e.message || '登录失败'
  } finally {
    loading.value = false
  }
}
</script>
