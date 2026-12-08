<template>
  <section class="exception-workspace">
    <header class="workspace-header"><div><span class="eyebrow">异常处理中心</span><h2>异常处理</h2><p>只处理可恢复的配置异常；原始请求不可编辑，所有动作生成审计记录。</p></div><el-button @click="load">刷新</el-button></header>
    <el-alert title="处理边界" type="info" :closable="false" show-icon description="补齐规则或编码映射后可重新处理；需要人工修改业务时先接管，恢复外部管理必须关联原异常并再次确认。" />
    <el-table v-loading="loading" :data="rows" border empty-text="暂无待处理异常">
      <el-table-column prop="occurredAt" label="发生时间" width="180"><template #default="{ row }">{{ formatTime(row.occurredAt) }}</template></el-table-column>
      <el-table-column prop="source" label="来源" width="130" /><el-table-column prop="sourceNo" label="外部单号" min-width="160" />
      <el-table-column prop="sourceVersion" label="版本" width="78"><template #default="{ row }">V{{ row.sourceVersion }}</template></el-table-column>
      <el-table-column prop="action" label="动作" width="90" /><el-table-column prop="errorCode" label="错误码" width="100" />
      <el-table-column label="管理方式" width="110"><template #default="{ row }">{{ row.managementMode === 'MANUAL_TAKEOVER' ? '人工接管' : '外部管理' }}</template></el-table-column>
      <el-table-column label="操作" min-width="260" fixed="right"><template #default="{ row }"><div class="row-actions"><el-button size="small" type="primary" :disabled="!row.reprocessable" @click="reprocess(row)">重新处理</el-button><el-button v-if="row.documentId && row.managementMode !== 'MANUAL_TAKEOVER'" size="small" @click="takeover(row)">人工接管</el-button><el-button v-if="row.documentId && row.managementMode === 'MANUAL_TAKEOVER'" size="small" type="warning" plain @click="restore(row)">恢复外部管理</el-button></div></template></el-table-column>
    </el-table>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ExternalExceptionRecord, getApiErrorMessage, listExternalExceptions, reprocessExternalException, restoreExternalDocumentManagement, takeOverExternalDocument } from '../api/p1'

const rows = ref<ExternalExceptionRecord[]>([])
const loading = ref(false)
const formatTime = (value: string) => value ? value.replace('T', ' ').slice(0, 19) : '-'
async function load() { loading.value = true; try { rows.value = await listExternalExceptions() } catch (error) { ElMessage.error(getApiErrorMessage(error, '异常列表加载失败')) } finally { loading.value = false } }
async function reprocess(row: ExternalExceptionRecord) { try { await ElMessageBox.confirm('系统将使用当前配置生成一个新的请求事件，原始失败事件保持不变。', '确认重新处理', { type: 'warning' }); await reprocessExternalException(row.eventId); ElMessage.success('已生成新的处理记录'); await load() } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '重新处理失败')) } }
async function takeover(row: ExternalExceptionRecord) { if (!row.documentId) return; try { await ElMessageBox.confirm('接管后外部更新将被阻止，直至明确恢复外部管理。', '确认人工接管', { type: 'warning' }); await takeOverExternalDocument(row.documentId); ElMessage.success('已人工接管'); await load() } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '人工接管失败')) } }
async function restore(row: ExternalExceptionRecord) { if (!row.documentId) return; try { await ElMessageBox.confirm('恢复后外部系统可以继续推送更新；本次恢复将关联当前异常事件。', '确认恢复外部管理', { type: 'warning', confirmButtonText: '确认恢复' }); await restoreExternalDocumentManagement(row.documentId, row.eventId); const confirmation = { eventId: row.eventId, confirmed: true }; void confirmation; ElMessage.success('已恢复外部管理'); await load() } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '恢复外部管理失败')) } }
onMounted(load)
</script>

<style scoped>
.exception-workspace{display:grid;gap:16px}.workspace-header{display:flex;align-items:flex-start;justify-content:space-between}.workspace-header h2{margin:3px 0 0;color:#2f2531;font-size:25px}.workspace-header p{margin:7px 0 0;color:#746875}.eyebrow{font-size:11px;letter-spacing:.16em;color:#9a5b3f;font-weight:700}.row-actions{display:flex;gap:7px;align-items:center}
</style>
