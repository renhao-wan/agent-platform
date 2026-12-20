import { reactive } from 'vue'

const TOKEN_KEY = 'idt_admin_token'
const NAME_KEY = 'idt_admin_name'
const ROLE_KEY = 'idt_admin_role'
const PERM_KEY = 'idt_admin_permissions'

function readPermissions() {
  try {
    const parsed = JSON.parse(sessionStorage.getItem(PERM_KEY) || '[]')
    return Array.isArray(parsed) ? parsed : []
  } catch (_) {
    return []
  }
}

export const auth = reactive({
  token: sessionStorage.getItem(TOKEN_KEY) || '',
  name: sessionStorage.getItem(NAME_KEY) || '',
  role: sessionStorage.getItem(ROLE_KEY) || '',
  permissions: readPermissions()
})

export function setAuth({ token, name, role, permissions }) {
  auth.token = token || ''
  auth.name = name || ''
  auth.role = role || ''
  auth.permissions = Array.isArray(permissions) ? permissions : []
  sessionStorage.setItem(TOKEN_KEY, auth.token)
  sessionStorage.setItem(NAME_KEY, auth.name)
  sessionStorage.setItem(ROLE_KEY, auth.role)
  sessionStorage.setItem(PERM_KEY, JSON.stringify(auth.permissions))
}

export function clearAuth() {
  auth.token = ''
  auth.name = ''
  auth.role = ''
  auth.permissions = []
  sessionStorage.removeItem(TOKEN_KEY)
  sessionStorage.removeItem(NAME_KEY)
  sessionStorage.removeItem(ROLE_KEY)
  sessionStorage.removeItem(PERM_KEY)
}

export function hasPerm(permission) {
  return auth.permissions.includes('*') || auth.permissions.includes(permission)
}

export function isAdmin() {
  return auth.permissions.includes('*') || auth.permissions.some(p => p.startsWith('admin:'))
}
