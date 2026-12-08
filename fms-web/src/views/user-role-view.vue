<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>用户与角色权限</h2>
        <p>验证用户启停、角色权限、数据范围和无权限入口。</p>
      </div>
      <div class="button-row">
        <el-button v-if="canExportUsers" :disabled="tenantQueryContext.changing" @click="openUserExport">导出用户列表</el-button>
        <el-button v-if="canCreateRole" @click="openCreateRoleDialog">新增角色</el-button>
        <el-button v-if="canCreateUser" type="primary" @click="openCreateUserDialog">新增用户</el-button>
      </div>
    </div>

    <el-alert v-if="offline" class="page-alert" type="error" show-icon :closable="false"
      title="后端接口请求失败，当前页面未使用本地示例数据。" />

    <el-tabs v-model="activeTab">
      <el-tab-pane v-if="canViewUsers" label="用户" name="users">
        <el-form class="filter-bar" :inline="true" :model="userFilters">
          <el-form-item label="关键词">
            <el-input v-model.trim="userFilters.keyword" clearable placeholder="用户名或姓名" />
          </el-form-item>
          <el-form-item label="角色">
            <el-select v-model="userFilters.roleCode" clearable class="filter-select" placeholder="全部角色">
              <el-option label="全部角色" value="" />
              <el-option v-for="role in roles" :key="role.roleCode" :label="role.roleName" :value="role.roleCode" />
            </el-select>
          </el-form-item>
          <el-form-item label="状态">
            <el-select v-model="userFilters.enabled" class="status-select">
              <el-option label="全部" value="all" />
              <el-option label="启用" value="enabled" />
              <el-option label="停用" value="disabled" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button @click="resetUserFilters">重置</el-button>
          </el-form-item>
        </el-form>

        <div v-if="canChangeUserStatus" class="batch-row">
          <el-button :disabled="selectedUsers.length === 0 || changingMemberState" @click="handleBatchStatus('enabled')">批量启用</el-button>
          <el-button :disabled="selectedUsers.length === 0 || changingMemberState" @click="handleBatchStatus('disabled')">批量停用</el-button>
        </div>

        <el-alert v-if="userListError" class="page-alert" type="error" show-icon :closable="false" :title="userListError" />
        <el-table v-else v-loading="usersLoading" :data="users" border row-key="userId" empty-text="暂无用户"
          @selection-change="handleUserSelectionChange">
          <el-table-column v-if="canChangeUserStatus || canExportUsers" type="selection" width="46" />
          <el-table-column prop="username" label="用户名" width="140" />
          <el-table-column prop="realName" label="姓名" width="130" />
          <el-table-column label="手机号" width="150">
            <template #default="{ row }">{{ row.phone || '-' }}</template>
          </el-table-column>
          <el-table-column label="角色" min-width="180">
            <template #default="{ row }">
              <el-tag v-for="role in row.roleCodes" :key="role" class="tag-gap">{{ roleName(role) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'danger'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="创建时间" width="175">
            <template #default="{ row }">{{ userCreateTime(row.createTime) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="330" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button v-if="canViewUsers" size="small" @click="openUserDetail(row)">详情</el-button>
                <el-button v-if="canEditUser" size="small" :loading="loadingEditUserId === row.userId"
                  @click="openEditUserDialog(row)">编辑</el-button>
                <el-button v-if="canResetUserPassword" size="small" @click="handleResetPassword(row)">重置密码</el-button>
                <el-button v-if="canChangeUserStatus" :disabled="changingMemberState" size="small"
                  @click="toggleUser(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
                <el-button v-if="canDeleteUser" :disabled="changingMemberState" size="small" type="danger" plain
                  @click="deleteUserRow(row)">移除</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
        <div v-if="userTotal !== null" class="user-page-footer">
          <div class="user-page-counts">
            <span>筛选结果 {{ userTotal }} 人</span>
            <span v-if="memberOccupancy !== null">全企业已占用名额 {{ memberOccupancy }}</span>
          </div>
          <el-pagination :current-page="userPage" :page-size="USER_PAGE_SIZE" :total="userTotal" :disabled="usersLoading"
            layout="prev, pager, next" @update:current-page="changeUserPage" />
        </div>
      </el-tab-pane>

      <el-tab-pane v-if="canViewRoles" label="角色权限" name="roles">
        <el-table :data="roles" border>
          <el-table-column prop="roleCode" label="角色编码" width="160" />
          <el-table-column prop="roleName" label="角色名称" width="160" />
          <el-table-column label="数据范围" width="130">
            <template #default="{ row }">{{ dataScopeName(row.dataScope) }}</template>
          </el-table-column>
          <el-table-column label="权限" min-width="260">
            <template #default="{ row }">
              <el-tag v-for="permission in row.permissions" :key="permission" class="tag-gap">
                {{ permissionName(permission) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="预置" width="90">
            <template #default="{ row }">
              <el-tag :type="row.preset ? 'info' : 'success'">{{ row.preset ? '是' : '否' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">{{ row.enabled ? '启用' : '停用' }}</template>
          </el-table-column>
          <el-table-column label="关联人数" width="100">
            <template #default="{ row }">{{ row.memberCount ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="305" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button v-if="canConfigureRole" size="small" @click="openRoleConfigDialog(row)">权限配置</el-button>
                <el-button v-if="canEditRole" size="small" @click="openEditRoleDialog(row)">编辑</el-button>
                <el-button v-if="canEditRole" size="small" :disabled="changingRoleState || !row.revision"
                  @click="toggleRole(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
                <el-button v-if="canDeleteRole" size="small" type="danger" plain :disabled="row.preset || changingRoleState"
                  @click="deleteRoleRow(row)">删除</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="userDetailVisible" title="用户详情" width="560px">
      <p v-if="userDetailLoading" role="status">正在读取用户详情…</p>
      <el-alert v-else-if="userDetailError" type="error" show-icon :closable="false" :title="userDetailError" />
      <el-descriptions v-else-if="selectedUser" :column="2" border>
        <el-descriptions-item label="用户名">{{ selectedUser.username }}</el-descriptions-item>
        <el-descriptions-item label="姓名">{{ selectedUser.realName }}</el-descriptions-item>
        <el-descriptions-item label="手机号">{{ selectedUser.phone || '-' }}</el-descriptions-item>
        <el-descriptions-item label="创建时间">{{ userCreateTime(selectedUser.createTime) }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ selectedUser.enabled ? '启用' : '停用' }}</el-descriptions-item>
        <el-descriptions-item label="角色" :span="2">
          <el-tag v-for="role in selectedUser.roleCodes" :key="role" class="tag-gap">{{ roleName(role) }}</el-tag>
        </el-descriptions-item>
      </el-descriptions>
    </el-dialog>

    <el-dialog v-model="exportDialogVisible" title="导出用户列表" width="420px"
      :show-close="!exportBusy" :close-on-click-modal="!exportBusy" :close-on-press-escape="!exportBusy">
      <p>{{ exportScope.selectedIds ? `导出已勾选的 ${exportScope.selectedIds.length} 个用户。` : '导出当前筛选结果。' }}</p>
      <el-form-item label="文件格式">
        <el-radio-group v-model="exportFormat" :disabled="exportBusy" aria-label="文件格式">
          <el-radio value="XLSX">Excel</el-radio>
          <el-radio value="CSV">CSV</el-radio>
        </el-radio-group>
      </el-form-item>
      <p v-if="exportReceipt">已生成 {{ exportReceipt.fileName }}</p>
      <p v-if="!canChooseExportLocation">文件由浏览器保存到默认下载目录。</p>
      <template #footer>
        <el-button :disabled="exportBusy" @click="exportDialogVisible = false">关闭</el-button>
        <el-button type="primary" :loading="exportBusy" @click="submitUserExport">
          {{ exportReceipt ? '下载文件' : '生成导出文件' }}
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="userDialogVisible" :title="editingUserId ? '编辑用户' : '创建全新用户'" width="620px"
      :show-close="!savingUser" :close-on-click-modal="!savingUser" :close-on-press-escape="!savingUser">
      <el-alert v-if="editingUserId && userEditIssue" type="warning" class="page-alert" :closable="false"
        :title="userEditIssue">
        <el-button link type="primary" :loading="loadingEditUserId === editingUserId" @click="loadUserEditContext(editingUserId)">
          重新读取并替换表单
        </el-button>
      </el-alert>
      <el-form ref="userFormRef" :model="userForm" :rules="editingUserId ? userEditRules : userRules"
        :disabled="savingUser || (editingUserId !== null && loadingEditUserId === editingUserId)"
        :label-width="editingUserId ? '100px' : '120px'">
        <el-form-item label="用户名" :prop="editingUserId ? undefined : 'username'">
          <el-input v-model.trim="userForm.username" :readonly="Boolean(editingUserId)" />
        </el-form-item>
        <el-form-item label="姓名" prop="realName">
          <el-input v-model.trim="userForm.realName" />
        </el-form-item>
        <el-form-item :label="editingUserId ? '手机号' : '企业联系手机号'" :prop="editingUserId ? 'phone' : undefined">
          <el-input v-model.trim="userForm.phone" :inputmode="editingUserId ? 'numeric' : undefined" />
        </el-form-item>
        <el-form-item :label="editingUserId ? '邮箱' : '企业联系邮箱'" prop="email">
          <el-input v-model.trim="userForm.email" />
        </el-form-item>
        <el-form-item v-if="!editingUserId" label="认证手机号" prop="loginPhone">
          <el-input v-model="userForm.loginPhone" inputmode="numeric" placeholder="选填，11 位数字，用于登录" />
        </el-form-item>
        <el-form-item v-if="!editingUserId" label="认证邮箱">
          <el-input v-model="userForm.loginEmail" placeholder="选填，用于登录" />
        </el-form-item>
        <el-form-item label="角色" prop="roleCodes">
          <el-select v-if="editingUserId" v-model="userEditRoleCodes" multiple class="form-control">
            <el-option v-for="role in userEditRoleOptions" :key="role.roleCode" :label="role.roleName" :value="role.roleCode" />
          </el-select>
          <el-select v-else v-model="userForm.roleCodes" multiple class="form-control"
            :loading="userCreationRolesLoading" :disabled="userCreationRoles.length === 0">
            <el-option v-for="role in userCreationRoles" :key="role.roleCode" :label="role.roleName" :value="role.roleCode" />
          </el-select>
        </el-form-item>
        <template v-if="!editingUserId && !userCreationRolesLoading">
          <el-alert v-if="userCreationRolesError" type="error" :closable="false" :title="userCreationRolesError">
            <el-button link type="primary" @click="loadUserCreationRoles">重新读取</el-button>
          </el-alert>
          <el-alert v-else-if="userCreationRoles.length === 0" type="warning" :closable="false"
            title="当前没有可授予的本企业角色，无法新增用户。" />
        </template>
        <el-alert v-if="!editingUserId" type="info" :closable="false" title="保存后系统生成初始密码，用户首次登录需修改密码。" />
      </el-form>
      <template #footer>
        <el-button :disabled="savingUser" @click="userDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingUser"
          :disabled="editingUserId ? Boolean(userEditIssue) || loadingEditUserId === editingUserId : userCreationRoles.length === 0"
          @click="editingUserId ? submitEditUser() : submitCreateUser()">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="userPasswordVisible" title="用户创建成功" width="480px" destroy-on-close
      :show-close="false" :close-on-click-modal="false" :close-on-press-escape="false">
      <p ref="userPasswordText" class="user-password-text"></p>
      <p>请立即安全交付初始密码。关闭后系统不再显示。</p>
      <template #footer>
        <el-button type="primary" @click="clearUserPassword">我已安全保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="roleDialogVisible" :title="roleDialogMode === 'create' ? '新增角色' : roleDialogMode === 'config' ? '配置角色权限' : '编辑角色'" width="640px">
      <el-form ref="roleFormRef" :model="roleForm" :rules="roleRules" label-width="100px">
        <el-form-item label="角色编码" prop="roleCode">
          <el-input v-model.trim="roleForm.roleCode" :disabled="roleDialogMode !== 'create'" />
        </el-form-item>
        <el-form-item label="角色名称" prop="roleName">
          <el-input v-model.trim="roleForm.roleName" :disabled="roleDialogMode === 'config'" />
        </el-form-item>
        <el-form-item v-if="roleDialogMode !== 'config'" label="备注">
          <el-input v-model="roleForm.remark" type="textarea" />
        </el-form-item>
        <el-form-item v-if="roleDialogMode === 'create' && canConfigureRole" label="复制自">
          <el-select v-model="roleForm.copyFromRoleCode" clearable class="form-control" @change="onCopyRoleChange">
            <el-option label="不复制" value="" />
            <el-option v-for="role in roles" :key="role.roleCode" :label="role.roleName" :value="role.roleCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="数据范围" prop="dataScope">
          <el-select v-model="roleForm.dataScope" :disabled="roleDialogMode === 'edit'" class="form-control">
            <el-option label="全部数据" value="ALL" :disabled="!supportsRoleScope('ALL')" />
            <el-option label="本部门及下级（暂不支持）" value="DEPT_AND_CHILD" disabled />
            <el-option label="本部门（暂不支持）" value="DEPT" disabled />
            <el-option label="仅本人" value="SELF" :disabled="!supportsRoleScope('SELF')" />
          </el-select>
          <span v-if="!supportsRoleScope('SELF')">所选操作仅支持全部数据范围。</span>
        </el-form-item>
        <template v-if="roleDialogMode !== 'edit' && canConfigureRole">
          <el-form-item v-if="roleFieldsReady" label="页面权限">
            <ul class="permission-sections permission-tree">
              <li v-for="section in configurableMenus" :key="section.index" class="permission-section">
                <el-checkbox v-bind="permissionCheckState(section.permissions)"
                  @change="changeRolePermissions(section.permissions, $event === true)">
                  {{ section.label }}
                </el-checkbox>
                <ul class="permission-tree">
                  <li v-for="page in section.pages" :key="page.index">
                    <el-checkbox v-bind="permissionCheckState(page.permissions)"
                      @change="changeRolePermissions(page.permissions, $event === true)">
                      {{ page.label }}<template v-if="page.permissions.length === 1">（{{ permissionName(page.permissions[0]) }}）</template>
                    </el-checkbox>
                    <ul v-if="page.permissions.length > 1" class="permission-tree">
                      <li v-for="permission in page.permissions" :key="permission">
                        <el-checkbox :model-value="selectedRolePermissions.has(permission)"
                          @change="changeRolePermissions([permission], $event === true)">
                          {{ permissionName(permission) }}
                        </el-checkbox>
                      </li>
                    </ul>
                  </li>
                </ul>
              </li>
            </ul>
          </el-form-item>
          <el-form-item v-if="roleFieldsReady" label="操作权限">
            <el-collapse class="permission-sections">
              <el-collapse-item v-for="group in permissionGroups" :key="group.owner" :name="group.owner" :title="group.label">
                <el-checkbox v-for="permission in group.permissions" :key="permission"
                  :model-value="selectedRolePermissions.has(permission)"
                  @change="changeRolePermissions([permission], $event === true)">
                  {{ permissionName(permission) }}
                </el-checkbox>
              </el-collapse-item>
            </el-collapse>
          </el-form-item>
          <el-form-item v-if="roleFieldsReady && retainedRolePermissions.length" label="历史权限">
            <el-checkbox v-for="permission in retainedRolePermissions" :key="permission" :model-value="true"
              @change="changeRolePermissions([permission], false)">
              {{ permissionName(permission) }}（仅可移除）
            </el-checkbox>
          </el-form-item>
          <el-form-item label="字段权限">
            <div v-loading="roleFieldsLoading" class="field-permissions">
              <section v-for="group in roleFieldGroups" :key="group.code" class="field-permission-group">
                <strong>{{ group.name }}</strong>
                <div v-for="field in group.fields" :key="field.fieldCode" class="field-permission-row">
                  <span>{{ field.fieldName }}</span>
                  <el-select v-model="field.accessLevel" :aria-label="`${group.name} · ${field.fieldName}`"
                    :clearable="field.revision === null" placeholder="未配置">
                    <el-option label="隐藏" value="HIDDEN" />
                    <el-option label="脱敏" value="MASKED" />
                    <el-option label="只读" value="READ" />
                    <el-option label="可编辑" value="EDIT" />
                  </el-select>
                </div>
              </section>
            </div>
          </el-form-item>
        </template>
      </el-form>
      <template #footer>
        <el-button @click="roleDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingRole" :disabled="roleFieldsLoading" @click="submitCreateRole">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { isAxiosError } from 'axios'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  createRole,
  createUser,
  createUserExport,
  deleteRole,
  deleteUser,
  downloadUserExport,
  getApiErrorMessage,
  getRoleActionCatalog,
  getRoleFieldPermissionCatalog,
  getRoleFieldPermissions,
  getUserDetail,
  getUserEditContext,
  isUserExportExpired,
  listRoles,
  listUserCreationRoles,
  listUserPage,
  resetUserPassword,
  type RoleRecord,
  type RoleAction,
  type RoleFieldPermission,
  type RoleFieldSetting,
  type UserEditContext,
  type UserEditRecord,
  type UserExportReceipt,
  type UserExportRequest,
  type UserQueryRecord,
  updateBatchUserStatus,
  updateRole,
  updateUser,
  updateUserStatus
} from '../api/p1'
import { appMenuSections } from '../router/navigation'
import { downloadFile } from '../utils/download'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

const USER_PAGE_SIZE = 20
const USER_ID_PATTERN = /^[1-9][0-9]{0,18}$/
const users = ref<UserQueryRecord[]>([])
const userPage = ref(1)
const userTotal = ref<number | null>(null)
const memberOccupancy = ref<number | null>(null)
const usersLoading = ref(false)
const userListError = ref('')
let userListController: AbortController | undefined
const roles = ref<RoleRecord[]>([])
const offline = ref(false)
const activeTab = ref('users')
const selectedUser = ref<UserQueryRecord | null>(null)
const userDetailVisible = ref(false)
const userDetailLoading = ref(false)
const userDetailError = ref('')
let userDetailController: AbortController | undefined
const userDialogVisible = ref(false)
const loadingEditUserId = ref<string | null>(null)
let userEditController: AbortController | undefined
const userEditState = ref<{ record: UserEditContext; current: () => boolean } | null>(null)
const userEditIssue = ref('')
const userCreationRoles = ref<Pick<RoleRecord, 'roleCode' | 'roleName'>[]>([])
const userCreationRolesLoading = ref(false)
const userCreationRolesError = ref('')
let userCreationRolesController: AbortController | undefined
const roleDialogVisible = ref(false)
const roleDialogMode = ref<'create' | 'edit' | 'config'>('create')
const savingUser = ref(false)
const changingMemberState = ref(false)
const savingRole = ref(false)
const changingRoleState = ref(false)
const editingUserId = ref<string | null>(null)
const userPasswordVisible = ref(false)
const userPasswordText = ref<HTMLElement | null>(null)
const editingRoleId = ref<number | null>(null)
const editingRoleSnapshot = ref<RoleRecord | null>(null)
const roleFields = ref<RoleFieldPermission[]>([])
const roleFieldGroups = computed(() => {
  const groups = new Map<string, { code: string; name: string; fields: RoleFieldPermission[] }>()
  for (const field of roleFields.value) {
    let group = groups.get(field.resourceCode)
    if (!group) {
      group = { code: field.resourceCode, name: field.resourceName, fields: [] }
      groups.set(field.resourceCode, group)
    }
    group.fields.push(field)
  }
  return Array.from(groups.values())
})
const initialRoleFields = ref<RoleFieldPermission[]>([])
const roleActions = ref<RoleAction[]>([])
const roleFieldsLoading = ref(false)
const roleFieldsReady = ref(false)
const copyRoleRevision = ref<string | null>(null)
let roleFieldLoadSequence = 0
let roleListLoadSequence = 0
const selectedUsers = ref<UserQueryRecord[]>([])
const recoveryRequestKeys = new Map<string, string>()
const userFormRef = ref<FormInstance>()
const roleFormRef = ref<FormInstance>()
const exportDialogVisible = ref(false)
const exportBusy = ref(false)
const exportScope = ref<Omit<UserExportRequest, 'format' | 'requestKey'>>({})
const exportFormat = ref<UserExportRequest['format']>('XLSX')
const exportInput = computed(() => ({ ...exportScope.value, format: exportFormat.value }))
const exportSignature = computed(() => JSON.stringify(exportInput.value))
const exportRequests = reactive(new Map<string, { requestKey: string; receipt?: UserExportReceipt }>())
const exportReceipt = computed(() => exportRequests.get(exportSignature.value)?.receipt)
const canChooseExportLocation = 'showSaveFilePicker' in window && typeof window.showSaveFilePicker === 'function'
let isExportContextCurrent: (() => boolean) | undefined
let exportController: AbortController | undefined

let pageActive = true

function captureUserContext() {
  const generation = tenantQueryContext.generation
  return () => pageActive && generation === tenantQueryContext.generation && !tenantQueryContext.changing
}

const currentContext = computed(captureUserContext)

function currentPermission(permission: string) {
  return computed(() => currentContext.value() && hasStoredPermission(permission))
}

const canViewUsers = currentPermission('user:view')
const canCreateUser = currentPermission('user:create')
const canEditUser = currentPermission('user:edit')
const canDeleteUser = currentPermission('user:delete')
const canChangeUserStatus = currentPermission('user:status')
const canResetUserPassword = currentPermission('user:reset_password')
const canExportUsers = currentPermission('user:export')
const canViewRoles = currentPermission('role:view')
const canCreateRole = currentPermission('role:create')
const canEditRole = currentPermission('role:edit')
const canDeleteRole = currentPermission('role:delete')
const canConfigureRole = currentPermission('role:config')

const userFilters = ref({
  keyword: '',
  roleCode: '',
  enabled: 'all'
})

function emptyUserForm() {
  return { username: '', realName: '', phone: '', email: '', loginPhone: '', loginEmail: '', roleCodes: [] as string[] }
}

const userForm = ref(emptyUserForm())

const userAssignableRoles = computed(() => userEditState.value?.record.assignableRoles ?? [])
const userAssignableRoleCodes = computed(() => new Set(userAssignableRoles.value.map(role => role.roleCode)))
const userEditRoleOptions = computed(() => {
  const retained = Array.from(new Set(userForm.value.roleCodes))
    .filter(code => !userAssignableRoleCodes.value.has(code))
    .map(code => ({ roleCode: code, roleName: canViewRoles.value ? roleName(code) : code }))
  return [...userAssignableRoles.value, ...retained]
})

const userEditRoleCodes = computed({
  get: () => userForm.value.roleCodes,
  set: (selection: string[]) => {
    const selected = new Set(selection)
    const original = userEditState.value?.record.roleCodes ?? []
    const originalCodes = new Set(original)
    const currentCodes = new Set(userForm.value.roleCodes)
    const assignable = userAssignableRoleCodes.value
    userForm.value.roleCodes = [
      ...original.filter(code => selected.has(code) && (currentCodes.has(code) || assignable.has(code))),
      ...Array.from(selected).filter(code => !originalCodes.has(code) && assignable.has(code))
    ]
  }
})

const roleForm = ref({
  roleCode: '',
  roleName: '',
  remark: '',
  copyFromRoleCode: '',
  dataScope: 'ALL',
  enabled: true,
  permissions: [] as string[]
})

const permissionLabels: Record<string, string> = {
  'subject:view': '查看会计科目',
  'subject:create': '新增会计科目',
  'subject:edit': '编辑会计科目',
  'subject:delete': '删除会计科目',
  'subject:status': '启停会计科目',
  'subject:import': '导入会计科目',
  'subject:export': '导出会计科目',
  'subject:auxiliary_manage': '配置科目辅助核算',
  'subject:reference': '查看科目引用',
  'auxiliary:view': '查看辅助核算',
  'auxiliary:status': '启停辅助核算类型',
  'auxiliary:custom_name_edit': '维护辅助核算名称',
  'auxiliary:group_setting': '设置辅助核算分组',
  'auxiliary:usage_view': '查看辅助核算引用',
  'auxiliary_group:create': '新增辅助核算分组',
  'auxiliary_group:edit': '编辑辅助核算分组',
  'auxiliary_group:delete': '删除辅助核算分组',
  'auxiliary_value:view': '查看辅助核算值',
  'auxiliary_value:create': '新增辅助核算值',
  'auxiliary_value:edit': '编辑辅助核算值',
  'auxiliary_value:delete': '删除辅助核算值',
  'auxiliary_value:status': '启停辅助核算值',
  'auxiliary_value:import': '导入辅助核算值',
  'auxiliary_value:export': '导出辅助核算值',
  'auxiliary_rule:view': '查看辅助规则',
  'auxiliary_rule:create': '新增辅助规则',
  'auxiliary_rule:edit': '编辑辅助规则',
  'auxiliary_rule:delete': '删除辅助规则',
  'auxiliary_rule:status': '启停辅助规则',
  'auxiliary_rule:copy': '复制辅助规则',
  'auxiliary_rule:validate': '校验辅助规则',
  'auxiliary_rule_template:view': '查看辅助规则模板',
  'auxiliary_rule_template:apply': '应用辅助规则模板',
  'subject:version_view': '查看企业科目版本',
  'subject:version_manage': '管理本企业科目版本',
  'subject:version_archive': '归档本企业科目版本',
  'tenant:view': '查看企业',
  'tenant:config': '配置企业',
  'tenant:theme_edit': '修改企业界面主题',
  'tenant:initialize_manual': '手动初始化企业',
  'tenant:initialize_retry': '重试企业初始化',
  'tenant:initialize_view': '查看企业初始化',
  'external:manage': '管理外部接入',
  'external:credential:manage': '管理外部接入凭据',
  'external:rule:edit': '编辑外部映射规则',
  'external:rule:publish': '发布外部映射规则',
  'external:mapping:manage': '管理外部映射规则',
  'external:code_mapping:manage': '管理外部编码映射',
  'external:document:view': '查看外部业务单据',
  'external:exception:handle': '处理外部接入异常',
  'external:log:view': '查看外部调用日志',
  'external:log:export': '导出外部调用日志',
  'cross:manage': '管理跨企业授权',
  'cross:assign': '分配跨企业授权用户',
  'audit:view': '查看审计日志',
  'audit:export': '导出审计日志',
  'user:view': '查看用户',
  'user:create': '新增用户',
  'user:edit': '编辑用户',
  'user:delete': '删除用户',
  'user:status': '启用停用用户',
  'user:reset_password': '重置用户密码',
  'user:export': '导出用户',
  'role:view': '查看角色',
  'role:create': '新增角色',
  'role:edit': '编辑角色',
  'role:delete': '删除角色',
  'role:config': '配置角色权限',
  'wecom:config': '配置企业微信',
  'wecom:sync': '同步企业微信员工',
  'employee:view': '查看员工主档',
  'balance:view': '查看期初余额',
  'balance:manage': '维护期初余额',
  'balance:import': '导入期初余额',
  'balance:export': '导出期初余额',
  'balance:seal': '封存期初余额',
  'period:view': '查看会计期间',
  'period:manage': '维护会计期间',
  'period:rule': '维护期间规则',
  'period:carry': '执行期间结转',
  'period:carry_forward': '执行期末结转',
  'period:close': '关闭会计期间',
  'voucher:view': '查看凭证',
  'voucher:create': '新增凭证',
  'voucher:submit': '提交凭证复核',
  'voucher:edit': '编辑凭证',
  'voucher:delete': '删除凭证',
  'voucher:review': '复核凭证',
  'voucher:post': '记账',
  'voucher:void': '作废凭证',
  'voucher:restore': '恢复凭证',
  'voucher:import': '导入凭证',
  'voucher:export': '导出凭证',
  'voucher:print': '打印凭证',
  'voucher:cashflow_manage': '维护已记账凭证现金流关联',
  'voucher_template:view': '查看凭证模板',
  'voucher_template:manage': '管理凭证模板',
  'accounting_rule:view': '查看会计规则',
  'print_template:view': '查看打印模板',
  'print_template:manage': '维护打印模板',
  'print_template:use': '使用打印模板',
  'print:batch': '批量打印',
  'notification:view': '查看通知',
  'ledger:balance_view': '查看科目余额表',
  'ledger:auxiliary_view': '查看辅助账',
  'ledger:view': '查看账簿（旧权限）',
  'ledger:balance.view': '查看科目余额表（旧权限）',
  'ledger:general.view': '查看总账（旧权限）',
  'ledger:detail.view': '查看明细账（旧权限）',
  'ledger:journal.view': '查看日记账（旧权限）',
  'ledger:general_view': '查看总账',
  'ledger:detail_view': '查看明细账',
  'ledger:journal_view': '查看日记账',
  'ledger:unposted.view': '查看非正式口径',
  'ledger:voucher.drill': '账簿下钻凭证',
  'ledger:export': '导出账簿',
  'ledger:print': '打印账簿',
  'report:trial_view': '查看试算报表',
  'report:view': '查看报表',
  'report:manage': '维护报表',
  'report:export': '导出报表',
  'report:print': '打印报表',
  'report:review': '复核报表',
  'report:adjust': '调整报表',
  'report:template_manage': '维护报表模板',
  'report:trial_export': '导出试算报表',
  'report:trial_print': '打印试算报表',
  'report:formal_view': '查看正式报表',
  'report:formal_generate': '生成正式报表',
  'report:formal_review': '复核正式报表',
  'report:formal_lock': '锁定正式报表',
  'report:formal_unlock': '解锁正式报表',
  'report:formal_void': '作废正式报表',
  'report:formal_import': '导入正式报表',
  'report:formal_export': '导出正式报表',
  'report:formal_print': '打印正式报表',
  'report:trace_view': '报表下钻追溯',
  'report:cashflow_manual': '现金流人工补录',
  'report:template_view': '查看报表模板',
  'report:template_create': '基于系统模板新建',
  'report:template_copy': '复制企业报表模板',
  'report:template_edit': '编辑报表模板',
  'report:template_import': '导入报表模板',
  'report:template_export': '导出报表模板',
  'report:template_print': '打印报表模板',
  'report:template_enable': '启用报表模板',
  'report:template_disable': '停用报表模板',
  'report:template_delete': '删除报表模板',
  'report:template_version_view': '查看模板版本',
  'report:rule_view': '查看报表生成规则',
  'report:rule_edit': '编辑报表生成规则',
  'report:rule_status': '启停报表生成规则',
  'report:allocation_view': '查看管理分配',
  'report:allocation_edit': '编辑管理分配',
  'report:allocation_import': '导入管理分配依据',
  'report:allocation_confirm': '确认管理分配',
  'report:allocation_status': '停用管理分配',
  'report:management_settlement_view': '查看管理内部结算',
  'report:management_settlement_edit': '编辑管理内部结算',
  'report:management_settlement_confirm': '确认管理内部结算',
  'report:management_settlement_invalidate': '失效管理内部结算',
  'asset:view': '查看固定资产',
  'asset:manage': '维护资产卡片和分类',
  'asset:depreciate': '试算、计提和取消折旧',
  'asset:dispose': '处置固定资产',
  'asset:partial_loss': '处理资产部分实际损失',
  'asset:inventory': '执行资产盘点和差异处理',
  'asset:report:view': '查看固定资产报表',
  'asset:import': '导入固定资产',
  'asset:export': '导出固定资产',
  'asset_category:view': '查看资产分类',
  'asset_category:manage': '维护资产分类',
  'asset_depreciation:view': '查看折旧任务和明细',
  'asset_depreciation:rule:manage': '维护自动折旧设置',
  'asset_depreciation:execute': '执行或重试折旧任务',
  'asset_depreciation:adjust': '撤销或调整折旧结果',
  'bank_account:view': '查看资金账户',
  'bank_account:manage': '维护资金账户',
  'settlement:view': '查看结算方式',
  'settlement:manage': '维护结算方式',
  'fund_flow:view': '查看资金流水',
  'fund_flow:manage': '维护资金流水',
  'fund_flow:voucher': '资金流水生成凭证',
  'fund_flow:auto_voucher:execute': '执行或重试资金自动制证任务',
  'fund_flow:voucher_link': '关联或解除关联已有凭证',
  'fund_voucher_rule:view': '查看资金制证规则',
  'fund_voucher_rule:manage': '维护资金制证规则',
  'fund_reconciliation:manage': '执行银行对账',
  'fund:import': '导入资金数据',
  'fund:export': '导出资金数据',
  'fund:view': '查看资金数据',
  'fund:manage': '维护资金数据',
  'fund:reconcile': '资金对账',
  'tenant:accounting_package.initialize': '初始化企业会计方案包',
  'tenant:accounting_package.retry': '重试会计方案包失败项',
  'tenant:accounting_package.view': '查看会计方案包初始化结果'
}

const configurableActionCodes = computed(() => new Set(roleActions.value
  .filter(action => action.domain === 'ENTERPRISE' && action.configurable).map(action => action.code)))

function supportsRoleScope(scope: string) {
  if (scope !== 'ALL' && scope !== 'SELF') return false
  return roleActions.value.every(action => !selectedRolePermissions.value.has(action.code)
    || action.supportedScopes.includes(scope))
}

const visibleRoleActions = computed(() => roleActions.value.filter(action =>
  configurableActionCodes.value.has(action.code) && Boolean(permissionLabels[action.code])
))

const retainedRolePermissions = computed(() => roleForm.value.permissions
  .filter(permission => !configurableActionCodes.value.has(permission)))

const configurableMenus = computed(() => {
  const visibleCodes = new Set(visibleRoleActions.value.map(action => action.code))
  return appMenuSections.filter(section => !section.disabled).map(section => {
    const pages = (section.children || []).filter(page => !page.disabled).map(page => ({
      index: page.index,
      label: page.label,
      permissions: (page.permissions || []).filter(permission => visibleCodes.has(permission))
    })).filter(page => page.permissions.length > 0)
    return {
      index: section.index,
      label: section.label,
      pages,
      permissions: Array.from(new Set(pages.flatMap(page => page.permissions)))
    }
  }).filter(section => section.pages.length > 0)
})

const permissionGroupLabels: Record<string, string> = {
  '01': '企业管理', '02': '用户权限', '03': '企业微信登录', '04': '会计科目',
  '05': '辅助核算维度', '06': '期初余额', '07': '凭证管理', '08': '会计期间',
  '09': '账簿管理', '10': '财务报表', '11': '固定资产', '12': '资金管理',
  '13': '跨企业授权', '14': '通知管理', '15': '审计日志', '16': '打印模板',
  '17': '外部系统接入'
}

const permissionGroups = computed(() => {
  const groups = new Map<string, string[]>()
  for (const action of visibleRoleActions.value) {
    const entries = groups.get(action.owner) || []
    entries.push(action.code)
    groups.set(action.owner, entries)
  }
  return Array.from(groups, ([owner, permissions]) => ({
    owner, label: permissionGroupLabels[owner] || '其他操作', permissions
  }))
})

const selectedRolePermissions = computed(() => new Set(roleForm.value.permissions))

function permissionCheckState(permissions: readonly string[]) {
  const count = permissions.filter(permission => selectedRolePermissions.value.has(permission)).length
  return { modelValue: count === permissions.length, indeterminate: count > 0 && count < permissions.length }
}

function changeRolePermissions(permissions: readonly string[], checked: boolean) {
  if (!roleFieldsReady.value || savingRole.value) return
  const selected = new Set(roleForm.value.permissions)
  for (const permission of permissions) {
    if (checked) selected.add(permission)
    else selected.delete(permission)
  }
  const copiedRole = roleForm.value.copyFromRoleCode && roles.value.find(role =>
    role.roleCode === roleForm.value.copyFromRoleCode && role.revision === copyRoleRevision.value)
  const baseline = editingRoleSnapshot.value?.permissions || (copiedRole ? copiedRole.permissions : [])
  const originalPermissions = new Set(baseline)
  roleForm.value.permissions = [
    ...baseline.filter(permission => selected.has(permission)),
    ...Array.from(selected).filter(permission => !originalPermissions.has(permission))
  ]
}

const userRules: FormRules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { pattern: /^[A-Za-z0-9_]+$/, message: '用户名只允许字母、数字和下划线', trigger: 'blur' }
  ],
  realName: [{ required: true, message: '请输入姓名', trigger: 'blur' }],
  email: [{ type: 'email', message: '请输入有效的企业联系邮箱', trigger: 'blur' }],
  loginPhone: [{ pattern: /^[0-9]{11}$/, message: '认证手机号须为 11 位数字', trigger: 'blur' }],
  roleCodes: [{ type: 'array', required: true, min: 1, message: '请至少选择一个角色', trigger: 'change' }]
}

const userEditRules: FormRules = {
  realName: userRules.realName,
  roleCodes: userRules.roleCodes,
  phone: [{
    pattern: /^[0-9]{11}$/,
    transform: (value: string) => value === (userEditState.value?.record.phone ?? '') ? '' : value,
    message: '企业联系手机号须为 11 位数字',
    trigger: 'blur'
  }],
  email: [{
    type: 'email',
    transform: (value: string) => value === (userEditState.value?.record.email ?? '') ? '' : value,
    message: '请输入有效的企业联系邮箱',
    trigger: 'blur'
  }, {
    validator: (_rule, value: string) => value === (userEditState.value?.record.email ?? '') || value.length <= 256,
    message: '企业联系邮箱不能超过 256 个字符',
    trigger: 'blur'
  }]
}

const roleRules: FormRules = {
  roleCode: [
    { required: true, message: '请输入角色编码', trigger: 'blur' },
    { pattern: /^[a-z_]+$/, message: '角色编码只允许小写字母和下划线', trigger: 'blur' }
  ],
  roleName: [{ required: true, message: '请输入角色名称', trigger: 'blur' }],
  dataScope: [{ required: true, message: '请选择数据范围', trigger: 'change' }]
}

async function loadUsers() {
  userListController?.abort()
  users.value = []
  selectedUsers.value = []
  userListError.value = ''
  usersLoading.value = false
  if (!canViewUsers.value) return

  const page = userPage.value
  const { keyword, roleCode, enabled } = userFilters.value
  const inContext = captureUserContext()
  const controller = new AbortController()
  const current = () => inContext() && !controller.signal.aborted
  userListController = controller
  usersLoading.value = true
  try {
    const result = await listUserPage({
      page, pageSize: USER_PAGE_SIZE, keyword: keyword.trim(), roleCode: roleCode || '',
      enabled: enabled === 'all' ? undefined : enabled === 'enabled'
    }, controller.signal)
    if (!current()) return
    if (!Array.isArray(result?.records) || result.page !== page || result.pageSize !== USER_PAGE_SIZE
        || !Number.isSafeInteger(result.total) || result.total < 0
        || result.records.some(row => typeof row?.userId !== 'string' || !USER_ID_PATTERN.test(row.userId)
          || !validRevision(row.memberRevision))) {
      throw new Error('Invalid user list response')
    }
    userTotal.value = result.total
    memberOccupancy.value = result.memberOccupancy ?? null
    const lastPage = Math.max(1, Math.ceil(result.total / USER_PAGE_SIZE))
    if (page > lastPage) {
      changeUserPage(lastPage)
    } else {
      users.value = result.records
    }
  } catch (error) {
    if (!current()) return
    userTotal.value = null
    memberOccupancy.value = null
    userListError.value = getApiErrorMessage(error, '用户列表读取失败，请重置筛选后重试。')
  } finally {
    if (userListController === controller) {
      userListController = undefined
      usersLoading.value = false
    }
  }
}

function changeUserPage(page: number) {
  if (page === userPage.value) return
  userPage.value = page
  clearUserReads()
  void loadUsers()
}

async function loadRoles() {
  const inContext = captureUserContext()
  const sequence = ++roleListLoadSequence
  const current = () => inContext() && sequence === roleListLoadSequence
  if (!canViewRoles.value) return
  try {
    const roleRows = await listRoles()
    if (!current()) return
    if (!Array.isArray(roleRows) || roleRows.some(role => typeof role?.memberCount !== 'number'
      || !Number.isSafeInteger(role.memberCount) || role.memberCount < 0)) {
      throw new Error('Invalid role list response')
    }
    roles.value = roleRows
    offline.value = false
  } catch {
    if (!current()) return
    roles.value = []
    offline.value = true
  }
}

function userCreateTime(value: string) {
  return value ? value.replace('T', ' ').slice(0, 19) : '-'
}

function roleName(roleCode: string) {
  return roles.value.find((role) => role.roleCode === roleCode)?.roleName || roleCode
}

function permissionName(permission: string) {
  return permissionLabels[permission] || '未登记权限'
}

function dataScopeName(dataScope: string) {
  const labels: Record<string, string> = {
    ALL: '全部数据',
    DEPARTMENT: '本部门数据',
    SELF: '仅本人数据'
  }
  return labels[dataScope] || dataScope
}

function resetUserFilters() {
  userFilters.value = {
    keyword: '',
    roleCode: '',
    enabled: 'all'
  }
}

function handleUserSelectionChange(selection: UserQueryRecord[]) {
  selectedUsers.value = selection
}

function clearUserDetail() {
  userDetailController?.abort()
  userDetailController = undefined
  selectedUser.value = null
  userDetailError.value = ''
  userDetailLoading.value = false
}

function clearUserEditRead() {
  userEditController?.abort()
  userEditController = undefined
  loadingEditUserId.value = null
}

function clearUserCreationRoles() {
  userCreationRolesController?.abort()
  userCreationRolesController = undefined
  userCreationRoles.value = []
  userCreationRolesLoading.value = false
  userCreationRolesError.value = ''
}

async function loadUserCreationRoles() {
  if (!canCreateUser.value || !userDialogVisible.value || editingUserId.value) return
  clearUserCreationRoles()
  const inContext = captureUserContext()
  const controller = new AbortController()
  const current = () => inContext() && !controller.signal.aborted && userDialogVisible.value && !editingUserId.value
  userCreationRolesController = controller
  userCreationRolesLoading.value = true
  try {
    const result = await listUserCreationRoles(controller.signal)
    if (!current()) return
    if (!validUserRoleOptions(result)) throw new Error('Invalid user creation roles response')
    userCreationRoles.value = result
  } catch (error) {
    if (!current()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    userCreationRolesError.value = status === 403 ? '当前无权在本企业创建用户。' : '暂时无法读取可授予的角色。'
  } finally {
    if (userCreationRolesController === controller) {
      userCreationRolesController = undefined
      userCreationRolesLoading.value = false
    }
  }
}

function clearUserReads() {
  userDetailVisible.value = false
  clearUserEditRead()
}

async function openUserDetail(row: UserQueryRecord) {
  if (!canViewUsers.value) return
  clearUserDetail()
  clearUserEditRead()
  const inContext = captureUserContext()
  const controller = new AbortController()
  const current = () => inContext() && !controller.signal.aborted
  userDetailController = controller
  userDetailLoading.value = true
  userDetailVisible.value = true
  try {
    const detail = await getUserDetail(row.userId, controller.signal)
    if (!current()) return
    if (detail?.userId !== row.userId) throw new Error('Invalid user detail response')
    selectedUser.value = detail
  } catch (error) {
    if (!current()) return
    userDetailError.value = getApiErrorMessage(error, '用户详情读取失败，请关闭后重试。')
  } finally {
    if (userDetailController === controller) {
      userDetailController = undefined
      userDetailLoading.value = false
    }
  }
}

function openCreateUserDialog() {
  if (!canCreateUser.value) return
  clearUserReads()
  editingUserId.value = null
  userForm.value = emptyUserForm()
  userDialogVisible.value = true
  void loadUserCreationRoles()
}

function openEditUserDialog(row: UserQueryRecord) {
  if (!canEditUser.value || userDialogVisible.value) return
  clearUserReads()
  void loadUserEditContext(row.userId)
}

async function loadUserEditContext(userId: string | null) {
  if (!userId || !canEditUser.value || savingUser.value || loadingEditUserId.value === userId) return
  const previous = userEditState.value
  const storage = window.localStorage
  const tenantCode = storage.getItem('fms_tenant')
  const loginInstance = storage.getItem('fms_login_instance')
  const inContext = captureUserContext()
  const sessionCurrent = previous?.current ?? (() => inContext() && tenantCode === storage.getItem('fms_tenant')
    && loginInstance === storage.getItem('fms_login_instance'))
  if (!sessionCurrent()) return
  clearUserEditRead()
  const controller = new AbortController()
  const current = () => sessionCurrent() && !controller.signal.aborted && userEditState.value === previous
  userEditController = controller
  loadingEditUserId.value = userId
  try {
    const context = await getUserEditContext(userId, controller.signal)
    if (!current()) return
    assertUserEditRecord(context, userId, tenantCode)
    if (!validUserRoleOptions(context.assignableRoles)
      || new Set(context.assignableRoles.map(role => role.roleCode)).size !== context.assignableRoles.length) {
      throw new Error('Invalid user edit roles response')
    }
    userForm.value = {
      ...emptyUserForm(),
      username: context.username,
      realName: context.realName ?? '',
      phone: context.phone ?? '',
      email: context.email ?? '',
      roleCodes: [...(context.roleCodes ?? [])]
    }
    userEditState.value = { record: context, current: sessionCurrent }
    editingUserId.value = userId
    userEditIssue.value = ''
    userDialogVisible.value = true
    userFormRef.value?.clearValidate()
  } catch (error) {
    if (!current()) return
    ElMessage.error(getApiErrorMessage(error, '用户编辑资料读取失败，请重试。'))
  } finally {
    if (userEditController === controller) {
      userEditController = undefined
      loadingEditUserId.value = null
    }
  }
}

function validUserRoleOptions(options: UserEditContext['assignableRoles']) {
  return Array.isArray(options) && !options.some(role =>
    !role || typeof role.roleCode !== 'string' || !role.roleCode || typeof role.roleName !== 'string' || !role.roleName
  )
}

function assertUserEditRecord(record: UserEditRecord, userId: string, tenantCode: string | null) {
  const responseId = record?.exportUserId ?? (Number.isSafeInteger(record?.userId) ? String(record.userId) : '')
  const revision = record?.memberRevision
  if (responseId !== userId || !tenantCode || record?.tenantCode !== tenantCode
    || typeof record.username !== 'string' || (record.realName !== null && typeof record.realName !== 'string')
    || (record.phone !== null && typeof record.phone !== 'string')
    || (record.email !== null && typeof record.email !== 'string')
    || (record.roleCodes !== null && (!Array.isArray(record.roleCodes)
      || record.roleCodes.some(role => typeof role !== 'string')))
    || !validRevision(revision)) {
    throw new Error('Invalid user edit context response')
  }
}

function validRevision(value: unknown): value is string {
  return typeof value === 'string' && value.trim() === value && USER_ID_PATTERN.test(value)
    && (value.length < 19 || value <= '9223372036854775807')
}

function editedContact(value: string, original: string | null) {
  return value === (original ?? '') ? original : value || null
}

async function submitEditUser() {
  const userId = editingUserId.value
  const state = userEditState.value
  const form = userForm.value
  if (!userId || !state || userEditIssue.value || loadingEditUserId.value === userId
    || savingUser.value || !canEditUser.value || !userDialogVisible.value || !state.current()) return
  const current = () => state.current() && userDialogVisible.value
    && userEditState.value === state && userForm.value === form
  const valid = await userFormRef.value?.validate().catch(() => false)
  if (!valid || !current() || !canEditUser.value || userEditIssue.value
    || savingUser.value || loadingEditUserId.value === userId) return
  const pageCurrent = captureUserContext()
  savingUser.value = true
  const { record } = state
  try {
    const saved = await updateUser(userId, {
      realName: form.realName,
      phone: editedContact(form.phone, record.phone),
      email: editedContact(form.email, record.email),
      roleCodes: [...form.roleCodes],
      expectedMemberRevision: record.memberRevision
    })
    if (!current()) return
    assertUserEditRecord(saved, userId, record.tenantCode)
    if (saved.username !== record.username) throw new Error('Invalid user edit response')
    offline.value = false
    userDialogVisible.value = false
    if (saved.memberRevision === record.memberRevision) {
      ElMessage.info('用户资料没有变化。')
    } else {
      void loadUsers()
      void loadRoles()
      ElMessage.success('用户信息已保存')
    }
  } catch (error) {
    if (!current()) return
    const response = isAxiosError<{ code?: unknown }>(error) ? error.response : undefined
    if (response?.status === 409 && response.data?.code === 3210) {
      userEditIssue.value = '用户资料已更新。请重新读取当前资料后再编辑。'
    } else if (response && [400, 401, 403, 404, 409].includes(response.status)) {
      ElMessage.error(getApiErrorMessage(error, '保存未完成，请检查输入或当前操作权限。'))
    } else {
      userEditIssue.value = '暂时无法确认保存结果。请重新读取当前资料后再编辑。'
    }
  } finally {
    if (pageCurrent()) savingUser.value = false
  }
}

async function submitCreateUser() {
  const storage = window.localStorage
  const tenantCode = storage.getItem('fms_tenant')
  const loginInstance = storage.getItem('fms_login_instance')
  const current = captureUserContext()
  const createContextCurrent = () => current() && tenantCode === storage.getItem('fms_tenant')
    && loginInstance === storage.getItem('fms_login_instance')
  const form = userForm.value
  if (savingUser.value || editingUserId.value || userPasswordVisible.value || !userDialogVisible.value
    || !canCreateUser.value || userCreationRoles.value.length === 0) return
  const valid = await userFormRef.value?.validate().catch(() => false)
  if (!valid || !createContextCurrent() || !userDialogVisible.value || form !== userForm.value || savingUser.value) return
  savingUser.value = true
  try {
    const payload = {
      realName: form.realName,
      phone: form.phone,
      email: form.email,
      roleCodes: form.roleCodes
    }
    const username = form.username
    const { user, initialPassword } = await createUser({
      username,
      ...payload,
      ...(form.loginPhone === '' ? {} : { loginPhone: form.loginPhone }),
      ...(form.loginEmail === '' ? {} : { loginEmail: form.loginEmail })
    })
    if (!createContextCurrent()) return
    if (user.username !== username || user.tenantCode !== tenantCode) {
      throw new Error('Invalid user creation response')
    }
    offline.value = false
    if (form === userForm.value) userDialogVisible.value = false
    void loadUsers()
    void loadRoles()
    const delivered = typeof initialPassword === 'string' && initialPassword.length > 0
      && await showOneTimeUserPassword(username, initialPassword, createContextCurrent)
    if (!delivered && createContextCurrent()) {
      ElMessage.warning('用户已创建，初始密码未能交付。请通过密码恢复由本人验证后设密。')
    }
  } catch (error) {
    if (createContextCurrent()) {
      const rejection = userCreateRejection(error)
      if (rejection) {
        ElMessage.error(rejection)
      } else {
        if (form === userForm.value) userDialogVisible.value = false
        void loadUsers()
        ElMessage.warning('暂时无法确认用户是否已创建。请先在当前企业核实，避免重复提交；若已创建，请通过密码恢复由本人验证后设密。')
      }
    }
  } finally {
    if (current()) savingUser.value = false
  }
}

function userCreateRejection(error: unknown) {
  if (!isAxiosError<{ code?: unknown; message?: unknown }>(error) || !error.response) return
  const { status, data } = error.response
  const code = data?.code
  const message = data?.message
  switch (status) {
    case 400:
      if (code === 3205) return '用户名只允许字母、数字和下划线。'
      if (code === 4001 && message === '认证标识格式无效') return '认证手机号或认证邮箱格式无效。'
      return '创建资料有误，请检查输入。'
    case 401:
      return '登录状态已失效，请重新登录。'
    case 403:
      return code === 3001 && message === '所选角色超出当前可授范围'
        ? '所选角色超出当前可授范围。'
        : '当前无权在本企业创建用户。'
    case 404:
      if (code === 3103) return '所选角色不存在或已停用，请重新选择。'
      break
    case 409:
      if (code === 3201) return '本企业用户数已达上限。'
      if (code === 3202 && message === '用户名已存在') return '用户名已存在。如需将已有身份加入本企业，请由该身份本人确认。'
      if (code === 3202) return '认证标识已存在，请核对本次填写的认证标识。'
      if (code === 3203) return '该企业联系手机号已存在。'
  }
}

async function showOneTimeUserPassword(username: string, password: string, current: () => boolean) {
  userPasswordVisible.value = true
  try {
    await nextTick()
    if (current() && userPasswordVisible.value && userPasswordText.value) {
      // 凭据只进入本次弹窗文本，避免保存到响应式状态。
      userPasswordText.value.textContent = `用户账号：${username}\n初始密码：${password}`
      return true
    }
  } catch {
    // 弹窗异常不改变已经提交的创建结果。
  }
  clearUserPassword()
  return false
}

function clearUserPassword() {
  if (userPasswordText.value) userPasswordText.value.textContent = ''
  userPasswordVisible.value = false
}

async function toggleUser(row: UserQueryRecord) {
  if (!canChangeUserStatus.value || changingMemberState.value) return
  const current = captureUserContext()
  const enabled = !row.enabled
  const action = enabled ? '启用' : '停用'
  changingMemberState.value = true
  try {
    await ElMessageBox.confirm(`确认${action}用户「${row.username}」？`, `${action}用户`, {
      confirmButtonText: action,
      cancelButtonText: '取消',
      type: 'warning'
    })
    if (!current() || !canChangeUserStatus.value) return
    const saved = await updateUserStatus(row.userId, enabled, row.memberRevision)
    if (!current()) return
    if (saved?.exportUserId !== row.userId || saved.enabled !== enabled || !validRevision(saved.memberRevision)) {
      throw new Error('Invalid member status response')
    }
    void loadUsers()
    offline.value = false
    if (saved.memberRevision === row.memberRevision) ElMessage.info('用户状态没有变化。')
    else ElMessage.success(`已${action}用户`)
  } catch (error) {
    if (!current() || error === 'cancel' || error === 'close') {
      return
    }
    void loadUsers()
    ElMessage.error(getApiErrorMessage(error, '暂时无法确认用户状态更新结果，已重新读取列表。'))
  } finally {
    if (current()) changingMemberState.value = false
  }
}

async function deleteUserRow(row: UserQueryRecord) {
  if (!canDeleteUser.value || changingMemberState.value) return
  const current = captureUserContext()
  changingMemberState.value = true
  try {
    await ElMessageBox.confirm(`确认将「${row.username}」从本企业移除？该成员的历史记录会保留。`, '移除成员', {
      confirmButtonText: '移除',
      cancelButtonText: '取消',
      type: 'warning'
    })
    if (!current() || !canDeleteUser.value) return
    await deleteUser(row.userId, row.memberRevision)
    if (!current()) return
    void loadUsers()
    void loadRoles()
    offline.value = false
    ElMessage.success('成员已移除')
  } catch (error) {
    if (!current() || error === 'cancel' || error === 'close') {
      return
    }
    void loadUsers()
    ElMessage.error(getApiErrorMessage(error, '暂时无法确认成员移除结果，正在重新读取列表。'))
  } finally {
    if (current()) changingMemberState.value = false
  }
}

async function openCreateRoleDialog() {
  editingRoleId.value = null
  editingRoleSnapshot.value = null
  roleDialogMode.value = 'create'
  copyRoleRevision.value = null
  roleForm.value = {
    roleCode: '',
    roleName: '',
    remark: '',
    copyFromRoleCode: '',
    dataScope: 'ALL',
    enabled: true,
    permissions: []
  }
  roleDialogVisible.value = true
  if (canConfigureRole.value) await loadRoleFields()
  else {
    roleFieldLoadSequence++
    roleFields.value = []
    initialRoleFields.value = []
    roleFieldsReady.value = true
    roleFieldsLoading.value = false
  }
}

function openEditRoleDialog(row: RoleRecord) {
  roleFieldLoadSequence++
  roleFieldsLoading.value = false
  roleFieldsReady.value = true
  editingRoleId.value = row.roleId
  editingRoleSnapshot.value = { ...row, permissions: [...row.permissions] }
  roleDialogMode.value = 'edit'
  roleForm.value = {
    roleCode: row.roleCode,
    roleName: row.roleName,
    remark: row.remark ?? '',
    copyFromRoleCode: '',
    dataScope: row.dataScope,
    enabled: row.enabled,
    permissions: [...row.permissions]
  }
  roleDialogVisible.value = true
}

async function openRoleConfigDialog(row: RoleRecord) {
  editingRoleId.value = row.roleId
  editingRoleSnapshot.value = { ...row, permissions: [...row.permissions] }
  roleDialogMode.value = 'config'
  roleForm.value = {
    roleCode: row.roleCode,
    roleName: row.roleName,
    remark: row.remark ?? '',
    copyFromRoleCode: '',
    dataScope: row.dataScope,
    enabled: row.enabled,
    permissions: [...row.permissions]
  }
  roleDialogVisible.value = true
  await loadRoleFields(row.roleId)
}

async function loadRoleFields(roleId?: number) {
  const inContext = captureUserContext()
  const sequence = ++roleFieldLoadSequence
  const current = () => inContext() && roleDialogVisible.value && sequence === roleFieldLoadSequence
  roleFieldsLoading.value = true
  roleFieldsReady.value = false
  roleFields.value = []
  initialRoleFields.value = []
  try {
    const [fields, actions] = await Promise.all([
      roleId === undefined ? getRoleFieldPermissionCatalog() : getRoleFieldPermissions(roleId),
      getRoleActionCatalog()
    ])
    if (!current()) return
    if (!Array.isArray(fields) || !Array.isArray(actions) || actions.some(action =>
      !Array.isArray(action?.supportedScopes) || !action.supportedScopes.includes('ALL')
      || action.supportedScopes.some(scope => scope !== 'ALL' && scope !== 'SELF'))) {
      throw new Error('Invalid role configuration directory')
    }
    const seen = new Set<string>()
    for (const field of fields) {
      const key = JSON.stringify([field.resourceCode, field.fieldCode])
      if (seen.has(key) || !field.resourceCode || !field.resourceName || !field.fieldCode || !field.fieldName
          || (field.accessLevel === null ? field.revision !== null
            : !['HIDDEN', 'MASKED', 'READ', 'EDIT'].includes(field.accessLevel) || !validRevision(field.revision))) {
        throw new Error('Invalid field permission directory')
      }
      seen.add(key)
    }
    roleActions.value = actions
    roleFields.value = fields.map(field => ({ ...field }))
    initialRoleFields.value = fields.map(field => ({ ...field }))
    roleFieldsReady.value = true
  } catch {
    if (current()) ElMessage.error('权限配置读取失败，请重新打开配置。')
  } finally {
    if (sequence === roleFieldLoadSequence) roleFieldsLoading.value = false
  }
}

async function onCopyRoleChange(roleCode: string | undefined) {
  copyRoleRevision.value = null
  if (!roleCode) {
    roleForm.value.permissions = []
    roleForm.value.dataScope = 'ALL'
    await loadRoleFields()
    return
  }
  const source = roles.value.find(role => role.roleCode === roleCode)
  if (!source || source.roleCode === 'system_admin' || !source.revision) {
    roleForm.value.copyFromRoleCode = ''
    ElMessage.warning('复制来源角色当前修订不可核，请刷新后重试。')
    await loadRoleFields()
    return
  }
  copyRoleRevision.value = source.revision
  roleForm.value.permissions = [...source.permissions]
  roleForm.value.dataScope = source.dataScope
  await loadRoleFields(source.roleId)
}

function roleFieldChanges(): RoleFieldSetting[] {
  return roleFields.value.flatMap(field => {
    const before = initialRoleFields.value.find(item => item.resourceCode === field.resourceCode
      && item.fieldCode === field.fieldCode)
    return field.accessLevel != null && field.accessLevel !== before?.accessLevel
      ? [{ resourceCode: field.resourceCode, fieldCode: field.fieldCode, accessLevel: field.accessLevel }]
      : []
  })
}

async function submitCreateRole() {
  if (savingRole.value) return
  const current = captureUserContext()
  const openingForm = roleForm.value
  const valid = await roleFormRef.value?.validate().catch(() => false)
  if (!valid || !current() || openingForm !== roleForm.value || savingRole.value) {
    return
  }
  if (roleDialogMode.value !== 'edit' && canConfigureRole.value && !roleFieldsReady.value) {
    ElMessage.warning('权限配置尚未读取，请重新打开配置。')
    return
  }
  if (!ensureRoleSaveAllowed()) return
  const mode = roleDialogMode.value
  const original = editingRoleSnapshot.value
  savingRole.value = true
  try {
    const payload = {
      roleName: roleForm.value.roleName,
      dataScope: roleForm.value.dataScope,
      permissions: roleForm.value.permissions
    }
    const expectedRoleRevision = editingRoleSnapshot.value?.revision
    if (editingRoleId.value && !expectedRoleRevision) {
      ElMessage.warning('角色当前修订不可核，请先完成升级。')
      return
    }
    const changedFields = roleDialogMode.value === 'edit' ? [] : roleFieldChanges()
    if (!editingRoleId.value && roleForm.value.copyFromRoleCode && !copyRoleRevision.value) {
      ElMessage.warning('复制来源角色当前修订不可核，请重新选择。')
      return
    }
    const remark = roleForm.value.remark || null
    const remarkPatch = roleForm.value.remark === (original?.remark ?? '') ? {} : { remark }
    const saved = editingRoleId.value
      ? await updateRole(editingRoleId.value, {
        expectedRoleRevision: expectedRoleRevision!,
        ...(mode === 'edit' ? { roleName: payload.roleName, ...remarkPatch } : { ...payload, fieldPermissions: changedFields })
      })
      : await createRole({
        roleCode: roleForm.value.roleCode,
        remark,
        copyFromRoleCode: roleForm.value.copyFromRoleCode || undefined,
        expectedCopyRoleRevision: copyRoleRevision.value || undefined,
        adjustCopy: !!roleForm.value.copyFromRoleCode,
        fieldPermissions: changedFields,
        ...payload
      })
    if (!current() || openingForm !== roleForm.value) return
    replaceRole(saved)
    offline.value = false
    roleDialogVisible.value = false
    if (saved.revision === expectedRoleRevision) ElMessage.info('角色信息没有变化。')
    else ElMessage.success(mode === 'create' ? '角色已创建' : mode === 'config' ? '角色权限已保存' : '角色信息已保存')
  } catch (error) {
    if (!current()) return
    ElMessage.error(getApiErrorMessage(error, '角色保存失败，请重新核对当前资料。'))
  } finally {
    if (current()) savingRole.value = false
  }
}

function ensureRoleSaveAllowed() {
  const form = roleForm.value
  const current = editingRoleId.value === null
    ? null : editingRoleSnapshot.value
  if (editingRoleId.value !== null && (!current || current.roleId !== editingRoleId.value)) {
    ElMessage.warning('无法确认当前角色，请刷新后重试。')
    return false
  }
  const changesPermissions = current
    ? current.permissions.length !== form.permissions.length
      || current.permissions.some((permission, index) => permission !== form.permissions[index])
    : form.permissions.length > 0 || !!form.copyFromRoleCode
  const changesBasicInfo = current
    ? current.roleName !== form.roleName || current.enabled !== form.enabled
      || (roleDialogMode.value === 'edit' && (current.remark ?? '') !== form.remark) : false
  const changesConfiguration = changesPermissions || (!!current && current.dataScope !== form.dataScope)
    || (roleDialogMode.value !== 'edit' && roleFieldChanges().length > 0)
  if ((!current || changesConfiguration || (!current.enabled && form.enabled)) && !supportsRoleScope(form.dataScope)) {
    ElMessage.warning('所选操作不支持当前数据范围。')
    return false
  }
  // 校验表单后读取当前权限；既有权限原样保留，不因其存在而要求重新配置。
  const needsCreate = !current
  const needsEdit = changesBasicInfo
    || (!!current && !changesConfiguration && !hasStoredPermission('role:config'))
  if ((needsCreate && !hasStoredPermission('role:create'))
    || (needsEdit && !hasStoredPermission('role:edit'))
    || (changesConfiguration && !hasStoredPermission('role:config'))) {
    ElMessage.warning('无本次角色编辑或权限配置的操作权限。')
    return false
  }
  return true
}

async function toggleRole(row: RoleRecord) {
  const revision = row.revision
  if (!canEditRole.value || changingRoleState.value || !revision) return
  const current = captureUserContext()
  const enabled = !row.enabled
  const action = enabled ? '启用' : '停用'
  changingRoleState.value = true
  try {
    await ElMessageBox.confirm(`确认${action}角色「${row.roleName}」？`, `${action}角色`, {
      confirmButtonText: action,
      cancelButtonText: '取消',
      type: 'warning'
    })
    if (!current() || !canEditRole.value) return
    const saved = await updateRole(row.roleId, {
      roleName: row.roleName, dataScope: row.dataScope, expectedRoleRevision: revision, enabled
    })
    if (!current()) return
    if (saved?.roleId !== row.roleId || saved.roleCode !== row.roleCode || saved.tenantCode !== row.tenantCode
      || saved.enabled !== enabled || !validRevision(saved.revision)) {
      throw new Error('Invalid role status response')
    }
    replaceRole(saved)
    offline.value = false
    if (saved.revision === revision) ElMessage.info('角色状态没有变化。')
    else ElMessage.success(`已${action}角色`)
  } catch (error) {
    if (!current() || error === 'cancel' || error === 'close') return
    void loadRoles()
    ElMessage.error(getApiErrorMessage(error, '暂时无法确认角色状态更新结果，正在重新读取列表。'))
  } finally {
    if (current()) changingRoleState.value = false
  }
}

async function deleteRoleRow(row: RoleRecord) {
  if (!canDeleteRole.value || row.preset || changingRoleState.value) return
  const current = captureUserContext()
  changingRoleState.value = true
  try {
    await ElMessageBox.confirm(`确认删除角色「${row.roleName}」？`, '删除角色', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning'
    })
    if (!current() || !canDeleteRole.value) return
    await deleteRole(row.roleId)
    if (!current()) return
    roles.value = roles.value.filter((role) => role.roleId !== row.roleId)
    offline.value = false
    ElMessage.success('角色已删除')
  } catch (error) {
    if (!current() || error === 'cancel' || error === 'close') {
      return
    }
    void loadRoles()
    ElMessage.error(getApiErrorMessage(error, '暂时无法确认角色删除结果，正在重新读取列表。'))
  } finally {
    if (current()) changingRoleState.value = false
  }
}

function replaceRole(saved: RoleRecord) {
  const before = roles.value.find((role) => role.roleId === saved.roleId)
  roles.value = before
    ? roles.value.map((role) => role.roleId === saved.roleId ? { ...before, ...saved } : role)
    : [saved, ...roles.value]
  void loadRoles()
}

async function handleResetPassword(row: UserQueryRecord) {
  const current = captureUserContext()
  try {
    await ElMessageBox.confirm(`确认发起用户「${row.username}」的密码恢复？设密需要本人验证。`, '发起密码恢复', {
      confirmButtonText: '发起',
      cancelButtonText: '取消',
      type: 'warning'
    })
    if (!current()) return
    const requestKey = recoveryRequestKeys.get(row.userId) || crypto.randomUUID()
    recoveryRequestKeys.set(row.userId, requestKey)
    const result = await resetUserPassword(row.userId, requestKey)
    if (!current()) return
    recoveryRequestKeys.delete(row.userId)
    offline.value = false
    ElMessageBox.alert(`恢复请求编号：${result.recoveryRequestId}。请本人完成验证后设置密码。`, '已发起密码恢复', {
      confirmButtonText: '知道了'
    })
  } catch (error) {
    if (!current() || error === 'cancel' || error === 'close') {
      return
    }
    offline.value = true
    ElMessage.error('恢复请求未确认，可再次发起以核对原请求状态。')
  }
}

function openUserExport() {
  if (exportDialogVisible.value || tenantQueryContext.changing || !hasStoredPermission('user:export')) return
  if (isExportContextCurrent && !isExportContextCurrent()) clearUserExport()
  const storage = window.localStorage
  const generation = tenantQueryContext.generation
  const tenantCode = storage.getItem('fms_tenant')
  const loginInstance = storage.getItem('fms_login_instance')
  if (!tenantCode || selectedUsers.value.some(row => !users.value.some(user => user.userId === row.userId))) {
    ElMessage.warning('当前企业或所选用户已变更，请刷新后重试。')
    return
  }
  const selectedIds = selectedUsers.value.map(row => row.userId)
  if (selectedIds.some(id => typeof id !== 'string' || !USER_ID_PATTERN.test(id))) {
    ElMessage.warning('无法确认所选用户的编号，请刷新列表后重试。')
    return
  }
  const { keyword, roleCode, enabled } = userFilters.value
  exportScope.value = selectedIds.length ? { selectedIds: selectedIds.sort() } : {
    keyword: keyword.trim() || undefined,
    roleCode: roleCode || undefined,
    enabled: enabled === 'all' ? undefined : enabled === 'enabled'
  }
  isExportContextCurrent = () => generation === tenantQueryContext.generation && !tenantQueryContext.changing
    && tenantCode === storage.getItem('fms_tenant') && loginInstance === storage.getItem('fms_login_instance')
  exportDialogVisible.value = true
}

async function submitUserExport() {
  const contextIsCurrent = isExportContextCurrent
  if (!exportDialogVisible.value || exportBusy.value || !contextIsCurrent?.()) return
  if (!hasStoredPermission('user:export')) {
    ElMessage.warning('当前没有用户导出权限。')
    return
  }
  const signature = exportSignature.value
  const input = exportInput.value
  const attempt = exportRequests.get(signature)
  const receipt = attempt?.receipt
  const controller = new AbortController()
  const current = () => !controller.signal.aborted && contextIsCurrent()
  exportController = controller
  exportBusy.value = true
  try {
    if (receipt) {
      if (Date.parse(receipt.expiresAt) <= Date.now()) {
        expireUserExport(signature)
        return
      }
      const fileName = await downloadFile({
        fileName: receipt.fileName,
        signal: controller.signal,
        async loadBlob() {
          if (!current()) throw new DOMException('当前企业或会话已变更', 'AbortError')
          const blob = await downloadUserExport(receipt.fileRef, input.format, controller.signal)
          if (!current()) throw new DOMException('当前企业或会话已变更', 'AbortError')
          return blob
        }
      })
      if (!current()) return
      exportRequests.delete(signature)
      exportDialogVisible.value = false
      ElMessage.success(canChooseExportLocation ? `文件已保存：${fileName}` : `已开始下载：${fileName}，请查看浏览器默认下载目录。`)
    } else {
      const requestKey = attempt?.requestKey ?? crypto.randomUUID()
      exportRequests.set(signature, { requestKey })
      const generated = await createUserExport({ ...input, requestKey }, controller.signal)
      if (!current()) return
      if (Date.parse(generated.expiresAt) <= Date.now()) {
        expireUserExport(signature)
        return
      }
      exportRequests.set(signature, { requestKey, receipt: generated })
    }
  } catch (error) {
    if (!current() || (error instanceof DOMException && error.name === 'AbortError')) return
    if (isUserExportExpired(error)) {
      expireUserExport(signature)
      return
    }
    ElMessage.error(getApiErrorMessage(error, receipt
      ? '下载或保存失败，请确认当前导出权限及保存位置后重试。'
      : '导出生成结果尚未确认，请保持原条件重试。'))
  } finally {
    if (exportController === controller) {
      exportController = undefined
      exportBusy.value = false
    }
  }
}

function expireUserExport(signature: string) {
  exportRequests.delete(signature)
  ElMessage.warning('导出文件已过期，请重新生成。')
}

function clearUserExport() {
  exportController?.abort()
  exportController = undefined
  isExportContextCurrent = undefined
  exportBusy.value = false
  exportDialogVisible.value = false
  exportRequests.clear()
  exportScope.value = {}
}

async function handleBatchStatus(status: 'enabled' | 'disabled') {
  if (!canChangeUserStatus.value || changingMemberState.value) return
  const current = captureUserContext()
  const targets = selectedUsers.value.map(({ userId, memberRevision }) => ({ userId, expectedMemberRevision: memberRevision }))
  if (targets.length === 0) {
    ElMessage.warning('请先勾选用户')
    return
  }
  const enabled = status === 'enabled'
  const action = enabled ? '启用' : '停用'
  changingMemberState.value = true
  try {
    await ElMessageBox.confirm(`确认批量${action}已勾选的 ${targets.length} 个用户？`, `批量${action}`, {
      confirmButtonText: action,
      cancelButtonText: '取消',
      type: 'warning'
    })
    if (!current() || !canChangeUserStatus.value) return
    const saved = await updateBatchUserStatus(targets, enabled)
    if (!current()) return
    const previous = new Map(targets.map(target => [target.userId, target.expectedMemberRevision]))
    if (!Array.isArray(saved?.members) || saved.members.length !== targets.length || saved.members.some(member =>
      !member || !previous.has(member.userId) || member.enabled !== enabled || !validRevision(member.memberRevision))
      || new Set(saved.members.map(member => member.userId)).size !== targets.length
      || saved.changedCount !== saved.members.filter(member => previous.get(member.userId) !== member.memberRevision).length) {
      throw new Error('Invalid batch member status response')
    }
    void loadUsers()
    offline.value = false
    if (saved.changedCount === 0) ElMessage.info('所选用户状态没有变化。')
    else ElMessage.success(`已批量${action} ${saved.changedCount} 个用户`)
  } catch (error) {
    if (!current() || error === 'cancel' || error === 'close') {
      return
    }
    void loadUsers()
    ElMessage.error(getApiErrorMessage(error, `暂时无法确认批量${action}结果，已重新读取列表。`))
  } finally {
    if (current()) changingMemberState.value = false
  }
}

watch(userDetailVisible, (visible) => {
  if (!visible) clearUserDetail()
}, { flush: 'sync' })

watch(userDialogVisible, (visible) => {
  if (!visible) {
    clearUserCreationRoles()
    if (editingUserId.value) clearUserEditRead()
    userForm.value = emptyUserForm()
    editingUserId.value = null
    userEditState.value = null
    userEditIssue.value = ''
  }
}, { flush: 'sync' })

watch(userFilters, () => {
  clearUserReads()
  userPage.value = 1
  userTotal.value = null
  memberOccupancy.value = null
  void loadUsers()
}, { deep: true })

function selectAvailableTab() {
  if (!canViewUsers.value && canViewRoles.value) {
    activeTab.value = 'roles'
  } else if (!canViewRoles.value && canViewUsers.value) {
    activeTab.value = 'users'
  }
}

watch(() => tenantQueryContext.generation, () => {
  userListController?.abort()
  clearUserReads()
  clearUserExport()
  clearUserPassword()
  recoveryRequestKeys.clear()
  userDialogVisible.value = false
  savingUser.value = false
  changingMemberState.value = false
  roleDialogVisible.value = false
  savingRole.value = false
  changingRoleState.value = false
  editingRoleSnapshot.value = null
  roleFieldLoadSequence++
  selectedUsers.value = []
  users.value = []
  roles.value = []
  offline.value = false
  resetUserFilters()
  selectAvailableTab()
  void loadRoles()
}, { flush: 'sync' })

onBeforeUnmount(() => {
  pageActive = false
  userListController?.abort()
  clearUserReads()
  clearUserCreationRoles()
  clearUserExport()
  clearUserPassword()
})

onMounted(async () => {
  selectAvailableTab()
  await Promise.all([loadUsers(), loadRoles()])
})
</script>

<style scoped>
.user-password-text {
  white-space: pre-wrap;
}

.button-row,
.batch-row {
  display: flex;
  gap: 8px;
}

.batch-row {
  margin-bottom: 12px;
}

.user-page-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 12px;
}

.user-page-counts {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
}

.filter-bar {
  align-items: center;
  background: #ffffff;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  margin: 12px 0;
  padding: 12px 12px 0;
}

.filter-select {
  width: 180px;
}

.status-select {
  width: 120px;
}

.form-control {
  width: 100%;
}

.permission-sections,
.field-permissions {
  width: 100%;
  max-height: 260px;
  overflow-y: auto;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  padding: 8px 12px;
}

.permission-tree {
  list-style: none;
  margin: 0;
}

.permission-tree .permission-tree {
  padding-left: 16px;
}

.permission-section + .permission-section {
  border-top: 1px solid #eef0f3;
  margin-top: 8px;
  padding-top: 8px;
}

.field-permission-group + .field-permission-group {
  border-top: 1px solid var(--el-border-color-lighter);
  margin-top: 8px;
  padding-top: 8px;
}

.field-permission-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: space-between;
  padding: 4px 0;
}

.field-permission-row .el-select {
  width: 150px;
}

.tag-gap {
  margin-right: 6px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  max-width: 300px;
}

.row-actions :deep(.el-button) {
  margin-left: 0;
}
</style>
