<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>本企信息</h2>
        <p>查看当前本企业的基本信息、模块和系统参数。</p>
      </div>
      <el-button :loading="loading" :disabled="tenantQueryContext.changing" @click="loadSummary"
        >刷新</el-button
      >
    </div>
    <el-alert v-if="error" type="error" show-icon :closable="false" :title="error" />
    <div v-loading="loading">
      <template v-if="summary">
        <el-card shadow="never">
          <template #header>基本信息</template>
          <el-descriptions :column="2" border>
            <el-descriptions-item label="企业编码">{{
              summary.basic.tenantCode
            }}</el-descriptions-item>
            <el-descriptions-item label="企业名称">{{
              summary.basic.tenantName
            }}</el-descriptions-item>
            <el-descriptions-item label="企业简称">{{
              summary.basic.shortName || '-'
            }}</el-descriptions-item>
            <el-descriptions-item label="状态">{{
              summary.basic.status === 'enabled' ? '启用' : '停用'
            }}</el-descriptions-item>
            <el-descriptions-item label="会计准则">{{ accountingStandard }}</el-descriptions-item>
            <el-descriptions-item label="结转方式">{{ carryForwardMethod }}</el-descriptions-item>
            <el-descriptions-item label="最大用户数">{{ capacity }}</el-descriptions-item>
            <el-descriptions-item label="创建时间">{{
              summary.basic.createTime
            }}</el-descriptions-item>
          </el-descriptions>
        </el-card>
        <el-card shadow="never">
          <template #header>模块</template>
          <el-table :data="moduleRows" border>
            <el-table-column prop="name" label="模块" min-width="180" />
            <el-table-column prop="status" label="当前状态" width="120" />
            <el-table-column prop="enabledAt" label="当前启用时间" min-width="230" />
          </el-table>
        </el-card>
        <el-card shadow="never">
          <template #header>系统参数</template>
          <el-descriptions :column="2" border>
            <el-descriptions-item label="允许同人制单与审核">{{
              sameAuditor
            }}</el-descriptions-item>
            <el-descriptions-item label="凭证分录行数上限">{{
              knownText(values?.systemParameters.maxVoucherLine)
            }}</el-descriptions-item>
            <el-descriptions-item label="默认折旧方法">{{
              knownText(values?.systemParameters.defaultDeprMethod)
            }}</el-descriptions-item>
            <el-descriptions-item label="默认残值率">{{ residualRate }}</el-descriptions-item>
          </el-descriptions>
        </el-card>
        <el-card v-if="canViewInitializationResults" shadow="never">
          <template #header>初始化结果</template>
          <el-button :loading="initializationLoading" :disabled="tenantQueryContext.changing" @click="loadInitializationResults">
            查看初始化结果
          </el-button>
          <el-alert v-if="initializationError" type="error" :title="initializationError" :closable="false" />
          <template v-if="initializationResults">
            <p>基础初始化：{{ tenantInitializationStatus(initializationResults.initialized) }}</p>
            <el-table :data="initializationRows" border>
              <el-table-column prop="name" label="组件" min-width="180" />
              <el-table-column prop="state" label="状态" width="110" />
              <el-table-column prop="count" label="数量" min-width="100" />
              <el-table-column prop="versions" label="来源版本" min-width="180" />
              <el-table-column prop="failure" label="失败原因" min-width="160" />
              <el-table-column v-if="hasInitializationRetryTargets" label="操作" width="125">
                <template #default="{ row }">
                  <el-button
                    v-if="retryTargetFor(row.code)"
                    :disabled="initializationRetryBusy || Boolean(pendingInitializationRetry)
                      || initializationRetryStorageBlocked || tenantQueryContext.changing"
                    :aria-label="'重试' + row.name"
                    @click="runInitializationRetry('submit', row.code)"
                  >重试</el-button>
                </template>
              </el-table-column>
            </el-table>
          </template>
        </el-card>
      </template>
      <el-empty v-else-if="!loading && !error" description="暂无可显示的本企信息" />
    </div>
    <el-card
      v-if="initializationRetryScope && (pendingInitializationRetry || initializationRetryMessage)"
      shadow="never"
      :aria-busy="initializationRetryBusy"
    >
      <template #header>失败项重试</template>
      <p v-if="pendingInitializationRetry">原请求编号 {{ pendingInitializationRetry.requestKey }}</p>
      <el-button
        v-if="pendingInitializationRetry"
        :loading="initializationRetryBusy"
        :disabled="tenantQueryContext.changing"
        @click="runInitializationRetry('lookup')"
      >查询原请求结果</el-button>
      <el-button
        v-if="pendingInitializationRetry && 'componentCode' in pendingInitializationRetry"
        :disabled="initializationRetryBusy || tenantQueryContext.changing"
        @click="runInitializationRetry('resume')"
      >继续原重试</el-button>
      <p v-if="initializationRetryMessage" role="status">{{ initializationRetryMessage }}</p>
    </el-card>
    <el-card v-if="manualInitializationScope" shadow="never" :aria-busy="manualInitializationBusy">
      <template #header>补初始化</template>
      <el-button v-if="!manualInitializationOpen" @click="manualInitializationOpen = true">补初始化</el-button>
      <div v-else class="page-stack">
        <el-checkbox-group
          :model-value="manualInitializationSelection"
          :disabled="manualInitializationBusy || Boolean(pendingManualInitialization)"
          aria-label="补初始化项目"
          class="initialization-options"
          @update:model-value="changeManualInitializationSelection"
        >
          <el-checkbox
            v-for="option in MANUAL_INITIALIZATION_OPTIONS"
            :key="option.code"
            :value="option.code"
            :disabled="option.required || (option.code === 'VOUCHER_AUXILIARY_MAPPINGS' && !auxiliaryInitializationSelected)"
          >{{ option.name }}{{ option.required ? '（必选）' : '' }}</el-checkbox>
        </el-checkbox-group>
        <p v-if="!auxiliaryInitializationSelected">未选择预置辅助核算维度，本次跳过辅助核算映射。</p>
        <p v-if="pendingManualInitialization">原请求编号 {{ pendingManualInitialization.requestKey }}</p>
        <el-space wrap>
          <el-button
            v-if="pendingManualInitialization"
            :loading="manualInitializationBusy"
            @click="runManualInitialization('lookup')"
          >查询原请求结果</el-button>
          <el-button
            v-if="pendingManualInitialization"
            :loading="manualInitializationBusy"
            :disabled="!manualInitializationWritable || manualInitializationStorageBlocked"
            @click="runManualInitialization('resume')"
          >续办原请求</el-button>
          <el-button
            v-if="!pendingManualInitialization"
            type="primary"
            :loading="manualInitializationBusy"
            :disabled="!manualInitializationWritable || manualInitializationStorageBlocked"
            @click="runManualInitialization('submit')"
          >提交补初始化</el-button>
        </el-space>
        <p v-if="manualInitializationMessage" role="status">{{ manualInitializationMessage }}</p>
        <p v-else-if="!manualInitializationWritable && !pendingManualInitialization">当前企业状态不允许补初始化。</p>
        <el-table v-if="manualInitializationRows.length" :data="manualInitializationRows" border aria-label="原请求处理结果">
          <el-table-column prop="name" label="项目" min-width="170" />
          <el-table-column prop="state" label="原请求结果" min-width="110" />
          <el-table-column prop="count" label="数量" min-width="90" />
          <el-table-column prop="failure" label="失败原因" min-width="150" />
        </el-table>
      </div>
    </el-card>
    <el-card v-if="themeAccess" shadow="never" :aria-busy="themeChecking || themeBusy">
      <template #header>界面主题</template>
      <div class="theme-settings">
        <div>
          <p>当前企业主题：{{ themeAppearance ? themeName(themeAppearance.themeId) : '待核实' }}</p>
          <p v-if="themeAppearance?.fallbackReason">现有主题配置无法使用，默认主题为标准蓝。</p>
          <p v-if="themeReadFailed">当前企业主题暂未核实，请刷新重试。</p>
        </div>
        <template v-if="themeAccess === 'EDIT'">
          <p>此设置影响本企业界面。选择时仅更新下方预览。</p>
          <el-radio-group
            class="theme-options"
            :model-value="chosenTheme"
            :disabled="themeBusy || Boolean(pendingTheme)"
            aria-label="界面主题候选"
            @change="chooseTheme"
          >
            <el-radio v-for="option in THEME_OPTIONS" :key="option.id" :value="option.id" class="theme-option" border>
              <span class="theme-option-label">
                <span class="theme-option-swatch" :style="{ backgroundColor: option.primary }" aria-hidden="true" />
                {{ option.name }}
              </span>
            </el-radio>
          </el-radio-group>
          <div v-if="previewTheme" class="theme-preview" :style="{
            '--theme-preview-color': previewTheme.primary,
            '--theme-preview-fill': previewTheme.fill
          }">
            <span>局部预览</span>
            <span class="theme-preview-button">主按钮</span>
            <span class="theme-preview-selection">选中行</span>
          </div>
          <p v-if="themeDisabledReason" id="theme-save-reason" role="status">{{ themeDisabledReason }}</p>
          <el-space wrap>
            <el-button
              id="theme-save-button"
              type="primary"
              :aria-disabled="themeSaveBlocked"
              :aria-describedby="themeDisabledReason ? 'theme-save-reason' : undefined"
              @click="runThemeAction('save')"
            >{{ pendingTheme ? '重试原保存' : '保存' }}</el-button>
            <el-button
              :aria-disabled="themeSaveBlocked || Boolean(pendingTheme)"
              :aria-describedby="themeDisabledReason ? 'theme-save-reason' : undefined"
              @click="runThemeAction('restore')"
            >恢复默认</el-button>
            <el-button
              v-if="pendingTheme"
              id="theme-lookup-button"
              :aria-disabled="themeChecking || themeBusy"
              @click="runThemeAction('lookup')"
            >查询原保存结果</el-button>
            <el-button
              v-if="themeDraftStale && !pendingTheme"
              :aria-disabled="themeChecking || themeBusy || themeReadFailed"
              @click="confirmThemeChoice"
            >按当前主题重新确认</el-button>
            <el-button
              :aria-disabled="themeBusy || Boolean(pendingTheme) || !themeDraft"
              @click="cancelThemeChoice"
            >取消选择</el-button>
          </el-space>
        </template>
        <p v-if="themeMessage" role="status">{{ themeMessage }}</p>
      </div>
    </el-card>
  </section>
</template>

<script setup lang="ts">
import { isAxiosError } from 'axios'
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRoute } from 'vue-router'
import {
  getApiErrorMessage,
  getCurrentUser,
  getTenantInitializationResults,
  getTenantInitializationRetryOperation,
  getTenantManualInitializationOperation,
  getTenantSelfSummary,
  getTenantTheme,
  getTenantThemeOperation,
  saveTenantTheme,
  submitTenantInitializationRetry,
  submitTenantManualInitialization,
  type TenantInitializationComponent,
  type TenantInitializationRetryRequest,
  type TenantManualInitializationComponent,
  type TenantManualInitializationRequest,
  type TenantManualInitializationResult,
  type TenantModuleCode,
  type TenantInitializationResults,
  type TenantSelfSummary,
  type TenantSourceFact,
  type TenantThemeAppearance,
  type TenantThemeChange,
  type TenantThemeOperation
} from '../api/p1'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { refreshTenantQueryContext, tenantQueryContext } from '../utils/tenant-query-context'
import { refreshTenantTheme } from '../utils/tenant-theme'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantInitializationRows, tenantInitializationStatus } from '../utils/tenant-initialization-results'
import {
  clearPendingThemeOperation, readPendingThemeOperation, rememberPendingThemeOperation, sameThemeSession, type ThemeSession
} from '../utils/tenant-theme-operation'

const route = useRoute()
const summary = ref<TenantSelfSummary | null>(null)
const loading = ref(false)
const error = ref('')
const initializationResults = ref<TenantInitializationResults | null>(null)
const initializationLoading = ref(false)
const initializationError = ref('')
let initializationRequest: AbortController | undefined
const canViewInitializationResults = computed(() => {
  void tenantQueryContext.generation
  return summary.value?.basic.status === 'enabled' && hasStoredPermission('tenant:initialize_view')
})
const initializationRows = computed(() => tenantInitializationRows(initializationResults.value))
const MANUAL_INITIALIZATION_ACTION = 'tenant:initialize_manual'
const INITIALIZATION_RETRY_ACTION = 'tenant:initialize_retry'
const initializationRetryScope = ref<string | null>(null)
const pendingInitializationRetry = ref<TenantInitializationRetryRequest | { requestKey: string } | null>(null)
const initializationRetryBusy = ref(false)
const initializationRetryStorageBlocked = ref(false)
const initializationRetryMessage = ref('')
let initializationRetryCommand: AbortController | undefined
const hasInitializationRetryTargets = computed(() => Boolean(initializationRetryScope.value
  && initializationRows.value.some(row => retryTargetFor(row.code))))
const MANUAL_INITIALIZATION_OPTIONS: readonly {
  code: TenantManualInitializationComponent; name: string; required?: true
}[] = [
  { code: 'ACCOUNTING_SUBJECTS', name: '预置会计科目（含企业科目年度版本）', required: true },
  { code: 'ACCOUNTING_PERIODS', name: '会计期间', required: true },
  { code: 'REPORT_TEMPLATES', name: '基础报表模板', required: true },
  { code: 'REPORT_GENERATION_RULES', name: '报表生成规则', required: true },
  { code: 'AUXILIARY_TYPES', name: '预置辅助核算维度' },
  { code: 'VOUCHER_RULES', name: '会计规则企业副本' },
  { code: 'VOUCHER_SUBJECT_MAPPINGS', name: '科目映射企业副本' },
  { code: 'VOUCHER_AUXILIARY_MAPPINGS', name: '辅助核算映射企业副本' },
  { code: 'BUSINESS_VOUCHER_TEMPLATES', name: '业务生成凭证模板企业副本' },
  { code: 'CARRY_FORWARD_RULES', name: '期末结转规则' },
  { code: 'ASSET_CATEGORIES', name: '预置资产分类' },
  { code: 'PRINT_TEMPLATES', name: '基线打印模板' }
]
const DEFAULT_MANUAL_INITIALIZATION_SELECTION = MANUAL_INITIALIZATION_OPTIONS.map(option => option.code)
const manualInitializationScope = ref<string | null>(null)
const manualInitializationOpen = ref(false)
const manualInitializationSelection = ref([...DEFAULT_MANUAL_INITIALIZATION_SELECTION])
const pendingManualInitialization = ref<TenantManualInitializationRequest | null>(null)
const manualInitializationResult = ref<TenantManualInitializationResult | null>(null)
const manualInitializationBusy = ref(false)
const manualInitializationStorageBlocked = ref(false)
const manualInitializationMessage = ref('')
let manualInitializationCommand: AbortController | undefined
const auxiliaryInitializationSelected = computed(() => manualInitializationSelection.value.includes('AUXILIARY_TYPES'))
const manualInitializationWritable = computed(() => !tenantQueryContext.changing && summary.value?.basic.status === 'enabled')
const manualInitializationRows = computed(() => {
  const components = manualInitializationResult.value?.components
  if (!components) return []
  const states = { SUCCEEDED: '已完成', FAILED: '失败', NOT_STARTED: '未执行', UNKNOWN: '待核' }
  const failures = { INIT_FAILED: '初始化执行失败', SOURCE_CONFLICT: '来源冲突', PRECONDITION_FAILED: '未满足执行条件' }
  return MANUAL_INITIALIZATION_OPTIONS.flatMap(({ code, name }) => {
    const item = components[code]
    return item ? [{
      name, state: states[item.state] ?? '待核', count: item.objectCount ?? '-',
      failure: item.failure ? failures[item.failure] ?? '-' : '-'
    }] : []
  })
})
let requestSequence = 0
let controller: AbortController | undefined
let mounted = true
const values = computed(() =>
  summary.value?.configuration.state === 'KNOWN' ? summary.value.configuration.value : null
)
function knownText<T>(fact?: TenantSourceFact<T>) {
  return fact?.state === 'KNOWN' ? String(fact.value) : '待核'
}
const accountingStandard = computed(() =>
  values.value?.accountingStandard.state === 'KNOWN'
    ? values.value.accountingStandard.value === 'small'
      ? '小企业会计准则'
      : '一般企业会计准则'
    : '待核'
)
const carryForwardMethod = computed(() =>
  values.value?.carryForwardMethod.state === 'KNOWN'
    ? values.value.carryForwardMethod.value === 'balance_sheet'
      ? '表结法'
      : '账结法'
    : '待核'
)
const capacity = computed(() =>
  values.value?.maxUserCount.state === 'KNOWN'
    ? values.value.maxUserCount.value.value === '0'
      ? '不限'
      : values.value.maxUserCount.value.value
    : '待核'
)
const sameAuditor = computed(() =>
  values.value?.systemParameters.allowSameAuditor.state === 'KNOWN'
    ? values.value.systemParameters.allowSameAuditor.value === 1
      ? '允许'
      : '不允许'
    : '待核'
)
const residualRate = computed(() =>
  values.value?.systemParameters.defaultResidualRate.state === 'KNOWN'
    ? values.value.systemParameters.defaultResidualRate.value + '%'
    : '待核'
)
const moduleNames: Record<TenantModuleCode, string> = {
  generalLedger: '总账管理',
  financialReport: '财务报表',
  fixedAsset: '固定资产',
  funds: '资金管理',
  auxiliary: '辅助核算',
  printTemplate: '打印模板',
  notification: '消息通知',
  auditLog: '审计日志',
  crossTenantAuth: '跨企业授权',
  wecom: '企业微信登录',
  externalIntegration: '外部系统接入'
}
const moduleRows = computed(() =>
  (Object.entries(moduleNames) as [TenantModuleCode, string][]).map(([code, name]) => {
    const modules = values.value?.modules
    const enabled = modules?.state === 'KNOWN' ? modules.value.modules[code] : null
    const times = values.value?.moduleEnabledAt
    const time = times?.state === 'KNOWN' ? times.value.current[code] : undefined
    return {
      name,
      status: enabled === null ? '待核' : enabled ? '启用' : '停用',
      enabledAt: enabled === true ? knownText(time) : enabled === false ? '-' : '待核'
    }
  })
)

const THEME_OPTIONS = [
  { id: 'BLUE', name: '标准蓝', primary: '#1D4ED8', fill: '#EFF6FF' },
  { id: 'TEAL', name: '青绿', primary: '#0F766E', fill: '#F0FDFA' },
  { id: 'VIOLET', name: '靛紫', primary: '#6D28D9', fill: '#F5F3FF' }
] as const
const THEME_DEFINITION_VERSION = 'THEME_SET_1'
const THEME_EDIT_ACTION = 'tenant:theme_edit'

const themeSession = ref<ThemeSession | null>(null)
const themeAccess = ref<'READ' | 'EDIT' | null>(null)
const themeWritable = ref(false)
const themeAppearance = ref<TenantThemeAppearance | null>(null)
const themeDraft = ref<Pick<TenantThemeChange, 'themeId' | 'expectedRevision'> | null>(null)
const pendingTheme = ref<TenantThemeChange | null>(null)
const themeChecking = ref(false)
const themeBusy = ref(false)
const themeReadFailed = ref(false)
const themeMessage = ref('')
let themeReadSequence = 0
let themeCommand: AbortController | undefined

function themeName(id: unknown) {
  return THEME_OPTIONS.find(option => option.id === id)?.name ?? '待核实'
}

const chosenTheme = computed(() => themeDraft.value?.themeId ?? themeAppearance.value?.themeId)
const previewTheme = computed(() => THEME_OPTIONS.find(option => option.id === chosenTheme.value))
const themeDraftStale = computed(() => Boolean(themeDraft.value && themeAppearance.value
  && themeDraft.value.expectedRevision !== themeAppearance.value.revision))
const themeDisabledReason = computed(() => {
  if (themeBusy.value) return '正在核实保存结果，请稍候。'
  if (themeChecking.value) return '正在核实当前主题和操作权限。'
  if (!themeWritable.value) return '当前企业状态不允许保存界面主题。'
  if (pendingTheme.value) return '原保存结果尚未核实。可以查询，或按原选择重试。'
  if (!themeAppearance.value || themeReadFailed.value) return '请先刷新并核实当前主题。'
  if (themeDraftStale.value) return '当前企业主题已变更，请核对后重新确认选择。'
  return ''
})
const themeSaveBlocked = computed(() => themeChecking.value || themeBusy.value || !themeWritable.value
  || (!pendingTheme.value && (!themeAppearance.value || themeReadFailed.value || themeDraftStale.value)))

function readThemeSession(): ThemeSession | null {
  const storage = window.localStorage
  const tenantCode = storage.getItem('fms_tenant')
  const instance = storage.getItem('fms_login_instance')
  if (!tenantCode || tenantCode === 'system' || !instance || !storage.getItem('fms_token')
      || storage.getItem(CROSS_SESSION_STORAGE_KEY) !== null
      || storage.getItem('fms_force_change_password') === 'true') return null
  return { tenantCode, instance, source: storage.getItem('fms_auth_source') }
}

function resetThemeSession(session: ThemeSession | null) {
  if (sameThemeSession(themeSession.value, session)) return
  themeSession.value = session
  themeAccess.value = null
  themeWritable.value = false
  themeAppearance.value = null
  themeChecking.value = false
  themeReadFailed.value = false
  themeMessage.value = ''
  pendingTheme.value = session ? readPendingThemeOperation(session) : null
  themeDraft.value = pendingTheme.value
}

function keepThemeRequest(session: ThemeSession, request: TenantThemeChange | null) {
  if (request) rememberPendingThemeOperation(session, request)
  else clearPendingThemeOperation()
  pendingTheme.value = request
}

function chooseTheme(value: unknown) {
  if (themeBusy.value || pendingTheme.value || !themeAppearance.value) return
  const option = THEME_OPTIONS.find(item => item.id === value)
  if (!option) return
  themeDraft.value = {
    themeId: option.id,
    expectedRevision: themeDraft.value?.expectedRevision ?? themeAppearance.value.revision
  }
  themeMessage.value = ''
}

function cancelThemeChoice() {
  if (themeBusy.value || pendingTheme.value) return
  themeDraft.value = null
  themeMessage.value = ''
}

function confirmThemeChoice() {
  if (themeChecking.value || themeBusy.value || themeReadFailed.value || pendingTheme.value
      || !themeDraft.value || !themeAppearance.value) return
  themeDraft.value = { themeId: themeDraft.value.themeId, expectedRevision: themeAppearance.value.revision }
  themeMessage.value = ''
}

function verifiedThemeAccess(me: Awaited<ReturnType<typeof getCurrentUser>>, tenantCode: string) {
  if (me?.user?.tenantCode !== tenantCode || !Array.isArray(me.permissions)) return null
  return me.permissions.includes(THEME_EDIT_ACTION) ? 'EDIT' : 'READ'
}

async function readThemeAppearance(tenantCode: string, signal: AbortSignal, current: () => boolean) {
  const sequence = ++themeReadSequence
  const fresh = () => current() && sequence === themeReadSequence
  try {
    const appearance = await getTenantTheme(tenantCode, signal)
    if (!fresh()) return
    if (appearance?.definitionVersion !== THEME_DEFINITION_VERSION
        || !THEME_OPTIONS.some(option => option.id === appearance.themeId)
        || typeof appearance.revision !== 'string' || !appearance.revision) {
      themeAppearance.value = null
      themeReadFailed.value = true
      return
    }
    themeAppearance.value = appearance
    themeReadFailed.value = false
  } catch (failure) {
    if (!fresh()) return
    themeReadFailed.value = true
    const status = isAxiosError(failure) ? failure.response?.status : undefined
    if (status === 401 || status === 403) themeAccess.value = null
  }
}

async function loadEnterpriseActions(session: ThemeSession, signal: AbortSignal, current: () => boolean) {
  try {
    const me = await getCurrentUser(signal)
    if (!current()) return
    setManualInitializationScope(manualInitializationScopeFor(me, session))
    setInitializationRetryScope(initializationRetryScopeFor(me, session))
    themeAccess.value = verifiedThemeAccess(me, session.tenantCode)
    if (themeAccess.value && themeWritable.value) {
      await readThemeAppearance(session.tenantCode, signal, current)
    } else {
      themeAppearance.value = null
      themeReadFailed.value = false
    }
  } catch {
    if (current()) {
      setManualInitializationScope(null)
      setInitializationRetryScope(null)
      themeAccess.value = null
    }
  } finally {
    if (current()) themeChecking.value = false
  }
}

function manualInitializationScopeFor(me: Awaited<ReturnType<typeof getCurrentUser>>, session: ThemeSession) {
  return initializationScopeFor(me, session, MANUAL_INITIALIZATION_ACTION, 'fms_manual_initialization')
}

function initializationRetryScopeFor(me: Awaited<ReturnType<typeof getCurrentUser>>, session: ThemeSession) {
  return initializationScopeFor(me, session, INITIALIZATION_RETRY_ACTION, 'fms_initialization_retry')
}

function initializationScopeFor(me: Awaited<ReturnType<typeof getCurrentUser>>, session: ThemeSession,
    action: string, storagePrefix: string) {
  if (me?.user?.tenantCode !== session.tenantCode || me.user.userId == null || !Array.isArray(me.permissions)
      || !me.permissions.includes(action)) return null
  // 两个动作独立核权，原键只供本次登录的本企发起成员回查。
  return `${storagePrefix}:${JSON.stringify([session.tenantCode, session.instance, session.source, me.user.userId])}`
}

function retryTargetFor(code: TenantInitializationComponent) {
  const item = initializationResults.value?.components[code]
  const target = item?.retryTarget
  return item?.state === 'FAILED' && target?.componentCode === code
    && /^[1-9][0-9]{0,18}$/.test(target.expectedResultSeq) ? target : null
}

function stopInitializationRetryCommand() {
  initializationRetryCommand?.abort()
  initializationRetryCommand = undefined
  initializationRetryBusy.value = false
}

function setInitializationRetryScope(scope: string | null) {
  if (scope === initializationRetryScope.value) return
  stopInitializationRetryCommand()
  initializationRetryScope.value = scope
  pendingInitializationRetry.value = null
  initializationRetryStorageBlocked.value = false
  initializationRetryMessage.value = ''
  if (!scope) return
  try {
    const saved = window.sessionStorage.getItem(scope)
    if (saved === null) return
    // 旧页面只保存了请求键，这类历史记录仍可查询。
    const original = saved.startsWith('{') ? JSON.parse(saved) as Partial<TenantInitializationRetryRequest> : null
    const key = original ? original.requestKey : saved
    if (typeof key !== 'string') throw new Error('缺少原请求编号')
    if (!/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(key)) throw new Error('原请求编号格式无效')
    if (original) {
      const { componentCode, expectedResultSeq } = original
      if (typeof componentCode !== 'string' || typeof expectedResultSeq !== 'string'
          || !/^[1-9][0-9]{0,18}$/.test(expectedResultSeq)) throw new Error('无有效原重试目标')
      pendingInitializationRetry.value = { requestKey: key, componentCode, expectedResultSeq }
    } else {
      pendingInitializationRetry.value = { requestKey: key }
    }
    initializationRetryMessage.value = '请查询原重试请求结果。'
  } catch {
    initializationRetryStorageBlocked.value = true
    initializationRetryMessage.value = '暂时无法读取本次登录的重试记录。请恢复浏览器会话存储后刷新页面。'
  }
}

async function runInitializationRetry(action: 'submit' | 'lookup' | 'resume', component?: TenantInitializationComponent) {
  const session = readThemeSession()
  const scope = initializationRetryScope.value
  const original = pendingInitializationRetry.value
  const originalRequest = original && 'componentCode' in original ? original : null
  const target = component === undefined ? null : retryTargetFor(component)
  if (!session || !scope || initializationRetryBusy.value || tenantQueryContext.changing) return
  if (action === 'submit' && (original || !target || initializationRetryStorageBlocked.value)) return
  if (action !== 'submit' && !original) return
  if (action === 'resume' && !originalRequest) return

  const command = new AbortController()
  const { signal } = command
  const generation = tenantQueryContext.generation
  const permissions = window.localStorage.getItem('fms_permissions')
  initializationRetryCommand = command
  initializationRetryBusy.value = true
  initializationRetryMessage.value = ''
  // 会话、企业或权限变化后，旧结果不能显示到当前页面，也不能清除旧成员的原请求。
  const current = () => mounted && initializationRetryCommand === command && !signal.aborted
    && !tenantQueryContext.changing && generation === tenantQueryContext.generation
    && sameThemeSession(session, readThemeSession()) && scope === initializationRetryScope.value
    && permissions === window.localStorage.getItem('fms_permissions')
  try {
    const me = await getCurrentUser(signal)
    if (!current()) return
    if (initializationRetryScopeFor(me, session) !== scope) {
      setInitializationRetryScope(null)
      return
    }
    let key = original?.requestKey
    let request = originalRequest
    if (action === 'submit' && target) {
      // 先保留服务端给出的组件、失败序号和原键，恢复时仍提交这一份请求。
      if (summary.value?.basic.tenantCode !== session.tenantCode
          || target.expectedResultSeq !== retryTargetFor(target.componentCode)?.expectedResultSeq) return
      try {
        key = createOperationUuid()
        request = { ...target, requestKey: key }
        window.sessionStorage.setItem(scope, JSON.stringify(request))
        pendingInitializationRetry.value = request
      } catch {
        initializationRetryMessage.value = '无法保留请求编号，重试未发出。请核对浏览器会话存储。'
        return
      }
    }
    if (!key) return
    const receipt = action === 'lookup'
      ? await getTenantInitializationRetryOperation(session.tenantCode, key, signal)
      : request && await submitTenantInitializationRetry(session.tenantCode, request, signal)
    const components = Object.values(receipt?.components ?? {})
    if (!current()) return
    if (receipt?.requestKey !== key || receipt?.action !== 'RETRY'
        || (receipt.status !== 'SUCCEEDED' && receipt.status !== 'FAILED')
        || components.length !== 1 || components[0]?.state !== receipt.status
        || (request && !Object.hasOwn(receipt.components, request.componentCode))) {
      initializationRetryMessage.value = '原请求结果尚未核实，请稍后查询原请求结果。'
      return
    }
    initializationRetryMessage.value = receipt.status === 'SUCCEEDED' ? '原重试请求已完成。' : '原重试请求已失败。'
    try {
      window.sessionStorage.removeItem(scope)
      pendingInitializationRetry.value = null
    } catch {
      initializationRetryMessage.value += ' 原请求记录暂无法清除。'
    }
    if (canViewInitializationResults.value) {
      clearInitializationResults()
      void loadInitializationResults()
    }
  } catch (failure) {
    if (!current()) return
    const status = isAxiosError(failure) ? failure.response?.status : undefined
    initializationRetryMessage.value = pendingInitializationRetry.value
      ? getApiErrorMessage(failure, '暂时无法确认原重试结果，请查询原请求结果。')
      : '暂时无法核实当前重试权限。'
    if (status === 409 && canViewInitializationResults.value) {
      clearInitializationResults()
      void loadInitializationResults()
    }
    if (status === 401 || status === 403) void loadSummary()
  } finally {
    if (initializationRetryCommand === command) stopInitializationRetryCommand()
  }
}

function normalizeManualInitializationSelection(values: readonly unknown[]) {
  // 年度版本由科目派生，未选辅助维度时不能提交辅助映射。
  return MANUAL_INITIALIZATION_OPTIONS.filter(({ code, required }) => required
    || (values.includes(code) && (code !== 'VOUCHER_AUXILIARY_MAPPINGS' || values.includes('AUXILIARY_TYPES'))))
    .map(option => option.code)
}

function changeManualInitializationSelection(values: readonly unknown[]) {
  if (!manualInitializationBusy.value && !pendingManualInitialization.value) {
    manualInitializationSelection.value = normalizeManualInitializationSelection(values)
  }
}

function stopManualInitializationCommand() {
  manualInitializationCommand?.abort()
  manualInitializationCommand = undefined
  manualInitializationBusy.value = false
}

function setManualInitializationScope(scope: string | null) {
  if (scope === manualInitializationScope.value) return
  stopManualInitializationCommand()
  manualInitializationScope.value = scope
  pendingManualInitialization.value = null
  manualInitializationResult.value = null
  manualInitializationSelection.value = [...DEFAULT_MANUAL_INITIALIZATION_SELECTION]
  manualInitializationOpen.value = false
  manualInitializationStorageBlocked.value = false
  manualInitializationMessage.value = ''
  if (!scope) return

  try {
    const saved = window.sessionStorage.getItem(scope)
    if (saved === null) return
    const original = JSON.parse(saved) as Partial<TenantManualInitializationRequest> | null
    if (!original || typeof original.requestKey !== 'string'
        || !/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(original.requestKey)
        || !Array.isArray(original.selectedComponents)) throw new Error('无有效原请求')
    const selectedComponents = normalizeManualInitializationSelection(original.selectedComponents)
    if (selectedComponents.length !== original.selectedComponents.length
        || !selectedComponents.every((code, index) => code === original.selectedComponents?.[index])) {
      throw new Error('无有效原请求选择')
    }
    pendingManualInitialization.value = { requestKey: original.requestKey, selectedComponents }
    manualInitializationSelection.value = selectedComponents
    manualInitializationMessage.value = '原请求结果尚未核实，请查询原请求结果。'
  } catch {
    manualInitializationStorageBlocked.value = true
    manualInitializationMessage.value = '暂时无法读取本次登录的请求记录。请恢复浏览器会话存储后刷新页面。'
  }
  manualInitializationOpen.value = true
}

function clearPendingManualInitialization(scope: string) {
  try {
    window.sessionStorage.removeItem(scope)
    pendingManualInitialization.value = null
  } catch {
    manualInitializationMessage.value += ' 原请求记录暂无法清除，请稍后查询。'
  }
}

async function runManualInitialization(action: 'submit' | 'lookup' | 'resume') {
  const session = readThemeSession()
  const scope = manualInitializationScope.value
  const original = pendingManualInitialization.value
  if (!session || !scope || manualInitializationBusy.value || tenantQueryContext.changing) return
  if (action === 'submit' ? original : !original) return
  if (action !== 'lookup' && (!manualInitializationWritable.value || manualInitializationStorageBlocked.value)) return

  const command = new AbortController()
  const { signal } = command
  const generation = tenantQueryContext.generation
  const permissions = window.localStorage.getItem('fms_permissions')
  manualInitializationCommand = command
  manualInitializationBusy.value = true
  manualInitializationMessage.value = ''
  manualInitializationResult.value = null
  // 切换会话、页面或权限后，旧响应不得显示到新范围，也不能解除该成员的原键保护。
  const current = () => mounted && manualInitializationCommand === command && !signal.aborted
    && !tenantQueryContext.changing && generation === tenantQueryContext.generation
    && sameThemeSession(session, readThemeSession()) && scope === manualInitializationScope.value
    && permissions === window.localStorage.getItem('fms_permissions')
  let sent = false
  try {
    const me = await getCurrentUser(signal)
    if (!current()) return
    if (manualInitializationScopeFor(me, session) !== scope) {
      setManualInitializationScope(null)
      return
    }
    if (action !== 'lookup' && (!manualInitializationWritable.value || summary.value?.basic.tenantCode !== session.tenantCode)) return
    let request = original
    if (!request) {
      try {
        request = {
          requestKey: createOperationUuid(),
          selectedComponents: normalizeManualInitializationSelection(manualInitializationSelection.value)
        }
        // 先保存原键和选择，避免中断或刷新后把未核实的提交当作新操作。
        window.sessionStorage.setItem(scope, JSON.stringify(request))
        pendingManualInitialization.value = request
      } catch {
        manualInitializationMessage.value = '无法准备并保留原请求，提交未发出。请核对浏览器会话存储后重试。'
        return
      }
    }
    sent = action !== 'lookup'
    const receipt = sent
      ? await submitTenantManualInitialization(session.tenantCode, request, signal)
      : await getTenantManualInitializationOperation(session.tenantCode, request.requestKey, signal)
    if (!current()) return
    if (receipt?.requestKey !== request.requestKey || receipt.action !== 'MANUAL'
        || (receipt.status !== 'SUCCEEDED' && receipt.status !== 'FAILED')
        || !receipt.components || typeof receipt.components !== 'object' || Array.isArray(receipt.components)) {
      manualInitializationMessage.value = '原请求结果尚未核实，请稍后查询原请求结果。'
      return
    }
    manualInitializationResult.value = receipt
    manualInitializationMessage.value = receipt.status === 'SUCCEEDED' ? '原补初始化请求已完成。' : '原补初始化请求已失败。'
    clearPendingManualInitialization(scope)
    if (canViewInitializationResults.value) {
      clearInitializationResults()
      void loadInitializationResults()
    }
  } catch (failure) {
    if (!current()) return
    const status = isAxiosError(failure) ? failure.response?.status : undefined
    if (action === 'submit' && sent && status === 400) {
      manualInitializationMessage.value = getApiErrorMessage(failure, '本次请求被拒绝，请核对所选项目和当前权限。')
      clearPendingManualInitialization(scope)
    } else if (action === 'resume' && sent) {
      manualInitializationMessage.value = getApiErrorMessage(failure, '暂时无法续办，请查询原请求结果。')
    } else if (sent && (status === 401 || status === 403)) {
      manualInitializationMessage.value = getApiErrorMessage(failure, '当前权限无法核实原请求，请恢复权限后查询。')
    } else {
      manualInitializationMessage.value = pendingManualInitialization.value
        ? '暂时无法确认原请求结果，请稍后查询原请求结果。'
        : '暂时无法核实当前操作权限，请稍后再试。'
    }
    if (status === 401 || status === 403) void loadSummary()
  } finally {
    if (manualInitializationCommand === command) {
      manualInitializationCommand = undefined
      manualInitializationBusy.value = false
    }
  }
}

function themeApiFailure(failure: unknown): { status?: number; code?: number } {
  if (!isAxiosError<{ code?: unknown }>(failure)) return {}
  return { status: failure.response?.status, code: Number(failure.response?.data?.code) }
}

function validThemeReceipt(receipt: TenantThemeOperation, request: TenantThemeChange) {
  return receipt?.operationId === request.operationId && receipt.themeId === request.themeId
    && ((receipt.result === 'CHANGED' && receipt.revision !== request.expectedRevision)
      || (receipt.result === 'NO_CHANGE' && receipt.revision === request.expectedRevision))
    && receipt.definitionVersion === THEME_DEFINITION_VERSION
    && typeof receipt.revision === 'string' && receipt.revision.length > 0
}

function createOperationUuid() {
  const bytes = window.crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-')
}

async function acceptThemeReceipt(receipt: TenantThemeOperation, request: TenantThemeChange,
    session: ThemeSession, signal: AbortSignal, current: () => boolean) {
  if (!current()) return
  if (!validThemeReceipt(receipt, request)) {
    themeMessage.value = '原保存结果暂无法核实，请查询原保存结果。'
    return
  }
  const lookupHadFocus = document.activeElement?.id === 'theme-lookup-button'
  keepThemeRequest(session, null)
  themeDraft.value = null
  themeMessage.value = receipt.result === 'CHANGED' ? '已确认原保存成功。' : '已确认原保存未改变企业主题。'
  if (lookupHadFocus) {
    void nextTick(() => {
      if (current() && document.activeElement === document.body) {
        document.getElementById('theme-save-button')?.focus({ preventScroll: true })
      }
    })
  }
  // 收据只说明该次保存，当前主题可能已被后来操作更新。
  const [appearanceRefresh] = await Promise.allSettled([
    refreshTenantTheme(session.tenantCode, session.instance, current, signal),
    readThemeAppearance(session.tenantCode, signal, current)
  ])
  if (current() && appearanceRefresh.status === 'rejected') themeAccess.value = null
}

async function runThemeAction(action: 'save' | 'restore' | 'lookup') {
  const session = themeSession.value
  const original = pendingTheme.value
  if (!session || themeAccess.value !== 'EDIT' || themeChecking.value || themeBusy.value
      || !sameThemeSession(session, readThemeSession())) return
  if (action === 'lookup' ? !original : themeSaveBlocked.value || (action === 'restore' && original)) return

  const expectedRevision = themeDraft.value?.expectedRevision ?? themeAppearance.value?.revision
  const themeId = action === 'restore' ? 'BLUE' : chosenTheme.value
  if (action === 'restore' && expectedRevision) themeDraft.value = { themeId: 'BLUE', expectedRevision }
  const generation = tenantQueryContext.generation
  const command = new AbortController()
  const { signal } = command
  themeCommand = command
  themeBusy.value = true
  themeMessage.value = ''
  const current = () => mounted && !signal.aborted && !tenantQueryContext.changing
    && generation === tenantQueryContext.generation && sameThemeSession(session, readThemeSession())
  let sending = false
  try {
    const me = await getCurrentUser(signal)
    if (!current()) return
    themeAccess.value = verifiedThemeAccess(me, session.tenantCode)
    if (themeAccess.value !== 'EDIT') {
      themeMessage.value = '当前账号没有修改企业界面主题的权限。'
      return
    }
    let request = original
    if (request) {
      try {
        const receipt = await getTenantThemeOperation(session.tenantCode, request.operationId, signal)
        await acceptThemeReceipt(receipt, request, session, signal, current)
        return
      } catch (failure) {
        if (!current()) return
        const { status, code } = themeApiFailure(failure)
        if (status !== 404 || code !== 1079) throw failure
        if (action === 'lookup') {
          themeMessage.value = '尚未查明原保存结果，请稍后查询或按原选择重试。'
          return
        }
      }
    }
    const latest = await getTenantSelfSummary(signal)
    if (!current()) return
    themeWritable.value = latest?.basic?.tenantCode === session.tenantCode && latest.basic.status === 'enabled'
    if (!themeWritable.value) return
    if (!request) {
      if (!themeId || !expectedRevision) return
      let operationId: string
      try { operationId = createOperationUuid() }
      catch {
        themeMessage.value = '当前环境无法安全发起保存，请在受支持的环境中重试。'
        return
      }
      request = { themeId, expectedRevision, operationId }
      themeDraft.value = { themeId, expectedRevision }
      keepThemeRequest(session, request)
    }
    sending = true
    const receipt = await saveTenantTheme(session.tenantCode, request, signal)
    await acceptThemeReceipt(receipt, request, session, signal, current)
  } catch (failure) {
    if (!current()) return
    const { status, code } = themeApiFailure(failure)
    if (sending && status === 409 && (code === 1076 || code === 1078)) {
      keepThemeRequest(session, null)
      themeMessage.value = code === 1076
        ? '当前企业主题已变更，请核对后重新确认选择。'
        : '无法确认原配置已妥善保留，本次保存被拒绝。'
      if (code === 1076) await readThemeAppearance(session.tenantCode, signal, current)
    } else if (sending && status === 409 && code === 1077) {
      themeMessage.value = '原保存请求与本次选择不一致，请核实原保存结果。'
    } else if (sending && !original && (status === 400 || status === 401 || status === 403)) {
      keepThemeRequest(session, null)
      themeMessage.value = '本次保存被拒绝，请核对企业状态和当前权限。'
    } else {
      themeMessage.value = pendingTheme.value
        ? '原保存结果暂无法核实，请稍后查询原保存结果。'
        : '暂时无法核实企业状态和操作权限，请稍后重试。'
    }
    if (status === 401 || status === 403) void loadSummary()
  } finally {
    if (themeCommand === command) {
      themeCommand = undefined
      themeBusy.value = false
    }
  }
}

function clearInitializationResults() {
  initializationRequest?.abort()
  initializationRequest = undefined
  initializationResults.value = null
  initializationLoading.value = false
  initializationError.value = ''
}

async function loadInitializationResults() {
  const tenantCode = summary.value?.basic.tenantCode
  if (!tenantCode || !canViewInitializationResults.value || tenantQueryContext.changing || initializationLoading.value) return
  clearInitializationResults()
  const generation = tenantQueryContext.generation
  const request = new AbortController()
  initializationRequest = request
  initializationLoading.value = true
  // 本企结果有单独权限，原会话或摘要目标变化后不能保留旧结果。
  const current = () => mounted && initializationRequest === request && !tenantQueryContext.changing
    && generation === tenantQueryContext.generation && summary.value?.basic.tenantCode === tenantCode
    && hasStoredPermission('tenant:initialize_view')
  try {
    const result = await getTenantInitializationResults(tenantCode, request.signal)
    if (current()) initializationResults.value = result
  } catch (failure) {
    if (current()) initializationError.value = getApiErrorMessage(failure, '初始化结果加载失败，请重试')
  } finally {
    if (initializationRequest === request) {
      initializationRequest = undefined
      initializationLoading.value = false
    }
  }
}

function clearSummary() {
  requestSequence++
  controller?.abort()
  controller = undefined
  summary.value = null
  error.value = ''
  loading.value = false
  clearInitializationResults()
}

function stopThemeCommand() {
  themeCommand?.abort()
  themeCommand = undefined
  themeBusy.value = false
}

async function loadSummary() {
  clearSummary()
  const nextSession = tenantQueryContext.changing ? null : readThemeSession()
  if (!sameThemeSession(themeSession.value, nextSession)) setManualInitializationScope(null)
  resetThemeSession(nextSession)
  if (!mounted || tenantQueryContext.changing) return
  const sequence = requestSequence
  const generation = tenantQueryContext.generation
  const current = () =>
    mounted &&
    sequence === requestSequence &&
    generation === tenantQueryContext.generation &&
    !tenantQueryContext.changing
  const request = new AbortController()
  controller = request
  const session = themeSession.value
  loading.value = true
  themeChecking.value = Boolean(session)
  try {
    const result = await getTenantSelfSummary(request.signal)
    if (!current()) return
    summary.value = result
    if (session && result?.basic?.tenantCode === session.tenantCode) {
      const themeCurrent = () => current() && sameThemeSession(session, readThemeSession())
      themeWritable.value = result.basic.status === 'enabled'
      void loadEnterpriseActions(session, request.signal, themeCurrent)
    } else {
      setManualInitializationScope(null)
      themeAccess.value = null
      themeChecking.value = false
    }
  } catch (failure) {
    if (current()) {
      error.value = getApiErrorMessage(failure, '本企信息加载失败，请重试')
      setManualInitializationScope(null)
      themeAccess.value = null
      themeChecking.value = false
    }
  } finally {
    if (current()) loading.value = false
  }
}
watch(
  () => tenantQueryContext.generation,
  () => {
    stopThemeCommand()
    setManualInitializationScope(null)
    setInitializationRetryScope(null)
    void loadSummary()
  },
  { flush: 'sync' }
)
watch(
  () => route.fullPath,
  () => {
    if (route.path === '/enterprise-info') void loadSummary()
    else {
      clearSummary()
      stopThemeCommand()
      resetThemeSession(null)
      setManualInitializationScope(null)
      setInitializationRetryScope(null)
    }
  }
)
onBeforeRouteLeave(() => {
  clearSummary()
  stopThemeCommand()
  stopManualInitializationCommand()
  stopInitializationRetryCommand()
})
onMounted(() => {
  window.addEventListener('focus', loadSummary)
  window.addEventListener('storage', refreshTenantQueryContext)
  void loadSummary()
})
onUnmounted(() => {
  mounted = false
  clearSummary()
  stopThemeCommand()
  setManualInitializationScope(null)
  setInitializationRetryScope(null)
  window.removeEventListener('focus', loadSummary)
  window.removeEventListener('storage', refreshTenantQueryContext)
})
</script>

<style scoped>
.initialization-options {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 17rem), 1fr));
  gap: 4px 12px;
}

.initialization-options .el-checkbox {
  height: auto;
  min-height: 32px;
  margin: 0;
  white-space: normal;
}

.theme-settings,
.theme-preview {
  display: grid;
  gap: 12px;
}

.theme-settings p {
  margin: 0;
}

.theme-settings .theme-options {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 9rem), 1fr));
  gap: 8px;
  width: min(100%, 30rem);
}

.theme-settings .theme-option {
  min-height: 44px;
  height: auto;
  margin: 0;
}

.theme-option-label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.theme-option-swatch {
  width: 12px;
  height: 12px;
  border-radius: var(--el-border-radius-small);
}

.theme-settings .el-button[aria-disabled='true'] {
  color: var(--el-disabled-text-color);
  background-color: var(--el-disabled-bg-color);
  border-color: var(--el-disabled-border-color);
  cursor: not-allowed;
}

.theme-preview {
  width: fit-content;
  max-width: 100%;
  padding: 12px;
  border: 1px solid var(--el-border-color);
  border-radius: var(--el-border-radius-base);
}

.theme-preview-button,
.theme-preview-selection {
  width: fit-content;
  padding: 4px 12px;
  border-radius: var(--el-border-radius-base);
}

.theme-preview-button {
  background: var(--theme-preview-color);
  color: var(--el-color-white);
}

.theme-preview-selection {
  background: var(--theme-preview-fill);
  color: var(--theme-preview-color);
}
</style>
