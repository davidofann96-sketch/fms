<template>
  <section class="page-stack depreciation-page">
    <div class="page-header">
      <div>
        <h2>折旧管理</h2>
        <p>配置自动折旧后，系统在次月 1 日校验并直接生成上月折旧明细和草稿凭证；执行记录进入审计日志。</p>
      </div>
      <div class="header-actions">
        <el-button v-if="canManageRule" type="primary" @click="openAutoSetting">自动折旧配置</el-button>
        <el-button v-if="canConfigureVoucherTemplate" @click="goDepreciationVoucherTemplate">配置凭证模板</el-button>
        <el-button v-if="canExecuteTask && canCreateVoucher" :loading="posting" @click="confirmPostDepreciation">生成本期折旧草稿</el-button>
      </div>
    </div>

    <el-form class="filter-bar" inline>
      <el-form-item label="年度">
        <el-select v-model="selectedYear" class="filter-select" @change="loadPeriods">
          <el-option v-for="year in years" :key="year" :label="`${year}年`" :value="year" />
        </el-select>
      </el-form-item>
      <el-form-item label="会计期间">
        <el-select v-model="selectedMonth" class="filter-select" placeholder="请选择已有期间" @change="loadPeriodData">
          <el-option v-for="period in periods" :key="period.id" :label="period.periodName" :value="period.month" />
        </el-select>
      </el-form-item>
      <el-button @click="loadPeriodData">刷新</el-button>
    </el-form>

    <section class="section-block">
      <div class="section-heading">
        <div><h3>折旧明细与凭证</h3><p>自动或人工生成的折旧结果均在此留痕，可追溯资产、折旧规则、计算快照和凭证。</p></div>
        <el-tag :type="autoEnabled ? 'success' : 'info'">自动折旧{{ autoEnabled ? '已启用' : '未启用' }}</el-tag>
      </div>
        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="人工处理入口：未记账草稿可撤销后修正资产卡片、工作量或模板并重新计提；已复核或已记账凭证须先按凭证规则退回或冲销，系统保留完整审计记录。"
        />
        <el-table :data="batchRows" border empty-text="暂无折旧明细">
          <el-table-column prop="batchNo" label="批次编号" min-width="160" />
          <el-table-column label="会计期间" width="120">
            <template #default="{ row }">{{ row.year }}-{{ String(row.month).padStart(2, '0') }}</template>
          </el-table-column>
          <el-table-column prop="assetCount" label="资产数量" width="100" align="right" />
          <el-table-column label="计提金额" width="130" align="right">
            <template #default="{ row }">{{ money(row.totalAmount) }}</template>
          </el-table-column>
          <el-table-column prop="voucherInternalNo" label="凭证编号" min-width="150" />
          <el-table-column label="状态" width="100">
            <template #default="{ row }"><el-tag>{{ depreciationBatchStatusText(row.status) }}</el-tag></template>
          </el-table-column>
          <el-table-column label="操作" width="180" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button size="small" @click="openBatchDetail(row)">详情</el-button>
                <el-button size="small" type="primary" @click="openVoucher(row)">查看凭证</el-button>
                <el-button
                  v-if="canAdjustTask && canVoidVoucher && row.status === 'POSTED'"
                  size="small"
                  type="danger"
                  :loading="cancellingBatchId === row.batchId"
                  @click="confirmCancelDepreciation(row)"
                >
                  撤销计提
                </el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
    </section>

    <el-dialog v-model="autoSettingVisible" title="自动折旧配置" width="720px">
      <el-form label-width="128px">
        <el-form-item label="启用自动折旧">
          <el-switch v-model="autoSettingFormEnabled" aria-label="启用自动折旧" />
        </el-form-item>
      </el-form>
      <el-descriptions :column="2" border>
        <el-descriptions-item label="执行口径">次月 1 日处理上月</el-descriptions-item>
        <el-descriptions-item label="生成结果">折旧明细 + 一张按部门汇总的草稿凭证</el-descriptions-item>
        <el-descriptions-item label="凭证后续">不自动复核、不自动记账</el-descriptions-item>
        <el-descriptions-item label="凭证模板">固定资产 / 折旧计提</el-descriptions-item>
        <el-descriptions-item label="追溯范围">资产、折旧参数、公式、模板、科目、维度、计算快照</el-descriptions-item>
      </el-descriptions>
      <el-alert v-if="settingBlockers.length" class="blocker-alert" type="error" :closable="false" show-icon :title="settingBlockers.join('；')" />
      <template #footer>
        <el-button v-if="canConfigureVoucherTemplate" @click="goDepreciationVoucherTemplate">编辑凭证模板</el-button>
        <el-button @click="autoSettingVisible = false">取消</el-button>
        <el-button type="primary" :loading="settingLoading" @click="saveAutoSetting">保存设置</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="batchDetailVisible" title="折旧批次详情" width="860px">
      <el-descriptions v-if="currentBatch" :column="3" border>
        <el-descriptions-item label="批次编号">{{ currentBatch.batchNo }}</el-descriptions-item>
        <el-descriptions-item label="会计期间">{{ currentBatch.year }}-{{ String(currentBatch.month).padStart(2, '0') }}</el-descriptions-item>
        <el-descriptions-item label="凭证编号">{{ currentBatch.voucherInternalNo }}</el-descriptions-item>
        <el-descriptions-item label="资产数量">{{ currentBatch.assetCount }}</el-descriptions-item>
        <el-descriptions-item label="计提金额">{{ money(currentBatch.totalAmount) }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ depreciationBatchStatusText(currentBatch.status) }}</el-descriptions-item>
        <el-descriptions-item label="凭证模板">固定资产 / 折旧计提（已固化生成时版本）</el-descriptions-item>
        <el-descriptions-item label="会计来源">固定资产折旧明细</el-descriptions-item>
        <el-descriptions-item label="追溯口径">资产卡片参数、计算公式、部门、科目、凭证</el-descriptions-item>
      </el-descriptions>
      <el-table :data="currentBatch?.details || []" border class="detail-table">
        <el-table-column prop="assetCode" label="资产编码" width="130" />
        <el-table-column prop="assetName" label="资产名称" min-width="160" />
        <el-table-column prop="departmentCode" label="部门" width="120" />
        <el-table-column prop="expenseSubjectCode" label="折旧费用科目" width="130" />
        <el-table-column prop="depreciationMethod" label="折旧方法" width="130" />
        <el-table-column label="规则参数" min-width="180">
          <template #default="{ row }">使用年限 {{ row.usefulYears }} 年；残值率 {{ row.residualRate }}%</template>
        </el-table-column>
        <el-table-column prop="calculationFormula" label="计算公式" min-width="260" />
        <el-table-column label="计提前累计折旧" width="140" align="right"><template #default="{ row }">{{ money(row.accumulatedBefore) }}</template></el-table-column>
        <el-table-column label="计提前净值" width="120" align="right"><template #default="{ row }">{{ money(row.netValueBefore) }}</template></el-table-column>
        <el-table-column label="本期折旧" width="120" align="right"><template #default="{ row }">{{ money(row.currentDepreciation) }}</template></el-table-column>
        <el-table-column label="计提后累计折旧" width="140" align="right"><template #default="{ row }">{{ money(row.accumulatedAfter) }}</template></el-table-column>
        <el-table-column label="期末净值" width="120" align="right"><template #default="{ row }">{{ money(row.netValueAfter) }}</template></el-table-column>
      </el-table>
      <template #footer>
        <el-button v-if="currentBatch?.voucherInternalNo" type="primary" @click="openVoucher(currentBatch)">查看凭证</el-button>
        <el-button @click="batchDetailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRoute } from 'vue-router'
import { hasStoredPermission } from '../utils/stored-permission'
import { noticePeriodTarget } from '../utils/notice-target-filter'
import {
  cancelAssetDepreciationBatch,
  executeAssetDepreciationTask,
  getAssetDepreciationAutoSetting,
  getAssetDepreciationReadiness,
  getApiErrorMessage,
  getAssetDepreciationBatch,
  listAssetDepreciationBatches,
  listAccountingPeriods,
  updateAssetDepreciationAutoSetting,
  type AccountingPeriod,
  type AssetDepreciationPostingResult,
} from '../api/p1'
const route = useRoute()
const noticeTarget = noticePeriodTarget(route.query, new Date().getFullYear())
const selectedYear = ref(noticeTarget.year)
const selectedMonth = ref<number | null>(noticeTarget.month)
const periods = ref<AccountingPeriod[]>([])

function goDepreciationVoucherTemplate() {
  window.location.href = '/voucher-templates?module=固定资产&type=折旧计提'
}
const batchRows = ref<AssetDepreciationPostingResult[]>([])
const currentBatch = ref<AssetDepreciationPostingResult | null>(null)
const batchDetailVisible = ref(false)
const posting = ref(false)
const settingLoading = ref(false)
const autoEnabled = ref(false)
const autoSettingVisible = ref(false)
const autoSettingFormEnabled = ref(false)
const settingBlockers = ref<string[]>([])
const cancellingBatchId = ref<number | null>(null)
const canManageRule = hasStoredPermission('asset_depreciation:rule:manage')
const canExecuteTask = hasStoredPermission('asset_depreciation:execute')
const canAdjustTask = hasStoredPermission('asset_depreciation:adjust')
const canCreateVoucher = hasStoredPermission('voucher:create')
const canVoidVoucher = hasStoredPermission('voucher:void')
const canConfigureVoucherTemplate = hasStoredPermission('voucher_template:view') && hasStoredPermission('voucher_template:manage')
const years = computed(() => Array.from({ length: 4 }, (_, index) => new Date().getFullYear() - index))

function tenantCode() { return window.localStorage.getItem('fms_tenant') || '' }
function money(value: number) { return Number(value || 0).toFixed(2) }
function depreciationBatchStatusText(status: string) {
  const labels: Record<string, string> = {
    POSTED: '已计提',
    CANCELLED: '已撤销'
  }
  return labels[status] || status
}

async function loadPeriods() {
  try {
    const result = await listAccountingPeriods({ tenantCode: tenantCode(), year: selectedYear.value })
    periods.value = result.periods.filter((item) => item.status !== '停用')
    if (!periods.value.some((item) => item.month === selectedMonth.value)) selectedMonth.value = periods.value[0]?.month ?? null
    await loadPeriodData()
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '会计期间加载失败')) }
}

async function loadPeriodData() {
  if (!selectedMonth.value) return
  try {
    const [depreciationBatches, setting] = await Promise.all([
      listAssetDepreciationBatches(tenantCode(), selectedYear.value, selectedMonth.value),
      getAssetDepreciationAutoSetting(tenantCode())
    ])
    batchRows.value = depreciationBatches
    autoEnabled.value = setting.enabled
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '折旧数据加载失败')) }
}

async function openBatchDetail(row: AssetDepreciationPostingResult) {
  try {
    currentBatch.value = await getAssetDepreciationBatch(tenantCode(), row.batchId)
    batchDetailVisible.value = true
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '折旧批次详情加载失败'))
  }
}

function openVoucher(row: AssetDepreciationPostingResult) {
  if (!row.voucherInternalNo) {
    ElMessage.warning('当前批次没有关联凭证')
    return
  }
  window.location.href = `/vouchers?keyword=${encodeURIComponent(row.voucherInternalNo)}`
}

async function confirmCancelDepreciation(row: AssetDepreciationPostingResult) {
  await ElMessageBox.confirm(
    `确认撤销折旧批次 ${row.batchNo}？系统将作废关联草稿凭证，并恢复资产到计提前状态。`,
    '撤销计提确认',
    { type: 'warning' }
  )
  cancellingBatchId.value = row.batchId
  try {
    await cancelAssetDepreciationBatch(tenantCode(), row.batchId)
    ElMessage.success('折旧计提已撤销')
    await loadPeriodData()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '撤销计提失败'))
  } finally {
    cancellingBatchId.value = null
  }
}

async function confirmPostDepreciation() {
  if (!selectedMonth.value) { ElMessage.warning('请选择会计期间'); return }
  const readiness = await getAssetDepreciationReadiness(tenantCode(), selectedYear.value, selectedMonth.value)
  if (!readiness.ready) { ElMessage.error(readiness.blockers.join('；')); return }
  await ElMessageBox.confirm(
    `确认生成 ${selectedYear.value} 年 ${selectedMonth.value} 月折旧明细和草稿凭证？`,
    '生成折旧草稿确认',
    { type: 'warning' }
  )
  posting.value = true
  try {
    const result = await executeAssetDepreciationTask(tenantCode(), selectedYear.value, selectedMonth.value)
    if (result.status === '校验失败') throw new Error(result.blockers.join('；'))
    ElMessage.success(`已生成折旧草稿凭证：${result.voucherInternalNo}`)
    await loadPeriodData()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '生成折旧草稿失败'))
  } finally {
    posting.value = false
  }
}

async function openAutoSetting() {
  autoSettingVisible.value = true
  autoSettingFormEnabled.value = autoEnabled.value
  settingBlockers.value = []
}

async function saveAutoSetting() {
  if (!selectedMonth.value) { ElMessage.warning('请选择用于启用检查的会计期间'); return }
  settingLoading.value = true
  try {
    settingBlockers.value = []
    if (autoSettingFormEnabled.value) {
      const readiness = await getAssetDepreciationReadiness(tenantCode(), selectedYear.value, selectedMonth.value)
      if (!readiness.ready) { settingBlockers.value = readiness.blockers; return }
    }
    const setting = await updateAssetDepreciationAutoSetting(tenantCode(), autoSettingFormEnabled.value, selectedYear.value, selectedMonth.value)
    autoEnabled.value = setting.enabled
    ElMessage.success(setting.enabled ? '自动折旧已启用' : '自动折旧已停用')
    autoSettingVisible.value = false
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '自动折旧设置失败'))
  } finally { settingLoading.value = false }
}

onMounted(loadPeriods)
</script>

<style scoped>
.depreciation-page { width: 100%; min-width: 0; overflow: hidden; }
.depreciation-page > * { width: 100%; min-width: 0; max-width: 100%; }
.filter-select { width: 160px; }
.depreciation-summary { margin-bottom: 16px; }
.automation-bar { display: flex; align-items: center; justify-content: space-between; gap: 16px; padding: 14px 16px; margin-bottom: 14px; border: 1px solid var(--el-border-color-light); border-radius: 6px; }
.automation-bar div { display: flex; flex-direction: column; gap: 4px; }
.automation-bar span { color: var(--el-text-color-secondary); font-size: 13px; }
.task-history { margin-top: 16px; }
.rule-table { margin: 16px 0; }
.depreciation-flow { margin: 18px 0; }
.depreciation-flow > strong { display: block; margin-bottom: 14px; }
.blocker-alert, .workload-table { margin-top: 14px; }
.detail-table { margin-top: 16px; }
.file-input { display: block; margin: 16px 0; }
@media (max-width: 760px) { .summary-grid { grid-template-columns: 1fr; } }
</style>
