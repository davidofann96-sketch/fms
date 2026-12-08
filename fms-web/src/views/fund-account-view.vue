<template>
  <section class="page-stack fund-account-page">
    <div class="page-header">
      <div>
        <h2>资金账户</h2>
        <p>维护银行账户、现金账户、结算方式和账面余额口径。</p>
      </div>
      <div class="header-actions">
        <el-button v-if="canManageAccounts && activeTab === 'accounts'" :disabled="operationLocked" @click="openAccountCreate" type="primary">新增账户</el-button>
        <el-button v-if="canManageSettlements && activeTab === 'settlements'" :disabled="operationLocked" @click="openMethodCreate" type="primary">新增结算方式</el-button>
      </div>
    </div>

    <el-alert v-if="pending" type="warning" :closable="false" show-icon title="原操作结果尚未确认">
      <el-button link type="primary" :loading="submitting" @click="retryPending">按原请求核实</el-button>
    </el-alert>
    <el-tabs v-model="activeTab">
      <el-tab-pane v-if="canReadAccounts" label="资金账户" name="accounts">
        <div v-if="canManageAccounts" class="button-row batch-account-actions">
          <el-button :disabled="operationLocked || loadingAccounts || confirmingAccountBatch || !selectedAccounts.length"
            :loading="submitting && pending?.command.kind === 'accountStatusBatch'" @click="confirmBatchEnable">批量启用</el-button>
          <el-button disabled>批量停用</el-button>
          <span class="batch-account-hint">停用暂不可用，需先核实账户引用。</span>
          <span v-if="selectedAccounts.length">已选择 {{ selectedAccounts.length }} 个账户</span>
          <span v-else class="batch-account-hint">请先选择需要操作的数据。可勾选本页已停用的账户。</span>
          <el-button v-if="selectedAccounts.length" link type="primary" :disabled="operationLocked || confirmingAccountBatch"
            @click="clearAccountSelection">取消选择</el-button>
        </div>
        <el-form class="filter-bar" inline>
          <el-form-item label="关键词">
            <el-input v-model.trim="accountFilters.keyword" clearable placeholder="账户名称或账号" />
          </el-form-item>
          <el-form-item label="状态">
            <el-select v-model="accountFilters.status" clearable placeholder="全部" class="filter-select">
              <el-option label="启用" value="enabled" />
              <el-option label="停用" value="disabled" />
            </el-select>
          </el-form-item>
          <el-button @click="resetAccountFilters">重置</el-button>
          <el-button type="primary" @click="searchAccounts">查询</el-button>
        </el-form>

        <el-table ref="accountTable" v-loading="loadingAccounts" :data="accounts" row-key="accountId" border
          empty-text="暂无资金账户" @selection-change="selectedAccounts = $event">
          <el-table-column v-if="canManageAccounts" type="selection" width="48" :selectable="canSelectAccount" />
          <el-table-column prop="accountCode" label="账户编码" width="110" />
          <el-table-column prop="accountName" label="账户名称" min-width="150" show-overflow-tooltip />
          <el-table-column prop="accountTypeName" label="账户类型" width="90" />
          <el-table-column label="账号" width="100">
            <template #default="{ row }">{{ row.maskedAccountNo || '-' }}</template>
          </el-table-column>
          <el-table-column label="关联科目" min-width="130" show-overflow-tooltip>
            <template #default="{ row }">{{ row.subjectCode }} {{ row.subjectName }}</template>
          </el-table-column>
          <el-table-column label="状态" width="80">
            <template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag></template>
          </el-table-column>
          <el-table-column label="操作" width="220">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button size="small" @click="showAccount(row)">详情</el-button>
                <el-button v-if="canManageAccounts" size="small" :disabled="operationLocked" @click="openAccountEdit(row)">编辑</el-button>
                <el-button v-if="canManageAccounts && !row.enabled" size="small" :disabled="operationLocked" @click="enableAccount(row)">启用</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination v-model:current-page="accountPage" :page-size="accountPageSize" :total="accountTotal"
          layout="total, prev, pager, next" />
      </el-tab-pane>

      <el-tab-pane v-if="canReadSettlements" label="结算方式" name="settlements">
        <el-table v-loading="loadingMethods" :data="methods" row-key="methodId" border empty-text="暂无结算方式">
          <el-table-column prop="methodCode" label="结算编码" width="160" />
          <el-table-column prop="methodName" label="结算名称" min-width="180" />
          <el-table-column label="来源" width="100">
            <template #default="{ row }">{{ row.systemPreset ? '系统预置' : '企业自定义' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag></template>
          </el-table-column>
          <el-table-column label="操作" width="180" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button v-if="canManageSettlements" size="small" :disabled="operationLocked" @click="openMethodEdit(row)">编辑</el-button>
                <el-button v-if="canManageSettlements && !row.enabled" size="small" :disabled="operationLocked" @click="enableMethod(row)">启用</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="detailVisible" title="资金账户详情" width="620px" @close="clearAccountDetail">
      <el-descriptions v-if="accountDetail" :column="1" border>
        <el-descriptions-item label="账户名称">{{ accountDetail.accountName }}</el-descriptions-item>
        <el-descriptions-item label="关联科目">{{ accountDetail.subjectCode }} {{ accountDetail.subjectName }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ accountDetail.enabled ? '启用' : '停用' }}</el-descriptions-item>
        <template v-if="accountDetail.accountType === 'BANK'">
          <el-descriptions-item label="开户银行">{{ accountDetail.bankName || '-' }}</el-descriptions-item>
          <el-descriptions-item label="支行信息">{{ accountDetail.branchInfo || '-' }}</el-descriptions-item>
          <el-descriptions-item v-if="accountDetail.bankAccountNo || accountDetail.maskedAccountNo" label="账号">
            <span class="detail-account-number">{{ accountDetail.bankAccountNo || accountDetail.maskedAccountNo }}</span>
          </el-descriptions-item>
        </template>
      </el-descriptions>
    </el-dialog>

    <el-dialog v-model="accountVisible" :title="editingAccount ? '编辑账户' : '新增账户'" width="720px"
      :show-close="!operationLocked" :close-on-click-modal="!operationLocked" :close-on-press-escape="!operationLocked">
      <el-form :model="accountForm" :disabled="operationLocked" label-width="110px">
        <div class="form-grid two-columns">
          <el-form-item label="账户类型" required>
            <el-radio-group v-model="accountForm.accountType" :disabled="Boolean(editingAccount)">
              <el-radio-button value="BANK">银行账户</el-radio-button>
              <el-radio-button value="CASH">现金账户</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item v-if="editingAccount" label="账户编码">
            <el-input :model-value="editingAccount.accountCode" readonly />
          </el-form-item>
          <el-form-item label="账户名称" required><el-input v-model.trim="accountForm.accountName" /></el-form-item>
          <el-form-item label="币种" required>
            <el-select v-model="accountForm.currencyCode" :disabled="Boolean(editingAccount)"><el-option label="人民币" value="CNY" /></el-select>
          </el-form-item>
          <el-form-item v-if="accountForm.accountType === 'BANK'" label="开户银行" required><el-input v-model.trim="accountForm.bankName" /></el-form-item>
          <el-form-item v-if="accountForm.accountType === 'BANK' && (!editingAccount || editingAccount.maskedAccountNo)"
              label="账号" :required="!editingAccount">
            <el-input v-if="editingAccount" :model-value="editingAccount.maskedAccountNo" readonly />
            <el-input v-else v-model="accountForm.bankAccountNo" autocomplete="off" />
          </el-form-item>
          <el-form-item v-if="accountForm.accountType === 'BANK'" label="支行信息"><el-input v-model.trim="accountForm.branchInfo" /></el-form-item>
          <el-form-item label="关联科目" required>
            <el-input v-if="editingAccount" :model-value="`${editingAccount.subjectCode} ${editingAccount.subjectName}`" readonly />
            <el-select v-else v-model="accountForm.subjectId" filterable
                :placeholder="accountForm.accountType === 'BANK' ? '搜索末级银行存款科目' : '搜索末级库存现金科目'">
              <el-option v-for="subject in fundSubjects" :key="subject.id" :label="subject.label" :value="subject.id" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="!editingAccount" label="启用状态"><el-switch v-model="accountForm.enabled" active-text="启用" inactive-text="停用" /></el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button :disabled="operationLocked" @click="accountVisible = false">取消</el-button>
        <el-button v-if="pending" type="primary" :loading="submitting" @click="retryPending">按原请求核实</el-button>
        <el-button v-else type="primary" :loading="submitting" :disabled="editorVersionStale" @click="submitAccount">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="methodVisible" :title="editingMethod ? '编辑结算方式' : '新增结算方式'" width="520px"
      :show-close="!operationLocked" :close-on-click-modal="!operationLocked" :close-on-press-escape="!operationLocked">
      <el-form :model="methodForm" :disabled="operationLocked" label-width="110px">
        <el-form-item label="结算编码" required><el-input v-model.trim="methodForm.methodCode" :disabled="Boolean(editingMethod)" /></el-form-item>
        <el-form-item label="结算名称" required><el-input v-model.trim="methodForm.methodName" /></el-form-item>
        <el-form-item v-if="!editingMethod" label="启用状态"><el-switch v-model="methodForm.enabled" active-text="启用" inactive-text="停用" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="operationLocked" @click="methodVisible = false">取消</el-button>
        <el-button v-if="pending" type="primary" :loading="submitting" @click="retryPending">按原请求核实</el-button>
        <el-button v-else type="primary" :loading="submitting" :disabled="editorVersionStale" @click="submitMethod">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, h, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type TableInstance } from 'element-plus'
import {
  fundMasterOutcomeUnknown,
  fundMasterVersionConflict,
  getApiErrorMessage,
  getFundMasterAccount,
  listAccountingSubjects,
  listFundMasterAccounts,
  listFundMasterSettlementMethods,
  sendFundMasterOperation,
  type AccountingSubject,
  type FundMasterAccount,
  type FundMasterAccountDetail,
  type FundMasterOperation,
  type FundMasterSettlementMethod
} from '../api/p1'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

const tenantCode = () => window.localStorage.getItem('fms_tenant') || ''
const canReadAccounts = hasStoredPermission('bank_account:view')
const canReadSettlements = hasStoredPermission('settlement:view')
const canManageAccounts = canReadAccounts && hasStoredPermission('bank_account:manage')
const canManageSettlements = canReadSettlements && hasStoredPermission('settlement:manage')
const activeTab = ref(canReadAccounts ? 'accounts' : 'settlements')
const accounts = ref<FundMasterAccount[]>([])
const accountTable = ref<TableInstance>()
const selectedAccounts = ref<FundMasterAccount[]>([])
const confirmingAccountBatch = ref(false)
const methods = ref<FundMasterSettlementMethod[]>([])
const subjects = ref<AccountingSubject[]>([])
const loadingAccounts = ref(false)
const loadingMethods = ref(false)
const accountVisible = ref(false)
const methodVisible = ref(false)
const detailVisible = ref(false)
const accountDetail = ref<FundMasterAccountDetail | null>(null)
const editingAccount = ref<FundMasterAccount | null>(null)
const editingMethod = ref<FundMasterSettlementMethod | null>(null)
const editorVersionStale = ref(false)
const accountFilters = reactive({ keyword: '', status: '' })
const accountPage = ref(1)
const accountPageSize = 20
const accountTotal = ref(0)
let appliedFilters: { keyword?: string; enabled?: boolean } = {}
const accountForm = reactive({
  accountName: '', accountType: 'BANK' as 'CASH' | 'BANK', subjectId: '',
  bankName: '', bankAccountNo: '', branchInfo: '', currencyCode: 'CNY', enabled: true
})
const methodForm = reactive({ methodCode: '', methodName: '', enabled: true })
const fundSubjects = computed(() => subjects.value.flatMap(item =>
  item.subjectId && item.enabled && item.leaf && item.subjectCode.startsWith(accountForm.accountType === 'BANK' ? '1002' : '1001')
    ? [{ id: item.subjectId, label: `${item.subjectCode} ${item.subjectName}` }] : []))
let mounted = true
let accountSequence = 0
let methodSequence = 0
let detailSequence = 0
let subjectSequence = 0

function captureScope() {
  const generation = tenantQueryContext.generation
  const tenant = tenantCode()
  const login = window.localStorage.getItem('fms_login_instance')
  return () => mounted && tenant !== '' && tenantCode() === tenant && generation === tenantQueryContext.generation
    && window.localStorage.getItem('fms_login_instance') === login && !tenantQueryContext.changing
}

type PendingOperation = { command: FundMasterOperation; requestKey: string; current: () => boolean; uncertain: boolean }
const pending = ref<PendingOperation | null>(null)
const submitting = ref(false)
const operationLocked = computed(() => submitting.value || pending.value !== null)

function isFundMasterDecimal(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value)
}

function canSelectAccount(row: FundMasterAccount) {
  return !operationLocked.value && !loadingAccounts.value && row.enabled === false
    && isFundMasterDecimal(row.accountId) && isFundMasterDecimal(row.version)
}

function clearAccountSelection() {
  accountTable.value?.clearSelection()
  selectedAccounts.value = []
}

function resetAccountFilters() {
  Object.assign(accountFilters, { keyword: '', status: '' })
  void searchAccounts()
}

function searchAccounts() {
  appliedFilters = { keyword: accountFilters.keyword || undefined,
    enabled: accountFilters.status === '' ? undefined : accountFilters.status === 'enabled' }
  if (accountPage.value !== 1) {
    accountPage.value = 1
    return
  }
  void loadAccounts()
}

async function loadAccounts() {
  if (!canReadAccounts) return
  const sequence = ++accountSequence
  const current = captureScope()
  const applicable = () => current() && sequence === accountSequence
  if (!applicable()) return
  clearAccountSelection()
  loadingAccounts.value = true
  try {
    const result = await listFundMasterAccounts({ ...appliedFilters, page: accountPage.value, pageSize: accountPageSize })
    if (applicable()) {
      accounts.value = result.records
      accountTotal.value = result.total
    }
  } catch (error) {
    if (applicable()) {
      accounts.value = []
      accountTotal.value = 0
      ElMessage.error(getApiErrorMessage(error, '资金账户加载失败'))
    }
  } finally {
    if (applicable()) loadingAccounts.value = false
  }
}
async function loadMethods() {
  if (!canReadSettlements) return
  const sequence = ++methodSequence
  const current = captureScope()
  const applicable = () => current() && sequence === methodSequence
  if (!applicable()) return
  loadingMethods.value = true
  try {
    const result = await listFundMasterSettlementMethods()
    if (applicable()) methods.value = result
  } catch (error) {
    if (applicable()) {
      methods.value = []
      ElMessage.error(getApiErrorMessage(error, '结算方式加载失败'))
    }
  } finally {
    if (applicable()) loadingMethods.value = false
  }
}

async function openAccountCreate() {
  if (!canManageAccounts || operationLocked.value) return
  editingAccount.value = null
  editorVersionStale.value = false
  subjects.value = []
  Object.assign(accountForm, { accountName: '', accountType: 'BANK', subjectId: '',
    bankName: '', bankAccountNo: '', branchInfo: '', currencyCode: 'CNY', enabled: true })
  accountVisible.value = true
  const current = captureScope()
  const sequence = ++subjectSequence
  const year = Number(new Intl.DateTimeFormat('en-US', { timeZone: 'Asia/Shanghai', year: 'numeric' }).format(new Date()))
  try {
    const result = await listAccountingSubjects(tenantCode(), year)
    if (current() && sequence === subjectSequence && accountVisible.value && !editingAccount.value) {
      subjects.value = result.subjects
    }
  } catch (error) {
    if (current() && sequence === subjectSequence && accountVisible.value && !editingAccount.value) {
      ElMessage.error(getApiErrorMessage(error, '会计科目加载失败'))
    }
  }
}

function openAccountEdit(row: FundMasterAccount) {
  if (!canManageAccounts || operationLocked.value) return
  editingAccount.value = row
  editorVersionStale.value = false
  Object.assign(accountForm, { accountName: row.accountName, accountType: row.accountType, subjectId: '',
    bankName: row.bankName || '', bankAccountNo: '', branchInfo: row.branchInfo || '', currencyCode: row.currencyCode, enabled: row.enabled })
  accountVisible.value = true
}

function submitAccount() {
  if (!accountForm.accountName.trim() || (!editingAccount.value && !accountForm.subjectId)
    || (accountForm.accountType === 'BANK' && !accountForm.bankName.trim())) {
    ElMessage.warning('请完整填写账户必填项')
    return
  }
  const selected = editingAccount.value
  if (selected) {
    const bank = selected.accountType === 'BANK' ? { bankName: accountForm.bankName.trim(), branchInfo: accountForm.branchInfo.trim() } : {}
    void startOperation({ kind: 'editAccount', id: selected.accountId, data: {
      expectedAccountVersion: selected.version, accountName: accountForm.accountName.trim(), ...bank
    } })
    return
  }
  const common = { accountName: accountForm.accountName.trim(), currencyCode: accountForm.currencyCode,
    subjectId: accountForm.subjectId, enabled: accountForm.enabled }
  if (accountForm.accountType === 'CASH') {
    void startOperation({ kind: 'createAccount', data: { ...common, accountType: 'CASH' } })
    return
  }
  const bankAccountNo = accountForm.bankAccountNo
  if (!bankAccountNo.trim() || new TextEncoder().encode(bankAccountNo).length > 256) {
    ElMessage.warning('请输入有效账号，长度最多 256 字节')
    return
  }
  void startOperation({ kind: 'createAccount', data: { ...common, accountType: 'BANK',
    bankName: accountForm.bankName.trim(), bankAccountNo, branchInfo: accountForm.branchInfo.trim() } })
}

function enableAccount(row: FundMasterAccount) {
  void startOperation({ kind: 'accountStatus', id: row.accountId, data: { expectedAccountVersion: row.version, action: 'ENABLE' } })
}

async function confirmBatchEnable() {
  const current = captureScope()
  if (!canManageAccounts || !current() || confirmingAccountBatch.value || !selectedAccounts.value.length
    || selectedAccounts.value.some(row => !canSelectAccount(row))) return

  const selected = selectedAccounts.value.map(row => ({
    label: `${row.accountCode} ${row.accountName}`,
    item: { accountId: row.accountId, expectedAccountVersion: row.version }
  }))
  confirmingAccountBatch.value = true
  try {
    await ElMessageBox.confirm(h('div', [
      h('p', `确认启用以下 ${selected.length} 个资金账户？启用后仍需满足后续业务的账户使用条件，历史记录保留。`),
      h('ul', { style: { maxHeight: '40vh', overflowY: 'auto' } }, selected.map(row => h('li', row.label)))
    ]), '批量启用资金账户', { type: 'info', confirmButtonText: '启用', cancelButtonText: '取消' })
    if (current()) await startOperation({ kind: 'accountStatusBatch', data: { action: 'ENABLE', items: selected.map(row => row.item) } })
  } catch (error) {
    if (current() && error !== 'cancel' && error !== 'close') ElMessage.error('无法确认批量启用')
  } finally {
    confirmingAccountBatch.value = false
  }
}

function clearAccountDetail() {
  ++detailSequence
  accountDetail.value = null
}

async function showAccount(row: FundMasterAccount) {
  const current = captureScope()
  if (detailVisible.value || !current()) return
  clearAccountDetail()
  const sequence = detailSequence
  try {
    const detail = await getFundMasterAccount(row.accountId)
    if (!current() || sequence !== detailSequence) return
    if (detail.accountId !== row.accountId || detail.tenantCode !== tenantCode()) throw new Error('账户详情不一致')
    accountDetail.value = detail
    detailVisible.value = true
  } catch (error) {
    if (current() && sequence === detailSequence) ElMessage.error(getApiErrorMessage(error, '账户详情暂时无法读取'))
  }
}

function openMethodCreate() {
  if (!canManageSettlements || operationLocked.value) return
  editingMethod.value = null
  editorVersionStale.value = false
  Object.assign(methodForm, { methodCode: '', methodName: '', enabled: true })
  methodVisible.value = true
}
function openMethodEdit(row: FundMasterSettlementMethod) {
  if (!canManageSettlements || operationLocked.value) return
  editingMethod.value = row
  editorVersionStale.value = false
  Object.assign(methodForm, { methodCode: row.methodCode, methodName: row.methodName, enabled: row.enabled })
  methodVisible.value = true
}
function submitMethod() {
  if (!methodForm.methodCode || !methodForm.methodName) { ElMessage.warning('请完整填写结算方式'); return }
  const selected = editingMethod.value
  if (selected) {
    void startOperation({ kind: 'editSettlement', id: selected.methodId, data: {
      expectedVersion: selected.version, methodName: methodForm.methodName.trim()
    } })
  } else {
    void startOperation({ kind: 'createSettlement', data: { methodCode: methodForm.methodCode.trim(),
      methodName: methodForm.methodName.trim(), enabled: methodForm.enabled } })
  }
}

async function enableMethod(row: FundMasterSettlementMethod) {
  const current = captureScope()
  try {
    const { value } = await ElMessageBox.prompt('请输入启用原因', '启用结算方式', {
      inputValidator: (reason: string) => reason.trim().length > 0 || '请输入启用原因'
    })
    if (current()) void startOperation({ kind: 'settlementStatus', id: row.methodId,
      data: { expectedVersion: row.version, action: 'ENABLE', reason: value.trim() } })
  } catch { /* 取消时没有写入。 */ }
}

async function startOperation(command: FundMasterOperation) {
  if (operationLocked.value) return
  const current = captureScope()
  if (!current()) return
  let requestKey: string
  try { requestKey = crypto.randomUUID() }
  catch { ElMessage.error('无法生成原请求编号'); return }
  pending.value = { command, requestKey, current, uncertain: false }
  await retryPending()
}

async function retryPending() {
  const original = pending.value
  if (!original || !original.current() || submitting.value) return
  submitting.value = true
  const command = original.command
  const batch = command.kind === 'accountStatusBatch'
  const account = batch || command.kind.endsWith('Account') || command.kind === 'accountStatus'
  try {
    const result = await sendFundMasterOperation(command, original.requestKey)
    if (!original.current()) return
    if (batch) {
      const items = command.data.items
      if (!result || !('items' in result) || result.committed !== true || !Array.isArray(result.items)
        || result.items.length !== items.length || items.some((item, index) => {
          const received = result.items[index]
          return !received || received.accountId !== item.accountId || !isFundMasterDecimal(received.version)
        })) throw new Error('原请求回执不完整')
    } else {
      if (!result || !('version' in result)) throw new Error('原请求回执不完整')
      const resultId = account ? result.accountId : result.methodId
      if (!isFundMasterDecimal(resultId) || !isFundMasterDecimal(result.version)
        || ('id' in command && command.id !== resultId)) throw new Error('原请求回执不完整')
    }
    pending.value = null
    if (account) accountVisible.value = false
    else methodVisible.value = false
    ElMessage.success(batch ? `已启用 ${command.data.items.length} 个账户` : '保存成功')
    await (account ? loadAccounts() : loadMethods())
  } catch (error) {
    if (!original.current()) return
    if (original.uncertain || fundMasterOutcomeUnknown(error)) {
      original.uncertain = true
      ElMessage.warning('操作结果尚未确认，请按原请求核实。')
      return
    }
    pending.value = null
    if (fundMasterVersionConflict(error)) {
      if (batch) {
        ElMessage.warning(getApiErrorMessage(error, '有账户记录已变化，请重新选择并核对。'))
      } else {
        editorVersionStale.value = true
        ElMessage.warning('记录已变化。请重新打开编辑页，核对后再提交。')
      }
      await (account ? loadAccounts() : loadMethods())
    } else {
      ElMessage.error(getApiErrorMessage(error, '资金主档操作失败'))
    }
  } finally {
    if (original.current()) submitting.value = false
  }
}

watch(accountPage, () => { void loadAccounts() })
watch(() => accountForm.accountType, accountType => {
  accountForm.subjectId = ''
  if (accountType === 'CASH') accountForm.bankAccountNo = ''
}, { flush: 'sync' })
watch(accountVisible, visible => { if (!visible) accountForm.bankAccountNo = '' })
watch(() => tenantQueryContext.generation, () => {
  detailVisible.value = false
  clearAccountDetail()
}, { flush: 'sync' })
watch(() => tenantQueryContext.generation, () => {
  accountVisible.value = false
  methodVisible.value = false
  pending.value = null
  submitting.value = false
  clearAccountSelection()
  accounts.value = []
  methods.value = []
  subjects.value = []
  accountTotal.value = 0
  loadingAccounts.value = false
  loadingMethods.value = false
})
function warnBeforeUnload(event: BeforeUnloadEvent) {
  if (pending.value?.current()) event.preventDefault()
}

onMounted(async () => {
  window.addEventListener('beforeunload', warnBeforeUnload)
  await Promise.all([loadAccounts(), loadMethods()])
})
onUnmounted(() => {
  mounted = false
  clearAccountDetail()
  accountForm.bankAccountNo = ''
  pending.value = null
  window.removeEventListener('beforeunload', warnBeforeUnload)
})
</script>

<style scoped>
.fund-account-page { width: 100%; min-width: 0; }
.batch-account-actions { margin-bottom: 12px; }
.batch-account-hint { color: var(--el-text-color-regular); font-size: 13px; }
.filter-select { width: 140px; }
.detail-account-number { overflow-wrap: anywhere; }
.two-columns { display: grid; grid-template-columns: 1fr 1fr; gap: 0 18px; }
@media (max-width: 800px) { .two-columns { grid-template-columns: 1fr; } }
</style>
