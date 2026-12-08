<template>
  <el-dialog :model-value="true" title="补录辅助维度" append-to-body width="min(920px, 95vw)"
    :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving" @close="emit('close')">
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <el-table v-if="fileErrors.length" :data="fileErrors" border max-height="240" aria-label="补录文件错误">
      <el-table-column prop="rowNumber" label="文件行" width="90" />
      <el-table-column prop="subject" label="科目" min-width="100" />
      <el-table-column prop="message" label="原因和处理办法" min-width="300" />
    </el-table>
    <div v-loading="loading" class="supplement-editor">
      <div v-if="edits.length && !loading" class="edit-line">
        <el-button :disabled="exporting || saving" @click="exportFile('xlsx')">下载 Excel</el-button>
        <el-button :disabled="exporting || saving" @click="exportFile('csv')">下载 CSV</el-button>
        <span v-if="!fileLines?.length">按表中维度编码填写对应的值编码，保留补录对象和原前序。</span>
      </div>
      <el-form v-if="edits.length > 1" inline aria-label="批量补录" @submit.prevent>
        <el-form-item label="统一填写维度">
          <el-select v-model="batchDimension" class="dimension-select" placeholder="选择维度" :disabled="saving" @change="batchValue = ''">
            <el-option v-for="dimension in sharedDimensions" :key="dimension.dimTypeId" :label="dimension.name" :value="dimension.dimTypeId" />
          </el-select>
        </el-form-item>
        <el-form-item label="统一填写的值">
          <el-select v-model="batchValue" filterable class="value-select" placeholder="选择值" :disabled="saving || !batchDimension">
            <el-option v-for="value in sharedValues" :key="value.valueId" :label="`${value.valueCode} ${value.valueName}`" :value="value.valueId" />
          </el-select>
        </el-form-item>
        <el-form-item><el-button :disabled="saving || !batchValue" @click="applyBatchValue">应用到全部所选记录</el-button></el-form-item>
      </el-form>
      <el-card v-for="edit in edits" :key="rowKey(edit.row)" shadow="never">
        <template #header>
          <div class="edit-line">
            <strong>{{ edit.row.documentNo }} {{ edit.row.subjectCode }} {{ edit.row.subjectName }}</strong>
            <span>原借方 {{ edit.state.debit }}　原贷方 {{ edit.state.credit }}</span>
          </div>
          <div v-if="edit.row.summary">{{ edit.row.summary }}</div>
        </template>
        <div v-for="(group, index) in edit.state.groups" :key="index" class="supplement-group">
          <div class="edit-line">
            <strong>组合 {{ index + 1 }}</strong>
            <el-input v-if="edit.state.balanceDirection !== '贷'" v-model.trim="group.debit" inputmode="decimal"
              aria-label="组合借方金额" placeholder="借方金额" class="amount-input" :disabled="saving || units(edit.state.debit) === 0n" />
            <el-input v-if="edit.state.balanceDirection !== '借'" v-model.trim="group.credit" inputmode="decimal"
              aria-label="组合贷方金额" placeholder="贷方金额" class="amount-input" :disabled="saving || units(edit.state.credit) === 0n" />
            <el-button :disabled="saving" @click="group.items.push({ dimTypeId: '', valueId: '' })">添加维度</el-button>
            <el-button :disabled="saving || edit.state.groups.length === 1" @click="edit.state.groups.splice(index, 1)">移除组合</el-button>
          </div>
          <div v-for="(item, itemIndex) in group.items" :key="itemIndex" class="edit-line">
            <el-select v-model="item.dimTypeId" filterable aria-label="维度" class="dimension-select" placeholder="选择维度"
              :disabled="saving" @change="item.valueId = ''; item.valueName = undefined">
              <el-option v-if="item.dimTypeId && !dimensionFor(edit.state, item.dimTypeId)" :label="item.dimTypeId" :value="item.dimTypeId" disabled />
              <el-option v-for="dimension in edit.state.dimensions" :key="dimension.dimTypeId" :value="dimension.dimTypeId"
                :label="dimension.name + (dimension.required ? '（必填）' : '')"
                :disabled="group.items.some((other, i) => i !== itemIndex && other.dimTypeId === dimension.dimTypeId)" />
            </el-select>
            <el-select v-model="item.valueId" filterable aria-label="维度值" class="value-select" placeholder="选择维度值"
              :disabled="saving || !item.dimTypeId">
              <el-option v-if="item.valueId && !hasValue(edit.state, item.dimTypeId, item.valueId)"
                :value="item.valueId" :label="item.valueName || '原值已不可选'" disabled />
              <el-option v-for="value in dimensionFor(edit.state, item.dimTypeId)?.values ?? []" :key="value.valueId"
                :value="value.valueId" :label="`${value.valueCode} ${value.valueName}`" />
            </el-select>
            <el-button :disabled="saving" @click="group.items.splice(itemIndex, 1)">移除维度</el-button>
          </div>
        </div>
        <el-button :disabled="saving" @click="edit.state.groups.push({ debit: '0', credit: '0', items: [] })">添加组合</el-button>
      </el-card>
      <el-form v-if="edits.length" label-position="top" @submit.prevent>
        <el-form-item label="补录原因" required>
          <el-input v-model="reason" type="textarea" :rows="3" :disabled="saving" />
        </el-form-item>
      </el-form>
    </div>
    <template #footer>
      <el-button :disabled="saving" @click="emit('close')">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="loading || resultUnknown || fileErrors.length > 0 || edits.length !== rows.length || !edits.length"
        @click="save">提交补录</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import {
  exportAuxiliarySupplementFile, getApiErrorMessage, getAuxiliarySupplementEditor, submitAuxiliarySupplement,
  type AuxiliarySupplementCandidate, type AuxiliarySupplementEditorState, type AuxiliarySupplementOwner,
  type AuxiliarySupplementFileLine, type AuxiliarySupplementFileProblem, type AuxiliarySupplementResult, type AuxiliarySupplementSubmission
} from '../api/p1'
import { downloadFile, makeDownloadBlob } from '../utils/download'
import { allocationUnits as units, supplementFileGroups, supplementFileRows, supplementTarget,
  type SupplementEditorRow } from '../utils/auxiliary-supplement-file'

const props = defineProps<{ tenantCode: string; ruleId: string; ownerType: AuxiliarySupplementOwner;
  rows: AuxiliarySupplementCandidate[]; fileLines?: AuxiliarySupplementFileLine[] }>()
const emit = defineEmits<{ close: []; saved: [result: AuxiliarySupplementResult] }>()
const loading = ref(true)
const saving = ref(false)
const error = ref('')
const resultUnknown = ref(false)
const reason = ref('')
const edits = ref<SupplementEditorRow[]>([])
const fileErrors = ref<AuxiliarySupplementFileProblem[]>([])
const exporting = ref(false)
const downloadController = new AbortController()
let mounted = true
onMounted(load)
onUnmounted(() => { mounted = false; downloadController.abort() })

const batchDimension = ref('')
const batchValue = ref('')
const sharedDimensions = computed(() => (edits.value[0]?.state.dimensions ?? []).filter(dimension =>
  edits.value.every(edit => dimensionFor(edit.state, dimension.dimTypeId))))
const sharedValues = computed(() => (sharedDimensions.value.find(dimension => dimension.dimTypeId === batchDimension.value)?.values ?? [])
  .filter(value => edits.value.every(edit => hasValue(edit.state, batchDimension.value, value.valueId))))

function rowKey(row: AuxiliarySupplementCandidate) {
  return row.entryId ?? `${row.year}/${row.periodId}/${row.stableSubjectId}`
}

async function load() {
  const prepared: SupplementEditorRow[] = []
  const imported = new Map<string, AuxiliarySupplementFileLine[]>()
  for (const line of props.fileLines ?? []) {
    const rows = imported.get(line.target) ?? []
    rows.push(line)
    imported.set(line.target, rows)
  }
  try {
    for (const row of props.rows) {
      const lines = imported.get(supplementTarget(row))
      let state: AuxiliarySupplementEditorState
      try {
        state = await readOriginal(row)
      } catch (failure) {
        if (!lines || !mounted) throw failure
        fileErrors.value.push({ rowNumber: lines[0].rowNumber, subject: row.subjectCode,
          message: getApiErrorMessage(failure, '原记录暂不能补录，请刷新后核对') })
        continue
      }
      if (!mounted) return
      if (lines) {
        const mapped = supplementFileGroups({ row, state }, lines)
        fileErrors.value.push(...mapped.errors)
        if (mapped.errors.length) continue
        state = { ...state, groups: mapped.groups }
        const validation = checkAllocations({ row, state })
        if (validation) {
          fileErrors.value.push({ rowNumber: lines[0].rowNumber, subject: row.subjectCode,
            message: `${validation}，请核对该记录在文件中的组合` })
          continue
        }
      }
      prepared.push({ row, state })
    }
    if (!fileErrors.value.length) edits.value = prepared
  } catch (failure) {
    if (mounted) error.value = getApiErrorMessage(failure, '整批原记录读取失败，请返回清单核对状态')
  } finally {
    if (mounted) loading.value = false
  }
}

function readOriginal(row: AuxiliarySupplementCandidate) {
  if (props.ownerType === 'INITIAL_BALANCE') {
    return getAuxiliarySupplementEditor(props.ruleId, { tenantCode: props.tenantCode, ...balanceIdentity(row) })
  }
  if (!row.voucherId || !row.entryId) throw new Error('凭证分录身份缺失')
  return getAuxiliarySupplementEditor(props.ruleId, { tenantCode: props.tenantCode, ownerType: 'VOUCHER',
    voucherId: row.voucherId, entryId: row.entryId })
}

function balanceIdentity(row: AuxiliarySupplementCandidate) {
  return { ownerType: 'INITIAL_BALANCE' as const, year: row.year, periodId: row.periodId,
    subjectCode: row.subjectCode, stableSubjectId: row.stableSubjectId }
}

function dimensionFor(state: AuxiliarySupplementEditorState, id: string) {
  return state.dimensions.find(dimension => dimension.dimTypeId === id)
}

function hasValue(state: AuxiliarySupplementEditorState, dimensionId: string, valueId: string) {
  return dimensionFor(state, dimensionId)?.values.some(value => value.valueId === valueId) ?? false
}

function applyBatchValue() {
  const selected = sharedValues.value.find(value => value.valueId === batchValue.value)
  if (!selected) return
  for (const { state } of edits.value) {
    for (const group of state.groups) {
      const item = group.items.find(value => value.dimTypeId === batchDimension.value)
      if (item) { item.valueId = selected.valueId; item.valueName = selected.valueName }
      else group.items.push({ dimTypeId: batchDimension.value, valueId: selected.valueId, valueName: selected.valueName })
    }
  }
}

function checkAllocations({ row, state }: (typeof edits.value)[number]) {
  let debit = 0n
  let credit = 0n
  for (const group of state.groups) {
    const debitUnits = units(group.debit)
    const creditUnits = units(group.credit)
    if (debitUnits === null || creditUnits === null) return `${row.subjectCode} 的组合金额格式无效`
    debit += debitUnits
    credit += creditUnits
    const used = new Set<string>()
    for (const item of group.items) {
      if (used.has(item.dimTypeId) || !hasValue(state, item.dimTypeId, item.valueId)) return `${row.subjectCode} 含重复维度或不可选的维度值`
      used.add(item.dimTypeId)
    }
    const missing = state.dimensions.find(dimension => dimension.required && !used.has(dimension.dimTypeId))
    if (missing) return `${row.subjectCode} 有组合缺少${missing.name}`
  }
  return debit === units(state.debit) && credit === units(state.credit) ? '' : `${row.subjectCode} 的借贷合计须等于原金额`
}

async function save() {
  if (saving.value || resultUnknown.value || fileErrors.value.length) return
  error.value = !reason.value.trim() || [...reason.value].length > 1024 ? '请输入1至1024个字符的补录原因'
    : edits.value.map(checkAllocations).find(Boolean) ?? ''
  if (error.value || edits.value.length !== props.rows.length || !edits.value.length) return
  const shared = { tenantCode: props.tenantCode, reason: reason.value }
  const items = (group: AuxiliarySupplementEditorState['groups'][number]) => group.items.map(({ dimTypeId, valueId }) => ({ dimTypeId, valueId }))
  const payload: AuxiliarySupplementSubmission = props.ownerType === 'VOUCHER' ? {
    ...shared, ownerType: 'VOUCHER', targets: edits.value.map(({ row, state }) => ({
      voucherId: row.voucherId!, entryId: row.entryId!, expectedState: state.expectedState,
      combinations: state.groups.map(group => ({ debit: group.debit, credit: group.credit, items: items(group) }))
    }))
  } : {
    ...shared, ownerType: 'INITIAL_BALANCE', targets: edits.value.map(({ row, state }) => ({
      year: row.year, periodId: row.periodId, subjectCode: row.subjectCode, stableSubjectId: row.stableSubjectId,
      expectedState: state.expectedState, combinations: state.groups.map(group => ({
        amount: state.balanceDirection === '贷' ? group.credit : group.debit, items: items(group)
      }))
    }))
  }
  saving.value = true
  try {
    const result = await submitAuxiliarySupplement(props.ruleId, payload)
    if (mounted) emit('saved', result)
  } catch (failure) {
    if (!mounted) return
    const status = (failure as { response?: { status?: number } } | null)?.response?.status
    resultUnknown.value = !status || status >= 500 || status === 409
    error.value = !status || status >= 500 ? '提交结果暂未确认，请返回清单刷新后核对'
      : getApiErrorMessage(failure, '补录提交失败')
  } finally {
    if (mounted) saving.value = false
  }
}

async function exportFile(format: 'xlsx' | 'csv') {
  if (exporting.value || saving.value || !edits.value.length) return
  const data = { tenantCode: props.tenantCode, ownerType: props.ownerType, format, rows: supplementFileRows(edits.value) }
  exporting.value = true
  error.value = ''
  try {
    await downloadFile({ fileName: `辅助维度补录.${format}`, signal: downloadController.signal,
      loadBlob: async () => makeDownloadBlob(await exportAuxiliarySupplementFile(props.ruleId, data)) })
  } catch (failure) {
    if (mounted && (failure as { name?: string } | null)?.name !== 'AbortError') {
      error.value = getApiErrorMessage(failure, '补录文件下载失败')
    }
  } finally {
    if (mounted) exporting.value = false
  }
}
</script>

<style scoped>
.supplement-editor { display: grid; gap: 12px; min-height: 48px; }
.edit-line { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; margin-bottom: 8px; }
.supplement-group { border-bottom: 1px solid var(--el-border-color-lighter); margin-bottom: 12px; }
.amount-input { width: 130px; }
.dimension-select { width: 150px; }
.value-select { width: 240px; max-width: 65vw; }
</style>
