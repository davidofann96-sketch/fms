<template>
  <section v-if="canConfigure" class="page-stack">
    <div class="page-header">
      <div>
        <h2>企业微信配置</h2>
        <p>配置企业应用、首次验证方式及会话设置。</p>
      </div>
      <div class="header-actions">
        <el-button :disabled="busy !== null" @click="load">重新读取</el-button>
      </div>
    </div>
    <el-alert v-if="error" type="error" show-icon :closable="false" :title="error" />
    <el-alert v-if="message" type="success" show-icon :closable="false" :title="message" />
    <el-alert
      v-if="needsReload && busy !== 'read'"
      type="warning"
      show-icon
      :closable="false"
      title="请先重新读取当前配置；不会自动重试保存，重新读取将覆盖未保存的输入。"
    />
    <el-alert
      v-if="uncertainSave"
      type="warning"
      show-icon
      :closable="false"
      title="先前保存的结果仍待核实。重新读取不代表原操作失败或已取消；如需提交新的配置，请编辑当前配置并重新测试。"
    />
    <el-card shadow="never">
      <template #header>{{ readinessLabel }}</template>
      <el-form
        :model="draft"
        label-width="180px"
        :disabled="busy !== null || needsReload || !snapshot"
        @submit.prevent
      >
        <el-form-item label="启用企业微信"><el-switch v-model="draft.enabled" /></el-form-item>
        <el-form-item label="企业标识（CorpID）" required
          ><el-input v-model="draft.corpId" autocomplete="off"
        /></el-form-item>
        <el-form-item label="应用编号（AgentID）" required
          ><el-input v-model="draft.agentId" autocomplete="off"
        /></el-form-item>
        <el-form-item label="回调地址" required
          ><el-input
            v-model="draft.redirectUri"
            placeholder="企业应用已登记的回调地址"
            autocomplete="off"
        /></el-form-item>
        <el-form-item label="应用秘密处理">
          <el-select v-model="draft.secretAction"
            ><el-option label="保留现有" value="KEEP" /><el-option label="替换" value="REPLACE"
          /></el-select>
          <span>{{
            snapshot?.secretConfigured ? '已确认配置材料就绪' : '当前未确认配置材料就绪'
          }}</span>
        </el-form-item>
        <el-form-item v-if="draft.secretAction === 'REPLACE'" label="新的应用秘密" required>
          <el-input
            v-model="draft.appSecret"
            type="password"
            autocomplete="new-password"
            placeholder="只输入本次替换值，不回填旧值"
          />
        </el-form-item>
        <el-form-item label="首次扫码处理方式">
          <el-select v-model="draft.firstScanMode"
            ><el-option label="自动创建" value="auto_create" /><el-option
              label="手动审核"
              value="manual_review"
          /></el-select>
        </el-form-item>
        <el-form-item label="首次验证方式" required>
          <el-select v-model="draft.verifyMode" placeholder="请选择验证方式"
            ><el-option label="企业验证码" value="enterprise_code" /><el-option
              label="手机验证码"
              value="mobile_code"
          /></el-select>
        </el-form-item>
        <template v-if="draft.verifyMode === 'enterprise_code'">
          <el-form-item label="企业验证码处理">
            <el-select v-model="draft.verificationSecretAction"
              ><el-option label="保留现有" value="KEEP" /><el-option label="替换" value="REPLACE"
            /></el-select>
            <span>{{
              snapshot?.verificationSecretConfigured
                ? '已确认配置材料就绪'
                : '当前未确认配置材料就绪'
            }}</span>
          </el-form-item>
          <el-form-item
            v-if="draft.verificationSecretAction === 'REPLACE'"
            label="新的企业验证码"
            required
          >
            <el-input
              v-model="draft.enterpriseVerifyCode"
              type="password"
              autocomplete="new-password"
              placeholder="只输入本次替换值，不回填旧值"
            />
          </el-form-item>
        </template>
        <el-form-item label="登录有效期">
          <el-select v-model="draft.jwtExpiresHours"
            ><el-option
              v-for="hours in [1, 8, 24, 48, 168]"
              :key="hours"
              :value="hours"
              :label="hours === 168 ? '7天' : `${hours}小时`"
          /></el-select>
        </el-form-item>
        <el-form-item label="续签有效期">
          <el-select v-model="draft.refreshExpiresDays"
            ><el-option
              v-for="days in [7, 30, 90, 180, 0]"
              :key="days"
              :value="days"
              :label="days === 0 ? '永久' : `${days}天`"
          /></el-select>
        </el-form-item>
        <el-form-item label="闲置退出时间">
          <el-select v-model="draft.idleTimeoutHours"
            ><el-option
              v-for="hours in [1, 2, 4, 8, 12, 0]"
              :key="hours"
              :value="hours"
              :label="hours === 0 ? '不限' : `${hours}小时`"
          /></el-select>
        </el-form-item>
        <el-form-item label="自动同步员工"><el-switch v-model="draft.autoSync" /></el-form-item>
      </el-form>
      <p v-if="busy === 'read'" role="status">正在读取配置……</p>
      <p v-else-if="snapshot?.configRevision == null">当前配置修订不可用，请重新读取。</p>
      <p v-else-if="!tested">请先测试连接；修改配置后需要重新测试。</p>
      <p v-if="uncertainSave && !needsReload && !newIntent">
        请先编辑当前配置，再测试并提交新的操作。
      </p>
      <div class="header-actions">
        <el-button :loading="busy === 'test'" :disabled="!canTest" @click="testConnection"
          >测试连接</el-button
        >
        <el-button
          type="primary"
          :loading="busy === 'save' || busy === 'confirm'"
          :disabled="!canSave"
          @click="save"
          >保存配置</el-button
        >
      </div>
    </el-card>
  </section>
</template>

<script setup lang="ts">
import { computed, watch } from 'vue'
import type { WecomConfig } from '../api/p1'
import { ElMessageBox } from 'element-plus'
import { useWecomConfigurationForm } from '../utils/wecom-configuration-form'

const props = defineProps<{ canConfigure: boolean }>()
const emit = defineEmits<{ configuration: [value: WecomConfig | null] }>()
const {
  draft,
  snapshot,
  busy,
  error,
  message,
  needsReload,
  uncertainSave,
  newIntent,
  tested,
  canTest,
  canSave,
  load,
  testConnection,
  save
} = useWecomConfigurationForm(() => props.canConfigure, confirmDisable)
watch(snapshot, (value) => emit('configuration', value), { immediate: true, flush: 'sync' })
async function confirmDisable() {
  try {
    await ElMessageBox.confirm(
      '确认停用当前企业的企业微信功能？停用后新的扫码登录和同步将被拒绝，员工、绑定及历史记录保留；现有会话仍按当前资格核验。需要时可重新启用、测试并保存。',
      '停用企业微信',
      { type: 'warning', confirmButtonText: '停用并保存', cancelButtonText: '取消' }
    )
    return true
  } catch {
    return false
  }
}
const readinessLabels = {
  UNCONFIGURED: '尚未配置',
  READY: '已配置，连接情况仍需测试',
  SECRET_UNAVAILABLE: '已保存配置，必要材料当前不可用',
  UNKNOWN: '配置就绪情况暂时无法确认'
}
const readinessLabel = computed(() =>
  snapshot.value ? readinessLabels[snapshot.value.readiness] : '尚未读取配置'
)
</script>
