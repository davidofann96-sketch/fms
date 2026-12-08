<template>
  <el-collapse>
    <el-collapse-item title="待补录记录" name="supplement">
      <el-form inline @submit.prevent="load">
        <el-form-item label="业务">
          <el-select v-model="ownerType" class="supplement-select">
            <el-option v-for="owner in owners" :key="owner.value" :label="owner.label" :value="owner.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="年度">
          <el-input-number v-model="year" :min="1" :max="9999" :precision="0" controls-position="right" />
        </el-form-item>
        <el-form-item>
          <el-button native-type="submit" type="primary" :loading="loading" :disabled="!ownerType || !year">查询</el-button>
        </el-form-item>
      </el-form>
      <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
      <template v-if="list">
        <el-alert v-if="!list.scopeKnown" title="部分规则适用范围无法核实" type="warning" :closable="false" show-icon />
        <el-form inline aria-label="待补录记录筛选" class="supplement-filters" @submit.prevent>
          <el-form-item label="期间">
            <el-select v-model="filters.periodId" clearable placeholder="全部期间" class="supplement-select">
              <el-option v-for="periodId in periods" :key="periodId" :label="periodId" :value="periodId" />
            </el-select>
          </el-form-item>
          <el-form-item label="科目"><el-input v-model.trim="filters.subject" clearable /></el-form-item>
          <el-form-item label="摘要或备注"><el-input v-model.trim="filters.summary" clearable /></el-form-item>
          <el-form-item label="借方或贷方金额">
            <el-input v-model.trim="filters.amount" inputmode="decimal" clearable />
          </el-form-item>
          <el-form-item label="状态">
            <el-select v-model="filters.status" clearable placeholder="全部状态" class="supplement-select">
              <el-option v-for="status in statuses" :key="status" :label="status" :value="status" />
            </el-select>
          </el-form-item>
          <el-form-item label="缺失维度">
            <el-select v-model="filters.dimension" clearable placeholder="全部维度" class="supplement-select">
              <el-option v-for="dimension in missingDimensions" :key="dimension" :label="dimensionLabel(dimension)" :value="dimension" />
            </el-select>
          </el-form-item>
          <el-form-item><el-button @click="resetFilters">重置</el-button></el-form-item>
        </el-form>
        <el-alert v-if="filters.amount && normalizedAmount === null" title="请输入有效的十进制金额" type="warning" :closable="false" />
        <div v-if="canEdit" class="supplement-actions">
          <el-button type="primary" :disabled="!selectedVisible.length" @click="openEditor(selectedVisible)">补录选中记录</el-button>
          <el-button :loading="importing" @click="fileInput?.click()">导入 Excel/CSV</el-button>
          <input ref="fileInput" type="file" accept=".xlsx,.csv" hidden @change="importFile" />
        </div>
        <el-table v-if="fileProblems.length" :data="fileProblems" border max-height="240" aria-label="补录文件错误">
          <el-table-column prop="rowNumber" label="文件行" width="90" />
          <el-table-column prop="subject" label="科目" min-width="100" />
          <el-table-column prop="message" label="原因和处理办法" min-width="300" />
        </el-table>
        <el-table :data="filteredRows" border :row-key="rowKey" empty-text="没有符合条件的待补录记录" @selection-change="selected = $event">
          <el-table-column v-if="canEdit" type="selection" :selectable="isEditable" width="48" />
          <el-table-column v-if="ownerType === 'VOUCHER'" label="原凭证" width="130">
            <template #default="{ row }">
              <el-button v-if="row.voucherId" link type="primary" @click="openVoucher(row.voucherId)">
                {{ row.documentNo || '查看凭证' }}
              </el-button>
            </template>
          </el-table-column>
          <el-table-column prop="periodId" label="期间" min-width="135" />
          <el-table-column label="科目" min-width="145">
            <template #default="{ row }">{{ row.subjectCode }} {{ row.subjectName || '' }}</template>
          </el-table-column>
          <el-table-column prop="summary" label="摘要或备注" min-width="120" show-overflow-tooltip />
          <el-table-column prop="debit" label="借方金额" min-width="105" align="right" />
          <el-table-column prop="credit" label="贷方金额" min-width="105" align="right" />
          <el-table-column prop="status" label="状态" width="90" />
          <el-table-column label="维度影响" min-width="190">
            <template #default="{ row }">{{ describeImpact(row) }}</template>
          </el-table-column>
          <el-table-column v-if="canEdit || canReview" label="操作" min-width="140">
            <template #default="{ row }">
              <el-button v-if="isEditable(row)" link type="primary" @click="openEditor([row])">补录</el-button>
              <el-button v-else-if="canReview && row.voucherId && needsDraft(row)" link type="primary" @click="openVoucher(row.voucherId)">
                {{ row.status === '已审核' ? '到凭证页取消复核' : '到凭证页退回' }}
              </el-button>
              <span v-else-if="needsDraft(row)">退回草稿后可补录</span>
            </template>
          </el-table-column>
        </el-table>
      </template>
      <AuxiliarySupplementEditor v-if="editRows.length && ownerType" :tenant-code="tenantCode" :rule-id="ruleId"
        :owner-type="ownerType" :rows="editRows" :file-lines="editFileLines" @close="editRows = []" @saved="afterSaved" />
    </el-collapse-item>
  </el-collapse>
</template>

<script setup lang="ts">
import { computed, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  getApiErrorMessage,
  listAuxiliarySupplementCandidates,
  previewAuxiliarySupplementFile,
  type AuxiliarySupplementCandidate,
  type AuxiliarySupplementCandidates,
  type AuxiliarySupplementOwner,
  type AuxiliarySupplementFileLine,
  type AuxiliarySupplementFileProblem,
  type AuxiliarySupplementResult,
  type AuxiliaryType
} from '../api/p1'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'
import AuxiliarySupplementEditor from './auxiliary-supplement-editor.vue'
import { supplementTarget } from '../utils/auxiliary-supplement-file'

const props = defineProps<{
  tenantCode: string
  ruleId: string
  initialYear: number | undefined
  businesses: string[]
  dimensions: AuxiliaryType[]
}>()
const emit = defineEmits<{ 'supplement-saved': [result: AuxiliarySupplementResult] }>()
const router = useRouter()
const owners = computed(() => {
  void tenantQueryContext.generation
  const options: { value: AuxiliarySupplementOwner; label: string }[] = []
  if (props.businesses.includes('凭证') && hasStoredPermission('voucher:view')) options.push({ value: 'VOUCHER', label: '未记账凭证' })
  if (props.businesses.includes('期初') && hasStoredPermission('balance:view')) options.push({ value: 'INITIAL_BALANCE', label: '未封存期初' })
  return options
})
const ownerType = ref(owners.value[0]?.value)
const year = ref(props.initialYear)
const list = ref<AuxiliarySupplementCandidates | null>(null)
const selected = ref<AuxiliarySupplementCandidate[]>([])
const editRows = ref<AuxiliarySupplementCandidate[]>([])
const editFileLines = ref<AuxiliarySupplementFileLine[]>([])
const fileProblems = ref<AuxiliarySupplementFileProblem[]>([])
const fileInput = ref<HTMLInputElement | null>(null)
const importing = ref(false)
const canEdit = computed(() => {
  void tenantQueryContext.generation
  if (tenantQueryContext.changing || !ownerType.value) return false
  return hasStoredPermission(ownerType.value === 'VOUCHER' ? 'voucher:edit' : 'balance:manage')
})
const canReview = computed(() => {
  void tenantQueryContext.generation
  return !tenantQueryContext.changing && ownerType.value === 'VOUCHER' && hasStoredPermission('voucher:review')
})
const error = ref('')
const loading = ref(false)
let request = 0
const filters = reactive({ periodId: '', subject: '', summary: '', amount: '', dimension: '', status: '' })
const periods = computed(() => [...new Set(list.value?.rows.map(row => row.periodId) ?? [])].sort())
const statuses = computed(() => [...new Set(list.value?.rows.map(row => row.status) ?? [])])
const missingDimensions = computed(() => [...new Set(list.value?.rows.flatMap(row =>
  row.missingByCombination.flatMap(group => group.dimTypeIds)) ?? [])].sort())
const normalizedAmount = computed(() => normalizedDecimal(filters.amount))
const filteredRows = computed(() => (list.value?.rows ?? []).filter(row => {
  if (filters.periodId && row.periodId !== filters.periodId) return false
  if (filters.subject && !`${row.subjectCode} ${row.subjectName ?? ''}`.includes(filters.subject)) return false
  if (filters.summary && !row.summary?.includes(filters.summary)) return false
  if (filters.status && row.status !== filters.status) return false
  if (filters.amount && (normalizedAmount.value === null
    || ![row.debit, row.credit].some(amount => normalizedDecimal(amount) === normalizedAmount.value))) return false
  return !filters.dimension || row.missingByCombination.some(group => group.dimTypeIds.includes(filters.dimension))
}))
const selectedVisible = computed(() => selected.value.filter(row => filteredRows.value.includes(row) && isEditable(row)))

watch([ownerType, year, () => tenantQueryContext.generation], () => {
  request++
  list.value = null
  selected.value = []
  editRows.value = []
  editFileLines.value = []
  fileProblems.value = []
  importing.value = false
  error.value = ''
  loading.value = false
}, { flush: 'sync' })
onUnmounted(() => { request++ })

function resetFilters() {
  Object.assign(filters, { periodId: '', subject: '', summary: '', amount: '', dimension: '', status: '' })
}

async function load() {
  if (!ownerType.value || !year.value || tenantQueryContext.changing) return
  const thisRequest = ++request
  const params = { tenantCode: props.tenantCode, ownerType: ownerType.value, year: year.value }
  list.value = null
  selected.value = []
  fileProblems.value = []
  importing.value = false
  error.value = ''
  loading.value = true
  try {
    const result = await listAuxiliarySupplementCandidates(props.ruleId, params)
    if (request !== thisRequest) return
    resetFilters()
    list.value = result
  } catch (failure) {
    if (request === thisRequest) error.value = getApiErrorMessage(failure, '待补录记录读取失败')
  } finally {
    if (request === thisRequest) loading.value = false
  }
}

function normalizedDecimal(amount: string | null) {
  if (!amount) return null
  const match = /^(-?)(\d+)(?:\.(\d+))?$/.exec(amount)
  if (!match) return null
  const integer = match[2].replace(/^0+(?=\d)/, '')
  const fraction = match[3]?.replace(/0+$/, '')
  const sign = integer === '0' && !fraction ? '' : match[1]
  return `${sign}${integer}${fraction ? `.${fraction}` : ''}`
}

function dimensionLabel(code: string) {
  return props.dimensions.find(dimension => dimension.dimCode === code)?.displayName ?? code
}

function describeImpact(row: AuxiliarySupplementCandidate) {
  if (!row.impactKnown) return '原组合或维度要求无法核实'
  const missing = row.missingByCombination.map(group => `第 ${group.ordinal} 个组合缺少 ${group.dimTypeIds.map(dimensionLabel).join('、')}`)
  if (row.multipleValueDimTypeIds.length) missing.push(`超出允许值数的维度 ${row.multipleValueDimTypeIds.map(dimensionLabel).join('、')}`)
  return missing.join('。')
}

function openVoucher(voucherId: string) {
  void router.push({ name: 'vouchers', query: { voucherId } })
}

function rowKey(row: AuxiliarySupplementCandidate) {
  return row.entryId ?? `${row.year}/${row.periodId}/${row.stableSubjectId}`
}

function isEditable(row: AuxiliarySupplementCandidate) {
  return canEdit.value && row.status === (ownerType.value === 'VOUCHER' ? '草稿' : '未封存')
    && row.impactKnown && row.debit !== null && row.credit !== null
}

function needsDraft(row: AuxiliarySupplementCandidate) {
  return row.status === '待复核' || row.status === '已审核'
}

function openEditor(rows: AuxiliarySupplementCandidate[]) {
  if (rows.length && rows.every(isEditable)) {
    editFileLines.value = []
    editRows.value = rows.slice()
  }
}

async function importFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || !ownerType.value || !canEdit.value || importing.value || !list.value) return
  const source = request
  importing.value = true
  fileProblems.value = []
  try {
    const preview = await previewAuxiliarySupplementFile(props.ruleId, props.tenantCode, ownerType.value, file)
    if (source !== request || !list.value) return
    const actual = new Map(list.value.rows.filter(isEditable).map(row => [supplementTarget(row), row]))
    const targets = new Map<string, AuxiliarySupplementCandidate>()
    const problems = [...preview.errors]
    for (const line of preview.lines) {
      const row = actual.get(line.target)
      if (row) targets.set(line.target, row)
      else problems.push({ rowNumber: line.rowNumber, subject: '', message: '当前清单没有可补录的原记录，请核对年度和业务或重新导出' })
    }
    fileProblems.value = problems
    if (problems.length || !targets.size) return
    editFileLines.value = preview.lines
    editRows.value = [...targets.values()]
  } catch (failure) {
    if (source === request) ElMessage.error(getApiErrorMessage(failure, '补录文件读取失败'))
  } finally {
    if (source === request) importing.value = false
  }
}

function afterSaved(result: AuxiliarySupplementResult) {
  editRows.value = []
  if (result.impactStatus === 'REFRESHED') ElMessage.success('补录已提交')
  else ElMessage.warning('补录已提交，规则影响暂未刷新')
  emit('supplement-saved', result)
  void load()
}
</script>

<style scoped>
.supplement-select { width: 150px; max-width: 62vw; }
.supplement-filters { margin-top: 12px; }
.supplement-actions { margin-bottom: 12px; }
</style>
