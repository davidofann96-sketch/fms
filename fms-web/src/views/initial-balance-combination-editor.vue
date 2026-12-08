<template>
  <div class="combination-editor">
    <el-card v-for="(group, index) in groups" :key="index" shadow="never">
      <div class="group-controls">
        <el-input v-model="group.amount" inputmode="decimal" placeholder="组合金额" aria-label="组合金额" :disabled="disabled" />
        <el-button :disabled="disabled" @click="group.items.push({ dimTypeId: '', valueId: '' })">添加维度</el-button>
        <el-button type="danger" plain :disabled="disabled" @click="groups.splice(index, 1)">删除组合</el-button>
      </div>
      <div v-for="(item, itemIndex) in group.items" :key="itemIndex" class="group-controls">
        <el-select v-model="item.dimTypeId" filterable placeholder="维度" aria-label="维度" :disabled="disabled"
          @change="item.valueId = ''; item.dimName = undefined; item.valueName = undefined">
          <el-option v-if="item.dimTypeId && !dimensions.some(type => type.dimCode === item.dimTypeId)"
            :value="item.dimTypeId" :label="item.dimName || item.dimTypeId" disabled />
          <el-option v-for="type in dimensions" :key="type.dimCode" :value="type.dimCode" :label="type.displayName"
            :disabled="group.items.some((other, i) => i !== itemIndex && other.dimTypeId === type.dimCode)" />
        </el-select>
        <el-select v-model="item.valueId" filterable placeholder="维度值" aria-label="维度值" :disabled="disabled || !item.dimTypeId">
          <el-option v-if="item.valueId && !options(item.dimTypeId).some(value => value.valueId === item.valueId)"
            :value="item.valueId" :label="item.valueName || '已保存的维度值'" disabled />
          <el-option v-for="value in options(item.dimTypeId)" :key="value.valueId"
            :value="value.valueId" :label="`${value.valueCode} ${value.valueName}`"
          >{{ auxiliaryValueOptionLabel(value) }}</el-option>
        </el-select>
        <el-button :disabled="disabled" @click="group.items.splice(itemIndex, 1)">删除维度</el-button>
      </div>
    </el-card>
    <div class="group-controls">
      <el-button :disabled="disabled" @click="groups.push({ amount: '', items: [] })">添加组合</el-button>
      <span v-if="groups.length && total !== null">组合合计 {{ total }}</span>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { AuxiliaryType, AuxiliaryValue, InitialBalanceCombinationInput } from '../api/p1'
import { auxiliaryValueOptionLabel } from '../utils/auxiliary-value-option-label'

type Draft = {
  amount: string
  items: (InitialBalanceCombinationInput['items'][number] & { dimName?: string; valueName?: string })[]
}

const props = defineProps<{ dimensions: AuxiliaryType[]; values: Record<string, AuxiliaryValue[]>; disabled?: boolean }>()
const groups = defineModel<Draft[]>({ required: true })

function options(dimension: string) {
  return (props.values[dimension] || []).filter((value): value is AuxiliaryValue & { valueId: string } =>
    typeof value.valueId === 'string' && /^[1-9][0-9]{0,18}$/.test(value.valueId))
}

const total = computed(() => {
  let amount = 0n
  for (const group of groups.value) {
    const match = /^([0-9]+)(?:\.([0-9]+))?$/.exec(group.amount.trim())
    if (!match) return null
    const fraction = (match[2] || '').replace(/0+$/, '')
    if (fraction.length > 6) return null
    amount += BigInt(match[1]) * 1_000_000n + BigInt(fraction.padEnd(6, '0'))
  }
  return `${amount / 1_000_000n}.${String(amount % 1_000_000n).padStart(6, '0')}`
})
</script>

<style scoped>
.combination-editor {
  display: grid;
  width: 100%;
  gap: 10px;
}

.group-controls {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
  align-items: center;
  gap: 8px;
}

.group-controls + .group-controls {
  margin-top: 8px;
}
</style>
