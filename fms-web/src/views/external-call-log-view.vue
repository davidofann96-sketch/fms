<template>
  <section class="external-workspace">
    <header class="workspace-header">
      <div>
        <span class="eyebrow">接口调用记录</span>
        <h2>调用日志</h2>
        <p>查看外部请求的脱敏摘要和处理结果；认证材料、签名和完整敏感载荷不会出现在页面或导出文件中。</p>
      </div>
      <div class="row-actions"><el-button @click="load">刷新</el-button><el-button v-if="canExport" @click="exportRows">导出</el-button></div>
    </header>

    <el-alert title="日志已统一脱敏" description="可用于追踪 request_id、来源单号、来源版本和 action；认证头、密钥、Token 等材料始终隐藏。导出会额外写入审计。" type="info" :closable="false" show-icon />

    <el-form class="filter-bar" :inline="true">
      <el-form-item label="来源系统"><el-input v-model.trim="filters.source" clearable placeholder="来源系统标识" /></el-form-item>
      <el-form-item label="调用类型"><el-select v-model="filters.callType" clearable placeholder="全部类型"><el-option label="全部" value="" /><el-option label="单据推送" value="DOCUMENT_PUSH" /><el-option label="数据查询" value="DATA_QUERY" /></el-select></el-form-item>
      <el-form-item label="结果"><el-select v-model="filters.success" clearable placeholder="全部结果"><el-option label="全部" value="" /><el-option label="成功" value="true" /><el-option label="失败" value="false" /></el-select></el-form-item>
      <el-form-item label="调用时间"><el-date-picker v-model="filters.timeRange" type="datetimerange" value-format="YYYY-MM-DDTHH:mm:ss" range-separator="至" start-placeholder="开始时间" end-placeholder="结束时间" /></el-form-item>
      <el-form-item><el-button @click="reset">重置</el-button><el-button type="primary" @click="search">查询</el-button></el-form-item>
    </el-form>

    <el-table v-loading="loading" :data="rows" border empty-text="暂无外部调用日志">
      <el-table-column label="调用时间" width="180"><template #default="{ row }">{{ formatTime(row.createTime) }}</template></el-table-column>
      <el-table-column prop="source" label="来源系统" width="150" />
      <el-table-column label="request_id" min-width="180"><template #default="{ row }">{{ requestMeta(row).requestId }}</template></el-table-column>
      <el-table-column label="source_no" min-width="150"><template #default="{ row }">{{ requestMeta(row).sourceNo }}</template></el-table-column>
      <el-table-column label="source_version" width="120"><template #default="{ row }">{{ requestMeta(row).sourceVersion }}</template></el-table-column>
      <el-table-column label="action" width="90"><template #default="{ row }">{{ requestMeta(row).action }}</template></el-table-column>
      <el-table-column label="调用类型" width="110"><template #default="{ row }">{{ callTypeName(row.callType) }}</template></el-table-column>
      <el-table-column prop="path" label="接口路径" min-width="260" show-overflow-tooltip />
      <el-table-column label="结果" width="100"><template #default="{ row }"><el-tag :type="row.httpStatus < 400 ? 'success' : 'danger'">{{ row.httpStatus }}</el-tag></template></el-table-column>
      <el-table-column label="操作" width="110" fixed="right"><template #default="{ row }"><el-button link type="primary" @click="openDetail(row)">调用详情</el-button></template></el-table-column>
    </el-table>
    <div class="pagination-bar"><el-pagination v-model:current-page="pagination.page" v-model:page-size="pagination.pageSize" :total="pagination.total" :page-sizes="[10, 20, 50, 100]" layout="total, sizes, prev, pager, next, jumper" @current-change="load" @size-change="search" /></div>

    <el-drawer v-model="detailVisible" title="调用详情" size="600px">
      <template v-if="detail">
        <el-alert title="以下内容均为脱敏摘要" type="info" :closable="false" show-icon />
        <el-descriptions :column="1" border class="detail-list">
          <el-descriptions-item label="调用时间">{{ formatTime(detail.createTime) }}</el-descriptions-item>
          <el-descriptions-item label="来源系统">{{ detail.source }}</el-descriptions-item>
          <el-descriptions-item label="request_id">{{ requestMeta(detail).requestId }}</el-descriptions-item>
          <el-descriptions-item label="source_no">{{ requestMeta(detail).sourceNo }}</el-descriptions-item>
          <el-descriptions-item label="source_version">{{ requestMeta(detail).sourceVersion }}</el-descriptions-item>
          <el-descriptions-item label="action">{{ requestMeta(detail).action }}</el-descriptions-item>
          <el-descriptions-item label="调用类型">{{ callTypeName(detail.callType) }}</el-descriptions-item>
          <el-descriptions-item label="接口路径">{{ detail.path }}</el-descriptions-item>
          <el-descriptions-item label="HTTP 状态">{{ detail.httpStatus }}</el-descriptions-item>
          <el-descriptions-item label="脱敏请求摘要"><pre>{{ detail.requestInfo || '-' }}</pre></el-descriptions-item>
          <el-descriptions-item label="失败原因"><pre>{{ detail.failureReason || '-' }}</pre></el-descriptions-item>
        </el-descriptions>
      </template>
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ExternalCallLogRecord, exportExternalCallLogs, getApiErrorMessage, listExternalCallLogs } from '../api/p1'
import { downloadFile } from '../utils/download'
import { hasStoredPermission } from '../utils/stored-permission'

type RequestMeta = { requestId: string; sourceNo: string; sourceVersion: string; action: string }
const rows = ref<ExternalCallLogRecord[]>([])
const loading = ref(false)
const detail = ref<ExternalCallLogRecord | null>(null)
const detailVisible = ref(false)
const filters = reactive<{ source: string; callType: string; success: string; timeRange: string[] }>({ source: '', callType: '', success: '', timeRange: [] })
const pagination = reactive({ page: 1, pageSize: 20, total: 0 })
const canExport = computed(() => hasStoredPermission('external:log:export'))
const formatTime = (value: string) => value ? value.replace('T', ' ').slice(0, 19) : '-'
const callTypeName = (value: string) => value === 'DATA_QUERY' || value === '数据查询' ? '数据查询' : value === 'DOCUMENT_PUSH' || value === '单据推送' ? '单据推送' : value || '-'

function requestMeta(log: ExternalCallLogRecord): RequestMeta {
  const values: RequestMeta = { requestId: '-', sourceNo: '-', sourceVersion: '-', action: '-' }
  for (const item of (log.requestInfo || '').split(';')) {
    const separator = item.indexOf('=')
    if (separator < 1) continue
    const key = item.slice(0, separator)
    const value = item.slice(separator + 1) || '-'
    if (key === 'request_id') values.requestId = value
    if (key === 'source_no') values.sourceNo = value
    if (key === 'source_version') values.sourceVersion = value
    if (key === 'action') values.action = value
  }
  return values
}

const query = () => ({ source: filters.source || undefined, callType: filters.callType || undefined, success: filters.success === '' ? undefined : filters.success === 'true', startTime: filters.timeRange[0] || undefined, endTime: filters.timeRange[1] || undefined, page: pagination.page, pageSize: pagination.pageSize })
async function load() { loading.value = true; try { const result = await listExternalCallLogs(query()); rows.value = result.records; pagination.total = result.total } catch (error) { ElMessage.error(getApiErrorMessage(error, '外部调用日志加载失败')) } finally { loading.value = false } }
function openDetail(row: ExternalCallLogRecord) { detail.value = row; detailVisible.value = true }
async function exportRows() { const { page, pageSize, ...exportQuery } = query(); void page; void pageSize; try { const fileName = await downloadFile(await exportExternalCallLogs(exportQuery)); ElMessage.success(`文件已保存：${fileName}`) } catch (error) { if ((error as Error).name !== 'AbortError') ElMessage.error(getApiErrorMessage(error, '外部调用日志导出失败')) } }
function search() { pagination.page = 1; void load() }
function reset() { Object.assign(filters, { source: '', callType: '', success: '', timeRange: [] }); search() }
onMounted(load)
</script>

<style scoped>
.external-workspace{display:grid;gap:16px}.workspace-header{display:flex;align-items:flex-start;justify-content:space-between;padding:4px 2px}.workspace-header h2{margin:3px 0 0;color:#17233c;font-size:25px}.workspace-header p{margin:7px 0 0;color:#667085}.eyebrow{font-size:11px;letter-spacing:.16em;color:#3f6f70;font-weight:700}.row-actions{display:flex;gap:8px;align-items:center}.pagination-bar{display:flex;justify-content:flex-end}.detail-list{margin-top:16px}pre{margin:0;white-space:pre-wrap;word-break:break-word}
</style>
