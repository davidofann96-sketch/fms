<template>
  <section v-if="canRead || canEdit" class="attachment-panel" aria-label="电子附件">
    <h3>电子附件</h3>
    <div v-if="canEdit && !pending && !staleRevision" class="attachment-actions">
      <input type="file" aria-label="选择并上传附件" :disabled="disabled || downloading !== null" @change="chooseFile" />
    </div>
    <div v-if="pending" class="attachment-actions" role="status">
      <span>{{ activeMutation ? '正在处理附件' : '上次附件操作结果待确认' }}（{{ pending.fileName }}）</span>
      <el-button v-if="canEdit && !activeMutation" size="small" :disabled="disabled || downloading !== null"
        @click="retry">重试原操作</el-button>
    </div>
    <p v-if="staleRevision" role="status">草稿已变化。请保留需要的编辑内容，重新打开当前草稿后再提交。</p>
    <div v-if="canRead" v-loading="loading">
      <div v-if="loadError" class="attachment-actions" role="status">
        <span>{{ loadError }}</span>
        <el-button size="small" @click="refresh">重新读取</el-button>
      </div>
      <el-table v-else :data="attachments" row-key="attachmentId" size="small" empty-text="暂无电子附件">
        <el-table-column prop="fileName" label="文件名" min-width="200" show-overflow-tooltip />
        <el-table-column label="上传时间" min-width="150">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" :width="canEdit ? 146 : 82" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :loading="downloading === row.attachmentId"
              :disabled="downloading !== null || Boolean(activeMutation)" @click="download(row.attachmentId)">下载</el-button>
            <el-button v-if="canEdit" link type="danger"
              :disabled="disabled || Boolean(pending) || staleRevision || downloading !== null"
              @click="confirmUnlink(row.attachmentId)">解除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>
  </section>
</template>

<script setup lang="ts">
import { isAxiosError } from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onBeforeUnmount, ref, shallowReactive, shallowRef, watch } from 'vue'
import { downloadVoucherAttachment, getApiErrorMessage, listVoucherAttachments, unlinkVoucherAttachment,
  uploadVoucherAttachment, type VoucherAttachment } from '../api/p1'
import { isCrossTenantSession } from '../utils/cross-tenant-session'
import { downloadFile } from '../utils/download'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

interface AttachmentContext {
  voucherId: string
  tenant: string
  draftRevision?: string
}

interface AttachmentScope {
  context: AttachmentContext
  binding: string
  generation: number
}

type AttachmentCommand = {
  fileName: string
  operationId: string
  expectedDraftRevision: string
} & ({ kind: 'upload'; file: File } | { kind: 'unlink'; attachmentId: string; reason: string })

const props = defineProps<{
  context: AttachmentContext | null
  editable?: boolean
  disabled?: boolean
  formatTime: (value: string) => string
}>()
const emit = defineEmits<{
  blocked: [value: boolean]
  mutating: [value: boolean]
  revision: [context: AttachmentContext, expected: string, next: string]
}>()

const attachments = shallowRef<VoucherAttachment[]>([])
const loading = ref(false)
const loadError = ref('')
const downloading = ref<string | null>(null)
const staleRevision = ref(false)
const pendingByVoucher = shallowReactive(new Map<string, AttachmentCommand>())
const activeMutation = shallowRef<AttachmentCommand | null>(null)
let listRequest: AbortController | undefined
let downloadRequest: AbortController | undefined
let mounted = true

function currentBinding() {
  const storage = window.localStorage
  const tenant = storage.getItem('fms_tenant')
  const login = storage.getItem('fms_login_instance')
  return tenant && login && storage.getItem('fms_token') && !isCrossTenantSession(storage)
    ? JSON.stringify([tenant, login, storage.getItem('fms_auth_source')]) : ''
}

const scope = computed<AttachmentScope | null>(() => {
  const context = props.context
  const generation = tenantQueryContext.generation
  const binding = currentBinding()
  if (!context || !binding || tenantQueryContext.changing
    || context.tenant !== window.localStorage.getItem('fms_tenant') || !revisionText(context.voucherId)) return null
  return { context, binding, generation }
})
const canRead = computed(() => scope.value !== null && hasStoredPermission('voucher:view'))
const canEdit = computed(() => scope.value !== null && props.editable === true && revisionText(scope.value.context.draftRevision)
  && hasStoredPermission('voucher:edit'))
const pending = computed(() => scope.value && pendingByVoucher.get(commandKey(scope.value)))

watch(() => tenantQueryContext.generation, () => {
  const binding = currentBinding()
  for (const key of pendingByVoucher.keys()) {
    if (!key.startsWith(binding + ':')) pendingByVoucher.delete(key)
  }
}, { flush: 'sync' })
watch(scope, active => {
  cancelReads()
  staleRevision.value = false
  attachments.value = []
  loadError.value = ''
  if (active) void load(active)
}, { immediate: true, flush: 'sync' })
watch(() => Boolean(pending.value || staleRevision.value), value => emit('blocked', value), { flush: 'sync' })
watch(() => pending.value != null && pending.value === activeMutation.value,
  value => emit('mutating', value), { flush: 'sync' })

onBeforeUnmount(() => {
  mounted = false
  cancelReads()
})

function cancelReads() {
  listRequest?.abort()
  listRequest = undefined
  loading.value = false
  downloadRequest?.abort()
  downloadRequest = undefined
  downloading.value = null
}

// 响应须仍属于当前凭证、登录绑定及企业请求批次。切换或本地权限已失效时，旧响应不能再刷新附件区。
function current(expected: AttachmentScope, permission: 'voucher:view' | 'voucher:edit') {
  return mounted && scope.value === expected && expected.generation === tenantQueryContext.generation
    && !tenantQueryContext.changing && currentBinding() === expected.binding && hasStoredPermission(permission)
}

function commandKey(expected: AttachmentScope) {
  return expected.binding + ':' + expected.context.voucherId
}

function revisionText(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value) && BigInt(value) <= 9223372036854775807n
}

function attachmentId(value: unknown): value is string {
  return typeof value === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(value)
}

async function load(expected: AttachmentScope) {
  if (!current(expected, 'voucher:view')) return
  listRequest?.abort()
  downloadRequest?.abort()
  const request = new AbortController()
  listRequest = request
  loading.value = true
  attachments.value = []
  loadError.value = ''
  try {
    const rows = await listVoucherAttachments(expected.context.voucherId, request.signal)
    if (request.signal.aborted || !current(expected, 'voucher:view')) return
    if (!Array.isArray(rows) || rows.some(row => !row || !attachmentId(row.attachmentId)
      || typeof row.fileName !== 'string' || !row.fileName.trim() || /[\/\\\r\n\0]/.test(row.fileName)
      || typeof row.contentType !== 'string' || !/^[a-z0-9.+_-]+\/[a-z0-9.+_-]+$/i.test(row.contentType)
      || !Number.isSafeInteger(row.fileSize) || row.fileSize <= 0 || typeof row.createdAt !== 'string')
      || new Set(rows.map(row => row.attachmentId)).size !== rows.length) {
      throw new Error('凭证附件列表响应无效')
    }
    attachments.value = rows
  } catch (error) {
    if (!request.signal.aborted && current(expected, 'voucher:view')) {
      loadError.value = getApiErrorMessage(error, '凭证附件读取失败')
    }
  } finally {
    if (listRequest === request) {
      listRequest = undefined
      loading.value = false
    }
  }
}

function refresh() {
  if (scope.value) void load(scope.value)
}

async function download(id: string) {
  const expected = scope.value
  const row = attachments.value.find(attachment => attachment.attachmentId === id)
  if (!expected || !row || downloadRequest || activeMutation.value
    || !current(expected, 'voucher:view')) return
  const request = new AbortController()
  downloadRequest = request
  downloading.value = row.attachmentId
  const checkCurrent = () => {
    if (!current(expected, 'voucher:view') || !attachments.value.includes(row)) request.abort()
    request.signal.throwIfAborted()
  }
  try {
    await downloadFile({
      fileName: row.fileName,
      signal: request.signal,
      async loadBlob() {
        checkCurrent()
        const blob = await downloadVoucherAttachment(expected.context.voucherId, row, request.signal)
        checkCurrent()
        return blob
      }
    })
  } catch (error) {
    if (!request.signal.aborted && current(expected, 'voucher:view')
      && !(error instanceof DOMException && error.name === 'AbortError')) {
      ElMessage.error(getApiErrorMessage(error, '电子附件下载失败'))
    }
  } finally {
    if (downloadRequest === request) {
      downloadRequest = undefined
      downloading.value = null
    }
  }
}

function canStart(expected: AttachmentScope) {
  return canEdit.value && current(expected, 'voucher:edit') && !props.disabled && !pending.value
    && !staleRevision.value && !downloadRequest
}

function chooseFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  const expected = scope.value
  const revision = expected?.context.draftRevision
  if (!file || !expected || !revisionText(revision) || !canStart(expected)) return
  void run(expected, {
    kind: 'upload', file, fileName: file.name, operationId: crypto.randomUUID(), expectedDraftRevision: revision
  })
}

async function confirmUnlink(id: string) {
  const expected = scope.value
  const row = attachments.value.find(attachment => attachment.attachmentId === id)
  const revision = expected?.context.draftRevision
  if (!expected || !row || !revisionText(revision) || !canStart(expected)) return
  const result = await ElMessageBox.prompt('解除后，该凭证将无法再下载「' + row.fileName + '」。请输入解除原因。', '解除电子附件', {
    type: 'warning',
    confirmButtonText: '解除附件',
    cancelButtonText: '取消',
    inputValidator: value => {
      const reason = value?.trim()
      return reason && reason.length <= 500 ? true : '请填写解除原因，最多 500 个字符'
    }
  }).catch(() => null)
  if (!result || !canStart(expected) || revision !== expected.context.draftRevision || !attachments.value.includes(row)) return
  await run(expected, {
    kind: 'unlink', attachmentId: row.attachmentId, fileName: row.fileName, reason: result.value.trim(),
    expectedDraftRevision: revision, operationId: crypto.randomUUID()
  })
}

function retry() {
  const expected = scope.value
  const command = pending.value
  if (expected && command && canEdit.value && !props.disabled && !downloadRequest) void run(expected, command)
}

async function run(expected: AttachmentScope, command: AttachmentCommand) {
  if (activeMutation.value || !current(expected, 'voucher:edit')) return
  const voucherId = expected.context.voucherId
  const key = commandKey(expected)
  const rechecking = pendingByVoucher.has(key)
  pendingByVoucher.set(key, command)
  activeMutation.value = command
  const { expectedDraftRevision, operationId } = command
  try {
    const result = command.kind === 'upload'
      ? await uploadVoucherAttachment(voucherId, command.file, { expectedDraftRevision, operationId })
      : await unlinkVoucherAttachment(voucherId, command.attachmentId, { expectedDraftRevision, operationId, reason: command.reason })
    if (!current(expected, 'voucher:edit')) return
    if (!result || !attachmentId(result.attachmentId) || !revisionText(result.draftRevision)
      || BigInt(result.draftRevision) !== BigInt(expectedDraftRevision) + 1n
      || (command.kind === 'unlink' && result.attachmentId !== command.attachmentId)) {
      throw new Error('附件操作回执待确认')
    }
    if (expected.context.draftRevision === expectedDraftRevision) {
      emit('revision', expected.context, expectedDraftRevision, result.draftRevision)
    }
    pendingByVoucher.delete(key)
    ElMessage.success(command.kind === 'upload' ? '电子附件已上传' : '电子附件已解除')
    void load(expected)
  } catch (error) {
    if (!current(expected, 'voucher:edit')) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (status !== undefined && status >= 400 && status < 500 && status !== 408 && status !== 499
      && !(rechecking && [401, 403, 404].includes(status))) {
      if (status === 409 && expected.context.draftRevision === expectedDraftRevision) staleRevision.value = true
      pendingByVoucher.delete(key)
      ElMessage.error(getApiErrorMessage(error, '附件操作失败'))
    } else {
      ElMessage.warning('附件操作结果待确认，请重试原操作')
    }
    void load(expected)
  } finally {
    if (activeMutation.value === command) activeMutation.value = null
  }
}
</script>

<style scoped>
.attachment-panel {
  margin-top: 20px;
}

.attachment-panel h3 {
  margin: 0 0 12px;
}

.attachment-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
}
</style>
