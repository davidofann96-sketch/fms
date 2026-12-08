<template>
  <el-select v-model="selection" clearable filterable :value-on-clear="''" :placeholder="placeholder"
    :loading="loading" :disabled="disabled || !dimensionCode" no-data-text="暂无维度值或分组" aria-label="维度值或分组">
    <el-option v-if="selection && !valueOptions.some(option => option.key === selection)
      && !groupOptions.some(option => option.key === selection)"
      :value="selection" :label="legacyValueCode || (selection.startsWith('group:') ? '已选分组' : '已选维度值')" disabled />
    <el-option-group v-if="valueOptions.length" label="维度值">
      <el-option v-for="option in valueOptions" :key="option.key" :label="option.label" :value="option.key" />
    </el-option-group>
    <el-option-group v-if="groupOptions.length" label="分组">
      <el-option v-for="option in groupOptions" :key="option.key" :label="option.label" :value="option.key" />
    </el-option-group>
  </el-select>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  listLedgerDimensionGroups, listLedgerDimensionValues,
  type LedgerFilterGroup, type LedgerFilterValue, type LedgerType
} from '../api/p1'
import { tenantQueryContext } from '../utils/tenant-query-context'

const props = defineProps<{
  ledgerType: LedgerType
  tenantCode: string
  year: number
  dimensionCode: string
  disabled?: boolean
}>()
const target = defineModel<string>({ required: true })
const legacyValueCode = defineModel<string>('legacyValueCode', { required: true })
const values = ref<LedgerFilterValue[]>([])
const groups = ref<LedgerFilterGroup[]>([])
const loading = ref(false)
const placeholder = computed(() => props.dimensionCode ? '全部' : '请先选择辅助维度')

const selection = computed({
  get: () => target.value || (legacyValueCode.value ? `code:${legacyValueCode.value}` : ''),
  set: (value: string) => {
    target.value = value
    legacyValueCode.value = ''
  }
})
const valueOptions = computed(() => values.value.map(value => ({
  key: !target.value && legacyValueCode.value === value.valueCode ? `code:${value.valueCode}` : `value:${value.valueId}`,
  label: `${value.valueCode} ${value.valueName}`
})))
const groupOptions = computed(() => {
  const byId = new Map(groups.value.map(group => [group.groupId, group]))
  return groups.value.map(group => {
    const names = [group.groupName]
    let parentId = group.parentGroupId
    while (parentId && names.length < byId.size) {
      const parent = byId.get(parentId)
      if (!parent) break
      names.push(parent.groupName)
      parentId = parent.parentGroupId
    }
    return { key: `group:${group.groupId}`, label: names.reverse().join(' / ') }
  })
})

watch(() => [props.ledgerType, props.tenantCode, props.year, props.dimensionCode, props.disabled, tenantQueryContext.generation] as const,
  async ([kind, tenant, year, dimension, disabled, generation], _, onCleanup) => {
    let active = true
    onCleanup(() => { active = false })
    values.value = []
    groups.value = []
    loading.value = false
    if (disabled || !tenant || !dimension || tenantQueryContext.changing) return

    loading.value = true
    const [valueResult, groupResult] = await Promise.allSettled([
      listLedgerDimensionValues(kind, tenant, year, dimension),
      listLedgerDimensionGroups(kind, tenant, year, dimension)
    ])
    if (!active || generation !== tenantQueryContext.generation || tenantQueryContext.changing
      || tenant !== props.tenantCode || year !== props.year || dimension !== props.dimensionCode) return
    loading.value = false
    if (valueResult.status === 'fulfilled') values.value = valueResult.value.values.filter(value => value.enabled)
    if (groupResult.status === 'fulfilled') groups.value = groupResult.value.groups
    if (valueResult.status === 'rejected' && groupResult.status === 'rejected') ElMessage.warning('无法加载维度值和分组选项')
    else if (valueResult.status === 'rejected') ElMessage.warning('无法加载维度值选项')
    else if (groupResult.status === 'rejected') ElMessage.warning('无法加载维度分组选项')
  }, { immediate: true })
</script>
