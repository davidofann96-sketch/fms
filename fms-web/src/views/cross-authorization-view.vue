<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>跨企业授权</h2>
        <p>管理本企业发出和收到的跨企业数据访问授权。</p>
      </div>
      <el-button v-if="canManage" type="primary" :disabled="saving" @click="openCreate">{{ pendingCreate ? '核实待确认授权' : '新建授权' }}</el-button>
    </div>

    <el-alert v-if="offline" type="error" :closable="false" show-icon title="授权数据加载失败，当前页面未使用本地示例数据。" />
    <template v-if="canManage">
      <template v-for="recovery in editRecoveries.values()" :key="recovery.request.authorizationId">
        <el-alert v-if="recovery.state === 'pending' || recovery.state === 'checking'" type="warning" :closable="false" show-icon
          :title="`${recovery.request.targetLabel}的授权编辑结果待核实`">
          <el-button size="small" :loading="recovery.state === 'checking'" @click="openEditRecovery(recovery.request.authorizationId)">核实原编辑结果</el-button>
        </el-alert>
      </template>
      <template v-for="request in pendingRevocations.values()" :key="request.row.id">
        <el-alert v-if="request.state !== 'submitting'" type="warning" :closable="false" show-icon
          :title="`${tenantDisplay(request.row.targetTenantName, request.row.targetTenantCode)}的撤销结果待核实`">
          <el-button size="small" :loading="request.state === 'checking'" @click="checkRevocation(request)">核实原撤销结果</el-button>
        </el-alert>
      </template>
    </template>

    <el-tabs v-model="activeTab" @tab-change="changeTab">
      <el-tab-pane v-if="canManage" label="已发出的授权" name="outgoing">
        <authorization-table :rows="rows" :outgoing="true" :can-manage="canManage" :can-assign="canAssign" @edit="openEdit" @revoke="confirmRevoke" @detail="openDetail" />
      </el-tab-pane>
      <el-tab-pane v-if="canViewIncoming" label="已收到的授权" name="incoming">
        <authorization-table :rows="rows" :outgoing="false" :can-manage="canManage" :can-assign="canAssign" @assign="openAssignment" @detail="openDetail" />
      </el-tab-pane>
    </el-tabs>

    <div class="row-actions">
      <span>共 {{ relationTotal }} 条；第 {{ relationPage }} 页</span>
      <el-button :disabled="relationLoading || relationPage <= 1" @click="changeRelationPage(relationPage - 1)">上一页</el-button>
      <el-button :disabled="relationLoading || !relationHasNext" @click="changeRelationPage(relationPage + 1)">下一页</el-button>
      <el-select :model-value="relationPageSize" style="width: 100px" aria-label="每页授权数" @change="changeRelationPageSize">
        <el-option v-for="size in [10, 20, 50, 100]" :key="size" :value="size" :label="size + ' 条/页'" />
      </el-select>
    </div>

    <el-form class="filter-bar" :inline="true" @submit.prevent="searchRelations">
      <el-form-item label="关键词"><el-input v-model.trim="keyword" clearable placeholder="对方企业编码或名称" /></el-form-item>
      <el-form-item label="权限包"><el-select v-model="relationFilters.permission" clearable placeholder="全部" style="width: 120px">
        <el-option v-for="item in permissionDefinitions" :key="item.value" :value="item.value" :label="item.label" />
      </el-select></el-form-item>
      <el-form-item label="状态"><el-select v-model="relationFilters.status" clearable placeholder="全部" style="width: 120px">
        <el-option v-for="state in relationStatuses" :key="state" :value="state" :label="statusName(state)" />
      </el-select></el-form-item>
      <el-form-item label="有效期"><el-date-picker v-model="relationDateRange" type="daterange" value-format="YYYY-MM-DD"
        range-separator="至" start-placeholder="开始日期" end-placeholder="结束日期" /></el-form-item>
      <el-form-item><el-button native-type="submit">搜索</el-button><el-button @click="resetRelationSearch">重置</el-button></el-form-item>
    </el-form>

    <el-dialog v-model="editorVisible" @close="clearTargetSearch(true)" @closed="closeEditRecovery"
      :title="editRecovery ? '核对授权编辑' : pendingCreate && !editing ? '核实原新建授权' : editing ? '编辑授权' : '新建授权'" width="620px" :close-on-click-modal="false">
      <template v-if="editRecovery">
        <el-alert :type="editRecovery.state === 'confirmed' ? 'success' : 'warning'" :closable="false" show-icon :title="editRecovery.message" />
        <el-descriptions title="原提交内容" :column="1" border>
          <el-descriptions-item label="被授权企业">{{ editRecovery.request.targetLabel }}</el-descriptions-item>
          <el-descriptions-item label="预期修订">{{ editRecovery.request.payload.expectedRevision }}</el-descriptions-item>
          <el-descriptions-item label="权限类型">{{ editRecovery.request.payload.permissions.map(permissionName).join('、') }}</el-descriptions-item>
          <el-descriptions-item label="有效期结束">{{ editRecovery.request.payload.validUntil }}</el-descriptions-item>
          <el-descriptions-item label="说明">{{ editRecovery.request.payload.description === undefined ? '保持原说明' : (editRecovery.request.payload.description ?? '清空说明') }}</el-descriptions-item>
        </el-descriptions>
        <el-descriptions v-if="editRecovery.result" title="原编辑结果" :column="1" border>
          <el-descriptions-item label="结果修订">{{ editRecovery.result.revision }}</el-descriptions-item>
          <el-descriptions-item label="收窄的分配数">{{ editRecovery.result.narrowedAssignmentCount }}</el-descriptions-item>
        </el-descriptions>
        <el-descriptions v-if="editRecovery.current" title="当前授权（供对照）" :column="1" border>
          <el-descriptions-item label="当前修订">{{ editRecovery.current.revision }}</el-descriptions-item>
          <el-descriptions-item label="权限类型">{{ editRecovery.current.permissions.map(permissionName).join('、') }}</el-descriptions-item>
          <el-descriptions-item label="有效期结束">{{ editRecovery.current.validUntil }}</el-descriptions-item>
          <el-descriptions-item label="说明">{{ editRecovery.current.description || '无' }}</el-descriptions-item>
        </el-descriptions>
      </template>
      <template v-else-if="pendingCreate && !editing">
        <el-alert type="warning" :closable="false" show-icon title="原请求结果待确认。继续时使用原编号和原提交内容。" />
        <el-descriptions :column="1" border>
          <el-descriptions-item label="被授权企业">{{ pendingCreate.targetLabel }}</el-descriptions-item>
          <el-descriptions-item label="权限类型">{{ pendingCreate.payload.permissions.map(permissionName).join('、') }}</el-descriptions-item>
          <el-descriptions-item label="有效期">{{ pendingCreate.payload.validFrom }} 至 {{ pendingCreate.payload.validUntil }}</el-descriptions-item>
          <el-descriptions-item v-if="pendingCreate.payload.description" label="说明">{{ pendingCreate.payload.description }}</el-descriptions-item>
        </el-descriptions>
      </template>
      <el-form v-else :model="form" label-width="110px">
        <el-form-item label="被授权企业" required>
          <el-input v-if="editing" :model-value="editing.targetTenantCode + ' - ' + (editing.targetTenantName || '')" disabled />
          <template v-else>
            <el-input v-model="targetKeyword" placeholder="企业编码或名称" @input="clearTargetSearch()" @keyup.enter="searchTargetTenants(1)">
              <template #append><el-button :loading="targetLoading" @click="searchTargetTenants(1)">搜索</el-button></template>
            </el-input>
            <el-select v-model="form.targetTenantId" :loading="targetLoading" placeholder="请选择搜索结果" class="form-control" @change="selectTargetTenant">
              <el-option v-if="selectedTarget && !targetOptions.some((item: CrossTargetTenant) => item.targetTenantId === selectedTarget!.targetTenantId)" :label="selectedTarget.tenantCode + ' - ' + selectedTarget.tenantName" :value="selectedTarget.targetTenantId" />
              <el-option v-for="tenant in targetOptions" :key="tenant.targetTenantId" :label="tenant.tenantCode + ' - ' + tenant.tenantName" :value="tenant.targetTenantId" />
            </el-select>
            <el-alert v-if="targetError" type="error" :title="targetError" :closable="false" />
            <div class="row-actions">
              <span>共 {{ targetPage?.total ?? '待核' }} 家；第 {{ targetPageNumber }} 页</span>
              <el-button :disabled="targetLoading || !targetPage || targetPageNumber <= 1" @click="searchTargetTenants(targetPageNumber - 1)">上一页</el-button>
              <el-button :disabled="targetLoading || !targetHasNext" @click="searchTargetTenants(targetPageNumber + 1)">下一页</el-button>
              <el-select :model-value="targetPageSize" style="width: 100px" aria-label="每页目标企业数" @change="changeTargetPageSize">
                <el-option v-for="size in [10, 20, 50, 100]" :key="size" :value="size" :label="size + ' 家/页'" />
              </el-select>
            </div>
          </template>
        </el-form-item>
        <el-form-item label="权限包版本">{{ packageCatalog[0]?.permissionSemanticsVersion || '不可核' }}</el-form-item>
        <el-form-item label="权限类型" required>
          <el-checkbox-group v-model="form.permissions">
            <el-checkbox v-for="item in permissionOptions" :key="item.value" :value="item.value" :disabled="item.disabled">
              {{ item.label }}<small class="permission-hint">{{ item.description }}；完整动作：{{ item.packageActions.join('、') || '无' }}；当前可用：{{ item.currentAvailableActions.join('、') || '无' }}<template v-if="item.unavailableActions.length">；未开放：{{ item.unavailableActions.map(action => action.actionCode + '（' + action.reasonCode + '）').join('、') }}</template></small>
            </el-checkbox>
          </el-checkbox-group>
          <small v-if="permissionOptions.some(item => form.permissions.includes(item.value) && item.unavailableActions.length)" class="permission-hint">
            未开放的动作以后开放时，仍须满足原授权、人员分配和当前访问条件才可使用。
          </small>
        </el-form-item>
        <el-form-item v-if="!editing" label="有效期开始" required><el-date-picker v-model="form.validFrom" type="date" value-format="YYYY-MM-DD" /></el-form-item>
        <el-form-item label="有效期结束" required><el-date-picker v-model="form.validUntil" type="date" value-format="YYYY-MM-DD" /></el-form-item>
        <el-form-item label="说明"><el-input v-model="form.description" type="textarea" :rows="3" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">{{ editRecovery || (pendingCreate && !editing) ? '关闭' : '取消' }}</el-button>
        <template v-if="editRecovery && canManage">
          <el-button v-if="editRecovery.state === 'pending' || editRecovery.state === 'checking'" :loading="editRecovery.state === 'checking'"
            :disabled="saving" type="primary" @click="readEditResult">核实原编辑结果</el-button>
          <el-button v-if="editRecovery.state !== 'confirmed'" :disabled="saving" @click="readCurrentEditComparison">读取当前授权</el-button>
          <el-button v-if="editRecovery.state === 'rejected' && editRecovery.current?.status === 'ACTIVE'"
            type="primary" :disabled="saving" @click="reloadEdit">按当前记录重新编辑</el-button>
        </template>
        <el-button v-else-if="canManage" type="primary" :loading="saving" @click="save">{{ pendingCreate && !editing ? '继续原请求' : '保存' }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="assignmentVisible" title="分配用户" width="620px">
      <p v-if="assignmentRow">仅可向启用用户分配该授权范围内的权限。</p>
      <el-table v-if="assignmentUsers.length" :data="assignmentUsers" border class="assignment-table">
        <el-table-column label="已分配用户" min-width="180"><template #default="{ row }">{{ memberLabel(row as CrossAuthorizationAssignment) }}</template></el-table-column>
        <el-table-column label="权限" min-width="180"><template #default="{ row }">{{ row.assignedPermissions.map(permissionName).join('、') }}</template></el-table-column>
        <el-table-column label="操作" width="90"><template #default="{ row }"><el-button v-if="canAssign" link type="danger" @click="removeAssignment(row as CrossAuthorizationAssignment)">移除</el-button></template></el-table-column>
      </el-table>
      <el-empty v-else description="暂无已分配用户" />
      <div class="row-actions">
        <el-button :disabled="assignmentPage <= 1" @click="changeAssignmentPage(assignmentPage - 1)">上一页</el-button>
        <span>第 {{ assignmentPage }} 页 / 共 {{ assignmentTotal }} 条</span>
        <el-button :disabled="!assignmentHasNext" @click="changeAssignmentPage(assignmentPage + 1)">下一页</el-button>
      </div>
      <el-form :model="assignmentForm" label-width="90px">
        <el-form-item label="搜索成员"><el-input v-model="eligibleKeyword" placeholder="姓名或用户名" @keyup.enter="changeEligiblePage(1)"><template #append><el-button @click="changeEligiblePage(1)">搜索</el-button></template></el-input></el-form-item>
        <el-form-item label="用户" required>
          <el-select v-model="assignmentForm.userId" placeholder="选择启用用户" class="form-control" @change="selectEligibleUser">
            <el-option v-if="selectedEligible && !eligibleUsers.some(item => item.userId === selectedEligible!.userId)" :label="memberLabel(selectedEligible)" :value="selectedEligible.userId" />
            <el-option v-for="user in eligibleUsers" :key="user.userId" :label="memberLabel(user)" :value="user.userId" />
          </el-select>
          <div class="row-actions">
            <el-button :disabled="eligiblePage <= 1" @click="changeEligiblePage(eligiblePage - 1)">上一页</el-button>
            <span>第 {{ eligiblePage }} 页 / 共 {{ eligibleTotal }} 人</span>
            <el-button :disabled="!eligibleHasNext" @click="changeEligiblePage(eligiblePage + 1)">下一页</el-button>
          </div>
          <small v-if="selectedEligible?.assignmentRevision">已有分配修订 {{ selectedEligible.assignmentRevision }}，状态 {{ selectedEligible.assignmentState }}，原版本 {{ selectedEligible.assignedPermissionSemanticsVersion }}</small>
        </el-form-item>
        <el-form-item label="权限" required><el-checkbox-group v-model="assignmentForm.permissions"><el-checkbox v-for="item in assignmentPermissions" :key="item.value" :value="item.value">{{ item.label }}</el-checkbox></el-checkbox-group></el-form-item>
        <el-form-item label="本次版本">{{ assignmentVersion || '不可核' }}</el-form-item>
      </el-form>
      <template #footer><el-button @click="assignmentVisible = false">取消</el-button><el-button v-if="canAssign" type="primary" :loading="saving" @click="saveAssignment">保存分配</el-button></template>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="授权详情" width="760px">
      <template v-if="detailRow">
        <el-alert type="info" :closable="false" title="授权编号用于追溯和审计。" />
        <el-descriptions :column="2" border class="detail-descriptions">
          <el-descriptions-item label="授权追溯号">{{ authorizationCode(detailRow) }}</el-descriptions-item>
          <el-descriptions-item label="授权方向">{{ directionName(detailRow) }}</el-descriptions-item>
          <el-descriptions-item label="授权方">{{ tenantDisplay(detailRow.sourceTenantName, detailRow.sourceTenantCode) }}</el-descriptions-item>
          <el-descriptions-item label="被授权方">{{ tenantDisplay(detailRow.targetTenantName, detailRow.targetTenantCode) }}</el-descriptions-item>
          <el-descriptions-item label="双方企业" :span="2">{{ tenantDisplay(detailRow.sourceTenantName, detailRow.sourceTenantCode) }} → {{ tenantDisplay(detailRow.targetTenantName, detailRow.targetTenantCode) }}</el-descriptions-item>
          <el-descriptions-item label="有效期">{{ validPeriod(detailRow) }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ relationStatus(detailRow) }}</el-descriptions-item>
          <el-descriptions-item label="状态原因">{{ relationStatusReason(detailRow) }}</el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ formatTime(detailRow.createTime) }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ formatTime(detailRow.updateTime) }}</el-descriptions-item>
          <el-descriptions-item label="说明" :span="2">{{ detailRow.description || '—' }}</el-descriptions-item>
        </el-descriptions>
        <section class="detail-card">
          <h3>权限业务范围</h3>
          <div v-for="scope in permissionScopes(detailRow)" :key="scope.code" class="scope-row">
            <div><strong>{{ scope.name }}</strong></div>
            <span>{{ scope.description }}</span>
            <template v-for="entry in detailRow.packageMetadata?.filter(item => item.permission === scope.code)" :key="entry.permission">
              <span>完整动作 {{ entry.packageActions.join('、') }}</span>
              <span>当前可用 {{ entry.currentAvailableActions.join('、') || '无' }}</span>
              <span v-if="entry.unavailableActions.length">未开放 {{ entry.unavailableActions.map(item => `${item.actionCode}（${item.reasonCode}）`).join('、') }}</span>
            </template>
          </div>
          <el-empty v-if="permissionScopes(detailRow).length === 0" description="未配置权限范围" :image-size="48" />
        </section>
        <section v-if="isReceived(detailRow) && canAssign && isEffective(detailRow)" class="detail-card">
          <h3>已分配用户</h3>
          <el-table v-if="detailAssignments.length" :data="detailAssignments" border size="small">
            <el-table-column label="用户" min-width="180"><template #default="{ row }">{{ memberLabel(row as CrossAuthorizationAssignment) }}</template></el-table-column>
            <el-table-column label="权限" min-width="180"><template #default="{ row }">{{ row.assignedPermissions.map(permissionName).join('、') }}</template></el-table-column>
          </el-table>
          <el-empty v-else description="暂无已分配用户" :image-size="48" />
          <div v-if="detailAssignmentTotal !== '0'" class="row-actions">
            <el-button :disabled="detailAssignmentLoading || detailAssignmentPage <= 1" @click="changeDetailAssignmentPage(detailAssignmentPage - 1)">上一页</el-button>
            <span>第 {{ detailAssignmentPage }} 页 / 共 {{ detailAssignmentTotal }} 条</span>
            <el-button :disabled="detailAssignmentLoading || !detailAssignmentHasNext" @click="changeDetailAssignmentPage(detailAssignmentPage + 1)">下一页</el-button>
          </div>
        </section>
        <section v-if="detailRow.history?.length" class="detail-card">
          <h3>授权历史</h3>
          <el-table :data="detailRow.history" border size="small">
            <el-table-column label="状态"><template #default="{ row }">{{ statusName(row.status) }}</template></el-table-column>
            <el-table-column label="发生时间" min-width="160"><template #default="{ row }">{{ formatTime(row.occurredAt) }}</template></el-table-column>
            <el-table-column prop="actorDisplay" label="操作人" />
            <el-table-column prop="reason" label="原因" />
          </el-table>
        </section>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, defineComponent, h, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { isAxiosError } from 'axios'
import { ElButton, ElMessage, ElMessageBox, ElTable, ElTableColumn, ElTag } from 'element-plus'
import { assignCrossAuthorizationUsers, createCrossAuthorization, CrossAuthorization, CrossAuthorizationPermission, CrossAuthorizationPermissionScope, getApiErrorMessage, getCrossAuthorizationDetail, getCrossAuthorizationPackages, listCrossAuthorizationAssignments, listCrossAuthorizationEligibleUsers, listIncomingCrossAuthorizations, listOutgoingCrossAuthorizations, searchCrossTargetTenants, removeCrossAuthorizationUser, revokeCrossAuthorization, type CrossTargetTenant, type CrossTargetTenantPage, type CrossAuthorizationPackageMetadata, type CrossAuthorizationAssignment, type CrossEligibleUser, updateCrossAuthorization } from '../api/p1'
import { tenantQueryContext } from '../utils/tenant-query-context'
import { grantedPermissionScopes } from '../utils/cross-authorization-permissions'
import { hasAnyStoredPermission } from '../utils/stored-permission'
import { getCrossAuthorizationEditResult, type CrossAuthorizationFilters, type CrossAuthorizationEditResult } from '../api/p1'
import {
  currentCrossEditSession, readPendingCrossAuthorizationCreate, readPendingCrossAuthorizationEdits, sameCrossEditSession,
  savePendingCrossAuthorizationCreate, savePendingCrossAuthorizationEdits, type PendingCrossAuthorizationCreate,
  type PendingCrossAuthorizationEdit
} from '../utils/cross-authorization-edit'

const permissionDefinitions: Array<{ value: CrossAuthorizationPermission; label: string; description: string }> = [
  { value: 'QUERY', label: '查询', description: '查看授权企业账簿、报表等数据' },
  { value: 'VOUCHER_REVIEW', label: '复核', description: '仅待复核凭证' },
  { value: 'AUDIT', label: '审计', description: '查看授权企业审计日志' }
]
const packageCatalog = ref<CrossAuthorizationPackageMetadata[]>([])
const permissionOptions = computed(() => permissionDefinitions.map(item => {
  const current = packageCatalog.value.find(entry => entry.permission === item.value)
  return { ...item, disabled: !current || (current.currentAvailableActions.length === 0
      && !editing.value?.permissions.includes(item.value)
      && !(selectedEligible.value?.assignmentState === 'ACTIVE' && selectedEligible.value.assignedPermissions?.includes(item.value))),
    packageActions: current?.packageActions || [], currentAvailableActions: current?.currentAvailableActions || [],
    unavailableActions: current?.unavailableActions || [] }
}))
const permissionName = (value: CrossAuthorizationPermission) => permissionDefinitions.find(item => item.value === value)?.label || '-'
const statusName = (value: CrossAuthorization['status']) => ({ ACTIVE: '生效', EXPIRED: '已过期', REVOKED: '已撤销' })[value] || value
const relationStatuses: CrossAuthorization['status'][] = ['ACTIVE', 'EXPIRED', 'REVOKED']
const todayInBeijing = () => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date())
const isEffective = (row: CrossAuthorization) => {
  const today = todayInBeijing()
  return row.status === 'ACTIVE' && row.validFrom <= today && today <= row.validUntil
}
function displayedRelationState(row: CrossAuthorization): CrossAuthorization['status'] | 'SCHEDULED' {
  if (row.status !== 'ACTIVE') return row.status
  const today = todayInBeijing()
  if (row.validFrom > today) return 'SCHEDULED'
  return row.validUntil < today ? 'EXPIRED' : 'ACTIVE'
}
const relationStatus = (row: CrossAuthorization) => {
  const state = displayedRelationState(row)
  return state === 'SCHEDULED' ? '未到生效日' : statusName(state)
}
const relationStatusReason = (row: CrossAuthorization) => displayedRelationState(row) !== row.status
  ? relationStatus(row) : row.history?.find(item => item.status === row.status)?.reason || row.statusReason || relationStatus(row)
const relationStatusType = (row: CrossAuthorization) =>
  ({ ACTIVE: 'success', EXPIRED: 'warning', REVOKED: 'info', SCHEDULED: 'info' } as const)[displayedRelationState(row)]
const fallbackPermissionScopes: CrossAuthorizationPermissionScope[] = permissionDefinitions.map((item) => ({
  code: item.value,
  name: item.label,
  description: item.description,
  available: true
}))
const currentTenant = () => window.localStorage.getItem('fms_tenant') || ''
const authorizationCode = (row: CrossAuthorization) => row.authorizationCode || row.id
const tenantDisplay = (name: string | undefined, code: string) => name && name !== code ? `${name}（${code}）` : code
const companyCell = (row: CrossAuthorization, outgoing: boolean) => {
  const name = outgoing ? row.targetTenantName : row.sourceTenantName
  const code = outgoing ? row.targetTenantCode : row.sourceTenantCode
  return h('div', { class: 'company-cell' }, [h('strong', {}, name || code), name && name !== code ? h('small', {}, code) : null])
}
const directionName = (row: CrossAuthorization) => row.direction === 'RECEIVED' || (!row.direction && row.targetTenantCode === currentTenant()) ? '已收到' : '已发出'
const isReceived = (row: CrossAuthorization) => row.direction === 'RECEIVED' || (!row.direction && row.targetTenantCode === currentTenant())
const validPeriod = (row: CrossAuthorization) => `${row.validFrom} 至 ${row.validUntil}`
const formatTime = (value?: string) => value ? value.replace('T', ' ').slice(0, 19) : '—'
const permissionScopes = (row: CrossAuthorization): CrossAuthorizationPermissionScope[] => grantedPermissionScopes(row.permissions, row.permissionScopes, fallbackPermissionScopes)
const permissionSummary = (row: CrossAuthorization) => permissionScopes(row)
  .map((scope) => `${scope.name}${scope.description ? `：${scope.description}` : ''}`)
  .join('；') || '—'

const AuthorizationTable = defineComponent({
  props: {
    rows: { type: Array as () => CrossAuthorization[], required: true },
    outgoing: { type: Boolean, required: true },
    canManage: { type: Boolean, required: true },
    canAssign: { type: Boolean, required: true }
  },
  emits: ['edit', 'revoke', 'assign', 'detail'],
  setup(props, { emit }) {
    return () => h(ElTable, { data: props.rows, border: true, emptyText: '暂无跨企业授权' }, () => [
      h(ElTableColumn, { label: '授权追溯号', width: 130 }, { default: ({ row }: { row: CrossAuthorization }) => authorizationCode(row) }),
      h(ElTableColumn, { label: '对方企业', minWidth: 190 }, { default: ({ row }: { row: CrossAuthorization }) => companyCell(row, props.outgoing) }),
      h(ElTableColumn, { label: '授权方向', width: 100 }, { default: ({ row }: { row: CrossAuthorization }) => directionName(row) }),
      h(ElTableColumn, { label: '权限业务范围', minWidth: 250 }, { default: ({ row }: { row: CrossAuthorization }) => permissionSummary(row) }),
      h(ElTableColumn, { label: '有效期', minWidth: 180 }, { default: ({ row }: { row: CrossAuthorization }) => validPeriod(row) }),
      h(ElTableColumn, { label: '状态原因/更新时间', minWidth: 190 }, { default: ({ row }: { row: CrossAuthorization }) => h('div', { class: 'status-cell' }, [
        h(ElTag, { type: relationStatusType(row) }, () => relationStatus(row)),
        h('small', {}, `${relationStatusReason(row)} · ${formatTime(row.updateTime)}`)
      ]) }),
      h(ElTableColumn, { label: '操作', width: props.outgoing ? 250 : 300, fixed: 'right' }, { default: ({ row }: { row: CrossAuthorization }) => {
        const actions: ReturnType<typeof h>[] = []
        actions.push(h(ElButton, { size: 'small', type: 'primary', link: true, onClick: () => emit('detail', row) }, () => '查看详情'))
        if (props.outgoing && props.canManage) {
          actions.push(h(ElButton, { size: 'small', disabled: row.status !== 'ACTIVE', onClick: () => emit('edit', row) }, () => '编辑'))
          actions.push(h(ElButton, { size: 'small', type: 'danger', plain: true, disabled: row.status !== 'ACTIVE', onClick: () => emit('revoke', row) }, () => '撤销'))
        }
        if (!props.outgoing && props.canAssign) {
          actions.push(h(ElButton, { size: 'small', disabled: !isEffective(row), onClick: () => emit('assign', row) }, () => '分配用户'))
        }
        return h('div', { class: 'row-actions' }, actions)
      } })
    ])
  }
})

const activeTab = ref<'outgoing' | 'incoming'>('outgoing')
const rows = ref<CrossAuthorization[]>([])
const relationPage = ref(1)
const relationPageSize = ref(20)
const relationTotal = ref('0')
const relationLoading = ref(false)
const relationHasNext = computed(() => BigInt(relationPage.value) * BigInt(relationPageSize.value) < BigInt(relationTotal.value))
const pendingCreate = ref<PendingCrossAuthorizationCreate | null>(null)
const targetKeyword = ref('')
const submittedTargetKeyword = ref('')
const targetPage = ref<CrossTargetTenantPage | null>(null)
const targetPageNumber = ref(1)
const targetPageSize = ref(20)
const targetLoading = ref(false)
const targetError = ref('')
const selectedTarget = ref<CrossTargetTenant | null>(null)
let targetSequence = 0
let targetController: AbortController | undefined
let targetMounted = true
const targetOptions = computed(() => targetPage.value?.records || [])
const targetHasNext = computed(() => targetPage.value !== null && targetPageNumber.value < 2147483647
  && BigInt(targetPageNumber.value) * BigInt(targetPageSize.value) < BigInt(targetPage.value.total))
const keyword = ref('')
const relationFilters = reactive<CrossAuthorizationFilters>({})
const relationDateRange = ref<[string, string] | null>(null)
const submittedFilters = ref<CrossAuthorizationFilters>({})
const offline = ref(false)
const editorVisible = ref(false)
const assignmentVisible = ref(false)
const saving = ref(false)
const editing = ref<CrossAuthorization | null>(null)
type EditRecovery = {
  request: PendingCrossAuthorizationEdit
  state: 'submitting' | 'pending' | 'checking' | 'confirmed' | 'rejected'
  message: string
  current: CrossAuthorization | null
  result?: CrossAuthorizationEditResult
}
const editRecoveries = reactive(new Map<string, EditRecovery>())
const activeEditRecoveryId = ref<string | null>(null)
const editRecovery = computed(() => activeEditRecoveryId.value ? editRecoveries.get(activeEditRecoveryId.value) : undefined)
type RevocationRequest = { row: CrossAuthorization; reason: string | null; state: 'submitting' | 'pending' | 'checking' }
const pendingRevocations = reactive(new Map<string, RevocationRequest>())
const assignmentRow = ref<CrossAuthorization | null>(null)
const assignmentUsers = ref<CrossAuthorizationAssignment[]>([])
const assignmentPage = ref(1)
const assignmentTotal = ref('0')
const assignmentPageSize = 20
const assignmentHasNext = computed(() => BigInt(assignmentPage.value) * BigInt(assignmentPageSize) < BigInt(assignmentTotal.value))
const eligibleUsers = ref<CrossEligibleUser[]>([])
const eligibleKeyword = ref('')
const eligiblePage = ref(1)
const eligibleTotal = ref('0')
const eligiblePageSize = 20
const eligibleHasNext = computed(() => BigInt(eligiblePage.value) * BigInt(eligiblePageSize) < BigInt(eligibleTotal.value))
const selectedEligible = ref<CrossEligibleUser | null>(null)
let assignmentSequence = 0
let eligibleSequence = 0
let relationSequence = 0
let detailSequence = 0
const detailVisible = ref(false)
const detailRow = ref<CrossAuthorization | null>(null)
const detailAssignments = ref<CrossAuthorizationAssignment[]>([])
const detailAssignmentPage = ref(1)
const detailAssignmentTotal = ref('0')
const detailAssignmentLoading = ref(false)
const detailAssignmentHasNext = computed(() => BigInt(detailAssignmentPage.value) * 20n < BigInt(detailAssignmentTotal.value))
const canManage = computed(() => !tenantQueryContext.changing && hasAnyStoredPermission(['cross:manage']))
const canAssign = computed(() => hasAnyStoredPermission(['cross:assign']))
const canViewIncoming = computed(() => canManage.value || canAssign.value)
const form = reactive({ targetTenantId: '', permissions: [] as CrossAuthorizationPermission[], validFrom: '', validUntil: '', description: '' })
const assignmentForm = reactive({ userId: undefined as string | undefined, permissions: [] as CrossAuthorizationPermission[] })
const assignmentPermissions = computed(() => permissionOptions.value.filter((item) => !item.disabled && assignmentRow.value?.permissions.includes(item.value)))
const memberLabel = (user: { userId: string; userDisplay: string | null }) => user.userDisplay == null
  ? `用户 ${user.userId}` : `${user.userDisplay}（${user.userId}）`
async function load() {
  const sequence = ++relationSequence
  const generation = tenantQueryContext.generation
  const tab = activeTab.value
  offline.value = false
  rows.value = []
  relationTotal.value = '0'
  const canRead = () => tab === 'outgoing' ? canManage.value : canViewIncoming.value
  if (tenantQueryContext.changing || !canRead()) {
    relationLoading.value = false
    return
  }
  const isCurrent = () => targetMounted && sequence === relationSequence && generation === tenantQueryContext.generation
    && tab === activeTab.value && !tenantQueryContext.changing && canRead()
  relationLoading.value = true
  try {
    const page = tab === 'outgoing'
      ? await listOutgoingCrossAuthorizations(relationPage.value, relationPageSize.value, submittedFilters.value)
      : await listIncomingCrossAuthorizations(relationPage.value, relationPageSize.value, submittedFilters.value)
    if (!isCurrent()) return
    rows.value = page.records
    relationTotal.value = page.total
  } catch (error) {
    if (!isCurrent()) return
    offline.value = true
    ElMessage.error(getApiErrorMessage(error, '授权数据加载失败'))
  } finally { if (sequence === relationSequence) relationLoading.value = false }
}
function searchRelations() {
  submittedFilters.value = {
    counterpartyKeyword: keyword.value || undefined,
    permission: relationFilters.permission || undefined,
    status: relationFilters.status || undefined,
    validFrom: relationDateRange.value?.[0],
    validUntil: relationDateRange.value?.[1]
  }
  relationPage.value = 1
  void load()
}
function resetRelationSearch() {
  keyword.value = ''
  Object.assign(relationFilters, { permission: undefined, status: undefined })
  relationDateRange.value = null
  searchRelations()
}
function changeTab() { relationPage.value = 1; void load() }
function changeRelationPage(page: number) {
  if (Number.isInteger(page) && page > 0) { relationPage.value = page; void load() }
}
function changeRelationPageSize(size: number) {
  if (Number.isInteger(size) && size > 0 && size <= 100) {
    relationPageSize.value = size
    relationPage.value = 1
    void load()
  }
}
function clearTargetSearch(clearKeyword = false) {
  targetSequence++
  targetController?.abort()
  targetController = undefined
  targetPage.value = null
  targetLoading.value = false
  targetError.value = ''
  form.targetTenantId = ''
  selectedTarget.value = null
  submittedTargetKeyword.value = ''
  targetPageNumber.value = 1
  if (clearKeyword) targetKeyword.value = ''
}
async function searchTargetTenants(page = 1) {
  if (!targetMounted || tenantQueryContext.changing || editing.value) return
  const query = page === 1 ? targetKeyword.value : submittedTargetKeyword.value
  if (!query.trim()) { clearTargetSearch(); targetError.value = '请输入企业编码或名称后搜索'; return }
  if (!Number.isInteger(page) || page < 1 || page > 2147483647) return
  targetSequence++
  targetController?.abort()
  targetController = new AbortController()
  const sequence = targetSequence
  const generation = tenantQueryContext.generation
  const current = () => targetMounted && sequence === targetSequence && generation === tenantQueryContext.generation && !tenantQueryContext.changing
  submittedTargetKeyword.value = query
  targetPageNumber.value = page
  targetPage.value = null
  targetError.value = ''
  targetLoading.value = true
  try {
    const result = await searchCrossTargetTenants({ keyword: query, page, pageSize: targetPageSize.value }, targetController.signal)
    if (current()) {
      if (!Array.isArray(result?.records) || typeof result.total !== 'string' || !/^(0|[1-9][0-9]*)$/.test(result.total)
        || result.records.some(item => typeof item.targetTenantId !== 'string' || !/^[1-9][0-9]*$/.test(item.targetTenantId)
          || BigInt(item.targetTenantId) > 9223372036854775807n || typeof item.tenantCode !== 'string' || typeof item.tenantName !== 'string')) {
        throw new Error('目标企业资料暂不可核')
      }
      targetPage.value = result
    }
  } catch (failure) {
    if (current()) { clearTargetSearch(); targetError.value = getApiErrorMessage(failure, '目标企业搜索失败，请重试') }
  } finally {
    if (current()) targetLoading.value = false
  }
}
function selectTargetTenant(id: string) {
  selectedTarget.value = targetOptions.value.find(item => item.targetTenantId === id) || null
  if (!selectedTarget.value) form.targetTenantId = ''
}
async function changeTargetPageSize(size: number) {
  if (!Number.isInteger(size) || size < 1 || size > 100) return
  targetPageSize.value = size
  await searchTargetTenants(1)
}
watch(() => tenantQueryContext.generation, () => {
  clearTargetSearch(true)
  pendingCreate.value = null
  editRecoveries.clear()
  activeEditRecoveryId.value = null
  restoreAuthorizationRequests()
  saving.value = false
  pendingRevocations.clear()
  editorVisible.value = false
  assignmentVisible.value = false
  assignmentRow.value = null
  selectedEligible.value = null
  packageCatalog.value = []
  rows.value = []
  relationTotal.value = '0'
  relationLoading.value = false
  detailVisible.value = false
  detailRow.value = null
  detailAssignments.value = []
  detailAssignmentTotal.value = '0'
  detailAssignmentLoading.value = false
  relationSequence++
  detailSequence++
  assignmentSequence++
  eligibleSequence++
}, { flush: 'sync' })
onUnmounted(() => { targetMounted = false; clearTargetSearch(true) })

async function openCreate() {
  if (!targetMounted || !canManage.value || saving.value || tenantQueryContext.changing) return
  activeEditRecoveryId.value = null
  if (pendingCreate.value) {
    editing.value = null
    editorVisible.value = true
    return
  }
  clearTargetSearch(true)
  editing.value = null
  packageCatalog.value = []
  const generation = tenantQueryContext.generation
  saving.value = true
  try {
    const catalog = await getCrossAuthorizationPackages()
    if (!targetMounted || generation !== tenantQueryContext.generation || tenantQueryContext.changing) return
    if (!Array.isArray(catalog) || catalog.length !== permissionDefinitions.length
      || new Set(catalog.map(item => item.permission)).size !== permissionDefinitions.length
      || catalog.some(item => !permissionDefinitions.some(definition => definition.value === item.permission)
        || typeof item.permissionSemanticsVersion !== 'string' || !item.permissionSemanticsVersion
        || !Array.isArray(item.packageActions) || !Array.isArray(item.currentAvailableActions)
        || !Array.isArray(item.unavailableActions))
      || new Set(catalog.map(item => item.permissionSemanticsVersion)).size !== 1) {
      throw new Error('当前权限包目录不可核')
    }
    packageCatalog.value = catalog
    Object.assign(form, { targetTenantId: '', permissions: [], validFrom: '', validUntil: '', description: '' })
    editorVisible.value = true
  } catch (error) {
    if (targetMounted && generation === tenantQueryContext.generation && !tenantQueryContext.changing) {
      ElMessage.error(getApiErrorMessage(error, '权限包目录加载失败'))
    }
  } finally { saving.value = false }
}
async function loadRelationCatalog(row: CrossAuthorization) {
  const generation = tenantQueryContext.generation
  const catalog = await getCrossAuthorizationPackages(row.id)
  if (!targetMounted || generation !== tenantQueryContext.generation || tenantQueryContext.changing) throw new Error('当前企业会话已变化')
  if (!Array.isArray(catalog) || catalog.length !== permissionDefinitions.length
    || new Set(catalog.map(item => item.permission)).size !== permissionDefinitions.length
    || catalog.some(item => !permissionDefinitions.some(definition => definition.value === item.permission)
      || item.permissionSemanticsVersion !== row.permissionSemanticsVersion || !Array.isArray(item.packageActions)
      || !Array.isArray(item.currentAvailableActions) || !Array.isArray(item.unavailableActions))) {
    throw new Error('授权权限包目录不可核')
  }
  packageCatalog.value = catalog
}
async function openEdit(row: CrossAuthorization) {
  if (saving.value || tenantQueryContext.changing || !canManage.value) return
  clearTargetSearch(true)
  if (editRecoveries.has(row.id)) {
    openEditRecovery(row.id)
    return
  }
  await loadEditor(row)
}
async function loadEditor(row: CrossAuthorization) {
  const generation = tenantQueryContext.generation
  saving.value = true
  packageCatalog.value = []
  try {
    await loadRelationCatalog(row)
    activeEditRecoveryId.value = null
    editing.value = row
    Object.assign(form, { targetTenantId: '', permissions: [...row.permissions], validFrom: row.validFrom,
      validUntil: row.validUntil, description: row.description ?? '' })
    editorVisible.value = true
    return true
  } catch (error) {
    if (targetMounted && generation === tenantQueryContext.generation && !tenantQueryContext.changing) {
      ElMessage.error(getApiErrorMessage(error, '授权权限包目录加载失败'))
    }
    return false
  } finally { if (generation === tenantQueryContext.generation) saving.value = false }
}

function restoreAuthorizationRequests() {
  const session = currentCrossEditSession()
  if (tenantQueryContext.changing || !session || !hasAnyStoredPermission(['cross:manage'])) return
  pendingCreate.value = readPendingCrossAuthorizationCreate(session)
  for (const request of readPendingCrossAuthorizationEdits(session)) {
    editRecoveries.set(request.authorizationId, { request, state: 'pending', current: null,
      message: '原授权编辑结果待核实。' })
  }
}

function persistEditRecoveries(session: NonNullable<ReturnType<typeof currentCrossEditSession>>) {
  const pending = [...editRecoveries.values()].filter(recovery =>
    ['submitting', 'pending', 'checking'].includes(recovery.state)).map(recovery => recovery.request)
  savePendingCrossAuthorizationEdits(session, pending)
}

function openEditRecovery(authorizationId: string) {
  if (saving.value || tenantQueryContext.changing || !currentCrossEditSession() || !hasAnyStoredPermission(['cross:manage'])
    || !editRecoveries.has(authorizationId)) return
  editing.value = null
  activeEditRecoveryId.value = authorizationId
  editorVisible.value = true
  if (editRecovery.value?.state === 'pending') void readEditResult()
}

function closeEditRecovery() {
  if (editorVisible.value) return
  if (editRecovery.value?.state === 'confirmed') editRecoveries.delete(editRecovery.value.request.authorizationId)
  activeEditRecoveryId.value = null
}

function isCurrentEditSession(session: NonNullable<ReturnType<typeof currentCrossEditSession>>, generation: number) {
  return targetMounted && generation === tenantQueryContext.generation && !tenantQueryContext.changing
    && sameCrossEditSession(session, currentCrossEditSession()) && hasAnyStoredPermission(['cross:manage'])
}

async function readEditResult() {
  const recovery = editRecovery.value
  const session = currentCrossEditSession()
  const generation = tenantQueryContext.generation
  if (!session || !recovery || recovery.state !== 'pending' || saving.value || !isCurrentEditSession(session, generation)) return
  const { request } = recovery
  recovery.state = 'checking'
  saving.value = true
  try {
    const result = await getCrossAuthorizationEditResult(request.authorizationId, request.payload.requestKey,
      request.payload.expectedRevision, request.expectedVersion)
    if (!isCurrentEditSession(session, generation) || editRecoveries.get(request.authorizationId) !== recovery) return
    recovery.result = result
    recovery.state = 'confirmed'
    recovery.message = result.status === 'APPLIED' ? '已核实原授权编辑已提交。' : '已核实原授权内容无变化。'
    persistEditRecoveries(session)
    await load()
  } catch (error) {
    if (isCurrentEditSession(session, generation) && editRecovery.value === recovery) {
      recovery.message = getApiErrorMessage(error, '原授权编辑结果仍待核实。')
    }
  } finally {
    if (recovery.state === 'checking') recovery.state = 'pending'
    if (generation === tenantQueryContext.generation) saving.value = false
    if (!editorVisible.value && editRecoveries.get(request.authorizationId) === recovery && recovery.state === 'confirmed') {
      editRecoveries.delete(request.authorizationId)
    }
  }
}

async function readCurrentEditComparison() {
  const recovery = editRecovery.value
  const session = currentCrossEditSession()
  const generation = tenantQueryContext.generation
  if (!session || !recovery || saving.value || !isCurrentEditSession(session, generation)) return
  const { request } = recovery
  saving.value = true
  recovery.current = null
  try {
    const current = await getCrossAuthorizationDetail(request.authorizationId)
    if (!isCurrentEditSession(session, generation) || editRecovery.value !== recovery) return
    if (current.sourceTenantId !== request.sourceTenantId || current.targetTenantId !== request.targetTenantId
      || BigInt(current.revision) < BigInt(request.payload.expectedRevision)) throw new Error('授权当前记录不可核')
    recovery.current = current
  } catch (error) {
    if (isCurrentEditSession(session, generation) && editRecovery.value === recovery) {
      ElMessage.error(getApiErrorMessage(error, '当前授权读取失败'))
    }
  } finally { if (generation === tenantQueryContext.generation) saving.value = false }
}
async function reloadEdit() {
  const recovery = editRecovery.value
  const current = recovery?.current
  if (recovery?.state !== 'rejected' || !current || current.status !== 'ACTIVE' || saving.value
    || tenantQueryContext.changing || !currentCrossEditSession() || !hasAnyStoredPermission(['cross:manage'])) return
  if (await loadEditor(current)) editRecoveries.delete(current.id)
}

function newAuthorizationRequestKey() {
  if (!window.crypto?.getRandomValues) throw new Error('无法安全生成请求编号')
  const bytes = window.crypto.getRandomValues(new Uint8Array(16))
  return Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
}

async function submitEdit(relation: CrossAuthorization, permissions: CrossAuthorizationPermission[], generation: number) {
  const session = currentCrossEditSession()
  if (!session || !isCurrentEditSession(session, generation) || relation.sourceTenantCode !== session.tenantCode
    || editRecoveries.has(relation.id)) return
  const packagesChanged = relation.permissions.length !== permissions.length
    || permissions.some(permission => !relation.permissions.includes(permission))
  const version = packagesChanged ? packageCatalog.value[0]?.permissionSemanticsVersion : undefined
  const expectedVersion = version ?? relation.permissionSemanticsVersion
  if (!expectedVersion || (packagesChanged && !version)) throw new Error('当前权限包版本不可核')
  const description = form.description
  const payload = {
    expectedRevision: relation.revision,
    permissions,
    permissionSemanticsVersion: version,
    validUntil: form.validUntil,
    description: description === (relation.description ?? '') ? undefined : description || null,
    requestKey: newAuthorizationRequestKey()
  }
  const recovery = reactive<EditRecovery>({
    request: { authorizationId: relation.id, sourceTenantId: relation.sourceTenantId, targetTenantId: relation.targetTenantId,
      targetLabel: tenantDisplay(relation.targetTenantName, relation.targetTenantCode), expectedVersion, payload },
    state: 'submitting', message: '原授权编辑结果待核实。', current: null
  })
  editRecoveries.set(relation.id, recovery)
  persistEditRecoveries(session)
  try {
    const result = await updateCrossAuthorization(relation.id, payload)
    if (!isCurrentEditSession(session, generation)) return
    if (result.permissionSemanticsVersion !== expectedVersion) throw new Error('跨企业授权编辑版本不可核')
    editRecoveries.delete(relation.id)
    persistEditRecoveries(session)
    editorVisible.value = false
    if (result.revision === payload.expectedRevision) ElMessage.info('授权内容无变化')
    else ElMessage.success('授权已保存')
    await load()
  } catch (error) {
    if (!isCurrentEditSession(session, generation)) return
    const response = isAxiosError(error) ? error.response : undefined
    const code = Number(response?.data?.code)
    const conflict = response?.status === 409 && [90130004, 90130005].includes(code)
    if ((response?.status === 400 && code === 90130001) || (response?.status === 403 && code === 90130002)
      || (response?.status === 404 && code === 90130003) || (response?.status === 503 && code === 90130006)) {
      editRecoveries.delete(relation.id)
      persistEditRecoveries(session)
      throw error
    }
    recovery.state = conflict ? 'rejected' : 'pending'
    if (conflict) {
      recovery.message = getApiErrorMessage(error, '授权编辑冲突，请核对当前记录')
      persistEditRecoveries(session)
    }
    if (editorVisible.value) activeEditRecoveryId.value = relation.id
  } finally {
    if (recovery.state === 'submitting') recovery.state = 'pending'
  }
}

async function save() {
  if (!targetMounted || saving.value || editRecovery.value || tenantQueryContext.changing || !canManage.value) return
  const session = currentCrossEditSession()
  if (!session) return
  const generation = tenantQueryContext.generation
  const creating = !editing.value
  const recovering = creating && pendingCreate.value !== null
  const selectedPermissions = form.permissions.filter((permission) => !permissionOptions.value.find((item) => item.value === permission)?.disabled)
  if (!recovering && selectedPermissions.length !== form.permissions.length) { ElMessage.warning('所选权限包当前不可用'); return }
  const target = selectedTarget.value
  if (!recovering && ((!editing.value && (!target || form.targetTenantId !== target.targetTenantId || targetLoading.value))
    || !selectedPermissions.length || !form.validFrom || !form.validUntil)) { ElMessage.warning('请完整填写授权信息'); return }
  saving.value = true
  try {
    if (!recovering && editing.value) {
      await submitEdit(editing.value, selectedPermissions, generation)
      return
    } else {
      if (!pendingCreate.value) {
        const version = packageCatalog.value[0]?.permissionSemanticsVersion
        if (!version || !target) throw new Error('当前授权目标或权限包版本不可核')
        const requestKey = newAuthorizationRequestKey()
        pendingCreate.value = {
          payload: { targetTenantId: target.targetTenantId, permissions: selectedPermissions, permissionSemanticsVersion: version,
            validFrom: form.validFrom, validUntil: form.validUntil, description: form.description, requestKey },
          targetLabel: tenantDisplay(target.tenantName, target.tenantCode)
        }
        savePendingCrossAuthorizationCreate(session, pendingCreate.value)
      }
      const sent = pendingCreate.value
      await createCrossAuthorization(sent.payload)
      if (!isCurrentEditSession(session, generation)) return
      if (pendingCreate.value === sent) {
        pendingCreate.value = null
        savePendingCrossAuthorizationCreate(session, null)
      }
    }
    if (!targetMounted || generation !== tenantQueryContext.generation || tenantQueryContext.changing) return
    editorVisible.value = false
    ElMessage.success('授权已保存')
    await load()
  } catch (error) {
    if (!isCurrentEditSession(session, generation)) return
    if (creating && pendingCreate.value) {
      const code = isAxiosError(error) ? Number(error.response?.data?.code) : NaN
      const status = isAxiosError(error) ? error.response?.status : undefined
      const knownRejection = !recovering && ((status === 400 && code === 90130001)
        || (status === 403 && code === 90130002) || (status === 404 && code === 90130003)
        || (status === 409 && [90130004, 90130005].includes(code)) || (status === 503 && code === 90130006))
      if (!knownRejection) {
        ElMessage.warning(getApiErrorMessage(error, '原授权结果仍待核实。') + ' 已保留原请求，请继续核实。')
        return
      }
      pendingCreate.value = null
      savePendingCrossAuthorizationCreate(session, null)
    }
    ElMessage.error(getApiErrorMessage(error, '授权保存失败'))
  } finally { if (generation === tenantQueryContext.generation) saving.value = false }
}
async function confirmRevoke(row: CrossAuthorization) {
  if (!targetMounted || tenantQueryContext.changing || !canManage.value) return
  const previous = pendingRevocations.get(row.id)
  if (previous) {
    await checkRevocation(previous)
    return
  }
  if (row.status !== 'ACTIVE') return
  const generation = tenantQueryContext.generation
  try {
    const { value: reason } = await ElMessageBox.prompt('撤销后，对方已分配用户将立即失去访问权限。可填写撤销原因。', '确认撤销授权',
      { type: 'warning', confirmButtonText: '确认撤销', cancelButtonText: '取消', inputPlaceholder: '撤销原因（选填）' })
    if (!targetMounted || generation !== tenantQueryContext.generation || tenantQueryContext.changing
      || !canManage.value || pendingRevocations.has(row.id)) return
    const originalReason = reason || null
    pendingRevocations.set(row.id, { row, reason: originalReason, state: 'submitting' })
    try {
      await revokeCrossAuthorization(row.id, row.revision, originalReason)
      if (!targetMounted || generation !== tenantQueryContext.generation || tenantQueryContext.changing) return
      pendingRevocations.delete(row.id)
      ElMessage.success('授权已撤销')
      await load()
    } catch (error) {
      if (!targetMounted || generation !== tenantQueryContext.generation || tenantQueryContext.changing) return
      const response = isAxiosError(error) ? error.response : undefined
      const code = Number(response?.data?.code)
      const conflict = response?.status === 409 && code === 90130004
      if (conflict || (response?.status === 400 && code === 90130001)
        || (response?.status === 403 && code === 90130002) || (response?.status === 404 && code === 90130003)) {
        pendingRevocations.delete(row.id)
        ElMessage.error(getApiErrorMessage(error, '授权撤销失败'))
        if (conflict) await load()
      } else {
        const request = pendingRevocations.get(row.id)
        if (request) request.state = 'pending'
        ElMessage.warning('原撤销结果待核实，请使用原请求核实。')
      }
    }
  } catch (error) {
    if (targetMounted && error !== 'cancel' && error !== 'close' && generation === tenantQueryContext.generation) {
      ElMessage.error(getApiErrorMessage(error, '授权撤销失败'))
    }
  }
}
async function checkRevocation(request: RevocationRequest) {
  if (!targetMounted || request.state !== 'pending' || tenantQueryContext.changing || !canManage.value) return
  const generation = tenantQueryContext.generation
  const row = request.row
  request.state = 'checking'
  try {
    const current = await getCrossAuthorizationDetail(row.id)
    if (!targetMounted || generation !== tenantQueryContext.generation || tenantQueryContext.changing || !canManage.value) return
    if (current.sourceTenantId !== row.sourceTenantId || current.targetTenantId !== row.targetTenantId) {
      throw new Error('授权当前记录不可核')
    }
    if (current.status !== 'REVOKED' || BigInt(current.revision) !== BigInt(row.revision) + 1n) {
      ElMessage.warning(`当前状态为${statusName(current.status)}，修订为 ${current.revision}。原撤销结果仍待核实。`)
      return
    }
    // 此修订已关闭。原入口只核对这个修订的撤销审计及持久通知。
    await revokeCrossAuthorization(row.id, row.revision, request.reason)
    if (!targetMounted || generation !== tenantQueryContext.generation || tenantQueryContext.changing) return
    pendingRevocations.delete(row.id)
    ElMessage.success('原撤销结果已核实')
    await load()
  } catch (error) {
    if (targetMounted && generation === tenantQueryContext.generation && !tenantQueryContext.changing) {
      ElMessage.warning(getApiErrorMessage(error, '原撤销结果仍待核实'))
    }
  } finally { request.state = 'pending' }
}
async function openAssignment(row: CrossAuthorization) {
  const generation = tenantQueryContext.generation
  editing.value = null
  assignmentRow.value = row
  packageCatalog.value = []
  selectedEligible.value = null
  eligibleKeyword.value = ''
  assignmentUsers.value = []
  eligibleUsers.value = []
  assignmentPage.value = 1
  eligiblePage.value = 1
  Object.assign(assignmentForm, { userId: undefined, permissions: [] })
  try {
    await loadRelationCatalog(row)
    if (!targetMounted || generation !== tenantQueryContext.generation || tenantQueryContext.changing || assignmentRow.value !== row) return
    await Promise.all([loadAssignmentPage(1), loadEligiblePage(1)])
    if (!targetMounted || generation !== tenantQueryContext.generation || assignmentRow.value !== row) return
    assignmentVisible.value = true
  } catch (error) { if (generation === tenantQueryContext.generation) ElMessage.error(getApiErrorMessage(error, '用户分配加载失败')) }
}
async function loadAssignmentPage(page: number) {
  const row = assignmentRow.value
  if (!row) return
  const sequence = ++assignmentSequence
  const generation = tenantQueryContext.generation
  const result = await listCrossAuthorizationAssignments(row.id, page, assignmentPageSize)
  if (!targetMounted || sequence !== assignmentSequence || generation !== tenantQueryContext.generation || assignmentRow.value !== row) return
  assignmentUsers.value = result.records
  assignmentPage.value = result.page
  assignmentTotal.value = result.total
}
async function loadEligiblePage(page: number) {
  const row = assignmentRow.value
  if (!row) return
  const sequence = ++eligibleSequence
  const generation = tenantQueryContext.generation
  const result = await listCrossAuthorizationEligibleUsers(row.id, page, eligiblePageSize, eligibleKeyword.value)
  if (!targetMounted || sequence !== eligibleSequence || generation !== tenantQueryContext.generation || assignmentRow.value !== row) return
  eligibleUsers.value = result.records
  eligiblePage.value = result.page
  eligibleTotal.value = result.total
}
async function changeAssignmentPage(page: number) {
  try { await loadAssignmentPage(page) }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '分配列表加载失败')) }
}
async function changeEligiblePage(page: number) {
  try { await loadEligiblePage(page) }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '可选成员加载失败')) }
}
function selectEligibleUser(userId: string) {
  const selected = eligibleUsers.value.find(user => user.userId === userId) || null
  selectedEligible.value = selected
  assignmentForm.permissions = selected?.assignmentState === 'ACTIVE' ? [...(selected.assignedPermissions || [])] : []
}
const retainsAssignmentVersion = computed(() => {
  const member = selectedEligible.value
  const existing = member?.assignedPermissions
  const proposed = assignmentForm.permissions
  return member?.assignmentState === 'ACTIVE' && !!existing && existing.length === proposed.length
    && existing.every(permission => proposed.includes(permission))
})
const assignmentVersion = computed(() => retainsAssignmentVersion.value
  ? selectedEligible.value?.assignedPermissionSemanticsVersion : packageCatalog.value[0]?.permissionSemanticsVersion)

function isCurrentAssignment(row: CrossAuthorization, generation: number) {
  return targetMounted && generation === tenantQueryContext.generation && !tenantQueryContext.changing
    && assignmentVisible.value && assignmentRow.value === row && hasAnyStoredPermission(['cross:assign'])
}

async function saveAssignment() {
  const row = assignmentRow.value
  const generation = tenantQueryContext.generation
  if (!row || saving.value || !isCurrentAssignment(row, generation)) return
  const selectedPermissions = [...assignmentForm.permissions]
  if (selectedPermissions.some(permission => !permissionOptions.value.some(item => item.value === permission && !item.disabled))) {
    ElMessage.warning('所选权限包当前不可用')
    return
  }
  const selected = selectedEligible.value
  const version = assignmentVersion.value
  if (!selected || selected.userId !== assignmentForm.userId || !selectedPermissions.length || !version) { ElMessage.warning('请选择用户、权限和明确版本'); return }
  saving.value = true
  try {
    await assignCrossAuthorizationUsers(row.id, { expectedRevision: row.revision,
      items: [{ userId: selected.userId, assignedPermissions: selectedPermissions,
        expectedAssignmentRevision: selected.assignmentRevision,
        assignedPermissionSemanticsVersion: retainsAssignmentVersion.value ? undefined : version }] })
    if (!isCurrentAssignment(row, generation)) return
    assignmentVisible.value = false
    ElMessage.success('用户权限已分配')
  } catch (error) {
    if (isCurrentAssignment(row, generation)) ElMessage.error(getApiErrorMessage(error, '用户权限分配失败'))
  } finally {
    if (generation === tenantQueryContext.generation) saving.value = false
  }
}
async function removeAssignment(item: CrossAuthorizationAssignment) {
  const row = assignmentRow.value
  const generation = tenantQueryContext.generation
  if (!row || !isCurrentAssignment(row, generation)) return
  try {
    await ElMessageBox.confirm(`确定移除“${memberLabel(item)}”的跨企业授权分配吗？`, '确认移除', { type: 'warning', confirmButtonText: '确认移除', cancelButtonText: '取消' })
    if (!isCurrentAssignment(row, generation) || !assignmentUsers.value.includes(item)) return
    await removeCrossAuthorizationUser(row.id, item.userId, row.revision, item.assignmentRevision)
    if (!isCurrentAssignment(row, generation)) return
    selectedEligible.value = null
    Object.assign(assignmentForm, { userId: undefined, permissions: [] })
    await Promise.all([loadAssignmentPage(assignmentPage.value), loadEligiblePage(eligiblePage.value)])
    if (isCurrentAssignment(row, generation)) ElMessage.success('用户分配已移除')
  } catch (error) {
    if (error !== 'cancel' && error !== 'close' && isCurrentAssignment(row, generation)) {
      ElMessage.error(getApiErrorMessage(error, '用户分配移除失败'))
    }
  }
}
async function openDetail(row: CrossAuthorization) {
  const sequence = ++detailSequence
  const generation = tenantQueryContext.generation
  try {
    const detail = await getCrossAuthorizationDetail(row.id)
    if (!targetMounted || generation !== tenantQueryContext.generation || sequence !== detailSequence) return
    detailRow.value = detail
    detailAssignments.value = []
    detailAssignmentTotal.value = '0'
    detailAssignmentPage.value = 1
    detailAssignmentLoading.value = false
    detailVisible.value = true
    if (isReceived(detail) && canAssign.value && isEffective(detail)) await changeDetailAssignmentPage(1)
  } catch (error) {
    if (generation === tenantQueryContext.generation && sequence === detailSequence) {
      ElMessage.error(getApiErrorMessage(error, '授权详情加载失败'))
    }
  }
}
async function changeDetailAssignmentPage(page: number) {
  const row = detailRow.value
  if (!row || !detailVisible.value || detailAssignmentLoading.value) return
  const sequence = detailSequence
  const generation = tenantQueryContext.generation
  detailAssignmentLoading.value = true
  try {
    const result = await listCrossAuthorizationAssignments(row.id, page, 20)
    if (!targetMounted || !detailVisible.value || generation !== tenantQueryContext.generation || sequence !== detailSequence) return
    detailAssignments.value = result.records
    detailAssignmentTotal.value = result.total
    detailAssignmentPage.value = result.page
  } catch (error) {
    if (sequence === detailSequence && generation === tenantQueryContext.generation) {
      ElMessage.error(getApiErrorMessage(error, '授权分配加载失败'))
    }
  } finally { if (sequence === detailSequence) detailAssignmentLoading.value = false }
}
onMounted(async () => {
  restoreAuthorizationRequests()
  if (!canManage.value && canAssign.value) {
    activeTab.value = 'incoming'
  }
  await load()
})
</script>

<style scoped>
.page-stack { display: grid; gap: 16px; }
.page-header { display: flex; align-items: center; justify-content: space-between; gap: 16px; }
.page-header h2 { margin: 0; color: #1f2937; }
.page-header p { margin: 6px 0 0; color: #6b7280; }
.filter-bar { margin: 0; }
.form-control { width: 100%; }
.row-actions { display: flex; flex-wrap: wrap; gap: 6px; }
.company-cell, .status-cell { display: grid; gap: 3px; }
.company-cell small, .status-cell small { color: #6b7280; font-size: 12px; }
.permission-hint { display: block; margin-left: 4px; color: #6b7280; }
.detail-descriptions { margin-top: 14px; }
.detail-card { margin-top: 14px; padding: 14px; border: 1px solid #e5e7eb; border-radius: 8px; }
.detail-card h3 { margin: 0 0 10px; font-size: 15px; color: #1f2937; }
.scope-row { display: grid; gap: 4px; padding: 9px 0; border-bottom: 1px solid #eef0f2; }
.scope-row:last-child { border-bottom: 0; }
.scope-row strong { margin-right: 8px; }
.scope-row span { color: #596579; font-size: 13px; }
.assignment-table { margin-bottom: 16px; }
@media (max-width: 760px) { .page-header { align-items: flex-start; flex-direction: column; } }
</style>
