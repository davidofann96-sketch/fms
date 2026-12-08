<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>会计期间</h2>
        <p>维护企业月度会计期间，展示总账启用期间、结转状态、结账预检和反结账入口。</p>
        <p class="period-line">
          当前总账启用期间：{{ enabledPeriod?.periodCode || '-' }}
          <span v-if="enabledPeriod">（{{ enabledPeriod.startDate }} 至 {{ enabledPeriod.endDate }}）</span>
        </p>
      </div>
      <div class="button-row action-wrap">
        <el-button @click="loadPage">刷新</el-button>
        <el-button v-if="canManagePeriods()" type="primary" @click="openCreateDialog">新增期间</el-button>
        <el-button v-if="canManagePeriods()" @click="openEnabledDialog">调整启用期间</el-button>
        <el-button @click="loadRules">期末结转规则</el-button>
      </div>
    </div>

    <el-alert v-if="apiError" class="page-alert" type="error" show-icon :closable="false" :title="apiError" />

    <div class="summary-grid">
      <div class="summary-item">
        <span>期间总数</span>
        <strong>{{ periods.length }}</strong>
      </div>
      <div class="summary-item">
        <span>进行中</span>
        <strong>{{ countByStatus('进行中') }}</strong>
      </div>
      <div class="summary-item">
        <span>已结转</span>
        <strong>{{ countByStatus('已结转') }}</strong>
      </div>
      <div class="summary-item">
        <span>已关账</span>
        <strong>{{ countByStatus('已关账') }}</strong>
      </div>
      <div class="summary-item">
        <span>已结账</span>
        <strong>{{ countByStatus('已结账') }}</strong>
      </div>
    </div>

    <el-form class="filter-bar" :inline="true" :model="filters">
      <el-form-item label="年度">
        <el-input-number v-model="filters.year" :min="firstAccountingYear" :max="lastAccountingYear"
          :precision="0" controls-position="right" />
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.status" clearable class="filter-select" placeholder="全部">
          <el-option label="全部" value="" />
          <el-option label="进行中" value="进行中" />
          <el-option label="已结转" value="已结转" />
          <el-option label="已关账" value="已关账" />
          <el-option label="已结账" value="已结账" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button @click="resetFilters">重置</el-button>
        <el-button type="primary" @click="loadPage">查询</el-button>
      </el-form-item>
    </el-form>

    <el-table v-loading="loading" :data="periods" border row-key="id" empty-text="暂无会计期间" :row-class-name="periodRowClassName">
      <el-table-column prop="year" label="会计年度" width="110" />
      <el-table-column prop="month" label="期间月份" width="100" />
      <el-table-column prop="periodName" label="期间名称" min-width="150" />
      <el-table-column prop="startDate" label="开始日期" width="120" />
      <el-table-column prop="endDate" label="结束日期" width="120" />
      <el-table-column label="期间状态" width="110">
        <template #default="{ row }">
          <el-tag :type="periodStatusType(row.status)">{{ row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="当前期" width="90">
        <template #default="{ row }">{{ row.current ? '是' : '否' }}</template>
      </el-table-column>
      <el-table-column label="总账启用期间" width="130">
        <template #default="{ row }">
          <el-tag v-if="enabledPeriod?.periodId === row.id" type="success">启用起始期</el-tag>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="结转规则" width="120">
        <template #default="{ row }">{{ row.carriedRuleCount }} / {{ row.enabledRuleCount }}</template>
      </el-table-column>
      <el-table-column prop="draftVoucherCount" label="草稿凭证" width="100" />
      <el-table-column label="待复核凭证" width="110">
        <template #default>0</template>
      </el-table-column>
      <el-table-column label="已复核未记账" width="130">
        <template #default>0</template>
      </el-table-column>
      <el-table-column label="已记账凭证" width="110">
        <template #default>0</template>
      </el-table-column>
      <el-table-column label="操作" width="360" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" @click="openDetail(row)">详情</el-button>
            <el-button v-if="canManagePeriods() && row.status === '进行中'" size="small" @click="openEditDialog(row)">编辑</el-button>
            <el-button v-if="row.status === '进行中'" size="small" @click="confirmDelete(row)">删除</el-button>
            <el-button v-if="hasApplicableCarryForward(row) && (row.status === '进行中' || row.status === '已结转')" size="small" @click="simulate(row)">结转预览</el-button>
            <el-button v-if="hasApplicableCarryForward(row) && row.status === '进行中'" size="small" @click="carryForward(row)">期末结转</el-button>
            <el-button v-if="hasApplicableCarryForward(row) && row.status === '已结转'" size="small" @click="cancelCarry(row)">撤销结转</el-button>
            <el-button v-if="row.status === '进行中' || row.status === '已结转'" size="small" @click="closingCheck(row)">结账预检</el-button>
            <el-button v-if="canAccountCloseRow(row)" size="small" type="primary" @click="accountClose(row)">关账</el-button>
            <el-button v-if="row.status === '已关账'" size="small" @click="cancelAccountClose(row)">取消关账</el-button>
            <el-button v-if="canCloseRow(row)" size="small" type="primary" @click="closePeriod(row)">结账</el-button>
            <el-button v-if="row.status === '已结账' && canReverseClose" size="small" type="warning" @click="reverseClose(row)">反结账</el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="periodDialogVisible"
      :title="editingPeriod ? '编辑期间' : '新增期间'"
      :show-close="!savingPeriod"
      :close-on-click-modal="!savingPeriod"
      :close-on-press-escape="!savingPeriod"
      width="620px"
    >
      <el-form ref="periodFormRef" :model="periodForm" :rules="periodRules" label-width="110px">
        <el-form-item label="会计年度" prop="year">
          <el-input v-if="editingPeriod" :model-value="editingPeriod.year" readonly class="form-control" />
          <el-input-number v-else v-model="periodForm.year" :min="firstDatedYear" :max="lastAccountingYear"
            :precision="0" :disabled="savingPeriod" class="form-control" />
        </el-form-item>
        <el-form-item label="期间月份" prop="month">
          <el-input
            :model-value="periodForm.month == null ? '' : `${periodForm.month}月`"
            :placeholder="loadingCreateMonth ? '正在查询可补建月份' : ''"
            readonly
            class="form-control"
          />
        </el-form-item>
        <el-form-item label="期间名称" prop="periodName">
          <el-input v-model.trim="periodForm.periodName" :disabled="savingPeriod || periodForm.month == null" class="form-control" />
        </el-form-item>
        <el-form-item label="开始日期" prop="startDate">
          <el-input :model-value="periodForm.startDate" readonly class="form-control" />
        </el-form-item>
        <el-form-item label="结束日期" prop="endDate">
          <el-input :model-value="periodForm.endDate" readonly class="form-control" />
        </el-form-item>
      </el-form>
      <el-alert v-if="!editingPeriod && createMonthHint" class="dialog-alert" type="warning" show-icon :closable="false" :title="createMonthHint" />
      <template #footer>
        <el-button :disabled="savingPeriod" @click="periodDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingPeriod" :disabled="!canManagePeriods() || periodForm.month == null" @click="submitPeriod">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="enabledDialogVisible" title="调整总账启用期间" width="560px" :show-close="!savingEnabled"
      :close-on-click-modal="!savingEnabled" :close-on-press-escape="!savingEnabled">
      <el-form label-width="120px" :disabled="savingEnabled">
        <el-form-item label="会计年度">
          <el-input-number v-model="enabledForm.year" :min="firstDatedYear" :max="lastAccountingYear"
            :precision="0" class="form-control" />
        </el-form-item>
        <el-form-item label="启用月份">
          <el-select v-model="enabledForm.month" class="form-control" :loading="loadingEnabledPeriods"
            :disabled="loadingEnabledPeriods" placeholder="请选择启用月份" no-data-text="所选年度暂无可选期间">
            <el-option v-for="item in periodsForEnabled" :key="item.id" :label="`${item.month}月 ${item.periodName}`" :value="item.month" />
          </el-select>
        </el-form-item>
      </el-form>
      <el-alert v-if="enabledPeriodsError" class="dialog-alert" type="error" show-icon :closable="false" :title="enabledPeriodsError" />
      <el-alert
        class="dialog-alert"
        type="warning"
        show-icon
        :closable="false"
        title="调整后，启用期间之前的会计期间将停用且不可操作；若前置期间已有结转、凭证或结账数据，系统将阻止调整并提示先清理。"
      />
      <template #footer>
        <el-button :disabled="savingEnabled" @click="enabledDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingEnabled" :disabled="!selectedEnabledPeriod || loadingEnabledPeriods"
          @click="submitEnabledPeriod">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="resultDialogVisible" :title="resultTitle" width="720px">
      <el-table v-if="carryResult" :data="carryResult.entries" border empty-text="暂无结转分录">
        <template #append>
          <div class="result-note">结转预览不生成凭证、不改变期间状态；期末结转才会写入结转结果。</div>
        </template>
        <el-table-column prop="ruleName" label="规则名称" min-width="150" />
        <el-table-column prop="targetSubjectCode" label="目标科目" width="120" />
        <el-table-column prop="direction" label="方向" width="100" />
        <el-table-column prop="amount" label="金额" width="120" align="right">
          <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
        </el-table-column>
      </el-table>
      <div v-else-if="closingResult" class="result-stack">
        <el-tag :type="closingResult.canClose ? 'success' : 'danger'">{{ closingResult.canClose ? '预检通过' : '预检不通过' }}</el-tag>
        <el-table :data="closingResult.checkItems" border empty-text="暂无检查项">
          <el-table-column prop="itemName" label="检查项" min-width="150" />
          <el-table-column prop="level" label="类型" width="90" />
          <el-table-column label="结果" width="100">
            <template #default="{ row }">
              <el-tag :type="row.passed ? 'success' : row.level === '提醒项' ? 'warning' : 'danger'">
                {{ row.passed ? '通过' : row.level === '提醒项' ? '提醒' : '不通过' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="message" label="说明" min-width="260" />
          <el-table-column label="关联凭证" min-width="160">
            <template #default="{ row }">
              <span v-if="!row.references?.length">-</span>
              <template v-else>
                <el-link
                  v-for="reference in row.references"
                  :key="reference"
                  type="primary"
                  class="reference-link"
                  @click="openVoucherFilter(reference)"
                >
                  {{ reference }}
                </el-link>
              </template>
            </template>
          </el-table-column>
        </el-table>
        <section>
          <h3>阻断项</h3>
          <p v-if="!closingResult.blockingItems.length">无</p>
          <ul v-else>
            <li v-for="item in closingResult.blockingItems" :key="item">{{ item }}</li>
          </ul>
        </section>
        <section>
          <h3>提醒项</h3>
          <p v-if="!closingResult.warningItems.length">无</p>
          <ul v-else>
            <li v-for="item in closingResult.warningItems" :key="item">{{ item }}</li>
          </ul>
        </section>
      </div>
      <div v-else-if="selectedPeriod" class="result-stack">
        <p>期间：{{ selectedPeriod.periodName }}</p>
        <p>状态：{{ selectedPeriod.status }}</p>
        <p>日期：{{ selectedPeriod.startDate }} 至 {{ selectedPeriod.endDate }}</p>
        <section v-if="selectedPeriod.impacts?.length">
          <h3>反结账影响</h3>
          <ul>
            <li v-for="item in selectedPeriod.impacts" :key="item.module">{{ item.module }}：{{ item.impact }}；{{ item.handlingSuggestion }}</li>
          </ul>
        </section>
      </div>
    </el-dialog>

    <el-dialog v-model="rulesDialogVisible" title="期末结转规则" width="980px">
      <div class="dialog-toolbar">
        <el-button type="primary" @click="openCreateRuleDialog">新增规则</el-button>
        <el-button v-if="presetSessionKey()" @click="openPresetDialog">查看系统预置</el-button>
      </div>
      <el-table v-loading="loadingRules" :data="rules" border row-key="ruleCode" empty-text="暂无结转规则">
        <el-table-column prop="ruleName" label="规则名称" min-width="140" />
        <el-table-column prop="sourceScope" label="来源科目范围" min-width="150" />
        <el-table-column prop="targetSubjectCode" label="目标科目" width="110" />
        <el-table-column prop="direction" label="方向" width="100" />
        <el-table-column prop="frequency" label="频次" width="100" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="来源" width="110">
          <template #default="{ row }">{{ row.systemPreset ? '系统预置' : '企业自定义' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="250" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button size="small" :disabled="row.systemPreset" @click="openEditRuleDialog(row)">编辑</el-button>
              <el-button size="small" @click="toggleRuleStatus(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
              <el-button size="small" type="danger" :disabled="row.systemPreset || row.enabled" @click="confirmDeleteRule(row)">删除</el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <el-dialog
      v-model="presetDialogVisible"
      title="系统预置结转模板"
      width="620px"
      :close-on-click-modal="!adoptingPreset"
      :close-on-press-escape="!adoptingPreset"
      :show-close="!adoptingPreset"
    >
      <template v-if="pendingPresetAdoption">
        <el-alert
          :title="adoptingPreset ? '正在确认采用结果…' : presetAdoptionError || '采用结果尚未确认，可按原请求重试。'"
          type="warning"
          show-icon
          :closable="false"
        />
        <el-descriptions :column="1">
          <el-descriptions-item label="预置模板标识">{{ pendingPresetAdoption.presetId }}</el-descriptions-item>
          <el-descriptions-item label="来源版次">{{ pendingPresetAdoption.sourceVersionNo }}</el-descriptions-item>
          <el-descriptions-item label="来源修订">{{ pendingPresetAdoption.expectedSourceRevision }}</el-descriptions-item>
          <el-descriptions-item label="目标年度">{{ pendingPresetAdoption.targetYear }}</el-descriptions-item>
        </el-descriptions>
      </template>
      <template v-else>
        <el-alert v-if="presetAdoptionError" :title="presetAdoptionError" type="error" show-icon :closable="false" />
        <el-form v-loading="loadingPresets" label-width="110px">
          <el-form-item label="系统预置模板">
            <el-select v-model="selectedPresetId" class="form-control" placeholder="请选择模板" no-data-text="暂无系统预置模板">
              <el-option v-for="item in availablePresets" :key="item.presetId" :value="item.presetId"
                :label="`${item.templateCode} · ${item.versionCode}（版次 ${item.sourceVersionNo}）`" />
            </el-select>
          </el-form-item>
          <el-descriptions v-if="selectedPreset" :column="1">
            <el-descriptions-item label="来源修订">{{ selectedPreset.sourceRevision }}</el-descriptions-item>
            <el-descriptions-item label="来源科目">{{ selectedPreset.definition.sourceAccount }}</el-descriptions-item>
            <el-descriptions-item label="目标科目">{{ selectedPreset.definition.targetAccount }}</el-descriptions-item>
            <el-descriptions-item label="结转方式">{{ selectedPreset.definition.direction }} · {{ selectedPreset.definition.frequency }}</el-descriptions-item>
          </el-descriptions>
          <el-form-item v-if="canManagePeriods()" label="目标年度">
            <el-select v-model="selectedPresetYear" class="form-control" placeholder="请选择目标年度"
              no-data-text="当前查询年度没有可用期间">
              <el-option v-if="presetAvailableYear !== undefined" :value="presetAvailableYear" :label="`${presetAvailableYear} 年`" />
            </el-select>
            <span v-if="!loadingPresets && presetAvailableYear === undefined">请先在期间列表查询有期间的年度。</span>
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button :disabled="adoptingPreset" @click="presetDialogVisible = false">关闭</el-button>
        <el-button v-if="canManagePeriods() && pendingPresetAdoption" type="primary" :loading="adoptingPreset" @click="submitPresetAdoption()">
          按原请求重试
        </el-button>
        <el-button v-else-if="canManagePeriods()" type="primary" :disabled="loadingPresets || !selectedPreset || selectedPresetYear === undefined"
          @click="startPresetAdoption">
          采用选定版本
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="ruleDialogVisible" :title="editingRule ? '编辑结转规则' : '新增结转规则'" width="620px">
      <el-form ref="ruleFormRef" :model="ruleForm" :rules="ruleRules" label-width="120px">
        <el-form-item label="规则名称" prop="ruleName">
          <el-input v-model.trim="ruleForm.ruleName" class="form-control" />
        </el-form-item>
        <el-form-item label="来源科目范围" prop="sourceScope">
          <el-select v-model="ruleForm.sourceScope" class="form-control">
            <el-option label="损益类收入" value="损益类收入" />
            <el-option label="损益类费用" value="损益类费用" />
            <el-option label="本年利润" value="本年利润" />
            <el-option label="指定科目" value="指定科目" />
          </el-select>
        </el-form-item>
        <el-form-item label="目标科目" prop="targetSubjectCode">
          <el-input v-model.trim="ruleForm.targetSubjectCode" class="form-control" placeholder="请输入末级科目编码" />
        </el-form-item>
        <el-form-item label="方向" prop="direction">
          <el-select v-model="ruleForm.direction" class="form-control">
            <el-option label="借转贷" value="借转贷" />
            <el-option label="贷转借" value="贷转借" />
          </el-select>
        </el-form-item>
        <el-form-item label="频次" prop="frequency">
          <el-select v-model="ruleForm.frequency" class="form-control">
            <el-option label="每月" value="每月" />
            <el-option label="仅12月" value="仅12月" />
            <el-option label="每年" value="每年" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用状态">
          <el-switch v-model="ruleForm.enabled" active-text="启用" inactive-text="停用" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="ruleDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingRule" @click="submitRule">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script lang="ts">
import type { CarryForwardPresetAdoption as PendingPresetAdoption } from '../api/p1'

const pendingPresetAdoptions = new Map<string, Readonly<PendingPresetAdoption>>()
</script>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { isAxiosError } from 'axios'
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  accountCloseAccountingPeriod,
  adoptCarryForwardPreset,
  cancelAccountCloseAccountingPeriod,
  closeAccountingPeriod,
  closingCheckAccountingPeriod,
  cancelCarryForward,
  createCarryForwardRule,
  createAccountingPeriod,
  deleteAccountingPeriod,
  deleteCarryForwardRule,
  executeCarryForward,
  getApiErrorMessage,
  getEnabledAccountingPeriod,
  listAccountingPeriods,
  listCarryForwardPresets,
  listCarryForwardRules,
  reverseCloseAccountingPeriod,
  simulateCarryForward,
  updateAccountingPeriod,
  updateCarryForwardRule,
  updateCarryForwardRuleStatus,
  updateEnabledAccountingPeriod,
  type AccountingPeriod,
  type CarryForwardPreset,
  type CarryForwardPresetAdoption,
  type CarryForwardResult,
  type CarryForwardRule,
  type CarryForwardRulePayload,
  type ClosingCheckResult,
  type EnabledAccountingPeriod
} from '../api/p1'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { noticePeriodTarget } from '../utils/notice-target-filter'
import { tenantQueryContext } from '../utils/tenant-query-context'

const firstAccountingYear = 1
const lastAccountingYear = 9999
const firstDatedYear = 1000
const currentYear = Number(new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Shanghai', year: 'numeric' }).format(new Date()))
const tenantCode = window.localStorage.getItem('fms_tenant') || ''
const route = useRoute()
const router = useRouter()
const noticeTarget = computed(() => noticePeriodTarget(route.query, currentYear))
function readPeriodPermissions(): string[] {
  try {
    const permissions = JSON.parse(window.localStorage.getItem('fms_permissions') || '[]')
    return Array.isArray(permissions) ? permissions : []
  }
  catch { return [] }
}
const permissions = readPeriodPermissions()
const canReverseClose = permissions.includes('period:close') && permissions.includes('report:formal_void')

const filters = reactive({ year: noticeTarget.value.year, status: '' })
const periods = ref<AccountingPeriod[]>([])
const enabledPeriod = ref<EnabledAccountingPeriod | null>(null)
const rules = ref<CarryForwardRule[]>([])
const loading = ref(false)
const loadingCreateMonth = ref(false)
const createMonthHint = ref('')
const loadingRules = ref(false)
const savingPeriod = ref(false)
const savingEnabled = ref(false)
const savingRule = ref(false)
const apiError = ref('')

const periodDialogVisible = ref(false)
const enabledDialogVisible = ref(false)
const resultDialogVisible = ref(false)
const rulesDialogVisible = ref(false)
const ruleDialogVisible = ref(false)
const presetDialogVisible = ref(false)
const availablePresets = ref<CarryForwardPreset[]>([])
const selectedPresetId = ref<string>()
const selectedPreset = computed(() => availablePresets.value.find(item => item.presetId === selectedPresetId.value))
const presetAvailableYear = ref<number>()
const selectedPresetYear = ref<number>()
const pendingPresetAdoption = ref<Readonly<CarryForwardPresetAdoption> | null>(null)
const loadingPresets = ref(false)
const adoptingPreset = ref(false)
const presetAdoptionError = ref('')
let ruleLoadSequence = 0
let presetLoadSequence = 0
const editingPeriod = ref<AccountingPeriod | null>(null)
const editingRule = ref<CarryForwardRule | null>(null)
const selectedPeriod = ref<AccountingPeriod | null>(null)
const carryResult = ref<CarryForwardResult | null>(null)
const closingResult = ref<ClosingCheckResult | null>(null)
const resultTitle = ref('结果')
const periodFormRef = ref<FormInstance>()
const ruleFormRef = ref<FormInstance>()

const periodForm = reactive({
  year: currentYear as number | undefined,
  month: undefined as number | undefined,
  periodName: '',
  startDate: '',
  endDate: ''
})

const enabledForm = reactive({
  year: currentYear as number | undefined,
  month: undefined as number | undefined
})

const ruleForm = reactive<CarryForwardRulePayload>({
  tenantCode,
  ruleName: '',
  sourceScope: '指定科目',
  targetSubjectCode: '',
  direction: '借转贷',
  frequency: '每月',
  enabled: true
})

const periodRules: FormRules = {
  periodName: [{ required: true, message: '请输入期间名称', trigger: 'blur' }]
}

const ruleRules: FormRules = {
  ruleName: [{ required: true, message: '请输入规则名称', trigger: 'blur' }],
  sourceScope: [{ required: true, message: '请选择来源科目范围', trigger: 'change' }],
  targetSubjectCode: [
    { required: true, message: '请输入目标科目编码', trigger: 'blur' },
    { pattern: /^\d{4,}$/, message: '请输入末级科目编码', trigger: 'blur' }
  ],
  direction: [{ required: true, message: '请选择方向', trigger: 'change' }],
  frequency: [{ required: true, message: '请选择频次', trigger: 'change' }]
}

const periodsForEnabled = ref<AccountingPeriod[]>([])
const loadingEnabledPeriods = ref(false)
const enabledPeriodsError = ref('')
const selectedEnabledPeriod = computed(() => periodsForEnabled.value.find(item =>
  item.year === enabledForm.year && item.month === enabledForm.month))
const firstClosablePeriodId = computed(() => {
  const candidate = periods.value
    .filter((item) => item.status === '进行中' || item.status === '已结转' || item.status === '已关账')
    .sort((left, right) => left.year - right.year || left.month - right.month)[0]
  return candidate?.id || ''
})

function countByStatus(status: AccountingPeriod['status']) {
  return periods.value.filter((item) => item.status === status).length
}

function periodRowClassName({ row }: { row: AccountingPeriod }) {
  const periodId = route.query.periodId
  const matches = periodId === undefined
    ? noticeTarget.value.month === row.month && noticeTarget.value.year === row.year
    : periodId === row.id
  return matches ? 'notice-target-row' : ''
}

function periodStatusType(status: AccountingPeriod['status']) {
  if (status === '已结账') return 'info'
  if (status === '已关账') return 'danger'
  if (status === '已结转') return 'warning'
  return 'success'
}

function hasApplicableCarryForward(row: AccountingPeriod) {
  return row.enabledRuleCount > 0
}

function canAccountCloseRow(row: AccountingPeriod) {
  return row.status === '已结转' || (row.status === '进行中' && !hasApplicableCarryForward(row))
}

function canCloseRow(row: AccountingPeriod) {
  return row.status === '已关账' && row.id === firstClosablePeriodId.value
}

function formatMoney(value: number) {
  return Number(value || 0).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

function monthStart(year: number, month: number) {
  return `${year}-${String(month).padStart(2, '0')}-01`
}

function monthEnd(year: number, month: number) {
  const lastDay = new Date(Date.UTC(year, month, 0)).getUTCDate()
  return `${year}-${String(month).padStart(2, '0')}-${String(lastDay).padStart(2, '0')}`
}

function isPeriodContextCurrent(generation: number) {
  return Boolean(tenantCode) && generation === tenantQueryContext.generation
    && !tenantQueryContext.changing && tenantCode === window.localStorage.getItem('fms_tenant')
}

function canManagePeriods() {
  return isPeriodContextCurrent(tenantQueryContext.generation) && readPeriodPermissions().includes('period:manage')
}

function isDatedYear(year: number | undefined): year is number {
  return year !== undefined && Number.isInteger(year) && year >= firstDatedYear && year <= lastAccountingYear
}

let periodLoadSequence = 0
async function loadPage() {
  const sequence = ++periodLoadSequence
  const generation = tenantQueryContext.generation
  const year = filters.year
  const status = filters.status || undefined
  const isCurrent = () => sequence === periodLoadSequence && isPeriodContextCurrent(generation)
  if (!isCurrent()) return
  loading.value = true
  apiError.value = ''
  periods.value = []
  enabledPeriod.value = null
  if (!Number.isInteger(year) || year < firstAccountingYear || year > lastAccountingYear) {
    loading.value = false
    apiError.value = '会计年度须为 1 至 9999 的整数'
    return
  }
  try {
    const rows = await readPeriodRows(year, status)
    if (!isCurrent()) return
    periods.value = rows
    if (status || rows.length) {
      try {
        const enabled = await getEnabledAccountingPeriod(tenantCode, year)
        if (!isCurrent()) return
        if (enabled.tenantCode !== tenantCode || enabled.year !== year) throw new Error('启用期间查询结果归属不可核')
        enabledPeriod.value = enabled
      } catch (error) {
        if (!isAxiosError(error) || error.response?.status !== 404 || error.response.data?.code !== 2302) throw error
      }
    }
  } catch (error) {
    if (isCurrent()) apiError.value = getApiErrorMessage(error, '会计期间接口请求失败')
  } finally {
    if (sequence === periodLoadSequence) loading.value = false
  }
}

function resetFilters() {
  filters.year = currentYear
  filters.status = ''
  loadPage()
}

function openCreateDialog() {
  if (!canManagePeriods() || periodDialogVisible.value || savingPeriod.value) return
  editingPeriod.value = null
  periodForm.year = isDatedYear(filters.year) ? filters.year : undefined
  periodDialogVisible.value = true
}

function openEditDialog(row: AccountingPeriod) {
  if (!canManagePeriods() || periodDialogVisible.value || savingPeriod.value
    || row.tenantCode !== tenantCode || row.status !== '进行中') return
  editingPeriod.value = row
  Object.assign(periodForm, {
    year: row.year,
    month: row.month,
    periodName: row.periodName,
    startDate: row.startDate,
    endDate: row.endDate
  })
  periodDialogVisible.value = true
}

async function readPeriodRows(year: number, status?: string) {
  const result = await listAccountingPeriods({ tenantCode, year, status })
  if (result.tenantCode !== tenantCode || result.year !== year || !Array.isArray(result.periods)
    || result.periods.some(row => row.tenantCode !== tenantCode || row.year !== year
      || !Number.isInteger(row.month) || row.month < 1 || row.month > 12)) {
    throw new Error('会计期间查询结果归属不可核')
  }
  return result.periods
}

watch(() => tenantQueryContext.generation, closePeriodDialogs, { flush: 'sync' })
onBeforeUnmount(closePeriodDialogs)

function closePeriodDialogs() {
  periodDialogVisible.value = false
  enabledDialogVisible.value = false
  rulesDialogVisible.value = false
  rules.value = []
  loadingRules.value = false
  ++ruleLoadSequence
  presetDialogVisible.value = false
  pendingPresetAdoption.value = null
  adoptingPreset.value = false
  loadingPresets.value = false
  ++presetLoadSequence
}

watch([periodDialogVisible, () => periodForm.year], async ([visible, year], _previous, onCleanup) => {
  loadingCreateMonth.value = false
  createMonthHint.value = ''
  if (!visible || editingPeriod.value) return

  Object.assign(periodForm, { month: undefined, periodName: '', startDate: '', endDate: '' })
  if (!isDatedYear(year) || !canManagePeriods()) return

  const generation = tenantQueryContext.generation
  let active = true
  onCleanup(() => { active = false })
  const isCurrent = () => active && isPeriodContextCurrent(generation)
  loadingCreateMonth.value = true
  try {
    const months = new Set((await readPeriodRows(year)).map(row => row.month))
    if (!isCurrent()) return

    let month = months.size ? Math.min(...months) : 1
    if (month > 1) {
      // 上年12月已存在时从本年1月补缺，否则保留本年可能的非1月建账起点。
      const previousPeriods = await readPeriodRows(year - 1)
      if (!isCurrent()) return
      if (previousPeriods.some(row => row.month === 12)) month = 1
    }
    while (months.has(month)) month += 1
    if (month > 12) {
      createMonthHint.value = '所选年度没有可补建月份，请选择其他年度。'
      return
    }
    Object.assign(periodForm, {
      month,
      periodName: `${year}年${month}月`,
      startDate: monthStart(year, month),
      endDate: monthEnd(year, month)
    })
  } catch (error) {
    if (isCurrent()) createMonthHint.value = getApiErrorMessage(error, '查询可补建月份失败')
  } finally {
    if (isCurrent()) loadingCreateMonth.value = false
  }
}, { flush: 'sync' })

async function submitPeriod() {
  const generation = tenantQueryContext.generation
  const row = editingPeriod.value
  const { year, month } = periodForm
  const isCurrent = () => periodDialogVisible.value && isPeriodContextCurrent(generation)
    && editingPeriod.value === row && periodForm.year === year && periodForm.month === month
  if (savingPeriod.value || year == null || month == null || !isCurrent() || !canManagePeriods()
    || (row ? row.tenantCode !== tenantCode || row.status !== '进行中' : !isDatedYear(year))) return

  savingPeriod.value = true
  try {
    const valid = await periodFormRef.value?.validate().catch(() => false)
    if (!valid || !isCurrent() || !canManagePeriods()) return
    if (row) {
      await updateAccountingPeriod(row.id, {
        tenantCode,
        periodName: periodForm.periodName,
        startDate: row.startDate,
        endDate: row.endDate
      })
    } else {
      await createAccountingPeriod({
        tenantCode,
        year,
        month,
        periodName: periodForm.periodName,
        startDate: monthStart(year, month),
        endDate: monthEnd(year, month)
      })
    }
    if (!isCurrent()) return
    ElMessage.success(row ? '期间已保存' : '期间已新增')
    periodDialogVisible.value = false
    await loadPage()
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '保存期间失败'))
  } finally {
    savingPeriod.value = false
  }
}

function openEnabledDialog() {
  if (!canManagePeriods() || enabledDialogVisible.value || savingEnabled.value) return
  enabledForm.year = isDatedYear(filters.year) ? filters.year : undefined
  enabledDialogVisible.value = true
}

watch([enabledDialogVisible, () => enabledForm.year, () => tenantQueryContext.generation], async ([visible, year, generation], previous, onCleanup) => {
  periodsForEnabled.value = []
  enabledForm.month = undefined
  loadingEnabledPeriods.value = false
  enabledPeriodsError.value = ''
  if (!visible || !isDatedYear(year) || !canManagePeriods()) return

  const loginInstance = window.localStorage.getItem('fms_login_instance')
  let active = true
  onCleanup(() => { active = false })
  const isCurrent = () => active && isPeriodContextCurrent(generation)
    && loginInstance === window.localStorage.getItem('fms_login_instance')
  loadingEnabledPeriods.value = true
  try {
    const rows = await readPeriodRows(year)
    if (!isCurrent() || !canManagePeriods()) return
    periodsForEnabled.value = rows.filter(row => row.status !== '已结账')
    if (!previous?.[0]) {
      enabledForm.month = (periodsForEnabled.value.find(row => row.id === enabledPeriod.value?.periodId)
        ?? periodsForEnabled.value[0])?.month
    }
  } catch (error) {
    if (isCurrent()) enabledPeriodsError.value = getApiErrorMessage(error, '查询可选启用期间失败')
  } finally {
    if (isCurrent()) loadingEnabledPeriods.value = false
  }
}, { flush: 'sync' })

async function submitEnabledPeriod() {
  const selected = selectedEnabledPeriod.value
  if (!selected || !enabledDialogVisible.value || savingEnabled.value || loadingEnabledPeriods.value || !canManagePeriods()) return
  const generation = tenantQueryContext.generation
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const isCurrent = () => enabledDialogVisible.value && isPeriodContextCurrent(generation) && canManagePeriods()
    && selectedEnabledPeriod.value === selected && loginInstance === window.localStorage.getItem('fms_login_instance')
  savingEnabled.value = true
  try {
    const updated = await updateEnabledAccountingPeriod({
      tenantCode,
      year: selected.year,
      month: selected.month
    })
    if (!isCurrent()) return
    if (updated.tenantCode !== tenantCode || updated.year !== selected.year || updated.month !== selected.month
      || updated.periodId !== selected.id) throw new Error('启用期间保存结果归属不可核')
    filters.year = selected.year
    enabledDialogVisible.value = false
    ElMessage.success('启用期间已调整')
    await loadPage()
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '调整启用期间失败'))
  } finally {
    savingEnabled.value = false
  }
}

async function confirmDelete(row: AccountingPeriod) {
  await ElMessageBox.confirm(`确认删除 ${row.periodName}？`, '删除期间', { type: 'warning' })
  try {
    await deleteAccountingPeriod(row.id, tenantCode)
    ElMessage.success('期间已删除')
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '删除期间失败'))
  }
}

function openDetail(row: AccountingPeriod) {
  selectedPeriod.value = row
  carryResult.value = null
  closingResult.value = null
  resultTitle.value = '期间详情'
  resultDialogVisible.value = true
}

async function simulate(row: AccountingPeriod) {
  try {
    carryResult.value = await simulateCarryForward(row.id)
    closingResult.value = null
    selectedPeriod.value = null
    resultTitle.value = '结转预览结果'
    resultDialogVisible.value = true
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '结转预览失败'))
  }
}

async function carryForward(row: AccountingPeriod) {
  await ElMessageBox.confirm(`确认对 ${row.periodName} 执行期末结转？`, '期末结转', { type: 'warning' })
  try {
    carryResult.value = await executeCarryForward(row.id)
    closingResult.value = null
    selectedPeriod.value = null
    resultTitle.value = '期末结转结果'
    resultDialogVisible.value = true
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '期末结转失败'))
  }
}

async function cancelCarry(row: AccountingPeriod) {
  await ElMessageBox.confirm(
    `确认撤销 ${row.periodName} 的期末结转？系统将清理本次结转状态和草稿凭证计数。`,
    '撤销结转',
    { type: 'warning' }
  )
  try {
    selectedPeriod.value = await cancelCarryForward(row.id)
    carryResult.value = null
    closingResult.value = null
    resultTitle.value = '撤销结转结果'
    resultDialogVisible.value = true
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '撤销结转失败'))
  }
}

async function closingCheck(row: AccountingPeriod) {
  try {
    closingResult.value = await closingCheckAccountingPeriod(row.id)
    carryResult.value = null
    selectedPeriod.value = null
    resultTitle.value = '结账预检结果'
    resultDialogVisible.value = true
    ElMessage[closingResult.value.canClose ? 'success' : 'warning'](
      closingResult.value.canClose ? '结账预检通过' : '结账预检不通过，请查看阻断项'
    )
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '结账预检失败'))
  }
}

function openVoucherFilter(reference: string) {
  const periodParts = closingResult.value?.periodId.split('-') || []
  router.push({
    path: '/vouchers',
    query: {
      q: reference,
      year: periodParts[1] || String(filters.year),
      month: periodParts[2] || ''
    }
  })
}

async function accountClose(row: AccountingPeriod) {
  await ElMessageBox.confirm(`确认对 ${row.periodName} 关账？系统会重新执行结账预检，关账后本期账务数据将冻结。`, '关账确认', { type: 'warning' })
  try {
    selectedPeriod.value = await accountCloseAccountingPeriod(row.id)
    carryResult.value = null
    closingResult.value = null
    resultTitle.value = '关账结果'
    resultDialogVisible.value = true
    ElMessage.success('期间已关账')
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '关账失败'))
  }
}

async function cancelAccountClose(row: AccountingPeriod) {
  await ElMessageBox.confirm(`确认取消 ${row.periodName} 的关账？取消后期间回到已结转状态。`, '取消关账确认', { type: 'warning' })
  try {
    selectedPeriod.value = await cancelAccountCloseAccountingPeriod(row.id)
    carryResult.value = null
    closingResult.value = null
    resultTitle.value = '取消关账结果'
    resultDialogVisible.value = true
    ElMessage.success('已取消关账')
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '取消关账失败'))
  }
}

async function closePeriod(row: AccountingPeriod) {
  await ElMessageBox.confirm(`确认对 ${row.periodName} 结账？`, '结账确认', { type: 'warning' })
  try {
    await closeAccountingPeriod(row.id)
    ElMessage.success('期间已结账')
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '结账失败'))
  }
}

async function reverseClose(row: AccountingPeriod) {
  await ElMessageBox.confirm(`确认反结账 ${row.periodName}？`, '反结账确认', { type: 'warning' })
  try {
    selectedPeriod.value = await reverseCloseAccountingPeriod(row.id)
    carryResult.value = null
    closingResult.value = null
    resultTitle.value = '反结账影响'
    resultDialogVisible.value = true
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '反结账失败'))
  }
}

async function loadRules() {
  const generation = tenantQueryContext.generation
  if (!isPeriodContextCurrent(generation)) return
  const sequence = ++ruleLoadSequence
  const isCurrent = () => sequence === ruleLoadSequence && isPeriodContextCurrent(generation)
  rulesDialogVisible.value = true
  loadingRules.value = true
  try {
    const result = await listCarryForwardRules(tenantCode)
    if (isCurrent()) rules.value = result
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '结转规则读取失败'))
  } finally {
    if (sequence === ruleLoadSequence) loadingRules.value = false
  }
}

// 查看预置只需本企查看权。新采用和原请求重放都使用当前本企的期间管理权。
function presetSessionKey() {
  const storage = window.localStorage
  const login = storage.getItem('fms_login_instance')
  if (!login || !storage.getItem('fms_token') || !isPeriodContextCurrent(tenantQueryContext.generation)
    || !readPeriodPermissions().includes('period:view')) return null
  return `fms_carry_forward_adoption:${JSON.stringify([tenantCode, login,
    storage.getItem('fms_auth_source'), storage.getItem(CROSS_SESSION_STORAGE_KEY)])}`
}

function isPositiveDecimal(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value)
    && (value.length < 19 || value <= '9223372036854775807')
}

function readPendingPresetAdoption(key: string) {
  const pending = pendingPresetAdoptions.get(key)
  if (pending) return pending
  try {
    const raw = window.sessionStorage.getItem(key)
    if (!raw) return null
    const { requestKey, presetId, sourceVersionNo, expectedSourceRevision, targetYear } = JSON.parse(raw)
    if (typeof requestKey === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(requestKey)
      && isPositiveDecimal(presetId) && isPositiveDecimal(sourceVersionNo) && isPositiveDecimal(expectedSourceRevision)
      && isDatedYear(targetYear)) {
      return Object.freeze({ requestKey, presetId, sourceVersionNo, expectedSourceRevision, targetYear })
    }
  } catch { /* 浏览器会话存储不可读时，使用当前文档内的原请求。 */ }
  return null
}

function storePendingPresetAdoption(key: string, command: Readonly<CarryForwardPresetAdoption> | null) {
  pendingPresetAdoption.value = command
  if (command) pendingPresetAdoptions.set(key, command)
  else pendingPresetAdoptions.delete(key)
  try {
    if (command) window.sessionStorage.setItem(key, JSON.stringify(command))
    else window.sessionStorage.removeItem(key)
  } catch { /* 当前文档仍保留或清理相同的请求；服务端按原键判断结果。 */ }
}

async function openPresetDialog() {
  const key = presetSessionKey()
  if (!key || presetDialogVisible.value || adoptingPreset.value) return
  const generation = tenantQueryContext.generation
  const sequence = ++presetLoadSequence
  const isCurrent = () => sequence === presetLoadSequence && presetDialogVisible.value
    && isPeriodContextCurrent(generation) && key === presetSessionKey()
  pendingPresetAdoption.value = canManagePeriods() ? readPendingPresetAdoption(key) : null
  presetAdoptionError.value = ''
  availablePresets.value = []
  presetAvailableYear.value = undefined
  selectedPresetId.value = undefined
  selectedPresetYear.value = undefined
  loadingPresets.value = false
  presetDialogVisible.value = true
  if (pendingPresetAdoption.value) return

  loadingPresets.value = true
  const year = filters.year
  const [presets, periodsForYear] = await Promise.allSettled([
    listCarryForwardPresets(),
    canManagePeriods() && isDatedYear(year) ? readPeriodRows(year) : Promise.resolve([])
  ])
  if (!isCurrent()) return
  loadingPresets.value = false
  if (presets.status === 'fulfilled' && Array.isArray(presets.value)) availablePresets.value = presets.value
  else presetAdoptionError.value = presets.status === 'rejected'
    ? getApiErrorMessage(presets.reason, '系统预置模板读取失败') : '系统预置模板结果不可用'
  if (periodsForYear.status === 'fulfilled' && periodsForYear.value.length) presetAvailableYear.value = year
  else if (periodsForYear.status === 'rejected' && !presetAdoptionError.value) {
    presetAdoptionError.value = getApiErrorMessage(periodsForYear.reason, '目标年度的会计期间读取失败')
  }
}

function startPresetAdoption() {
  const key = presetSessionKey()
  const source = selectedPreset.value
  const targetYear = selectedPresetYear.value
  if (!key || !canManagePeriods() || loadingPresets.value || pendingPresetAdoption.value || adoptingPreset.value
    || !source || !isDatedYear(targetYear) || targetYear !== presetAvailableYear.value || targetYear !== filters.year) return
  if (!isPositiveDecimal(source.presetId) || !isPositiveDecimal(source.sourceVersionNo) || !isPositiveDecimal(source.sourceRevision)) {
    presetAdoptionError.value = '选定模板的来源版本不可用，请关闭后重新读取。'
    return
  }
  let requestKey: string
  try { requestKey = window.crypto.randomUUID() }
  catch { presetAdoptionError.value = '无法生成采用请求编号'; return }
  // 响应丢失时采用可能已提交，同一来源、年度和请求键才能回读原结果。
  storePendingPresetAdoption(key, Object.freeze({
    requestKey, presetId: source.presetId, sourceVersionNo: source.sourceVersionNo,
    expectedSourceRevision: source.sourceRevision, targetYear
  }))
  void submitPresetAdoption(true)
}

async function submitPresetAdoption(firstSubmission = false) {
  const command = pendingPresetAdoption.value
  const key = presetSessionKey()
  const generation = tenantQueryContext.generation
  const sequence = presetLoadSequence
  const isCurrent = () => sequence === presetLoadSequence && isPeriodContextCurrent(generation) && key === presetSessionKey()
  if (!command || !key || !presetDialogVisible.value || adoptingPreset.value || !canManagePeriods()) return
  presetAdoptionError.value = ''
  adoptingPreset.value = true
  try {
    const result = await adoptCarryForwardPreset(command)
    if (!isCurrent()) return
    if (!result || typeof result.ruleCode !== 'string' || !result.ruleCode.trim()
      || !isPositiveDecimal(result.ruleId) || !isPositiveDecimal(result.ruleVersionId)
      || result.presetId !== command.presetId || result.sourceVersionNo !== command.sourceVersionNo
      || result.sourceRevision !== command.expectedSourceRevision) {
      throw new Error('采用结果无法与原请求匹配')
    }
    storePendingPresetAdoption(key, null)
    presetDialogVisible.value = false
    ElMessage.success(`已采用系统预置结转模板，规则编码 ${result.ruleCode}`)
    void loadRules()
  } catch (error) {
    if (!isCurrent()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (status === 400 || status === 409 || (firstSubmission && (status === 401 || status === 403 || status === 404))) {
      storePendingPresetAdoption(key, null)
      if (status === 409) availablePresets.value = []
      presetAdoptionError.value = getApiErrorMessage(error, '采用请求未通过，请核对后重新选择')
    } else {
      presetAdoptionError.value = '尚未确认采用结果。请保留当前来源和目标年度，按原请求重试。'
    }
  } finally {
    if (isCurrent()) adoptingPreset.value = false
  }
}

function openCreateRuleDialog() {
  editingRule.value = null
  Object.assign(ruleForm, {
    tenantCode,
    ruleName: '',
    sourceScope: '指定科目',
    targetSubjectCode: '',
    direction: '借转贷',
    frequency: '每月',
    enabled: true
  })
  ruleDialogVisible.value = true
}

function openEditRuleDialog(row: CarryForwardRule) {
  if (row.systemPreset) return
  editingRule.value = row
  Object.assign(ruleForm, {
    tenantCode,
    ruleName: row.ruleName,
    sourceScope: row.sourceScope,
    targetSubjectCode: row.targetSubjectCode,
    direction: row.direction,
    frequency: row.frequency,
    enabled: row.enabled
  })
  ruleDialogVisible.value = true
}

async function submitRule() {
  const valid = await ruleFormRef.value?.validate()
  if (!valid) return
  savingRule.value = true
  try {
    if (editingRule.value) {
      await updateCarryForwardRule(editingRule.value.ruleCode, ruleForm)
      ElMessage.success('规则已保存')
    } else {
      await createCarryForwardRule(ruleForm)
      ElMessage.success('规则已新增')
    }
    ruleDialogVisible.value = false
    await loadRules()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '保存结转规则失败'))
  } finally {
    savingRule.value = false
  }
}

async function toggleRuleStatus(row: CarryForwardRule) {
  try {
    await updateCarryForwardRuleStatus(tenantCode, row.ruleCode, !row.enabled)
    ElMessage.success(row.enabled ? '规则已停用' : '规则已启用')
    await loadRules()
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '调整规则状态失败'))
  }
}

async function confirmDeleteRule(row: CarryForwardRule) {
  await ElMessageBox.confirm(`确认删除规则“${row.ruleName}”？`, '删除结转规则', { type: 'warning' })
  try {
    await deleteCarryForwardRule(tenantCode, row.ruleCode)
    ElMessage.success('规则已删除')
    await loadRules()
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '删除结转规则失败'))
  }
}

onMounted(loadPage)
watch([() => noticeTarget.value.year, () => noticeTarget.value.month], ([year, month]) => {
  if (route.path !== '/period' || month == null) return
  if (filters.year === year && filters.status === '') return
  if (filters.year !== year) {
    periods.value = []
    enabledPeriod.value = null
  }
  filters.year = year
  filters.status = ''
  void loadPage()
})
</script>

<style scoped>
.page-stack {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.page-header {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  align-items: flex-start;
  flex-wrap: wrap;
}

.page-header h2 {
  margin: 0 0 8px;
  font-size: 21px;
  color: #1f2937;
}

.page-header p {
  margin: 0;
  color: #6b7280;
  line-height: 1.5;
}

.period-line {
  margin-top: 8px !important;
  color: #374151 !important;
}

.button-row,
.row-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.action-wrap {
  justify-content: flex-end;
  max-width: 620px;
}

.page-alert,
.dialog-alert {
  margin-top: 4px;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.summary-item {
  border: 1px solid #dfe5ef;
  border-radius: 6px;
  background: #fff;
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.summary-item span {
  color: #6b7280;
}

.summary-item strong {
  font-size: 26px;
  color: #111827;
}

.filter-bar {
  padding: 14px 16px;
  border: 1px solid #dfe5ef;
  border-radius: 6px;
  background: #fff;
}

.filter-select {
  width: 150px;
}

.form-control {
  width: 100%;
}

.dialog-toolbar {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 12px;
}

.result-stack {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.result-stack h3 {
  margin: 0 0 6px;
  font-size: 16px;
}

.result-note {
  padding: 10px 12px;
  color: #4b5563;
  background: #f8fafc;
  border-top: 1px solid #e5e7eb;
}

.reference-link {
  margin-right: 8px;
}

:deep(.notice-target-row) {
  --el-table-tr-bg-color: var(--el-color-primary-light-9);
}

.result-stack p,
.result-stack ul {
  margin: 0;
}

@media (max-width: 960px) {
  .page-header {
    flex-direction: column;
  }

  .summary-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
