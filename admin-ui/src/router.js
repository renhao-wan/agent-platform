import { createRouter, createWebHistory } from 'vue-router'
import { auth, hasPerm } from './stores/auth'
import AdminLayout from './layout/AdminLayout.vue'
import LoginView from './views/LoginView.vue'
import ChatView from './views/ChatView.vue'
import UsersView from './views/UsersView.vue'
import RbacView from './views/RbacView.vue'
import MappingsView from './views/MappingsView.vue'
import IdentitiesView from './views/IdentitiesView.vue'
import ClientsView from './views/ClientsView.vue'
import SourcesView from './views/SourcesView.vue'
import ToolsView from './views/ToolsView.vue'
import KnowledgeView from './views/KnowledgeView.vue'

const routes = [
  { path: '/login', component: LoginView, meta: { public: true } },
  {
    path: '/',
    component: AdminLayout,
    redirect: '/chat',
    children: [
      { path: 'chat', component: ChatView, meta: { title: '对话调试' } },
      { path: 'users', component: UsersView, meta: { title: '用户管理', perm: 'admin:console' } },
      { path: 'rbac', component: RbacView, meta: { title: '角色权限', perm: 'admin:rbac' } },
      { path: 'mappings', component: MappingsView, meta: { title: '业务系统映射', perm: 'admin:console' } },
      { path: 'identities', component: IdentitiesView, meta: { title: '入站身份绑定', perm: 'admin:console' } },
      { path: 'clients', component: ClientsView, meta: { title: '调用方', perm: 'admin:console' } },
      { path: 'sources', component: SourcesView, meta: { title: '契约来源', perm: 'admin:source' } },
      { path: 'tools', component: ToolsView, meta: { title: '工具目录', perm: 'admin:tool' } },
      { path: 'knowledge', component: KnowledgeView, meta: { title: '知识检索', perm: 'admin:knowledge' } }
    ]
  },
  { path: '/:pathMatch(.*)*', redirect: '/chat' }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

router.beforeEach(to => {
  if (to.meta.public) {
    return true
  }
  if (!auth.token) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (to.meta.perm && !hasPerm(to.meta.perm)) {
    return '/chat'
  }
  return true
})

export default router
