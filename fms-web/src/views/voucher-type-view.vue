<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>凭证类型</h2>
        <p>正式凭证序号按会计期间和凭证类型分别编排。</p>
      </div>
      <el-button v-if="canCreate" type="primary" :disabled="loading || saving" @click="openCreate">新增类型</el-button>
    </div>
    <el-table v-loading="loading" :data="rows" border empty-text="暂无凭证类型">
      <el-table-column prop="typeCode" label="类型编码" width="140" />
      <el-table-column prop="typeName" label="类型名称" min-width="180" />
      <el-table-column prop="voucherWord" label="凭证字" width="120" />
      <el-table-column prop="numberPrefix" label="编号前缀" width="120" />
      <el-table-column label="默认" width="90">
        <template #default="{ row }">{{ row.defaultType ? '是' : '否' }}</template>
      </el-table-column>
      <el-table-column label="来源" width="120">
        <template #default="{ row }">{{ row.systemPreset ? '系统预置' : '企业自建' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag></template>
      </el-table-column>
      <el-table-column v-if="canEdit" label="操作" width="180" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" :disabled="loading || saving" @click="openEdit(row)">编辑</el-button>
            <el-button size="small" :disabled="loading || saving" @click="toggleStatus(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>
    <el-dialog v-model="visible" :title="editor?.row ? '编辑凭证类型' : '新增凭证类型'" width="560px"
      :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving">
      <el-form :model="form" :disabled="saving" label-width="100px">
        <el-form-item label="类型编码" required><el-input v-model.trim="form.typeCode" :disabled="!!editor?.row" placeholder="例如 ADJ" /></el-form-item>
        <el-form-item label="类型名称" required><el-input v-model.trim="form.typeName" placeholder="例如 调整凭证" /></el-form-item>
        <el-form-item label="凭证字" required><el-input v-model.trim="form.voucherWord" maxlength="4" placeholder="例如 调" /></el-form-item>
        <el-form-item label="编号前缀" required><el-input v-model.trim="form.numberPrefix" maxlength="8" placeholder="例如 调-" /></el-form-item>
        <el-form-item label="默认类型"><el-switch v-model="form.defaultType" /></el-form-item>
        <el-form-item label="启用状态"><el-switch v-model="form.enabled" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="saving" @click="visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  getApiErrorMessage, listVoucherTypes, saveVoucherType, updateVoucherType,
  type VoucherTypeRecord, type VoucherTypeSavePayload
} from '../api/p1'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

type PageScope = { generation: number; tenantCode: string; loginInstance: string; authSource: string | null }
type VoucherPermission = 'voucher:view' | 'voucher:create' | 'voucher:edit'

const storage = window.localStorage
const loading = ref(false)
const saving = ref(false)
const visible = ref(false)
const rows = ref<VoucherTypeRecord[]>([])
const editor = shallowRef<{ scope: PageScope; row: VoucherTypeRecord | null } | null>(null)
const emptyForm = {
  typeCode: '', typeName: '', voucherWord: '', numberPrefix: '',
  defaultType: false, enabled: true
}
const form = reactive({ ...emptyForm })
const canCreate = computed(() => captureScope('voucher:create') !== null)
const canEdit = computed(() => captureScope('voucher:edit') !== null)
let mounted = true
let rowsScope: PageScope | null = null
let loadSequence = 0

function isCurrent(scope: PageScope) {
  return mounted && !tenantQueryContext.changing && scope.generation === tenantQueryContext.generation
    && storage.getItem('fms_tenant') === scope.tenantCode && storage.getItem('fms_login_instance') === scope.loginInstance
    && storage.getItem('fms_auth_source') === scope.authSource && storage.getItem(CROSS_SESSION_STORAGE_KEY) === null
    && !!storage.getItem('fms_token')
}

function allows(scope: PageScope, permission: VoucherPermission) {
  return isCurrent(scope) && hasStoredPermission('voucher:view')
    && (permission === 'voucher:view' || hasStoredPermission(permission))
}

function captureScope(permission: VoucherPermission): PageScope | null {
  const generation = tenantQueryContext.generation
  const tenantCode = storage.getItem('fms_tenant')
  const loginInstance = storage.getItem('fms_login_instance')
  if (!tenantCode || tenantCode === 'system' || !loginInstance) return null
  const scope = { generation, tenantCode, loginInstance, authSource: storage.getItem('fms_auth_source') }
  return allows(scope, permission) ? scope : null
}

function isCurrentRow(scope: PageScope, row: VoucherTypeRecord) {
  return rowsScope === scope && row.tenantCode === scope.tenantCode && rows.value.includes(row)
    && allows(scope, 'voucher:edit')
}

function editableFields(row: VoucherTypeRecord) {
  const { typeCode, typeName, voucherWord, numberPrefix, defaultType, enabled } = row
  return { typeCode, typeName, voucherWord, numberPrefix, defaultType, enabled }
}

async function load() {
  const scope = captureScope('voucher:view')
  if (!scope) return
  const request = ++loadSequence
  const applicable = () => request === loadSequence && allows(scope, 'voucher:view')
  rowsScope = null
  loading.value = true
  try {
    const result = await listVoucherTypes(scope.tenantCode)
    if (!applicable()) return
    rows.value = result
    rowsScope = scope
  } catch (error) {
    if (!applicable()) return
    rows.value = []
    ElMessage.error(getApiErrorMessage(error, '凭证类型加载失败'))
  } finally {
    if (request === loadSequence && isCurrent(scope)) loading.value = false
  }
}

function openCreate() {
  const scope = captureScope('voucher:create')
  if (!scope || loading.value || saving.value) return
  editor.value = { scope, row: null }
  Object.assign(form, emptyForm)
  visible.value = true
}

function openEdit(row: VoucherTypeRecord) {
  const scope = rowsScope
  if (!scope || loading.value || saving.value || !isCurrentRow(scope, row)) return
  editor.value = { scope, row }
  Object.assign(form, editableFields(row))
  visible.value = true
}

async function confirmDisable(row: VoucherTypeRecord) {
  try {
    await ElMessageBox.confirm(`停用「${row.typeName}」后，新建凭证时将不能选择此类型。可在列表重新启用。`, '停用凭证类型', {
      confirmButtonText: '停用', cancelButtonText: '取消', type: 'warning'
    })
    return true
  } catch {
    return false
  }
}

async function submit() {
  const selected = editor.value
  if (!selected || loading.value || saving.value) return
  const { scope, row } = selected
  const applicable = () => visible.value && editor.value === selected
    && (row ? isCurrentRow(scope, row) : allows(scope, 'voucher:create'))
  if (!applicable()) return
  if (!form.typeCode || !form.typeName || !form.voucherWord || !form.numberPrefix) {
    ElMessage.warning('请完整填写凭证类型')
    return
  }
  const payload: VoucherTypeSavePayload = {
    ...form, tenantCode: scope.tenantCode, typeCode: row?.typeCode ?? form.typeCode,
    numberRule: row?.numberRule ?? 'MONTHLY'
  }
  saving.value = true
  try {
    if (row?.enabled && !payload.enabled && !(await confirmDisable(row))) return
    if (!applicable()) return
    if (row) await updateVoucherType(row.typeCode, payload)
    else await saveVoucherType(payload)
    if (!applicable()) return
    visible.value = false
    ElMessage.success(row ? '凭证类型已保存' : '凭证类型已新增')
    await load()
  } catch (error) {
    if (applicable()) ElMessage.error(getApiErrorMessage(error, '凭证类型保存失败'))
  } finally {
    if (isCurrent(scope)) saving.value = false
  }
}

async function toggleStatus(row: VoucherTypeRecord) {
  const scope = rowsScope
  if (!scope || visible.value || loading.value || saving.value || !isCurrentRow(scope, row)) return
  const enabled = !row.enabled
  saving.value = true
  try {
    if (!enabled && !(await confirmDisable(row))) return
    if (!isCurrentRow(scope, row)) return
    await updateVoucherType(row.typeCode, { ...editableFields(row), tenantCode: scope.tenantCode, numberRule: row.numberRule, enabled })
    if (!isCurrentRow(scope, row)) return
    ElMessage.success(enabled ? '凭证类型已启用' : '凭证类型已停用')
    await load()
  } catch (error) {
    if (isCurrentRow(scope, row)) ElMessage.error(getApiErrorMessage(error, '凭证类型状态更新失败'))
  } finally {
    if (isCurrent(scope)) saving.value = false
  }
}

watch(visible, (open) => {
  if (open) return
  editor.value = null
  Object.assign(form, emptyForm)
}, { flush: 'sync' })

watch(() => tenantQueryContext.generation, () => {
  visible.value = false
  rowsScope = null
  rows.value = []
  loading.value = false
  saving.value = false
  void load()
}, { flush: 'sync' })

onBeforeUnmount(() => { mounted = false })
onMounted(load)
</script>
