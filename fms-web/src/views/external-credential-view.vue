<template>
  <section class="external-workspace">
    <header class="workspace-header">
      <div>
        <span class="eyebrow">第三方接入管理</span>
        <h2>接入系统</h2>
        <p>注册外部来源、分配最小权限，并通过 HMAC 签名安全接收业务单据。</p>
      </div>
      <div class="row-actions">
        <el-button @click="load">刷新</el-button>
        <el-button v-if="canManageCredentials()" type="primary" @click="openCreate">创建凭据</el-button>
      </div>
    </header>

    <el-alert
      title="签名密钥只在创建或轮换成功后展示一次；请立即复制并按外部系统的密钥管理规范保存。页面不会保存密钥。"
      type="info"
      :closable="false"
      show-icon
    />

    <el-table v-loading="loading" :data="rows" border empty-text="暂无接入系统">
      <el-table-column prop="systemName" label="外部系统" min-width="170" />
      <el-table-column prop="source" label="来源标识" min-width="150" />
      <el-table-column prop="clientId" label="Client ID" min-width="220" />
      <el-table-column label="接口范围" min-width="240">
        <template #default="{ row }">
          <div class="scope-list">
            <el-tag v-for="scope in row.scopes || []" :key="scope" size="small" effect="plain">{{ scopeLabel(scope) }}</el-tag>
            <span v-if="!row.scopes?.length" class="muted">未配置</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="凭据状态" width="105">
        <template #default="{ row }">
          <el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="最近调用" width="170">
        <template #default="{ row }">{{ formatTime(row.lastCallAt || '') }}</template>
      </el-table-column>
      <el-table-column label="操作" min-width="360" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" link type="primary" @click="openDetail(row)">详情</el-button>
            <el-button size="small" link @click="openEdit(row)">编辑</el-button>
            <template v-if="canManageCredentials()">
              <el-button size="small" @click="toggleEnabled(row)">{{ row.enabled ? '停用凭据' : '启用凭据' }}</el-button>
              <el-button size="small" @click="rotate(row)">正常轮换</el-button>
            </template>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="detailVisible" title="接入系统详情" width="620px">
      <el-descriptions v-if="detail" :column="1" border>
        <el-descriptions-item label="系统名称">{{ detail.systemName }}</el-descriptions-item>
        <el-descriptions-item label="来源标识">{{ detail.source }}</el-descriptions-item>
        <el-descriptions-item label="Client ID">{{ detail.clientId }}</el-descriptions-item>
        <el-descriptions-item label="接口范围"><div class="scope-list"><el-tag v-for="scope in detail.scopes || []" :key="scope" size="small" effect="plain">{{ scopeLabel(scope) }}</el-tag></div></el-descriptions-item>
        <el-descriptions-item label="制单人名称">{{ detail.preparerName || '-' }}</el-descriptions-item>
        <el-descriptions-item label="描述">{{ detail.description || '-' }}</el-descriptions-item>
        <el-descriptions-item label="最近 30 天成功调用">{{ detail.recentSuccessCount || 0 }}</el-descriptions-item>
        <el-descriptions-item label="最近 30 天失败调用">{{ detail.recentFailureCount || 0 }}</el-descriptions-item>
        <el-descriptions-item label="最后调用时间">{{ formatTime(detail.lastCallAt || '') }}</el-descriptions-item>
      </el-descriptions>
    </el-dialog>

    <el-dialog v-model="editorVisible" :title="editingId ? '编辑接入系统' : '注册外部系统'" width="640px" :close-on-click-modal="false">
      <el-form :model="form" label-width="110px">
        <el-form-item label="来源标识" required>
          <el-input v-model.trim="form.source" placeholder="例如 order-system" :disabled="Boolean(editingId)" />
        </el-form-item>
        <el-form-item label="系统名称" required>
          <el-input v-model.trim="form.systemName" placeholder="用户可识别的外部系统名称" />
        </el-form-item>
        <el-form-item label="制单人名称">
          <el-input v-model.trim="form.preparerName" placeholder="可选，默认使用系统名称" />
        </el-form-item>
        <el-form-item label="接口范围" required>
          <el-checkbox-group v-model="form.scopeCodes" class="scope-options">
            <el-checkbox v-for="option in scopeOptions" :key="option.value" :value="option.value">{{ option.label }}</el-checkbox>
          </el-checkbox-group>
          <small class="form-help">默认仅允许写入单据和查询自身状态；报表范围会额外开启数据查询。</small>
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model.trim="form.description" type="textarea" :rows="3" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">{{ editingId ? '保存' : '注册并生成签名密钥' }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="secretVisible" title="签名密钥仅展示一次" width="640px" :close-on-click-modal="false" :show-close="false">
      <el-alert
        title="请立即复制签名密钥。关闭后无法再次查看；如已泄露，请使用“紧急吊销”立即使旧密钥失效。"
        type="warning"
        :closable="false"
        show-icon
      />
      <div v-if="oneTimeSecret" class="secret-panel">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="Client ID"><code>{{ oneTimeSecret.clientId }}</code></el-descriptions-item>
          <el-descriptions-item label="接口范围"><div class="scope-list"><el-tag v-for="scope in oneTimeSecret.scopes" :key="scope" size="small" effect="plain">{{ scopeLabel(scope) }}</el-tag></div></el-descriptions-item>
        </el-descriptions>
        <label class="secret-label" for="signing-key">Signing Key</label>
        <div class="secret-row">
          <el-input id="signing-key" :model-value="oneTimeSecret.signingKey" readonly />
          <el-button type="primary" @click="copySigningKey">复制密钥</el-button>
        </div>
      </div>
      <template #footer>
        <el-button type="primary" @click="closeSecret">我已安全保存，关闭</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createExternalCredential,
  ExternalCredentialCreatedRecord,
  ExternalCredentialRecord,
  getApiErrorMessage,
  listExternalCredentials,
  rotateExternalCredential,
  setExternalCredentialEnabled,
  updateExternalCredentialMetadata
} from '../api/p1'
import { hasStoredPermission } from '../utils/stored-permission'

const canManageCredentials = () => hasStoredPermission('external:credential:manage')

const scopeOptions = [
  { value: 'document:write', label: '单据写入' },
  { value: 'document:status:read', label: '自身状态查询' },
  { value: 'report:balance-sheet:read', label: '资产负债表查询' },
  { value: 'report:profit:read', label: '利润表查询' },
  { value: 'report:cash-flow:read', label: '现金流量表查询' },
  { value: 'report:ledger:read', label: '账簿查询' },
  { value: 'report:subject-balance:read', label: '科目余额查询' }
]

const rows = ref<ExternalCredentialRecord[]>([])
const loading = ref(false)
const saving = ref(false)
const editorVisible = ref(false)
const detailVisible = ref(false)
const secretVisible = ref(false)
const detail = ref<ExternalCredentialRecord | null>(null)
const oneTimeSecret = ref<ExternalCredentialCreatedRecord | null>(null)
const editingId = ref<number | null>(null)
const form = reactive({
  source: '',
  systemName: '',
  preparerName: '',
  description: '',
  scopeCodes: ['document:write', 'document:status:read'] as string[]
})

const formatTime = (value: string) => value ? value.replace('T', ' ').slice(0, 19) : '-'
const scopeLabel = (value: string) => scopeOptions.find((option) => option.value === value)?.label || value

async function load() {
  loading.value = true
  try {
    rows.value = await listExternalCredentials()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '接入系统加载失败'))
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    source: '',
    systemName: '',
    preparerName: '',
    description: '',
    scopeCodes: ['document:write', 'document:status:read']
  })
  editorVisible.value = true
}

function openEdit(row: ExternalCredentialRecord) {
  editingId.value = row.credentialId
  Object.assign(form, {
    source: row.source,
    systemName: row.systemName,
    preparerName: row.preparerName || '',
    description: row.description || '',
    scopeCodes: [...(row.scopes || [])]
  })
  editorVisible.value = true
}

function openDetail(row: ExternalCredentialRecord) {
  detail.value = row
  detailVisible.value = true
}

function presentSecret(result: ExternalCredentialCreatedRecord) {
  oneTimeSecret.value = result
  secretVisible.value = true
}

async function copySigningKey() {
  if (!oneTimeSecret.value) return
  try {
    await navigator.clipboard.writeText(oneTimeSecret.value.signingKey)
    ElMessage.success('签名密钥已复制；请勿粘贴到聊天、日志或代码中')
  } catch {
    ElMessage.error('复制失败，请确认浏览器允许访问剪贴板')
  }
}

function closeSecret() {
  secretVisible.value = false
  oneTimeSecret.value = null
}

async function save() {
  if (!form.source || !form.systemName) {
    ElMessage.warning('请填写来源标识和系统名称')
    return
  }
  if (!form.scopeCodes.length) {
    ElMessage.warning('请至少选择一个接口范围')
    return
  }
  saving.value = true
  try {
    if (editingId.value) {
      const saved = await updateExternalCredentialMetadata(editingId.value, {
        systemName: form.systemName,
        preparerName: form.preparerName,
        description: form.description
      })
      const row = rows.value.find((item) => item.credentialId === editingId.value)
      if (row) Object.assign(row, saved)
      editorVisible.value = false
      ElMessage.success('接入系统信息已保存')
    } else {
      if (!canManageCredentials()) return
      const result = await createExternalCredential({
        source: form.source,
        systemName: form.systemName,
        preparerName: form.preparerName,
        description: form.description,
        scopes: [...form.scopeCodes]
      })
      editorVisible.value = false
      presentSecret(result)
    }
    await load()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, editingId.value ? '接入系统信息保存失败' : '接入系统注册失败'))
  } finally {
    saving.value = false
  }
}

async function toggleEnabled(row: ExternalCredentialRecord) {
  if (!canManageCredentials()) return
  const enabled = !row.enabled
  try {
    Object.assign(row, await setExternalCredentialEnabled(row.credentialId, enabled))
    ElMessage.success(enabled ? '凭据已启用' : '凭据已停用')
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '凭据状态更新失败'))
  }
}

async function rotate(row: ExternalCredentialRecord) {
  if (!canManageCredentials()) return
  try {
    await ElMessageBox.confirm(
      '新旧签名密钥将并行 24 小时，请确认外部系统已准备切换。',
      '确认正常轮换',
      { type: 'warning', confirmButtonText: '轮换并生成新密钥', cancelButtonText: '取消' }
    )
    const result = await rotateExternalCredential(row.credentialId)
    presentSecret(result)
    await load()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '签名密钥轮换失败'))
  }
}

onMounted(load)
</script>

<style scoped>
.external-workspace{display:grid;gap:16px}.workspace-header{display:flex;align-items:flex-start;justify-content:space-between;padding:4px 2px}.workspace-header h2{margin:3px 0 0;color:#17233c;font-size:25px}.workspace-header p{margin:7px 0 0;color:#667085}.eyebrow{font-size:11px;letter-spacing:.16em;color:#3f6f70;font-weight:700}.row-actions{display:flex;gap:6px;align-items:center}.scope-list{display:flex;flex-wrap:wrap;gap:4px;align-items:center}.scope-options{display:grid;grid-template-columns:repeat(2,minmax(180px,1fr));gap:6px 12px}.form-help{display:block;margin-top:6px;color:#667085;line-height:1.5}.muted{color:#98a2b3}.secret-panel{display:grid;gap:16px;margin-top:18px}.secret-label{font-size:13px;font-weight:600;color:#344054}.secret-row{display:flex;gap:8px;align-items:center}.secret-row .el-input{flex:1}.secret-row code{word-break:break-all}.secret-row :deep(input){font-family:ui-monospace,SFMono-Regular,Menlo,monospace;letter-spacing:.02em}
</style>
