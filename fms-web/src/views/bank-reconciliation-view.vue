<template>
  <section class="page-stack bank-reconciliation-page">
    <div class="page-header">
      <div>
        <h2>银行对账</h2>
        <p>导入银行对账单，匹配企业资金流水，生成银行存款余额调节表。</p>
      </div>
      <div class="header-actions">
        <el-dropdown trigger="click" @command="downloadTemplate">
          <el-button>模板下载</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="xlsx">Excel 模板</el-dropdown-item>
              <el-dropdown-item command="csv">CSV 模板</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button type="primary" @click="importVisible = true">导入对账单</el-button>
        <el-dropdown trigger="click" :disabled="!currentResult" @command="exportResult">
          <el-button :disabled="!currentResult">导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="xlsx">导出 Excel</el-dropdown-item>
              <el-dropdown-item command="csv">导出 CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button type="success" :disabled="!currentResult || currentResult.completed" @click="completeCurrent">完成对账</el-button>
      </div>
    </div>

    <el-form class="filter-bar" inline>
      <el-form-item label="年度">
        <el-select v-model="form.year" class="filter-select">
          <el-option v-for="year in yearOptions" :key="year" :label="`${year}年`" :value="year" />
        </el-select>
      </el-form-item>
      <el-form-item label="期间">
        <el-select v-model="form.month" class="filter-select">
          <el-option v-for="period in periods" :key="period.id" :label="`${period.month}月`" :value="period.month" />
        </el-select>
      </el-form-item>
      <el-form-item label="银行账户">
        <el-select v-model="form.accountCode" filterable class="form-control" placeholder="请选择银行账户">
          <el-option v-for="account in bankAccounts" :key="account.accountCode" :label="account.accountName" :value="account.accountCode" />
        </el-select>
      </el-form-item>
      <el-button type="primary" @click="selectExisting">查询</el-button>
    </el-form>

    <div class="summary-grid">
      <div class="summary-item"><span>已匹配</span><strong>{{ currentResult?.matched.length || 0 }}</strong></div>
      <div class="summary-item"><span>企业已记银行未达</span><strong>{{ currentResult?.companyUnmatched.length || 0 }}</strong></div>
      <div class="summary-item"><span>银行已记企业未达</span><strong>{{ currentResult?.bankUnmatched.length || 0 }}</strong></div>
      <div class="summary-item"><span>对账状态</span><strong>{{ currentResult?.completed ? '已完成' : '未完成' }}</strong></div>
    </div>

    <section v-if="currentResult" class="reconcile-layout">
      <el-card shadow="never">
        <template #header>已匹配</template>
        <el-table :data="currentResult.matched" border height="260" empty-text="暂无已匹配记录">
          <el-table-column prop="transactionNo" label="企业流水" width="150" />
          <el-table-column prop="statementLineId" label="银行流水ID" width="110" />
          <el-table-column prop="direction" label="方向" width="80" />
          <el-table-column label="金额" width="100"><template #default="{ row }">{{ money(row.amount) }}</template></el-table-column>
          <el-table-column prop="summary" label="摘要" min-width="160" />
        </el-table>
      </el-card>

      <el-card shadow="never">
        <template #header>企业已记银行未达</template>
        <el-table :data="currentResult.companyUnmatched" border height="260" empty-text="暂无企业未达">
          <el-table-column width="42">
            <template #default="{ row }"><el-radio v-model="selectedTransactionNo" :value="row.transactionNo" /></template>
          </el-table-column>
          <el-table-column prop="transactionNo" label="流水编号" width="150" />
          <el-table-column prop="direction" label="方向" width="80" />
          <el-table-column label="金额" width="100"><template #default="{ row }">{{ money(row.amount) }}</template></el-table-column>
          <el-table-column prop="summary" label="摘要" min-width="160" />
        </el-table>
      </el-card>

      <el-card shadow="never">
        <template #header>
          <div class="card-header-line">
            <span>银行已记企业未达</span>
            <el-button size="small" type="primary" :disabled="!selectedTransactionNo || !selectedStatementLineId" @click="manualMatch">手动匹配</el-button>
          </div>
        </template>
        <el-table :data="currentResult.bankUnmatched" border height="260" empty-text="暂无银行未达">
          <el-table-column width="42">
            <template #default="{ row }"><el-radio v-model="selectedStatementLineId" :value="row.statementLineId" /></template>
          </el-table-column>
          <el-table-column prop="statementLineId" label="流水ID" width="90" />
          <el-table-column prop="transactionDate" label="日期" width="110" />
          <el-table-column label="方向" width="80"><template #default="{ row }">{{ row.incomeAmount > 0 ? '收入' : '支出' }}</template></el-table-column>
          <el-table-column label="金额" width="100"><template #default="{ row }">{{ money(row.incomeAmount || row.expenseAmount) }}</template></el-table-column>
          <el-table-column prop="summary" label="摘要" min-width="160" />
          <el-table-column v-if="canRouteBankLine" label="处理" width="120" fixed="right">
            <template #default="{ row }"><el-button size="small" type="primary" @click="openRouteDialog(row)">生成企业流水</el-button></template>
          </el-table-column>
        </el-table>
      </el-card>
    </section>

    <el-card v-if="currentResult?.adjustment" shadow="never">
      <template #header>银行存款余额调节表</template>
      <el-descriptions border :column="3">
        <el-descriptions-item label="企业账面余额">{{ money(currentResult.adjustment.companyBookBalance) }}</el-descriptions-item>
        <el-descriptions-item label="银行对账单余额">{{ money(currentResult.adjustment.bankStatementBalance) }}</el-descriptions-item>
        <el-descriptions-item label="调节后差额">{{ money(currentResult.adjustment.difference) }}</el-descriptions-item>
        <el-descriptions-item label="银行已收企业未收">{{ money(currentResult.adjustment.bankReceivedCompanyUnreceived) }}</el-descriptions-item>
        <el-descriptions-item label="银行已付企业未付">{{ money(currentResult.adjustment.bankPaidCompanyUnpaid) }}</el-descriptions-item>
        <el-descriptions-item label="企业已收银行未收">{{ money(currentResult.adjustment.companyReceivedBankUnreceived) }}</el-descriptions-item>
        <el-descriptions-item label="企业已付银行未付">{{ money(currentResult.adjustment.companyPaidBankUnpaid) }}</el-descriptions-item>
        <el-descriptions-item label="企业调节后余额">{{ money(currentResult.adjustment.adjustedCompanyBalance) }}</el-descriptions-item>
        <el-descriptions-item label="银行调节后余额">{{ money(currentResult.adjustment.adjustedBankBalance) }}</el-descriptions-item>
      </el-descriptions>
    </el-card>

    <el-dialog v-model="importVisible" title="导入银行对账单" width="760px">
      <el-alert title="请使用企业视角填写收入金额或支出金额，二者必须且只能填写一项。" type="info" show-icon :closable="false" />
      <el-radio-group v-model="importMode" class="import-mode">
        <el-radio-button value="standard">标准模板</el-radio-button>
        <el-radio-button value="mapping">自定义列映射</el-radio-button>
      </el-radio-group>
      <div class="import-tools">
        <input ref="fileInput" class="hidden-input" type="file" accept=".csv,text/csv" @change="readImportFile" />
        <el-button @click="fileInput?.click()">选择 CSV 文件</el-button>
        <span class="muted-text">{{ importFileName || '未选择文件，也可以直接粘贴 CSV 内容' }}</span>
      </div>
      <el-form v-if="importMode === 'mapping'" class="mapping-grid" label-width="96px">
        <el-form-item label="日期列"><el-input v-model="importMapping.date" /></el-form-item>
        <el-form-item label="摘要列"><el-input v-model="importMapping.summary" /></el-form-item>
        <el-form-item label="收入列"><el-input v-model="importMapping.income" placeholder="如收入金额" /></el-form-item>
        <el-form-item label="支出列"><el-input v-model="importMapping.expense" placeholder="如支出金额" /></el-form-item>
        <el-form-item label="带符号金额列"><el-input v-model="importMapping.signedAmount" placeholder="可选，正数为收入、负数为支出" /></el-form-item>
        <el-form-item label="余额列"><el-input v-model="importMapping.balance" /></el-form-item>
        <el-form-item label="流水号列"><el-input v-model="importMapping.serial" /></el-form-item>
      </el-form>
      <el-input
        v-model="statementCsv"
        type="textarea"
        :rows="8"
        placeholder="字段示例：日期,摘要,收入金额,支出金额,余额,银行流水号&#10;2026-06-12,客户回款,500.00,,1500.00,B001"
      />
      <el-table v-if="previewRows.length" :data="previewRows" border class="preview-table">
        <el-table-column prop="transactionDate" label="日期" width="110" />
        <el-table-column prop="summary" label="摘要" min-width="160" />
        <el-table-column prop="incomeAmount" label="收入金额" width="110" />
        <el-table-column prop="expenseAmount" label="支出金额" width="110" />
        <el-table-column prop="balance" label="余额" width="110" />
        <el-table-column prop="bankSerialNo" label="银行流水号" width="130" />
      </el-table>
      <template #footer>
        <el-button @click="importVisible = false">取消</el-button>
        <el-button type="primary" :loading="importing" @click="runImport">导入</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="routeVisible" title="银行流水生成企业流水" width="620px">
      <el-alert type="warning" :closable="false" show-icon title="仅在银行流水尚无企业资金流水时使用；生成后仍需按规则生成凭证或关联已有凭证，系统不会重复制证。" />
      <el-descriptions v-if="routingLine" border :column="2" class="route-summary">
        <el-descriptions-item label="银行流水号">{{ routingLine.bankSerialNo || '-' }}</el-descriptions-item>
        <el-descriptions-item label="金额">{{ money(routingLine.incomeAmount || routingLine.expenseAmount) }}</el-descriptions-item>
        <el-descriptions-item label="摘要" :span="2">{{ routingLine.summary }}</el-descriptions-item>
      </el-descriptions>
      <el-form label-width="100px">
        <el-form-item label="结算方式" required><el-select v-model="routeForm.settlementMethodCode"><el-option v-for="method in enabledMethods" :key="method.methodCode" :label="method.methodName" :value="method.methodCode" /></el-select></el-form-item>
        <el-form-item label="对方"><el-input v-model.trim="routeForm.counterparty" /></el-form-item>
        <el-form-item label="处理说明"><el-input v-model.trim="routeForm.remark" type="textarea" :rows="2" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="routeVisible = false">取消</el-button><el-button type="primary" :loading="routing" @click="confirmRoute">确认生成并匹配</el-button></template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  completeBankReconciliation,
  getApiErrorMessage,
  importBankStatement,
  listAccountingPeriods,
  listBankReconciliations,
  listFundAccounts,
  listSettlementMethods,
  manualMatchBankReconciliation,
  routeBankStatementToFundTransaction,
  type AccountingPeriod,
  type BankStatementLineRecord,
  type BankReconciliationResult,
  type FundAccountRecord,
  type SettlementMethodRecord
} from '../api/p1'
import { downloadFile } from '../utils/download'
import { hasStoredPermission } from '../utils/stored-permission'

const tenantCode = () => window.localStorage.getItem('fms_tenant') || ''
const currentYear = new Date().getFullYear()
const yearOptions = Array.from({ length: 4 }, (_, index) => currentYear - index)
const periods = ref<AccountingPeriod[]>([])
const accounts = ref<FundAccountRecord[]>([])
const methods = ref<SettlementMethodRecord[]>([])
const results = ref<BankReconciliationResult[]>([])
const currentResult = ref<BankReconciliationResult | null>(null)
const importVisible = ref(false)
const importing = ref(false)
const statementCsv = ref('')
const fileInput = ref<HTMLInputElement | null>(null)
const importFileName = ref('')
const importMode = ref<'standard' | 'mapping'>('standard')
const importMapping = reactive({
  date: '日期',
  summary: '摘要',
  income: '收入金额',
  expense: '支出金额',
  signedAmount: '',
  balance: '余额',
  serial: '银行流水号'
})
const selectedTransactionNo = ref('')
const selectedStatementLineId = ref<number | ''>('')
const canRouteBankLine = hasStoredPermission('fund_reconciliation:manage') && hasStoredPermission('fund_flow:manage')
const routeVisible = ref(false)
const routing = ref(false)
const routingLine = ref<BankStatementLineRecord | null>(null)
const routeForm = reactive({ settlementMethodCode: '', counterparty: '', remark: '' })
const form = reactive({ year: currentYear, month: new Date().getMonth() + 1, accountCode: '' })

const bankAccounts = computed(() => accounts.value.filter(item => item.enabled && item.accountType === 'BANK'))
const enabledMethods = computed(() => methods.value.filter(item => item.enabled))
const previewRows = computed(() => normalizeRows(parseCsv(statementCsv.value)).slice(0, 5))

watch(() => form.year, async () => {
  await Promise.all([loadPeriods(), loadAccounts()])
  form.month = periods.value[0]?.month || form.month
})
watch(() => form.accountCode, () => loadSavedMapping())

function money(value: number) { return Number(value || 0).toFixed(2) }

async function loadPeriods() {
  const result = await listAccountingPeriods({ tenantCode: tenantCode(), year: form.year })
  periods.value = result.periods.filter(item => item.status !== '停用')
}
async function loadAccounts() {
  accounts.value = await listFundAccounts(tenantCode(), form.year)
  if (!form.accountCode) form.accountCode = bankAccounts.value[0]?.accountCode || ''
  loadSavedMapping()
}
async function loadResults() {
  results.value = await listBankReconciliations(tenantCode())
}
function selectExisting() {
  currentResult.value = results.value.find(item => item.year === form.year && item.month === form.month && item.accountCode === form.accountCode) || null
  selectedTransactionNo.value = ''
  selectedStatementLineId.value = ''
}
async function runImport() {
  const rows = parseCsv(statementCsv.value)
  const lines = normalizeRows(rows)
  if (!lines.length || !form.accountCode) {
    ElMessage.warning('请选择银行账户并粘贴银行对账单内容')
    return
  }
  importing.value = true
  try {
    currentResult.value = await importBankStatement({
      tenantCode: tenantCode(),
      year: form.year,
      month: form.month,
      accountCode: form.accountCode,
      lines
    })
    importVisible.value = false
    statementCsv.value = ''
    importFileName.value = ''
    saveMapping()
    await loadResults()
    ElMessage.success('银行对账单已导入并自动匹配')
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '银行对账单导入失败'))
  } finally {
    importing.value = false
  }
}
async function readImportFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  if (!file.name.toLowerCase().endsWith('.csv')) {
    ElMessage.warning('请选择 CSV 文件')
    input.value = ''
    return
  }
  statementCsv.value = await file.text()
  importFileName.value = file.name
  input.value = ''
}
async function manualMatch() {
  if (!currentResult.value || !selectedTransactionNo.value || !selectedStatementLineId.value) return
  try {
    currentResult.value = await manualMatchBankReconciliation({
      tenantCode: tenantCode(),
      reconciliationId: currentResult.value.reconciliationId,
      transactionNo: selectedTransactionNo.value,
      statementLineId: selectedStatementLineId.value
    })
    selectedTransactionNo.value = ''
    selectedStatementLineId.value = ''
    ElMessage.success('手动匹配已完成')
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '手动匹配失败'))
  }
}
function openRouteDialog(line: BankStatementLineRecord) {
  routingLine.value = line
  Object.assign(routeForm, {
    settlementMethodCode: enabledMethods.value.find(item => item.methodCode === 'BANK_TRANSFER')?.methodCode || enabledMethods.value[0]?.methodCode || '',
    counterparty: '', remark: '银行对账确认后生成企业资金流水'
  })
  routeVisible.value = true
}
async function confirmRoute() {
  if (!currentResult.value || !routingLine.value || !routeForm.settlementMethodCode) {
    ElMessage.warning('请选择结算方式'); return
  }
  routing.value = true
  try {
    const result = await routeBankStatementToFundTransaction({
      tenantCode: tenantCode(), reconciliationId: currentResult.value.reconciliationId,
      statementLineId: routingLine.value.statementLineId, ...routeForm
    })
    currentResult.value = result.reconciliation
    routeVisible.value = false
    ElMessage.success(`已生成企业流水 ${result.transaction.transactionNo}；可到资金流水中生成或关联凭证`)
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '银行流水处理失败')) }
  finally { routing.value = false }
}
async function completeCurrent() {
  if (!currentResult.value) return
  try {
    const adjustment = await completeBankReconciliation({ tenantCode: tenantCode(), reconciliationId: currentResult.value.reconciliationId })
    currentResult.value = { ...currentResult.value, completed: true, adjustment }
    ElMessage.success('对账已完成，余额调节表已生成')
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '完成对账失败'))
  }
}
async function downloadTemplate(format: 'csv' | 'xlsx') {
  const content = '日期,摘要,收入金额,支出金额,余额,银行流水号\n2026-06-12,客户回款,500.00,,1500.00,B001\n2026-06-13,供应商扣款,,300.00,1200.00,B002'
  const fileName = await downloadFile({
    fileName: `银行对账单模板-${form.year}.${format === 'xlsx' ? 'xls' : 'csv'}`,
    contentType: format === 'xlsx' ? 'application/vnd.ms-excel;charset=utf-8' : 'text/csv;charset=utf-8',
    content: `\uFEFF${content}`
  })
  ElMessage.success(`模板文件已生成：${fileName}`)
}
async function exportResult(format: 'csv' | 'xlsx') {
  if (!currentResult.value) return
  const lines = [
    '类型,编号,方向,金额,摘要',
    ...currentResult.value.matched.map(item => `已匹配,${item.transactionNo},${item.direction},${money(item.amount)},${item.summary}`),
    ...currentResult.value.companyUnmatched.map(item => `企业已记银行未达,${item.transactionNo},${item.direction},${money(item.amount)},${item.summary}`),
    ...currentResult.value.bankUnmatched.map(item => `银行已记企业未达,${item.statementLineId},${item.incomeAmount > 0 ? '收入' : '支出'},${money(item.incomeAmount || item.expenseAmount)},${item.summary}`)
  ]
  const fileName = await downloadFile({
    fileName: `银行对账结果-${form.year}-${String(form.month).padStart(2, '0')}.${format === 'xlsx' ? 'xls' : 'csv'}`,
    contentType: format === 'xlsx' ? 'application/vnd.ms-excel;charset=utf-8' : 'text/csv;charset=utf-8',
    content: `\uFEFF${lines.join('\n')}`
  })
  ElMessage.success(`导出文件已生成：${fileName}`)
}
function parseCsv(text: string) {
  return text.replace(/^\uFEFF/, '').split(/\r?\n/).filter(line => line.trim()).map(line => line.split(',').map(cell => cell.trim()))
}
function normalizeRows(rows: string[][]) {
  if (rows.length <= 1) return []
  if (importMode.value === 'standard') {
    return rows.slice(1).map(([transactionDate, summary, incomeAmount, expenseAmount, balance, bankSerialNo]) => ({
      transactionDate,
      summary,
      incomeAmount: Number(incomeAmount || 0),
      expenseAmount: Number(expenseAmount || 0),
      balance: Number(balance || 0),
      bankSerialNo: bankSerialNo || ''
    }))
  }
  const header = rows[0]
  const indexOf = (name: string) => name ? header.findIndex(item => item === name) : -1
  const indexes = {
    date: indexOf(importMapping.date),
    summary: indexOf(importMapping.summary),
    income: indexOf(importMapping.income),
    expense: indexOf(importMapping.expense),
    signedAmount: indexOf(importMapping.signedAmount),
    balance: indexOf(importMapping.balance),
    serial: indexOf(importMapping.serial)
  }
  return rows.slice(1).map(row => {
    const signed = indexes.signedAmount >= 0 ? Number(row[indexes.signedAmount] || 0) : 0
    const income = indexes.income >= 0 ? Number(row[indexes.income] || 0) : (signed > 0 ? signed : 0)
    const expense = indexes.expense >= 0 ? Number(row[indexes.expense] || 0) : (signed < 0 ? Math.abs(signed) : 0)
    return {
      transactionDate: indexes.date >= 0 ? row[indexes.date] : '',
      summary: indexes.summary >= 0 ? row[indexes.summary] : '',
      incomeAmount: income,
      expenseAmount: expense,
      balance: indexes.balance >= 0 ? Number(row[indexes.balance] || 0) : 0,
      bankSerialNo: indexes.serial >= 0 ? row[indexes.serial] : ''
    }
  })
}
function mappingKey() {
  return `fms_bank_reconciliation_mapping_${tenantCode()}_${form.accountCode}`
}
function loadSavedMapping() {
  if (!form.accountCode) return
  const saved = window.localStorage.getItem(mappingKey())
  if (!saved) return
  try {
    Object.assign(importMapping, JSON.parse(saved))
  } catch {
    window.localStorage.removeItem(mappingKey())
  }
}
function saveMapping() {
  if (importMode.value === 'mapping' && form.accountCode) {
    window.localStorage.setItem(mappingKey(), JSON.stringify(importMapping))
  }
}

onMounted(async () => {
  try {
    await Promise.all([loadPeriods(), loadAccounts(), loadResults(), listSettlementMethods(tenantCode()).then(data => { methods.value = data })])
    form.month = periods.value[0]?.month || form.month
    selectExisting()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '银行对账页面加载失败'))
  }
})
</script>

<style scoped>
.bank-reconciliation-page { width: 100%; min-width: 0; overflow: hidden; }
.reconcile-layout { display: grid; grid-template-columns: minmax(0, 1fr); gap: 16px; }
.card-header-line { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.import-tools { display: flex; align-items: center; gap: 12px; margin: 12px 0; }
.import-mode { margin-top: 12px; }
.mapping-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 12px; margin-top: 12px; }
.preview-table { margin-top: 12px; }
.route-summary { margin: 12px 0; }
.hidden-input { display: none; }
.muted-text { color: #606266; }
</style>
