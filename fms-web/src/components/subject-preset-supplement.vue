<template>
  <el-dialog :model-value="true" title="从平台预置补齐科目" width="min(780px, 95vw)"
    :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving"
    @update:model-value="emit('close')">
    <el-form label-position="top">
      <el-form-item label="目标年度及版本">{{ target.year }} 年 · {{ target.versionCode }}</el-form-item>
      <el-form-item label="已发布的平台版本" required>
        <el-select v-model="source" placeholder="请选择预置版本" :disabled="saving"
          no-data-text="本年度暂无已发布的平台版本" @change="precheck">
          <el-option v-for="code in sources" :key="code" :label="code" :value="code" />
        </el-select>
      </el-form-item>
      <el-button :disabled="!source || saving" :loading="loading" @click="precheck">重新预检</el-button>
      <el-alert v-if="error" type="error" :title="error" :closable="false" />
      <template v-if="preview">
        <el-alert v-for="blocker in preview.blockers" :key="blocker" type="error" :title="blocker" :closable="false" />
        <el-table :data="preview.items" max-height="360" border empty-text="此版本没有启用的预置科目">
          <el-table-column prop="subjectCode" label="科目编码" width="110" />
          <el-table-column label="预检结果" min-width="200">
            <template #default="{ row }">{{ row.reason }}</template>
          </el-table-column>
          <el-table-column label="处理方式" min-width="190">
            <template #default="{ row }">
              <el-radio-group v-if="row.outcome === 'DISABLED_CHOICE'" v-model="choices[row.subjectCode]" :disabled="saving">
                <el-radio value="KEEP_DISABLED">保留停用</el-radio>
                <el-radio value="ENABLE" :disabled="!canEnable()">重新启用</el-radio>
              </el-radio-group>
              <span v-else>{{ outcomeLabels[row.outcome as keyof typeof outcomeLabels] }}</span>
            </template>
          </el-table-column>
        </el-table>
        <el-form-item label="变更原因" required>
          <el-input v-model.trim="reason" type="textarea" :disabled="saving" maxlength="1024" />
        </el-form-item>
      </template>
    </el-form>
    <template #footer>
      <el-button :disabled="saving" @click="emit('close')">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="!ready" @click="submit">确认补齐</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  applyAccountingSubjectPresetSupplement, getApiErrorMessage, previewAccountingSubjectPresetSupplement,
  type AccountingSubjectPresetSupplementCommand, type AccountingSubjectPresetSupplementPreview,
  type AccountingSubjectVersion
} from '../api/p1'

const props = defineProps<{
  tenant: string
  target: AccountingSubjectVersion
  sources: string[]
  isCurrent: () => boolean
  canEnable: () => boolean
}>()
const emit = defineEmits<{ close: [], applied: [version: string] }>()
const source = ref('')
const reason = ref('')
const preview = ref<AccountingSubjectPresetSupplementPreview>()
type Choice = AccountingSubjectPresetSupplementCommand['disabledChoices'][number]['action']
const choices = ref<Record<string, Choice>>({})
const outcomeLabels = { ADD: '新增', SKIP: '跳过', CONFLICT: '先处理冲突' }
const error = ref('')
const loading = ref(false)
const saving = ref(false)
let sequence = 0
let mounted = true
onBeforeUnmount(() => { mounted = false })
const current = () => mounted && props.isCurrent()
const disabledItems = computed(() => preview.value?.items.filter(item => item.outcome === 'DISABLED_CHOICE') ?? [])
const ready = computed(() => !!preview.value && !loading.value && !!reason.value && !preview.value.blockers.length
  && !preview.value.items.some(item => item.outcome === 'CONFLICT')
  && disabledItems.value.every(({ subjectCode }) => choices.value[subjectCode] === 'KEEP_DISABLED'
    || (choices.value[subjectCode] === 'ENABLE' && props.canEnable())))

async function precheck() {
  const request = ++sequence
  preview.value = undefined
  choices.value = {}
  error.value = ''
  if (!current() || !source.value || !props.sources.includes(source.value)) return
  loading.value = true
  try {
    const result = await previewAccountingSubjectPresetSupplement(props.tenant, props.target.year,
      props.target.versionCode, source.value)
    if (request !== sequence || !current()) return
    if (result.year !== props.target.year || result.versionCode !== props.target.versionCode
        || result.presetVersionCode !== source.value || !result.sourceRevision || !result.targetRevision) {
      throw new Error('科目预检范围已变化')
    }
    preview.value = result
  } catch (failure) {
    if (request === sequence && current()) error.value = getApiErrorMessage(failure, '预检失败，请重新读取')
  } finally {
    if (request === sequence && mounted) loading.value = false
  }
}

async function submit() {
  const checked = preview.value
  if (!checked || saving.value || !current() || !ready.value) return
  const command: AccountingSubjectPresetSupplementCommand = {
    presetVersionCode: checked.presetVersionCode, expectedSourceRevision: checked.sourceRevision,
    expectedTargetRevision: checked.targetRevision, changeReason: reason.value,
    disabledChoices: disabledItems.value.map(({ subjectCode }) => ({ subjectCode, action: choices.value[subjectCode] }))
  }
  saving.value = true
  try {
    const addCount = checked.items.filter(item => item.outcome === 'ADD').length
    const enableCount = command.disabledChoices.filter(choice => choice.action === 'ENABLE').length
    const confirmed = await ElMessageBox.confirm(
      `向 ${checked.year} 年版本 ${checked.versionCode} 新增 ${addCount} 个科目，重新启用 ${enableCount} 个科目？`,
      '确认补齐科目', { confirmButtonText: '确认补齐', cancelButtonText: '返回', type: 'warning' }
    ).then(() => true, () => false)
    if (!confirmed || !current() || !ready.value || checked !== preview.value) return
    const result = await applyAccountingSubjectPresetSupplement(props.tenant, checked.year, checked.versionCode, command)
    if (!current()) return
    if (result.year !== checked.year || result.versionCode !== checked.versionCode
        || result.presetVersionCode !== checked.presetVersionCode || result.sourceRevision !== checked.sourceRevision
        || !result.targetRevision) throw new Error('补齐结果范围已变化')
    ElMessage.success(`新增 ${result.addedCodes.length} 个，跳过 ${result.skippedCodes.length} 个，保留停用 ${result.keptDisabledCodes.length} 个，重新启用 ${result.enabledCodes.length} 个`)
    emit('applied', result.versionCode)
  } catch (failure) {
    if (current()) {
      preview.value = undefined
      error.value = getApiErrorMessage(failure, '未能确认补齐结果，请重新预检')
    }
  } finally {
    if (mounted) saving.value = false
  }
}
</script>
