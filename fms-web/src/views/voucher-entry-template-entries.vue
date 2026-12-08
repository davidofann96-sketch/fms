<template>
  <el-table :data="entries ?? []" border empty-text="暂无分录">
    <el-table-column prop="subjectCode" label="科目编码" width="110" />
    <el-table-column prop="subjectName" label="科目名称" min-width="120" />
    <el-table-column prop="summary" label="摘要" min-width="120" show-overflow-tooltip />
    <el-table-column prop="direction" label="方向" width="65" />
    <el-table-column label="示例金额" width="110" align="right">
      <template #default="{ row }">{{ amountText(row.amount) }}</template>
    </el-table-column>
    <el-table-column label="辅助核算" min-width="240">
      <template #default="{ row }">
        <ul v-if="row.combinations?.length" class="template-combinations">
          <li v-for="(group, index) in row.combinations" :key="index">
            {{ combinationItems(group.items) }}
            <span v-if="group.debit !== undefined">，借 {{ amountText(group.debit) }}</span>
            <span v-if="group.credit !== undefined">，贷 {{ amountText(group.credit) }}</span>
          </li>
        </ul>
        <span v-else>{{ auxiliaryItems(row.auxiliaries) }}</span>
      </template>
    </el-table-column>
  </el-table>
</template>

<script setup lang="ts">
import type { VoucherCombinationInput, VoucherTemplateEntry } from '../api/p1'

defineProps<{ entries: VoucherTemplateEntry[] | null }>()

function amountText(value: VoucherTemplateEntry['amount']) {
  if (typeof value === 'number') return Number.isFinite(value) ? value.toFixed(2) : '-'
  if (!value || value === '***') return value || '-'
  const [whole, fraction = ''] = value.split('.')
  return `${whole}.${fraction.replace(/0+$/, '').padEnd(2, '0')}`
}

function combinationItems(items?: VoucherCombinationInput['items']) {
  return items?.map(({ dimTypeId, valueId }) => `${dimTypeId} / ${valueId}`).join('；') || '无辅助项目'
}

function auxiliaryItems(items?: VoucherTemplateEntry['auxiliaries']) {
  return items?.map(({ dimName, valueName }) => `${dimName}：${valueName}`).join('；') || '-'
}
</script>

<style scoped>
.template-combinations {
  margin: 0;
  padding-inline-start: 18px;
}
</style>
