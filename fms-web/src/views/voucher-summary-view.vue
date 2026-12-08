<template>
  <section class="page-stack">
    <div class="page-header">
      <div><h2>常用摘要库</h2><p>维护凭证录入时可快速选择的常用摘要。</p></div>
      <el-button v-if="canCreate" type="primary" :disabled="Boolean(statusChange)" @click="openCreate">新增摘要</el-button>
    </div>
    <el-form class="filter-bar" inline><el-form-item label="关键词"><el-input v-model.trim="keyword" clearable placeholder="摘要内容或分类" /></el-form-item><el-button type="primary" @click="load">查询</el-button></el-form>
    <el-table v-loading="loading" :data="filteredRows" border empty-text="暂无常用摘要">
      <el-table-column label="分类" width="150">
        <template #default="{ row }">{{ row.category || '未分类' }}</template>
      </el-table-column>
      <el-table-column prop="summaryText" label="摘要内容" min-width="260" />
      <el-table-column prop="usageCount" label="使用次数" width="110" />
      <el-table-column label="状态" width="100"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
      <el-table-column v-if="canEdit || canToggle" label="操作" width="180" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button v-if="canEdit" size="small" :disabled="Boolean(statusChange)" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="canToggle" size="small" :disabled="Boolean(statusChange)" @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>
    <el-dialog v-model="visible" :title="editor?.id != null ? '编辑常用摘要' : '新增常用摘要'" width="560px"
      :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving">
      <el-form :model="form" :disabled="saving" label-width="90px" @submit.prevent="submit">
        <el-form-item label="分类">
          <el-select v-model="form.category" filterable allow-create clearable default-first-option placeholder="选择或输入分类">
            <el-option v-for="category in categories" :key="category" :label="category" :value="category" />
          </el-select>
        </el-form-item>
        <el-form-item label="摘要内容" required>
          <el-input v-model="form.summaryText" placeholder="例如 报销差旅费" />
        </el-form-item>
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
import { getApiErrorMessage, listVoucherSummaries, saveVoucherSummary, updateVoucherSummary, updateVoucherSummaryStatus, type VoucherSummaryRecord } from '../api/p1'
import { isCrossTenantSession } from '../utils/cross-tenant-session'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

type SummaryPermission = 'voucher:create' | 'voucher:edit' | 'voucher:delete'
type SummarySession = { tenantCode: string; instance: string; generation: number }

const rows = ref<VoucherSummaryRecord[]>([])
const keyword = ref('')
const loading = ref(false)
const visible = ref(false)
const saving = ref(false)
const editor = shallowRef<{ id: number | null; session: SummarySession; permission: SummaryPermission } | null>(null)
const statusChange = shallowRef<SummarySession | null>(null)
const form = reactive({ category: '', summaryText: '' })
const categories = computed(() => [...new Set(rows.value.flatMap(row => row.category ? [row.category] : []))])
const filteredRows = computed(() => rows.value.filter(row =>
  row.summaryText.includes(keyword.value) || (row.category ?? '未分类').includes(keyword.value)))
let active = true
let listRequest = 0

function currentSession(permission: SummaryPermission): SummarySession | null {
  const { changing, generation } = tenantQueryContext
  const storage = window.localStorage
  if (!active || changing || isCrossTenantSession(storage) || !hasStoredPermission(permission)) return null
  const tenantCode = storage.getItem('fms_tenant')
  const instance = storage.getItem('fms_login_instance')
  return tenantCode && instance && storage.getItem('fms_token') ? { tenantCode, instance, generation } : null
}

function isCurrent(session: SummarySession, permission: SummaryPermission) {
  const current = currentSession(permission)
  return current !== null && current.tenantCode === session.tenantCode
    && current.instance === session.instance && current.generation === session.generation
}

const canCreate = computed(() => currentSession('voucher:create') !== null)
const canEdit = computed(() => currentSession('voucher:edit') !== null)
const canToggle = computed(() => currentSession('voucher:delete') !== null)

async function load() {
  const session = currentSession('voucher:create')
  if (!session) return
  const request = ++listRequest
  const isCurrentList = () => request === listRequest && isCurrent(session, 'voucher:create')
  loading.value = true
  try {
    const result = await listVoucherSummaries({ tenantCode: session.tenantCode, includeDisabled: true })
    if (isCurrentList()) rows.value = result.filter(row => row.tenantCode === session.tenantCode)
  } catch (error) {
    if (isCurrentList()) ElMessage.error(getApiErrorMessage(error, '常用摘要加载失败'))
  } finally {
    if (request === listRequest) loading.value = false
  }
}

function openCreate() { openEditor(null) }
function openEdit(row: VoucherSummaryRecord) { openEditor(row) }

function openEditor(row: VoucherSummaryRecord | null) {
  const permission = row ? 'voucher:edit' : 'voucher:create'
  const session = currentSession(permission)
  if (!session || visible.value || saving.value || statusChange.value
    || (row && (row.tenantCode !== session.tenantCode || !rows.value.includes(row)))) return
  editor.value = { id: row?.summaryId ?? null, session, permission }
  Object.assign(form, { category: row?.category ?? '', summaryText: row?.summaryText ?? '' })
  visible.value = true
}

async function submit() {
  const target = editor.value
  if (!visible.value || !target || saving.value || !isCurrent(target.session, target.permission)) return
  const summaryText = form.summaryText.trim()
  if (!summaryText || Array.from(summaryText).length > 200) {
    ElMessage.warning(summaryText ? '摘要内容不能超过200字' : '请输入摘要内容')
    return
  }
  const isCurrentEditor = () => editor.value === target && isCurrent(target.session, target.permission)
  saving.value = true
  try {
    const payload = { tenantCode: target.session.tenantCode, category: form.category?.trim() ?? '', summaryText }
    if (target.id === null) await saveVoucherSummary(payload)
    else await updateVoucherSummary(target.id, payload)
    if (!isCurrentEditor()) return
    visible.value = false
    ElMessage.success('常用摘要已保存')
    await load()
  } catch (error) {
    if (isCurrentEditor()) ElMessage.error(getApiErrorMessage(error, '常用摘要保存失败'))
  } finally {
    if (editor.value === target) saving.value = false
  }
}

async function toggle(row: VoucherSummaryRecord) {
  const session = currentSession('voucher:delete')
  if (!session || statusChange.value || saving.value || visible.value
    || row.tenantCode !== session.tenantCode || !rows.value.includes(row)) return
  statusChange.value = session
  try {
    try { await ElMessageBox.confirm(`确认${row.enabled ? '停用' : '启用'}“${row.summaryText}”？`, '状态确认') }
    catch { return }
    if (!isCurrent(session, 'voucher:delete') || !rows.value.includes(row)) return
    await updateVoucherSummaryStatus(row.summaryId, { tenantCode: session.tenantCode, enabled: !row.enabled })
    if (isCurrent(session, 'voucher:delete')) await load()
  } catch (error) {
    if (isCurrent(session, 'voucher:delete')) ElMessage.error(getApiErrorMessage(error, '状态更新失败'))
  } finally {
    if (statusChange.value === session) statusChange.value = null
  }
}

watch(() => tenantQueryContext.generation, () => {
  listRequest++
  rows.value = []
  visible.value = false
  editor.value = null
  saving.value = false
  loading.value = false
  statusChange.value = null
  Object.assign(form, { category: '', summaryText: '' })
  void load()
})

onMounted(load)
onBeforeUnmount(() => { active = false })
</script>
