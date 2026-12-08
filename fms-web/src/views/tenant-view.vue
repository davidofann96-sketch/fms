<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>企业管理</h2>
        <p>管理企业并查看配置、初始化和用户概况。</p>
      </div>
      <div class="header-actions">
        <el-dropdown v-if="canExportTenants" trigger="click" @command="handleExportTenants">
          <el-button :loading="exportingTenants">导出企业列表</el-button>
          <template #dropdown><el-dropdown-menu>
            <el-dropdown-item command="xlsx">Excel</el-dropdown-item>
            <el-dropdown-item command="csv">CSV</el-dropdown-item>
          </el-dropdown-menu></template>
        </el-dropdown>
        <el-button v-if="canCreateTenant" type="primary" @click="openCreateDialog">{{ pendingCreate ? '核对创建结果' : '新建企业' }}</el-button>
      </div>
    </div>

    <el-row :gutter="12">
      <el-col :span="8">
        <el-card shadow="never">
          <template #header>企业总数</template>
          <strong class="metric">{{ directoryTotal }}</strong>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card shadow="never">
          <template #header>本页启用模块</template>
          <strong class="metric">{{ directoryModuleCount }}</strong>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card shadow="never">
          <template #header>本页基础初始化完成</template>
          <strong class="metric">{{ directoryInitializedCount }}</strong>
        </el-card>
      </el-col>
    </el-row>

    <el-alert v-if="directoryError" type="error" show-icon :closable="false" :title="directoryError" />
    <el-form class="filter-bar" :inline="true" :model="filters" @submit.prevent="searchTenantDirectory">
      <el-form-item label="关键词">
        <el-input v-model="filters.keyword" clearable placeholder="企业编码或名称" />
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.status" class="status-select">
          <el-option label="全部" value="all" />
          <el-option label="启用" value="enabled" />
          <el-option label="禁用" value="disabled" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :loading="directoryLoading" @click="searchTenantDirectory">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <el-table :data="directoryRows" v-loading="directoryLoading" :empty-text="directoryError ? '企业列表加载失败' : '暂无符合条件的企业'" border>
      <el-table-column v-if="canExportTenants" label="勾选" width="65">
        <template #default="{ row }">
          <el-checkbox :aria-label="`勾选企业 ${row.tenantCode}`"
            :model-value="exportSelection.includes(row.tenantCode)" @change="selectExportTenant(row.tenantCode, $event === true)" />
        </template>
      </el-table-column>
      <el-table-column prop="tenantCode" label="企业编码" width="130" />
      <el-table-column prop="tenantName" label="企业名称" min-width="160" />
      <el-table-column label="用户数/上限" width="130">
        <template #default="{ row }">
          {{ row.facts.currentUserCount.state === 'KNOWN' ? row.facts.currentUserCount.value : '待核' }} / {{ directoryCapacity(row) }}
        </template>
      </el-table-column>
      <el-table-column label="启用模块数" width="120">
        <template #default="{ row }">
          {{ queryFactText(row.facts.enabledModuleCount) }}
        </template>
      </el-table-column>
      <el-table-column label="会计准则" width="150"><template #default="{ row }">{{ row.facts.accountingStandard.state === 'KNOWN' ? accountingStandardText(row.facts.accountingStandard.value) : '待核' }}</template></el-table-column>
      <el-table-column label="结转方式" width="130"><template #default="{ row }">{{ row.facts.carryForwardMethod.state === 'KNOWN' ? carryForwardMethodText(row.facts.carryForwardMethod.value) : '待核' }}</template></el-table-column>
      <el-table-column label="初始化" width="180">
        <template #default="{ row }">
          <el-tag :type="row.facts.initialized.state === 'UNKNOWN' ? 'info' : row.facts.initialized.value ? 'success' : 'warning'">
            {{ directoryInitialized(row) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tag :type="row.status === 'enabled' ? 'success' : 'danger'">
            {{ row.status === 'enabled' ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="createTime" label="创建时间" width="170" />
      <el-table-column label="操作" width="360" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button v-if="canViewTenantDetailRow(row)" size="small" @click="openDetail(row)">详情</el-button>
            <el-button v-if="canEditTenantRow(row)" size="small" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="canViewTenantConfigRow(row)" size="small" @click="openConfig(row)">配置</el-button>
            <el-button v-if="canChangeTenantStatusRow(row)" size="small"
              :disabled="pendingTenantStatuses.has(row.tenantCode)" @click="toggleTenant(row)">
              {{ row.status === 'enabled' ? '停用' : '启用' }}
            </el-button>
            <el-button v-if="canDeleteTenantRow(row)" size="small" @click="handleDeferredTenantAction('delete', row)">删除</el-button>
            <el-button v-if="canResetTenantRow(row)" size="small" @click="handleDeferredTenantAction('reset', row)">数据重置</el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <div class="table-pagination">
      <span>共 {{ directoryTotal }} 家；第 {{ pagination.page }} 页</span>
      <el-select :model-value="pagination.pageSize" aria-label="每页企业数" style="width: 110px" @change="changeTenantPageSize">
        <el-option v-for="size in [10, 20, 50, 100]" :key="size" :label="size + ' 家/页'" :value="size" />
      </el-select>
      <el-button :disabled="directoryLoading || !directoryPage || pagination.page <= 1" @click="changeTenantPage(pagination.page - 1)">上一页</el-button>
      <el-button :disabled="directoryLoading || !directoryHasNext" @click="changeTenantPage(pagination.page + 1)">下一页</el-button>
    </div>

    <el-dialog v-model="detailDialogVisible" title="企业详情" width="900px" @close="clearQueryDetail">
      <el-alert v-if="detailError" type="error" show-icon :closable="false" :title="detailError" />
      <div v-loading="detailLoading">
        <template v-if="queryDetail">
          <h3>基本信息</h3>
          <el-descriptions :column="2" border>
            <el-descriptions-item label="企业编码">{{ queryDetail.basic.tenantCode }}</el-descriptions-item>
            <el-descriptions-item label="企业名称">{{ queryDetail.basic.tenantName }}</el-descriptions-item>
            <el-descriptions-item label="企业简称">{{ queryDetail.basic.shortName || '-' }}</el-descriptions-item>
            <el-descriptions-item label="状态">{{ queryDetail.basic.status === 'enabled' ? '启用' : '停用' }}</el-descriptions-item>
            <el-descriptions-item label="会计准则">{{ detailConfiguration?.accountingStandard.state === 'KNOWN' ? accountingStandardText(detailConfiguration.accountingStandard.value) : '待核' }}</el-descriptions-item>
            <el-descriptions-item label="结转方式">{{ detailConfiguration?.carryForwardMethod.state === 'KNOWN' ? carryForwardMethodText(detailConfiguration.carryForwardMethod.value) : '待核' }}</el-descriptions-item>
            <el-descriptions-item label="最大用户数">{{ detailCapacity }}</el-descriptions-item>
            <el-descriptions-item label="创建时间">{{ queryDetail.basic.createTime }}</el-descriptions-item>
          </el-descriptions>
          <h3>模块及系统参数</h3>
          <el-table :data="detailModuleRows" border>
            <el-table-column prop="name" label="模块" min-width="160" />
            <el-table-column prop="state" label="当前状态" width="110" />
            <el-table-column prop="time" label="当前启用时间" min-width="220" />
          </el-table>
          <el-descriptions :column="2" border>
            <el-descriptions-item label="允许同人制单与审核">{{ detailConfiguration?.systemParameters.allowSameAuditor.state === 'KNOWN' ? detailConfiguration.systemParameters.allowSameAuditor.value === 1 ? '允许' : '不允许' : '待核' }}</el-descriptions-item>
            <el-descriptions-item label="凭证分录行数上限">{{ queryFactText(detailConfiguration?.systemParameters.maxVoucherLine) }}</el-descriptions-item>
            <el-descriptions-item label="默认折旧方法">{{ queryFactText(detailConfiguration?.systemParameters.defaultDeprMethod) }}</el-descriptions-item>
            <el-descriptions-item label="默认残值率">{{ detailConfiguration?.systemParameters.defaultResidualRate.state === 'KNOWN' ? detailConfiguration.systemParameters.defaultResidualRate.value + '%' : '待核' }}</el-descriptions-item>
          </el-descriptions>
          <h3>初始化摘要</h3>
          <p>基础初始化：{{ detailInitialized }}</p>
          <el-button v-if="canViewInitializationResults" size="small" :loading="initializationResultsLoading" @click="loadInitializationResults">
            查看初始化结果
          </el-button>
          <el-alert v-if="canViewInitializationResults && initializationResultsError" class="page-alert"
            type="error" :title="initializationResultsError" :closable="false" />
          <el-table :data="detailComponents" border>
            <el-table-column prop="name" label="组件" min-width="180" />
            <el-table-column prop="state" label="状态" width="110" />
            <el-table-column prop="count" label="数量" min-width="110" />
            <el-table-column v-if="canViewInitializationResults && initializationResults" prop="versions" label="来源版本" min-width="180" />
            <el-table-column v-if="canViewInitializationResults && initializationResults" prop="failure" label="失败原因" min-width="160" />
          </el-table>
          <h3>用户概况</h3>
          <el-descriptions :column="2" border>
            <el-descriptions-item label="当前用户数">{{ queryDetail.users.currentUserCount.state === 'KNOWN' ? queryDetail.users.currentUserCount.value : '待核' }}</el-descriptions-item>
            <el-descriptions-item label="初始管理员状态">{{ queryDetail.users.initialAdministrator.state === 'KNOWN' ? '可核' : queryDetail.users.initialAdministrator.state === 'REMOVED' ? '已移除' : '待核' }}</el-descriptions-item>
            <el-descriptions-item label="初始管理员用户名">{{ queryDetail.users.initialAdministrator.state === 'KNOWN' ? queryDetail.users.initialAdministrator.value.username : queryDetail.users.initialAdministrator.state === 'REMOVED' ? '-' : '待核' }}</el-descriptions-item>
            <el-descriptions-item label="初始管理员姓名">{{ queryDetail.users.initialAdministrator.state === 'KNOWN' ? queryDetail.users.initialAdministrator.value.realName || '-' : queryDetail.users.initialAdministrator.state === 'REMOVED' ? '-' : '待核' }}</el-descriptions-item>
          </el-descriptions>
        </template>
      </div>
    </el-dialog>

    <el-dialog v-model="editDialogVisible" title="编辑企业" width="560px" :before-close="closeEditDialog">
      <el-alert v-if="editReloadMessage" class="page-alert" type="warning" show-icon :closable="false" :title="editReloadMessage" />
      <el-form ref="editFormRef" :model="editForm" :rules="editRules" :disabled="!canEditTenant || savingEdit" label-width="110px">
        <el-form-item label="企业编码">
          <el-input v-model="editForm.tenantCode" disabled />
        </el-form-item>
        <el-form-item label="企业名称" prop="tenantName">
          <el-input v-model="editForm.tenantName" />
        </el-form-item>
        <el-form-item label="企业简称" prop="shortName">
          <el-input v-model="editForm.shortName" @input="editShortNameChanged = true" />
        </el-form-item>
        <el-form-item label="最大用户数" prop="maxUserCount">
          <el-input v-model="editForm.maxUserCount" inputmode="numeric" class="form-control" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="editForm.remark" @input="editRemarkChanged = true" type="textarea" :rows="3" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editDialogVisible = false">关闭</el-button>
        <el-button v-if="canEditTenant" type="primary" :loading="savingEdit" :disabled="!!editReloadMessage" @click="submitEditTenant">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="configDialogVisible" title="配置" width="760px">
      <section class="config-section">
        <h3>总账启用设置</h3>
        <p class="sub-text">
          当前启用期间：{{ enabledPeriodInfo || '未获取' }}
          <span v-if="enabledPeriodRestriction">；{{ enabledPeriodRestriction }}</span>
        </p>
        <el-skeleton v-if="periodLoading" :rows="2" animated />
        <el-form v-else-if="enabledPeriodAdjustable !== null" :inline="true" :model="enabledPeriodForm" class="inline-config-form">
          <el-form-item label="年度">
            <el-input-number v-model="enabledPeriodForm.year" :min="1" :max="9999" class="small-number" :disabled="!canEditTenantConfig || enabledPeriodAdjustable !== true || savingEnabledPeriod" />
          </el-form-item>
          <el-form-item label="启用月份">
            <el-select v-model="enabledPeriodForm.month" class="month-select" :disabled="!canEditTenantConfig || enabledPeriodAdjustable !== true || savingEnabledPeriod">
              <el-option v-for="month in 12" :key="month" :label="`${month} 月`" :value="month" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button
              v-if="canEditTenantConfig"
              type="primary"
              :loading="savingEnabledPeriod"
              :disabled="enabledPeriodAdjustable !== true || periodLoading || !canEditTenantConfig"
              @click="submitEnabledPeriod"
            >
              保存启用期间
            </el-button>
          </el-form-item>
        </el-form>
      </section>

      <section class="config-section">
        <h3>模块配置</h3>
      <el-table :data="moduleConfigRows" border>
        <el-table-column prop="name" label="模块" min-width="220" />
        <el-table-column prop="required" label="必选" width="90">
          <template #default="{ row }">
            <el-tag :type="row.required ? 'info' : 'success'">{{ row.required ? '是' : '否' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="启用" width="120">
          <template #default="{ row }">
            <el-switch
              v-model="row.enabled"
              :disabled="row.required || !canEditTenantConfig"
            />
          </template>
        </el-table-column>
        <el-table-column prop="note" label="说明" min-width="220" />
      </el-table>
      </section>

      <section class="config-section">
        <h3>系统参数</h3>
      <el-form class="system-params" :model="systemParameters" label-width="180px">
        <el-form-item label="允许制单与复核同人">
          <el-switch v-model="systemParameters.ALLOW_SAME_AUDITOR" :active-value="1" :inactive-value="0" :disabled="!canEditTenantConfig" />
        </el-form-item>
        <el-form-item label="单张凭证最大行数">
          <el-input v-model="systemParameters.MAX_VOUCHER_LINE" inputmode="numeric" class="form-control" :disabled="!canEditTenantConfig" />
        </el-form-item>
        <el-form-item label="默认折旧方法">
          <el-select v-model="systemParameters.DEFAULT_DEPR_METHOD" class="form-control" :disabled="!canEditTenantConfig">
            <el-option label="平均年限法" value="平均年限法" />
          </el-select>
        </el-form-item>
        <el-form-item label="默认残值率(%)">
          <el-input v-model="systemParameters.DEFAULT_RESIDUAL_RATE" inputmode="decimal" class="form-control" :disabled="!canEditTenantConfig" />
        </el-form-item>
      </el-form>
      </section>
      <template #footer>
        <el-button @click="configDialogVisible = false">关闭</el-button>
        <el-button v-if="canConfigureTenant" type="primary" :loading="savingConfig" @click="submitTenantConfig">保存配置</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="createDialogVisible" :title="pendingCreate ? '核对企业创建结果' : '新建企业'" width="640px"
      :close-on-click-modal="!creating" :close-on-press-escape="!creating" :show-close="!creating" destroy-on-close>
      <el-alert v-if="createWaitRequest" type="info" :closable="false" title="正在等待企业创建结果。停止等待后仍需核对原请求。" />
      <el-alert v-else-if="pendingCreate" type="warning" :closable="false" title="上次提交结果暂不可核，请沿原请求继续核对。" />
      <el-form ref="createFormRef" :model="createForm" :rules="createRules" :disabled="creating || !!pendingCreate" label-width="110px">
        <el-form-item label="企业编码" prop="tenantCode">
          <el-input v-model="createForm.tenantCode" readonly placeholder="系统自动生成" />
        </el-form-item>
        <el-form-item label="企业名称" prop="tenantName">
          <el-input v-model.trim="createForm.tenantName" placeholder="请输入企业名称" />
        </el-form-item>
        <el-form-item label="企业简称" prop="shortName">
          <el-input v-model.trim="createForm.shortName" placeholder="请输入企业简称" />
        </el-form-item>
        <el-form-item label="会计准则" prop="accountingStandard">
          <el-select v-model="createForm.accountingStandard" class="form-control">
            <el-option label="小企业会计准则" value="small" />
            <el-option label="一般企业会计准则" value="enterprise" />
          </el-select>
        </el-form-item>
        <el-form-item label="建账财政年度" prop="bookStartFiscalYear">
          <el-input v-model="createForm.bookStartFiscalYear" inputmode="numeric"
            class="form-control" placeholder="请输入年度" />
        </el-form-item>
        <el-form-item label="明细账起始期间" prop="bookStartPeriod">
          <el-date-picker v-model="createForm.bookStartPeriod" type="month" format="YYYY-MM"
            value-format="YYYY-MM" class="form-control" placeholder="请选择起始月份" :disabled-date="isBookStartMonthUnavailable" />
        </el-form-item>
        <el-form-item label="历史迁移方式" prop="migrationMode">
          <el-select v-model="createForm.migrationMode" class="form-control" placeholder="请选择历史迁移方式">
            <el-option label="完整历史迁移" value="FULL_HISTORY" />
            <el-option label="余额迁移" value="BALANCE_MIGRATION" />
          </el-select>
        </el-form-item>
        <el-form-item label="初始化方案" prop="initializationPackage">
          <el-select v-model="createForm.initializationPackage" class="form-control" :loading="packageOptionsLoading"
            :disabled="packageOptionsLoading || !packageOptions.length" :placeholder="packageOptionsPlaceholder">
            <el-option v-for="option in packageOptions" :key="option.packageId" :label="option.displayName" :value="option.packageId" />
          </el-select>
          <el-button v-if="packageOptionsError" link type="danger" @click="loadCreationPackageOptions">{{ packageOptionsError }}，重试</el-button>
        </el-form-item>
        <el-form-item label="结转方式" prop="carryForwardMethod">
          <el-radio-group v-model="createForm.carryForwardMethod">
            <el-radio value="balance_sheet">表结法</el-radio>
            <el-radio value="income_statement">账结法</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="初始化方式" prop="initializationMode">
          <el-radio-group v-model="createForm.initializationMode">
            <el-radio value="auto" :disabled="!canAutoInitializeTenant">自动初始化</el-radio>
            <el-radio value="skip">跳过初始化</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="最大用户数" prop="maxUserCount">
          <el-input v-model="createForm.maxUserCount" inputmode="numeric" class="form-control" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model.trim="createForm.remark" type="textarea" :rows="3" placeholder="请输入备注" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button v-if="createWaitRequest" @click="createWaitRequest.abort()">停止等待</el-button>
        <el-button v-else :disabled="creating" @click="createDialogVisible = false">{{ pendingCreate ? '关闭' : '取消' }}</el-button>
        <el-button type="primary" :loading="creating" :disabled="!pendingCreate && !hasCurrentPackageSelection" @click="submitCreateTenant">
          {{ pendingCreate ? '核对原请求' : '保存' }}
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { isAxiosError } from 'axios'
import { computed, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { tenantQueryContext } from '../utils/tenant-query-context'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { downloadFile } from '../utils/download'
import { tenantInitializationRows, tenantInitializationStatus } from '../utils/tenant-initialization-results'
import {
  createTenant,
  createTenantArchive,
  deleteTenant,
  exportTenants,
  getTenant,
  getTenantInitializationResults,
  getTenantEditInput,
  getTenantConfigInput,
  type TenantInputFact,
  getApiErrorMessage,
  type TenantPlatformDetail,
  type TenantInitializationResults,
  type TenantSourceFact,
  type TenantListPage,
  type TenantListQuery,
  type TenantListItem,
  type TenantBasicInformation,
  getEnabledAccountingPeriod,
  listTenantInitializationPackages,
  listTenants,
  type TenantInitializationPackageOption,
  resetTenantData,
  updateTenant,
  updateEnabledAccountingPeriod,
  updateTenantConfig,
  updateTenantStatus
} from '../api/p1'
import { hasStoredPermission } from '../utils/stored-permission'

const router = useRouter()
type TenantDirectoryRow = TenantBasicInformation & { facts: TenantListItem }
const directoryPage = ref<TenantListPage | null>(null)
const directoryLoading = ref(false)
const directoryError = ref('')
const pagination = ref({ page: 1, pageSize: 20 })
const appliedFilters = ref<{ keyword: string; status: 'all' | 'enabled' | 'disabled' }>({ keyword: '', status: 'all' })
let directorySequence = 0
let directoryController: AbortController | undefined
let directoryMounted = true
const directoryRows = computed<TenantDirectoryRow[]>(() => directoryPage.value?.records.map(facts => ({ ...facts.basic, facts })) || [])
const directoryTotal = computed(() => directoryPage.value?.total ?? '待核')
const directoryHasNext = computed(() => directoryPage.value !== null && pagination.value.page < 2147483647
  && BigInt(pagination.value.page) * BigInt(pagination.value.pageSize) < BigInt(directoryPage.value.total))
const directoryInitializedCount = computed(() => directoryPage.value === null ? '待核' : directoryRows.value.some(row => row.facts.initialized.state === 'UNKNOWN')
  ? '待核' : directoryRows.value.filter(row => row.facts.initialized.value === true).length)
const directoryModuleCount = computed(() => directoryPage.value === null ? '待核' : directoryRows.value.some(row => row.facts.enabledModuleCount.state === 'UNKNOWN')
  ? '待核' : directoryRows.value.reduce((total, row) => total + (row.facts.enabledModuleCount.value as number), 0))
const pendingTenantStatuses = ref(new Set<string>())
const createDialogVisible = ref(false)
const detailDialogVisible = ref(false)
const editDialogVisible = ref(false)
const configDialogVisible = ref(false)
const creating = ref(false)
const createWaitRequest = shallowRef<AbortController | null>(null)
const pendingCreate = ref<Parameters<typeof createTenant>[0] | null>(null)
let creationAttempt = 0
let creationCredentialOwner: number | null = null
const savingEdit = ref(false)
const savingConfig = ref(false)
const savingEnabledPeriod = ref(false)
const periodLoading = ref(false)
const createFormRef = ref<FormInstance>()
const editFormRef = ref<FormInstance>()
const selectedTenant = ref<TenantBasicInformation | null>(null)
const queryDetail = ref<TenantPlatformDetail | null>(null)
const detailLoading = ref(false)
const detailError = ref('')
const initializationResults = ref<TenantInitializationResults | null>(null)
const initializationResultsError = ref('')
const initializationResultsLoading = ref(false)
let initializationResultsRequest: AbortController | undefined
let detailSequence = 0
let detailController: AbortController | undefined
let detailMounted = true
const currentYear = new Date().getFullYear()
const currentTenantCode = computed(() => { void tenantQueryContext.generation; return window.localStorage.getItem('fms_tenant') || '' })
const isSystemTenantContext = computed(() => currentTenantCode.value === 'system')
const canExportTenants = computed(() => isSystemTenantContext.value && hasStoredPermission('tenant:export'))
const exportSelection = ref<string[]>([])
const exportingTenants = ref(false)
let exportController: AbortController | undefined

function selectExportTenant(code: string, checked: boolean) {
  exportController?.abort()
  exportSelection.value = checked ? [...new Set([...exportSelection.value, code])] : exportSelection.value.filter(value => value !== code)
}
const canCreateTenant = computed(() => isSystemTenantContext.value && hasStoredPermission('tenant:create'))
const canAutoInitializeTenant = computed(() => canCreateTenant.value && hasStoredPermission('tenant:initialize_auto'))
const canViewTenantDetail = computed(() => hasStoredPermission('tenant:view'))
const canViewInitializationResults = computed(() => isSystemTenantContext.value
  && hasStoredPermission('tenant:view') && hasStoredPermission('tenant:initialize_view'))
const canEditTenant = computed(() => {
  void tenantQueryContext.generation
  return isSystemTenantContext.value && hasStoredPermission('tenant:edit')
})
const canViewTenantConfig = computed(() => hasStoredPermission('tenant:config'))
const canEditTenantConfig = computed(() => isSystemTenantContext.value && hasStoredPermission('tenant:config'))
const canConfigureTenant = computed(() => canEditTenantConfig.value)
const canChangeTenantStatus = computed(() => isSystemTenantContext.value && hasStoredPermission('tenant:status'))
const canDeleteTenant = computed(() => isSystemTenantContext.value && hasStoredPermission('tenant:delete'))
const canResetTenantData = computed(() => canDeleteTenant.value)
const filters = ref({
  keyword: '',
  status: 'all'
})

const createForm = ref({
  tenantCode: '',
  tenantName: '',
  shortName: '',
  accountingStandard: 'small',
  bookStartFiscalYear: '',
  bookStartPeriod: '',
  migrationMode: '',
  initializationPackage: '',
  carryForwardMethod: 'balance_sheet',
  initializationMode: 'auto',
  maxUserCount: '100',
  remark: ''
})

const packageOptions = ref<TenantInitializationPackageOption[]>([])
const packageOptionsLoading = ref(false)
const packageOptionsError = ref('')
let packageOptionsRequest: AbortController | undefined
const hasCurrentPackageSelection = computed(() => !packageOptionsLoading.value && packageOptions.value
  .some(option => option.packageId === createForm.value.initializationPackage))
const packageOptionsPlaceholder = computed(() => {
  if (packageOptionsLoading.value) return '正在读取初始化方案'
  if (createForm.value.initializationMode === 'auto' && !validFiscalYear(createForm.value.bookStartFiscalYear)) {
    return '请先填写建账财政年度'
  }
  return packageOptions.value.length ? '请选择初始化方案' : '当前无可选初始化方案'
})

const editForm = ref({
  tenantCode: '',
  tenantName: '',
  shortName: '',
  maxUserCount: '',
  remark: ''
})

const enabledPeriodForm = ref({
  year: currentYear,
  month: 1
})
const enabledPeriodInfo = ref('')
const enabledPeriodRestriction = ref('')
const enabledPeriodAdjustable = ref<boolean | null>(null)

const editRules: FormRules = {
  tenantName: [
    { required: true, whitespace: true, message: '请输入企业名称', trigger: 'blur' },
    { validator: (_rule, value: string | undefined, callback) => {
      callback(Array.from(value ?? '').length > 128 ? new Error('企业名称不能超过128字') : undefined)
    }, trigger: 'blur' }
  ],
  shortName: [{ validator: (_rule, value: string | undefined, callback) => {
    callback(Array.from(value ?? '').length > 128 ? new Error('企业简称不能超过128字') : undefined)
  }, trigger: 'blur' }],
  maxUserCount: [
    { required: true, message: '请输入最大用户数', trigger: 'blur' },
    { pattern: /^(0|[1-9][0-9]*)$/, message: '请输入非负整数，0表示不限', trigger: 'blur' }
  ]
}

const moduleConfigRows = ref([
  { key: 'generalLedger', name: '总账管理', enabled: true, required: true, note: '必选模块' },
  { key: 'financialReport', name: '财务报表', enabled: true, required: false, note: '关闭前由系统核对使用情况' },
  { key: 'fixedAsset', name: '固定资产', enabled: true, required: false, note: '关闭前由系统核对使用情况' },
  { key: 'funds', name: '资金管理', enabled: true, required: false, note: '关闭前由系统核对使用情况' },
  { key: 'auxiliary', name: '辅助核算维度', enabled: true, required: true, note: '基础框架常驻，具体维度可按需启用' },
  { key: 'printTemplate', name: '打印模板', enabled: true, required: false, note: '可单独关闭' },
  { key: 'notification', name: '通知管理', enabled: true, required: false, note: '可单独关闭' },
  { key: 'auditLog', name: '审计日志', enabled: true, required: true, note: '始终强制开启' },
  { key: 'crossTenantAuth', name: '跨企业授权', enabled: true, required: false, note: '关闭前核对发出或收到的生效授权' },
  { key: 'wecom', name: '企业微信登录', enabled: false, required: false, note: '需企业微信应用配置才能实际生效' },
  { key: 'externalIntegration', name: '外部系统接入', enabled: false, required: false, note: '需额外 API 凭证配置后才可开启' }
])

const systemParameters = ref({
  ALLOW_SAME_AUDITOR: 0 as 0 | 1,
  MAX_VOUCHER_LINE: '', DEFAULT_DEPR_METHOD: '', DEFAULT_RESIDUAL_RATE: ''
})
const editOriginal = ref<{
  tenantCode: string
  shortName: string | null
  remark: string | null
  configRevision: string
  generation: number
  loginInstance: string
} | null>(null)
const editShortNameChanged = ref(false)
const editRemarkChanged = ref(false)
const editReloadMessage = ref('')
const configRevision = ref<string | null>(null)
let prefillSequence = 0
let prefillController: AbortController | undefined
function tenantUiCurrent(generation: number) {
  return directoryMounted && generation === tenantQueryContext.generation && !tenantQueryContext.changing
}


const createRules: FormRules = {
  tenantCode: [
    { required: true, message: '企业编码生成失败，请关闭后重新打开新建企业', trigger: 'blur' },
    { pattern: /^[A-Za-z0-9]+$/, message: '企业编码只允许字母和数字', trigger: 'blur' }
  ],
  tenantName: [{ required: true, message: '请输入企业名称', trigger: 'blur' }],
  accountingStandard: [{ required: true, message: '请选择会计准则', trigger: 'change' }],
  bookStartFiscalYear: [
    { required: true, message: '请输入建账财政年度', trigger: 'blur' },
    { validator: (_rule, value, callback) => {
      if (!validFiscalYear(value)) {
        callback(new Error('建账财政年度须在1至9999之间'))
        return
      }
      callback()
    }, trigger: 'blur' }
  ],
  bookStartPeriod: [
    { required: true, message: '请选择明细账起始期间', trigger: 'change' },
    { pattern: /^[1-9][0-9]{3}-(0[1-9]|1[0-2])$/, message: '请选择 1000 年至 9999 年之间的有效起始月份', trigger: 'change' }
  ],
  migrationMode: [{ required: true, type: 'enum', enum: ['FULL_HISTORY', 'BALANCE_MIGRATION'],
    message: '请选择历史迁移方式', trigger: 'change' }],
  initializationPackage: [{ required: true, message: '请选择初始化方案', trigger: 'change' }],
  carryForwardMethod: [{ required: true, message: '请选择结转方式', trigger: 'change' }],
  initializationMode: [{ required: true, message: '请选择初始化方式', trigger: 'change' }],
  maxUserCount: [
    { required: true, message: '请输入最大用户数', trigger: 'blur' },
    { pattern: /^(0|[1-9][0-9]*)$/, message: '请输入非负整数，0表示不限', trigger: 'blur' }
  ]
}

type TenantPermissionRow = Pick<TenantBasicInformation, 'tenantCode'>

function isVisibleTenantRow(row: TenantPermissionRow) {
  return isSystemTenantContext.value || row.tenantCode === currentTenantCode.value
}

function canViewTenantRow(row: TenantPermissionRow) {
  return canViewTenantDetail.value && isVisibleTenantRow(row)
}

function canViewTenantDetailRow(row: TenantPermissionRow) {
  return canViewTenantRow(row)
}

function canEditTenantRow(row: TenantPermissionRow) {
  return canEditTenant.value && isVisibleTenantRow(row)
}

function canViewTenantConfigRow(row: TenantPermissionRow) {
  return canViewTenantConfig.value && isVisibleTenantRow(row)
}

function canChangeTenantStatusRow(row: TenantPermissionRow) {
  return canChangeTenantStatus.value && isVisibleTenantRow(row)
}

function canDeleteTenantRow(row: TenantPermissionRow) {
  return canDeleteTenant.value && isVisibleTenantRow(row)
}

function canResetTenantRow(row: TenantPermissionRow) {
  return canResetTenantData.value && isVisibleTenantRow(row)
}

function clearTenantDirectory() {
  exportController?.abort()
  directorySequence++
  directoryController?.abort()
  directoryController = undefined
  directoryPage.value = null
  directoryError.value = ''
  directoryLoading.value = false
}
async function loadTenants() {
  clearTenantDirectory()
  if (!directoryMounted || tenantQueryContext.changing) return
  if (!isSystemTenantContext.value) {
    await router.replace('/enterprise-info')
    return
  }
  if (canExportTenants.value && !hasStoredPermission('tenant:view')) return
  const sequence = directorySequence
  const generation = tenantQueryContext.generation
  const current = () => directoryMounted && sequence === directorySequence && generation === tenantQueryContext.generation && !tenantQueryContext.changing
  const params: TenantListQuery = {
    keyword: appliedFilters.value.keyword,
    status: appliedFilters.value.status === 'all' ? undefined : appliedFilters.value.status,
    page: pagination.value.page, pageSize: pagination.value.pageSize
  }
  directoryController = new AbortController()
  directoryLoading.value = true
  try {
    const page = await listTenants(params, directoryController.signal)
    if (current()) {
      if (!Array.isArray(page?.records) || typeof page.total !== 'string' || !/^(0|[1-9][0-9]*)$/.test(page.total)) {
        throw new Error('企业列表资料暂不可核')
      }
      directoryPage.value = page
    }
  } catch (failure) {
    if (current()) directoryError.value = getApiErrorMessage(failure, '企业列表加载失败，请重试')
  } finally {
    if (current()) directoryLoading.value = false
  }
}
async function searchTenantDirectory() {
  const status = filters.value.status
  if (status !== 'all' && status !== 'enabled' && status !== 'disabled') return
  appliedFilters.value = { keyword: filters.value.keyword, status }
  exportSelection.value = []
  pagination.value.page = 1
  await loadTenants()
}
async function changeTenantPage(page: number) {
  if (!Number.isInteger(page) || page < 1 || page > 2147483647 || page === pagination.value.page) return
  pagination.value.page = page
  await loadTenants()
}
async function changeTenantPageSize(size: number) {
  if (!Number.isInteger(size) || size < 1 || size > 100) return
  pagination.value = { page: 1, pageSize: size }
  await loadTenants()
}
function directoryCapacity(row: TenantDirectoryRow) {
  return row.facts.maxUserCount.state === 'KNOWN' ? row.facts.maxUserCount.value.value === '0' ? '不限' : row.facts.maxUserCount.value.value : '待核'
}
function directoryInitialized(row: TenantDirectoryRow) {
  return row.facts.initialized.state === 'KNOWN' ? row.facts.initialized.value ? '已完成' : '未完成' : '待核'
}
watch(() => tenantQueryContext.generation, () => { exportSelection.value = []; void loadTenants() }, { flush: 'sync' })
watch(canExportTenants, allowed => { if (!allowed) { exportController?.abort(); exportSelection.value = [] } }, { flush: 'sync' })
onUnmounted(() => { directoryMounted = false; clearTenantDirectory() })

function validFiscalYear(value: string) {
  return /^[1-9][0-9]{0,3}$/.test(value)
}

function isBookStartMonthUnavailable(date: Date) {
  const year = date.getFullYear()
  return year < 1000 || year > 9999
}

const packageOptionsQuery = computed(() => {
  if (!createDialogVisible.value || pendingCreate.value || !canCreateTenant.value || tenantQueryContext.changing) return null
  const { accountingStandard, initializationMode } = createForm.value
  if (accountingStandard !== 'small' && accountingStandard !== 'enterprise') return null
  if (initializationMode === 'skip') return { accountingStandard, initializationMode } as const
  const { bookStartFiscalYear } = createForm.value
  if (initializationMode !== 'auto' || !canAutoInitializeTenant.value || !validFiscalYear(bookStartFiscalYear)) return null
  return { accountingStandard, initializationMode, bookStartFiscalYear: Number(bookStartFiscalYear) } as const
})

async function loadCreationPackageOptions() {
  packageOptionsRequest?.abort()
  packageOptionsRequest = undefined
  packageOptions.value = []
  packageOptionsError.value = ''
  packageOptionsLoading.value = false
  const params = packageOptionsQuery.value
  if (!params) {
    if (!pendingCreate.value) createForm.value.initializationPackage = ''
    return
  }
  const form = createForm.value
  const generation = tenantQueryContext.generation
  const request = new AbortController()
  packageOptionsRequest = request
  packageOptionsLoading.value = true
  const isCurrent = () => packageOptionsRequest === request && !request.signal.aborted && createForm.value === form
    && packageOptionsQuery.value === params && tenantUiCurrent(generation)
  try {
    const options = await listTenantInitializationPackages(params, request.signal)
    if (!isCurrent()) return
    packageOptions.value = options
    if (!options.some(option => option.packageId === form.initializationPackage)) form.initializationPackage = ''
  } catch (failure) {
    if (isCurrent()) packageOptionsError.value = getApiErrorMessage(failure, '初始化方案读取失败')
  } finally {
    if (packageOptionsRequest === request) {
      packageOptionsRequest = undefined
      packageOptionsLoading.value = false
    }
  }
}

watch(packageOptionsQuery, () => { void loadCreationPackageOptions() }, { flush: 'sync' })
onUnmounted(() => packageOptionsRequest?.abort())

function openCreateDialog() {
  if (!canCreateTenant.value || creating.value) {
    return
  }
  if (pendingCreate.value) {
    createDialogVisible.value = true
    return
  }
  createForm.value = {
    tenantCode: generateTenantCode(),
    tenantName: '',
    shortName: '',
    accountingStandard: 'small',
    bookStartFiscalYear: '',
    bookStartPeriod: '',
    migrationMode: '',
    initializationPackage: '',
    carryForwardMethod: 'balance_sheet',
    initializationMode: canAutoInitializeTenant.value ? 'auto' : 'skip',
    maxUserCount: '100',
    remark: ''
  }
  createDialogVisible.value = true
}

function generateTenantCode() {
  const existingCodes = new Set(directoryRows.value.map((tenant) => tenant.tenantCode))
  for (let attempt = 0; attempt < 20; attempt += 1) {
    const suffix = Math.floor(100000 + Math.random() * 900000).toString()
    const code = `T${suffix}`
    if (!existingCodes.has(code)) {
      return code
    }
  }
  return `T${Date.now().toString().slice(-10)}`
}

function clearInitializationResults() {
  initializationResultsRequest?.abort()
  initializationResultsRequest = undefined
  initializationResults.value = null
  initializationResultsLoading.value = false
  initializationResultsError.value = ''
}

function clearQueryDetail() {
  detailSequence++
  detailController?.abort()
  detailController = undefined
  queryDetail.value = null
  detailError.value = ''
  detailLoading.value = false
  clearInitializationResults()
}

async function loadInitializationResults() {
  const tenantCode = queryDetail.value?.basic.tenantCode
  if (!tenantCode || !canViewInitializationResults.value || tenantQueryContext.changing || initializationResultsLoading.value) return
  clearInitializationResults()
  const request = new AbortController()
  initializationResultsRequest = request
  initializationResultsLoading.value = true
  const generation = tenantQueryContext.generation
  // 明细拥有单独授权。关闭、切换企业或会话失效后，旧请求不得再更新详情。
  const current = () => detailMounted && detailDialogVisible.value && initializationResultsRequest === request
    && generation === tenantQueryContext.generation && !tenantQueryContext.changing
    && queryDetail.value?.basic.tenantCode === tenantCode && hasStoredPermission('tenant:view')
    && hasStoredPermission('tenant:initialize_view')
  try {
    const result = await getTenantInitializationResults(tenantCode, request.signal)
    if (current()) initializationResults.value = result
  } catch (failure) {
    if (current()) initializationResultsError.value = getApiErrorMessage(failure, '初始化结果加载失败，请重试')
  } finally {
    if (initializationResultsRequest === request) {
      initializationResultsRequest = undefined
      initializationResultsLoading.value = false
    }
  }
}
async function openDetail(row: Pick<TenantBasicInformation, 'tenantCode'>) {
  if (!canViewTenantDetailRow(row)) return
  clearQueryDetail()
  detailDialogVisible.value = true
  const sequence = detailSequence
  const generation = tenantQueryContext.generation
  const current = () => detailMounted && sequence === detailSequence && generation === tenantQueryContext.generation && !tenantQueryContext.changing
  if (tenantQueryContext.changing) return
  detailController = new AbortController()
  detailLoading.value = true
  try {
    const result = await getTenant(row.tenantCode, detailController.signal)
    if (current()) queryDetail.value = result
  } catch (failure) {
    if (current()) detailError.value = getApiErrorMessage(failure, '企业详情加载失败，请重试')
  } finally {
    if (current()) detailLoading.value = false
  }
}
const detailConfiguration = computed(() => queryDetail.value?.configuration.state === 'KNOWN' ? queryDetail.value.configuration.value : null)
const detailModuleRows = computed(() => moduleConfigRows.value.map(item => {
  const modules = detailConfiguration.value?.modules
  const enabled = modules?.state === 'KNOWN' ? modules.value.modules[item.key as keyof typeof modules.value.modules] : null
  const times = detailConfiguration.value?.moduleEnabledAt
  const time = times?.state === 'KNOWN' ? times.value.current[item.key as keyof typeof times.value.current] : undefined
  return { name: item.name, state: enabled === null ? '待核' : enabled ? '启用' : '停用', time: enabled === true ? queryFactText(time) : enabled === false ? '-' : '待核' }
}))
const detailComponents = computed(() => tenantInitializationRows(
  canViewInitializationResults.value ? initializationResults.value : null,
  queryDetail.value?.initialization.components
))
function queryFactText<T>(fact?: TenantSourceFact<T>) { return fact?.state === 'KNOWN' ? String(fact.value) : '待核' }
const detailCapacity = computed(() => detailConfiguration.value?.maxUserCount.state === 'KNOWN'
  ? detailConfiguration.value.maxUserCount.value.value === '0' ? '不限' : detailConfiguration.value.maxUserCount.value.value : '待核')
const detailInitialized = computed(() => {
  const result = canViewInitializationResults.value ? initializationResults.value?.initialized : undefined
  const fact = result ?? queryDetail.value?.initialization.initialized
  return tenantInitializationStatus(fact)
})
watch(() => tenantQueryContext.generation, () => { clearQueryDetail(); detailDialogVisible.value = false }, { flush: 'sync' })
onUnmounted(() => { detailMounted = false; clearQueryDetail() })

function clearTenantForms() {
  prefillSequence++
  prefillController?.abort()
  prefillController = undefined
  selectedTenant.value = null
  editOriginal.value = null
  editReloadMessage.value = ''
  savingEdit.value = false
  configRevision.value = null
  periodLoading.value = false
  savingEnabledPeriod.value = false
  enabledPeriodAdjustable.value = null
  enabledPeriodInfo.value = ''
  enabledPeriodRestriction.value = ''
  editDialogVisible.value = false
  configDialogVisible.value = false
}
function inputValue<T>(fact: TenantInputFact<T> | undefined): T {
  if (fact?.state !== 'KNOWN') throw new Error('企业当前资料待核，暂不能保存')
  return fact.value
}
function tenantEditContextCurrent(generation: number, loginInstance: string) {
  const storage = window.localStorage
  return tenantUiCurrent(generation) && storage.getItem('fms_login_instance') === loginInstance
    && storage.getItem('fms_tenant') === 'system' && hasStoredPermission('tenant:edit')
}
function closeEditDialog(done: () => void) {
  editDialogVisible.value = false
  done()
}
async function openEdit(row: TenantBasicInformation) {
  const generation = tenantQueryContext.generation
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  if (!loginInstance || !canEditTenantRow(row) || !tenantEditContextCurrent(generation, loginInstance)) return
  clearTenantForms()
  const tenantCode = row.tenantCode
  const sequence = prefillSequence
  const current = () => sequence === prefillSequence && tenantEditContextCurrent(generation, loginInstance)
  prefillController = new AbortController()
  try {
    const input = await getTenantEditInput(tenantCode, prefillController.signal)
    if (!current()) return
    const capacity = inputValue(input.maxUserCount)
    const revision = inputValue(input.configRevision)
    const remark = inputValue(input.managementRemark)
    if (input.tenantCode !== tenantCode || typeof input.tenantName !== 'string'
      || !(input.shortName === null || typeof input.shortName === 'string')
      || typeof capacity !== 'string' || !/^(0|[1-9][0-9]*)$/.test(capacity)
      || typeof revision !== 'string' || !/^[1-9][0-9]*$/.test(revision)
      || !(remark === null || typeof remark === 'string')) throw new Error('企业当前资料待核，暂不能保存')
    selectedTenant.value = row
    editOriginal.value = { tenantCode, shortName: input.shortName, remark, configRevision: revision, generation, loginInstance }
    editShortNameChanged.value = false
    editRemarkChanged.value = false
    editForm.value = { tenantCode: input.tenantCode, tenantName: input.tenantName,
      shortName: input.shortName ?? '', maxUserCount: capacity, remark: remark ?? '' }
    editDialogVisible.value = true
  } catch (failure) {
    if (current()) ElMessage.error(getApiErrorMessage(failure, '企业当前资料待核，暂不能保存'))
  }
}
async function openConfig(row: TenantBasicInformation) {
  if (!canViewTenantConfigRow(row) || tenantQueryContext.changing) return
  clearTenantForms()
  const sequence = prefillSequence
  const generation = tenantQueryContext.generation
  prefillController = new AbortController()
  try {
    const input = await getTenantConfigInput(row.tenantCode, prefillController.signal)
    if (sequence !== prefillSequence || !tenantUiCurrent(generation)) return
    const revision = inputValue(input.configRevision)
    const modules = inputValue(input.modules)
    const parameters = input.systemParameters
    const auditor = inputValue(parameters?.ALLOW_SAME_AUDITOR)
    const lines = inputValue(parameters?.MAX_VOUCHER_LINE)
    const method = inputValue(parameters?.DEFAULT_DEPR_METHOD)
    const residual = inputValue(parameters?.DEFAULT_RESIDUAL_RATE)
    if (typeof revision !== 'string' || !/^[1-9][0-9]*$/.test(revision) || !modules
      || Object.keys(modules).length !== moduleConfigRows.value.length
      || moduleConfigRows.value.some(item => {
        const enabled = modules[item.key as keyof typeof modules]
        return typeof enabled !== 'boolean' || (item.required && !enabled)
      })
      || (auditor !== 0 && auditor !== 1) || typeof lines !== 'string' || typeof method !== 'string' || typeof residual !== 'string') {
      throw new Error('企业当前配置待核，暂不能保存')
    }
    selectedTenant.value = row
    configRevision.value = revision
    moduleConfigRows.value = moduleConfigRows.value.map(item => ({ ...item, enabled: modules[item.key as keyof typeof modules] }))
    systemParameters.value = { ALLOW_SAME_AUDITOR: auditor, MAX_VOUCHER_LINE: lines, DEFAULT_DEPR_METHOD: method, DEFAULT_RESIDUAL_RATE: residual }
    enabledPeriodInfo.value = ''
    enabledPeriodRestriction.value = ''
    enabledPeriodAdjustable.value = null
    configDialogVisible.value = true
    void loadEnabledPeriod(row.tenantCode)
  } catch (failure) {
    if (sequence === prefillSequence && tenantUiCurrent(generation)) ElMessage.error(getApiErrorMessage(failure, '企业当前配置待核，暂不能保存'))
  }
}
watch(() => tenantQueryContext.generation, () => {
  clearTenantForms()
  ++creationAttempt
  createWaitRequest.value?.abort()
  createWaitRequest.value = null
  creating.value = false
  createDialogVisible.value = false
  pendingCreate.value = null
  ElMessageBox.close()
}, { flush: 'sync' })
onUnmounted(() => {
  clearTenantForms()
  ++creationAttempt
  createWaitRequest.value?.abort()
  createWaitRequest.value = null
  if (creationCredentialOwner !== null) ElMessageBox.close()
})

async function resetFilters() {
  filters.value = { keyword: '', status: 'all' }
  await searchTenantDirectory()
}

async function handleExportTenants(format: 'csv' | 'xlsx') {
  if (!canExportTenants.value || exportingTenants.value || tenantQueryContext.changing) return
  const request = new AbortController()
  exportController = request
  exportingTenants.value = true
  try {
    const exported = await exportTenants({
      keyword: appliedFilters.value.keyword, status: appliedFilters.value.status === 'all' ? undefined : appliedFilters.value.status,
      tenantCode: [...exportSelection.value], format
    }, request.signal)
    request.signal.throwIfAborted()
    if (!canExportTenants.value) return
    const fileName = await downloadFile({ ...exported, base64Encoded: true, signal: request.signal })
    ElMessage.success(`企业列表已导出：${fileName}`)
  } catch (error) {
    if (!request.signal.aborted) ElMessage.error(getApiErrorMessage(error, '企业列表导出失败'))
  } finally {
    exportingTenants.value = false
    exportController = undefined
  }
}


async function handleDeferredTenantAction(command: 'delete' | 'reset', row: TenantBasicInformation) {
  if (command === 'delete' ? !canDeleteTenantRow(row) : !canResetTenantRow(row)) {
    return
  }
  const generation = tenantQueryContext.generation
  if (!tenantUiCurrent(generation)) return
  selectedTenant.value = row
  const actionLabel = command === 'delete' ? '删除企业' : '数据重置'
  if (command === 'reset' && row.status !== 'disabled') {
    ElMessage.warning('企业禁用后才可数据重置')
    return
  }
  try {
    const password = await ElMessageBox.prompt('归档包使用 AES-256 加密，口令仅本次使用且不会保存。请输入至少 12 位归档口令。', `${actionLabel}：先生成归档包`, {
      inputType: 'password', inputPattern: /^.{12,128}$/, inputErrorMessage: '归档口令长度为 12-128 位', confirmButtonText: '生成并下载', cancelButtonText: '取消'
    })
    if (!tenantUiCurrent(generation)) return
    const archive = await createTenantArchive(row.tenantCode, password.value)
    if (!tenantUiCurrent(generation)) return
    await downloadFile({ ...archive, base64Encoded: true })
    if (!tenantUiCurrent(generation)) return
    await ElMessageBox.prompt(`已生成归档包 ${archive.fileName}（SHA-256：${archive.sha256}）。确认已下载后，请输入企业编码 ${row.tenantCode} 执行不可恢复的${actionLabel}。`, `${actionLabel}：二次确认`, {
      inputPattern: new RegExp(`^${row.tenantCode}$`), inputErrorMessage: '企业编码不匹配', confirmButtonText: `确认${actionLabel}`, cancelButtonText: '取消', type: 'warning'
    })
    if (!tenantUiCurrent(generation)) return
    const result = command === 'delete'
      ? await deleteTenant(row.tenantCode, archive.sha256)
      : await resetTenantData(row.tenantCode, archive.sha256)
    if (!tenantUiCurrent(generation)) return
    ElMessage.success(`${actionLabel}已执行，清理 ${result.removedRecordCount} 条记录`)
    await loadTenants()
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    ElMessage.error(error instanceof Error ? error.message : `${actionLabel}失败`)
  }
}

function accountingStandardText(value: string) {
  return value === 'small' ? '小企业会计准则' : '一般企业会计准则'
}

function carryForwardMethodText(value: string) {
  return value === 'balance_sheet' ? '表结法' : '账结法'
}

async function loadEnabledPeriod(tenantCode: string) {
  const sequence = prefillSequence
  const generation = tenantQueryContext.generation
  const current = () => sequence === prefillSequence && tenantUiCurrent(generation) && selectedTenant.value?.tenantCode === tenantCode && configDialogVisible.value
  if (!current()) return
  periodLoading.value = true
  enabledPeriodAdjustable.value = null
  enabledPeriodInfo.value = ''
  enabledPeriodRestriction.value = ''
  try {
    const year = enabledPeriodForm.value.year
    const result = await getEnabledAccountingPeriod(tenantCode, year)
    if (!current()) return
    if (result.tenantCode !== tenantCode || result.year !== year) throw new Error('启用期间查询结果归属不可核')
    enabledPeriodForm.value = { year: result.year, month: result.month }
    enabledPeriodInfo.value = `${result.periodCode}（${result.startDate} 至 ${result.endDate}）`
    enabledPeriodRestriction.value = result.restrictionReason || ''
    enabledPeriodAdjustable.value = result.adjustable === true
  } catch {
    if (current()) { enabledPeriodInfo.value = '启用期间加载失败'; enabledPeriodRestriction.value = '请稍后重试' }
  } finally {
    if (current()) periodLoading.value = false
  }
}
async function submitEnabledPeriod() {
  if (!selectedTenant.value || !canEditTenantConfig.value || !canViewTenantConfigRow(selectedTenant.value)
    || periodLoading.value || savingEnabledPeriod.value || enabledPeriodAdjustable.value !== true) return
  const tenantCode = selectedTenant.value.tenantCode
  const { year, month } = enabledPeriodForm.value
  const sequence = prefillSequence
  const generation = tenantQueryContext.generation
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const current = () => sequence === prefillSequence && tenantUiCurrent(generation)
    && selectedTenant.value?.tenantCode === tenantCode && configDialogVisible.value
    && loginInstance === window.localStorage.getItem('fms_login_instance')
  if (!current()) return
  if (!Number.isInteger(year) || year < 1000 || year > 9999 || !Number.isInteger(month) || month < 1 || month > 12) {
    ElMessage.error('启用期间须为1000至9999年之间的有效月份')
    return
  }
  const currentPeriod = () => current() && enabledPeriodForm.value.year === year && enabledPeriodForm.value.month === month
  savingEnabledPeriod.value = true
  try {
    const result = await updateEnabledAccountingPeriod({ tenantCode, year, month })
    if (!currentPeriod()) return
    if (result.tenantCode !== tenantCode || result.year !== year || result.month !== month || !result.periodId) {
      throw new Error('启用期间保存结果归属不可核')
    }
    enabledPeriodInfo.value = `${result.periodCode}（${result.startDate} 至 ${result.endDate}）`
    enabledPeriodRestriction.value = result.restrictionReason || ''
    enabledPeriodAdjustable.value = result.adjustable === true
    ElMessage.success('启用期间已保存')
  } catch (failure) {
    if (currentPeriod()) ElMessage.error(getApiErrorMessage(failure, '启用期间保存失败，请重试'))
  } finally {
    if (current()) savingEnabledPeriod.value = false
  }
}

async function submitCreateTenant() {
  if (creating.value || !canCreateTenant.value || !createDialogVisible.value) return
  const generation = tenantQueryContext.generation
  if (!tenantUiCurrent(generation)) return
  const attempt = ++creationAttempt
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const isSameAttempt = () => attempt === creationAttempt && tenantUiCurrent(generation)
    && window.localStorage.getItem('fms_login_instance') === loginInstance
  const isCurrent = () => isSameAttempt() && canCreateTenant.value && hasStoredPermission('tenant:create')
  const form = createForm.value
  let request = pendingCreate.value
  creating.value = true
  try {
    if (!request) {
      const valid = await createFormRef.value?.validate().catch(() => false)
      if (!valid || createForm.value !== form || !hasCurrentPackageSelection.value) return
      request = {
        tenantCode: form.tenantCode, tenantName: form.tenantName, shortName: form.shortName,
        accountingStandard: form.accountingStandard, bookStartFiscalYear: Number(form.bookStartFiscalYear),
        bookStartPeriod: form.bookStartPeriod, migrationMode: form.migrationMode, initializationPackage: form.initializationPackage,
        carryForwardMethod: form.carryForwardMethod, initializationMode: form.initializationMode,
        maxUserCount: form.maxUserCount, remark: form.remark
      }
    }
    if (!isCurrent() || !createDialogVisible.value) return
    const waiting = new AbortController()
    createWaitRequest.value = waiting
    const { tenant, initialAdminUsername, initialAdminPassword } = await createTenant(request, waiting.signal)
    if (createWaitRequest.value === waiting) createWaitRequest.value = null
    if (!isSameAttempt()) return
    if (!isCurrent()) {
      pendingCreate.value = request
      return
    }
    if (tenant.tenantCode !== request.tenantCode) {
      pendingCreate.value = request
      ElMessage.warning('企业创建响应与原请求不一致，请继续核对原请求')
      return
    }
    createDialogVisible.value = false
    pendingCreate.value = null
    if (initialAdminUsername && typeof initialAdminPassword === 'string' && initialAdminPassword.length > 0) {
      await showOneTimeTenantAdminCredential(attempt, initialAdminUsername, initialAdminPassword)
    } else {
      ElMessage.info('已确认企业创建成功。需要恢复初始管理员登录时，请按权限使用初始管理员密码重置。')
    }
    if (isCurrent()) void loadTenants()
  } catch (failure) {
    if (!isSameAttempt() || !request) return
    if (pendingCreate.value || !isAxiosError(failure) || !failure.response || failure.response.status >= 500) {
      pendingCreate.value = request
      // 停止等待只作用于浏览器，服务端仍可能提交；保留原输入供后续核对。
      if (isCurrent() && !createWaitRequest.value?.signal.aborted) {
        ElMessage.warning(getApiErrorMessage(failure, '企业创建结果暂不可核，请沿原请求继续核对'))
      }
    } else if (isCurrent()) {
      ElMessage.error(getApiErrorMessage(failure, '企业创建失败'))
    }
  } finally {
    if (attempt === creationAttempt) {
      createWaitRequest.value = null
      creating.value = false
    }
  }
}

async function showOneTimeTenantAdminCredential(attempt: number, username: string, password: string) {
  creationCredentialOwner = attempt
  try {
    await ElMessageBox.alert(`管理员账号：${username}\n初始密码：${password}\n\n请立即安全保存；关闭后系统不再显示。`, '企业创建成功', {
      confirmButtonText: '我已安全保存',
      closeOnClickModal: false,
      closeOnPressEscape: false,
      showClose: false
    })
  } catch {
    // 企业已经创建；弹框生命周期异常不得误报为创建失败或重复创建。
  } finally {
    if (creationCredentialOwner === attempt) creationCredentialOwner = null
  }
}

async function submitEditTenant() {
  const original = editOriginal.value
  const form = editFormRef.value
  if (!original || !form || savingEdit.value || editReloadMessage.value) return
  const current = () => editDialogVisible.value && editOriginal.value === original
    && selectedTenant.value?.tenantCode === original.tenantCode
    && tenantEditContextCurrent(original.generation, original.loginInstance)
  if (!current()) return

  const request = {
    tenantName: editForm.value.tenantName,
    shortName: editShortNameChanged.value ? editForm.value.shortName : original.shortName,
    maxUserCount: editForm.value.maxUserCount,
    remark: editRemarkChanged.value ? editForm.value.remark : original.remark,
    expectedConfigRevision: original.configRevision
  }
  const unknownResult = '暂时无法确认保存结果。请先留存本次输入，关闭后重新打开“编辑”核对当前资料。'
  savingEdit.value = true
  try {
    const valid = await form.validate().catch(() => false)
    if (!valid || !current()) return
    const saved = await updateTenant(original.tenantCode, request)
    if (!current()) return
    if (saved?.tenantCode !== original.tenantCode) {
      editReloadMessage.value = unknownResult
      return
    }
    editDialogVisible.value = false
    ElMessage.success('企业信息已保存')
    if (canViewTenantDetail.value) void loadTenants()
  } catch (failure) {
    if (!current()) return
    const status = isAxiosError(failure) ? failure.response?.status : undefined
    if (status === 409) {
      editReloadMessage.value = '企业资料已变更，本次修改尚未保存。请先留存本次输入，关闭后重新打开“编辑”读取最新资料，再决定需要修改的字段。'
    } else if (!status || status >= 500) {
      editReloadMessage.value = unknownResult
    } else {
      ElMessage.error(getApiErrorMessage(failure, '企业信息保存失败，请核对填写内容后重试'))
    }
  } finally {
    if (editOriginal.value === original) savingEdit.value = false
  }
}

async function submitTenantConfig() {
  const tenant = selectedTenant.value
  const revision = configRevision.value
  const generation = tenantQueryContext.generation
  const sequence = prefillSequence
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  if (!tenant || !revision || !loginInstance || savingConfig.value) return
  const current = () => configDialogVisible.value && prefillSequence === sequence
    && configRevision.value === revision && selectedTenant.value?.tenantCode === tenant.tenantCode
    && tenantUiCurrent(generation) && window.localStorage.getItem('fms_login_instance') === loginInstance
    && canEditTenantConfig.value && hasStoredPermission('tenant:config') && canViewTenantConfigRow(tenant)
  if (!current()) return
  const parameters = systemParameters.value
  const residual = parameters.DEFAULT_RESIDUAL_RATE
  if (!/^[1-9][0-9]*$/.test(parameters.MAX_VOUCHER_LINE) || BigInt(parameters.MAX_VOUCHER_LINE) < 2n
    || !['平均年限法', '工作量法', '双倍余额递减法', '年数总和法'].includes(parameters.DEFAULT_DEPR_METHOD)
    || !/^(0|[1-9][0-9]*)(\.[0-9]*[1-9])?$/.test(residual)
    || BigInt(residual.split('.')[0]) > 100n || residual.startsWith('100.')
    || (parameters.ALLOW_SAME_AUDITOR !== 0 && parameters.ALLOW_SAME_AUDITOR !== 1)) {
    ElMessage.error('请输入合法的系统参数')
    return
  }
  const modules = Object.fromEntries(moduleConfigRows.value.map((item) => [item.key, item.enabled]))
  const request = { modules, systemParameters: { ...parameters }, expectedConfigRevision: revision }
  savingConfig.value = true
  try {
    const saved = await updateTenantConfig(tenant.tenantCode, request)
    if (!current()) return
    if (saved?.tenantCode !== tenant.tenantCode) {
      ElMessage.warning('暂时无法确认保存结果，请重新打开配置核对当前资料')
      return
    }
    configDialogVisible.value = false
    ElMessage.success('模块配置已更新')
    if (canViewTenantDetail.value) void loadTenants()
  } catch (failure) {
    if (!current()) return
    const response = isAxiosError(failure) ? failure.response : undefined
    const status = response?.status
    if (status === 409 && String(response?.data?.code) === '1004') {
      // 可核实的关闭阻断应展示对象和处理入口，保留当前配置输入。
      ElMessage.warning(getApiErrorMessage(failure, '请处理模块关闭阻断项后重试'))
    } else if (status === 409) {
      ElMessage.warning('企业配置已变更。当前输入已保留，请先留存后重新打开配置读取最新资料。')
    } else if (!status || status >= 500) {
      ElMessage.warning('暂时无法确认保存结果，请先留存输入，再重新打开配置核对。')
    } else {
      ElMessage.error(getApiErrorMessage(failure, '模块配置保存失败，请核对填写内容后重试'))
    }
  } finally {
    savingConfig.value = false
  }
}


async function toggleTenant(row: TenantBasicInformation) {
  const { tenantCode, tenantId, status, tenantName } = row
  const nextStatus = status === 'enabled' ? 'disabled' : 'enabled'
  const actionText = nextStatus === 'enabled' ? '启用' : '停用'
  const generation = tenantQueryContext.generation
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const current = () => tenantUiCurrent(generation) && canChangeTenantStatusRow(row)
    && hasStoredPermission('tenant:status') && window.localStorage.getItem('fms_login_instance') === loginInstance
  if (!loginInstance || !current() || pendingTenantStatuses.value.has(tenantCode)) return
  pendingTenantStatuses.value.add(tenantCode)
  try {
    await ElMessageBox.confirm(`确认${actionText}企业「${tenantName}」？`, `${actionText}企业`, {
      confirmButtonText: actionText,
      cancelButtonText: '取消',
      type: 'warning'
    })
    if (!current()) return
    if (!directoryRows.value.some(item => item.tenantCode === tenantCode && item.tenantId === tenantId && item.status === status)) {
      ElMessage.warning('企业列表已变化，请核对当前状态后重新操作。')
      return
    }
    const saved = await updateTenantStatus(tenantCode, nextStatus)
    if (!current()) return
    if (saved?.tenantCode !== tenantCode || saved.status !== nextStatus) {
      ElMessage.warning('暂时无法确认企业状态，请刷新列表核对。')
      if (canViewTenantDetail.value) await loadTenants()
      return
    }
    ElMessage.success(`企业已${actionText}`)
    if (canViewTenantDetail.value) await loadTenants()
  } catch (error) {
    if (!current() || error === 'cancel' || error === 'close') return
    const responseStatus = isAxiosError(error) ? error.response?.status : undefined
    if (!responseStatus || responseStatus >= 500) {
      ElMessage.warning('暂时无法确认企业状态，请刷新列表核对后再操作。')
      if (canViewTenantDetail.value) await loadTenants()
    } else {
      ElMessage.error(getApiErrorMessage(error, '企业状态更新失败'))
    }
  } finally {
    pendingTenantStatuses.value.delete(tenantCode)
  }
}

onMounted(() => {
  void loadTenants()
})
</script>

<style scoped>
.header-actions {
  display: flex;
  gap: 8px;
}

.filter-bar {
  align-items: center;
  background: #ffffff;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  margin: 12px 0;
  padding: 12px 12px 0;
}

.status-select {
  width: 140px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  max-width: 320px;
}

.row-actions :deep(.el-button) {
  margin-left: 0;
}

.form-control {
  width: 100%;
}

.dialog-alert {
  margin-top: 12px;
}

.tag-gap {
  margin-right: 6px;
}

.status-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 6px;
}

.config-section {
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  margin-bottom: 14px;
  padding: 14px;
}

.config-section h3 {
  color: #1f2937;
  font-size: 16px;
  font-weight: 600;
  line-height: 24px;
  margin: 0 0 8px;
}

.inline-config-form {
  align-items: center;
  margin-top: 12px;
}

.small-number {
  width: 130px;
}

.month-select {
  width: 130px;
}

.system-params {
  margin-top: 12px;
}
</style>
