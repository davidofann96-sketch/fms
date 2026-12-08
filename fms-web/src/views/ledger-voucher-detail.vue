<template>
  <el-dialog v-model="detailVisible" title="凭证详情" width="760px">
    <el-descriptions v-if="currentVoucher" :column="2" border>
      <el-descriptions-item label="内部编号">{{ currentVoucher.internalNo }}</el-descriptions-item>
      <el-descriptions-item label="正式编号">{{ currentVoucher.formalNo || '-' }}</el-descriptions-item>
      <el-descriptions-item label="凭证日期">{{ currentVoucher.voucherDate }}</el-descriptions-item>
      <el-descriptions-item label="状态">{{ currentVoucher.status }}</el-descriptions-item>
      <el-descriptions-item label="凭证字">{{ currentVoucher.voucherType }}</el-descriptions-item>
      <el-descriptions-item label="凭证来源">{{ currentVoucher.source || '手工录入' }}</el-descriptions-item>
      <el-descriptions-item label="来源单号">{{ currentVoucher.sourceNo || '-' }}</el-descriptions-item>
      <el-descriptions-item label="摘要" :span="2">{{ currentVoucher.summary }}</el-descriptions-item>
    </el-descriptions>
    <el-table v-if="currentVoucher" class="detail-table" :data="currentVoucher.entries" border>
      <el-table-column prop="subjectCode" label="科目编码" width="110" />
      <el-table-column prop="subjectName" label="科目名称" min-width="160" />
      <el-table-column prop="summary" label="摘要" min-width="160" />
      <el-table-column label="借方金额" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(row.debitAmountText ?? row.debitAmount) }}</template>
      </el-table-column>
      <el-table-column label="贷方金额" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(row.creditAmountText ?? row.creditAmount) }}</template>
      </el-table-column>
    </el-table>
    <template #footer>
      <el-button type="primary" @click="detailVisible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getApiErrorMessage, getLedgerVoucherDetail, type LedgerEntryRow, type LedgerQueryPage, type VoucherRecord } from '../api/p1'
import { formatLedgerAmount as formatMoney } from '../utils/ledger-print'

const props = defineProps<{ ledgerType: 'detail' | 'journal'; snapshot: LedgerQueryPage | null }>()
const detailVisible = ref(false)
const currentVoucher = ref<VoucherRecord | null>(null)
let request = 0

watch(() => props.snapshot, () => {
  request++
  detailVisible.value = false
  currentVoucher.value = null
})

async function open(row: LedgerEntryRow) {
  const snapshot = props.snapshot
  if (!snapshot || !row.sourceRowKey) {
    ElMessage.warning('请重新查询后打开凭证')
    return
  }
  const sequence = ++request
  detailVisible.value = false
  currentVoucher.value = null
  try {
    const detail = await getLedgerVoucherDetail(props.ledgerType, {
      querySnapshotRef: snapshot.querySnapshotRef,
      queryDigest: snapshot.queryDigest,
      sourceRowKey: row.sourceRowKey
    })
    if (sequence !== request || props.snapshot !== snapshot) return
    if (String(detail.voucherId) !== row.voucherId) {
      ElMessage.warning('凭证与原账簿分录不一致，请重新查询')
      return
    }
    currentVoucher.value = detail
    detailVisible.value = true
  } catch (error) {
    if (sequence === request && props.snapshot === snapshot) {
      ElMessage.error(getApiErrorMessage(error, '凭证详情加载失败'))
    }
  }
}

defineExpose({ open })
</script>
