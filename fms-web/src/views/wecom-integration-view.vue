<template>
  <div class="page-stack">
    <div class="page-header">
      <div>
        <h2>企业微信</h2>
        <p>管理企业应用配置，查看及同步员工、部门资料。</p>
      </div>
    </div>
    <WecomConfigurationPanel
      v-if="canConfigure"
      :can-configure="canConfigure"
      @configuration="configuration = $event"
    />
    <el-card v-if="canSync" v-loading="busy === 'read'" shadow="never">
      <template #header>
        <div class="page-header">
          <h3>企微员工</h3>
          <div class="header-actions">
            <el-button :loading="busy === 'read'" :disabled="busy !== null" @click="load"
              >重新读取员工</el-button
            >
            <el-tooltip :disabled="!syncDisabledReason" :content="syncDisabledReason">
              <span
                ><el-button
                  type="primary"
                  :loading="busy === 'sync'"
                  :disabled="busy !== null || !!syncDisabledReason"
                  @click="synchronize"
                  >同步员工及部门</el-button
                ></span
              >
            </el-tooltip>
          </div>
        </div>
      </template>
      <el-alert
        v-if="error"
        :type="unknownResult ? 'warning' : 'error'"
        :title="error"
        show-icon
        :closable="false"
      />
      <p v-if="syncDisabledReason">{{ syncDisabledReason }}</p>
      <el-descriptions v-if="result" title="本次同步结果" :column="4">
        <el-descriptions-item label="新增员工">{{ result.added }}</el-descriptions-item>
        <el-descriptions-item label="更新员工">{{ result.updated }}</el-descriptions-item>
        <el-descriptions-item label="停用员工">{{ result.disabled }}</el-descriptions-item>
        <el-descriptions-item label="同步部门">{{ result.departmentsSynced }}</el-descriptions-item>
      </el-descriptions>
      <el-table v-if="loaded" :data="employees" empty-text="暂无员工资料">
        <el-table-column prop="wxUserId" label="企微员工账号" min-width="150" />
        <el-table-column prop="realName" label="姓名" min-width="100" />
        <el-table-column prop="phone" label="手机号" min-width="140" />
        <el-table-column prop="email" label="邮箱" min-width="180" />
        <el-table-column prop="departmentName" label="部门" min-width="140" />
        <el-table-column label="系统账号关联" min-width="130"
          ><template #default="{ row }">{{
            row.userId == null ? '未关联' : '已关联'
          }}</template></el-table-column
        >
        <el-table-column label="状态" width="90"
          ><template #default="{ row }"
            ><el-tag :type="row.enabled ? 'success' : 'info'">{{
              row.enabled ? '启用' : '停用'
            }}</el-tag></template
          ></el-table-column
        >
      </el-table>
      <el-empty v-else :description="busy === 'read' ? '正在读取员工资料' : '员工资料尚未取得'" />
      <p v-if="loaded">共 {{ employees.length }} 名员工</p>
    </el-card>
    <el-empty v-if="!canConfigure && !canSync" description="当前会话无权查看企业微信" />
  </div>
</template>

<script setup lang="ts">
import { computed, shallowRef, watch } from 'vue'
import type { WecomConfig } from '../api/p1'
import WecomConfigurationPanel from './wecom-configuration-panel.vue'
import { isCrossTenantSession } from '../utils/cross-tenant-session'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'
import { useWecomEmployees } from '../utils/wecom-employees'

function currentTenantCode() {
  try {
    return window.localStorage.getItem('fms_tenant') ?? ''
  } catch {
    return ''
  }
}
function hasHomePermission(permission: string) {
  void tenantQueryContext.generation
  if (tenantQueryContext.changing) return false
  try {
    const tenant = currentTenantCode()
    return (
      !!tenant &&
      tenant.toLowerCase() !== 'system' &&
      !isCrossTenantSession(window.localStorage) &&
      hasStoredPermission(permission)
    )
  } catch {
    return false
  }
}
const canConfigure = computed(() => hasHomePermission('wecom:config'))
const canSync = computed(() => hasHomePermission('wecom:sync'))
const configuration = shallowRef<WecomConfig | null>(null)
watch(
  [canConfigure, () => tenantQueryContext.generation, () => tenantQueryContext.changing],
  () => {
    configuration.value = null
  },
  { flush: 'sync' }
)
const unavailable = computed(() => {
  if (!canConfigure.value) return ''
  if (!configuration.value) return '企微配置尚未核实，请重新读取配置。'
  if (!configuration.value.enabled) return '企业微信配置尚未启用。'
  if (!configuration.value.configured) return '企微配置尚未就绪，请先核实配置。'
  return ''
})
const {
  employees,
  loaded,
  result,
  busy,
  error,
  unknownResult,
  syncDisabledReason,
  load,
  synchronize
} = useWecomEmployees(
  () => canSync.value,
  () => unavailable.value,
  currentTenantCode
)
</script>
