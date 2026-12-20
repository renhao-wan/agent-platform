<template>
  <el-container class="layout">
    <el-aside width="212px" class="sidebar">
      <div class="brand-box">
        <div class="brand-title">AI 助手平台</div>
        <div class="brand-sub">管理后台</div>
      </div>
      <el-menu :default-active="route.path" router>
        <el-menu-item index="/chat">对话调试</el-menu-item>
        <el-menu-item v-if="can('admin:console')" index="/users">用户管理</el-menu-item>
        <el-menu-item v-if="can('admin:rbac')" index="/rbac">角色权限</el-menu-item>
        <el-menu-item v-if="can('admin:console')" index="/mappings">业务系统映射</el-menu-item>
        <el-menu-item v-if="can('admin:console')" index="/identities">入站身份绑定</el-menu-item>
        <el-menu-item v-if="can('admin:console')" index="/clients">调用方</el-menu-item>
        <el-menu-item v-if="can('admin:source')" index="/sources">契约来源</el-menu-item>
        <el-menu-item v-if="can('admin:tool')" index="/tools">工具目录</el-menu-item>
        <el-menu-item v-if="can('admin:knowledge')" index="/knowledge">知识检索</el-menu-item>
      </el-menu>
    </el-aside>

    <el-container>
      <el-header class="topbar">
        <span class="title">{{ route.meta.title || '管理后台' }}</span>
        <span class="spacer" />
        <el-tag size="small" type="info">{{ auth.name || '—' }}</el-tag>
        <el-tag size="small">{{ auth.role || '—' }}</el-tag>
        <el-button text type="primary" @click="logout">退出登录</el-button>
      </el-header>
      <el-main class="content">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { useRoute, useRouter } from 'vue-router'
import { auth, clearAuth, hasPerm } from '../stores/auth'

const route = useRoute()
const router = useRouter()

function can(permission) {
  return hasPerm(permission)
}

function logout() {
  clearAuth()
  router.replace('/login')
}
</script>
