<template>
  <section v-if="isPlatform" class="page-stack">
    <div class="page-header">
      <h2>辅助核算</h2>
    </div>
    <el-alert v-if="!canManagePlatformPresets && !canManagePlatformRuleTemplates" type="warning" show-icon
      :closable="false" title="无权维护平台预置辅助核算。" />
    <section v-if="canManagePlatformPresets" class="page-stack">
      <div>
        <h3>预置辅助维度</h3>
        <p>默认启停设置用于后续新建企业初始化。已有企业继续使用原设置。</p>
      </div>
      <el-alert v-if="presetError" type="error" show-icon :closable="false" :title="presetError" />
      <div class="button-row">
        <span v-if="platformPresets">当前版本 {{ platformPresets.version }}</span>
        <el-button :loading="loadingPresets" :disabled="Boolean(savingPreset)" @click="loadPlatformPresets">刷新</el-button>
      </div>
      <el-table v-loading="loadingPresets" :data="platformPresets?.items ?? []" border row-key="dimCode"
        empty-text="尚未取得预置辅助维度">
        <el-table-column prop="dimName" label="维度名称" min-width="150" />
        <el-table-column label="默认状态" min-width="115">
          <template #default="{ row }">{{ row.enabledByDefault ? '启用' : '停用' }}</template>
        </el-table-column>
        <el-table-column label="支持分组" min-width="115">
          <template #default="{ row }">{{ row.groupSupported ? '是' : '否' }}</template>
        </el-table-column>
        <el-table-column label="默认分组" min-width="115">
          <template #default="{ row }">{{ row.groupEnabledByDefault ? '开启' : '关闭' }}</template>
        </el-table-column>
        <el-table-column label="操作" min-width="150">
          <template #default="{ row }">
            <el-button :loading="savingPreset === row.dimCode" :disabled="loadingPresets || Boolean(savingPreset)"
              @click="changePlatformPreset(row)">{{ row.enabledByDefault ? '改为默认停用' : '改为默认启用' }}</el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>
    <PlatformAuxiliaryRuleTemplates v-if="canManagePlatformRuleTemplates" />
  </section>
  <section v-else class="page-stack">
    <div class="page-header">
      <div>
        <h2>辅助核算</h2>
        <p>维护企业维度类型、维度值、维度值分组/层级和科目版本下的辅助核算规则。</p>
      </div>
      <div class="header-actions">
        <el-dropdown @command="handleTemplateCommand">
          <el-button :loading="Boolean(downloadingTemplate)">模板下载</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="excel">Excel 模板</el-dropdown-item>
              <el-dropdown-item command="csv">CSV 模板</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button :loading="importingValues" @click="openImportDialog">导入</el-button>
        <el-dropdown v-if="canExportValues" :disabled="Boolean(exportingFormat)" @command="handleExportCommand">
          <el-button :loading="Boolean(exportingFormat)">导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="excel">Excel</el-dropdown-item>
              <el-dropdown-item command="csv">CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button v-if="valueMutationPermissions.create" type="primary" @click="openValueDialog()">新增维度值</el-button>
      </div>
    </div>

    <input ref="valueImportInputRef" class="hidden-file-input" type="file" accept=".csv,.xlsx,text/csv,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" @change="handleValueImport" />

    <el-alert v-if="apiError" class="page-alert" type="error" show-icon :closable="false" :title="apiError" />

    <el-row :gutter="12">
      <el-col :span="12">
        <el-card shadow="never">
          <template #header>维度类型</template>
          <strong class="metric">{{ typeListKnown ? dimensionTypes.length : '—' }}</strong>
        </el-card>
      </el-col>
      <el-col :span="12">
        <el-card shadow="never">
          <template #header>维度值查询结果</template>
          <strong class="metric">{{ valueList?.total ?? '—' }}</strong>
        </el-card>
      </el-col>
    </el-row>

    <el-tabs v-model="activeTab">
      <el-tab-pane label="维度类型" name="types">
        <el-form class="filter-bar" :inline="true" :model="filters">
          <el-form-item label="关键词">
            <el-input v-model.trim="filters.keyword" clearable placeholder="维度名称" />
          </el-form-item>
          <el-form-item label="状态">
            <el-select v-model="filters.status" class="status-select">
              <el-option label="全部" value="all" />
              <el-option label="启用" value="enabled" />
              <el-option label="停用" value="disabled" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button @click="resetFilters">重置</el-button>
          </el-form-item>
        </el-form>

        <el-table v-loading="loadingTypes" :data="filteredTypes" border row-key="dimCode"
          :empty-text="typeListKnown ? '暂无辅助核算维度' : '维度类型当前不可核实'">
          <el-table-column prop="displayName" label="维度名称" min-width="150" />
          <el-table-column prop="dimName" label="系统名称" width="140" />
          <el-table-column prop="category" label="类别" width="100" />
          <el-table-column label="是否预置" width="100">
            <template #default="{ row }">{{ row.preset ? '是' : '否' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'danger'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="维度值分组/层级" width="150">
            <template #default="{ row }">
              {{ groupStateText(row) }}
            </template>
          </el-table-column>
          <el-table-column prop="valueCount" label="维度值数量" width="120" />
          <el-table-column label="是否已使用" width="110">
            <template #default="{ row }">{{ row.used ? '是' : '否' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="300" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button size="small" @click="selectType(row)">详情</el-button>
                <el-button v-if="canRenameType(row) || canSetTypeGrouping(row)" size="small" @click="openTypeDialog(row)">编辑</el-button>
                <el-button v-if="typePermissions.status" size="small" :loading="typeSavingCode === row.dimCode" @click="confirmTypeStatus(row)">
                  {{ row.enabled ? '停用' : '启用' }}
                </el-button>
                <el-button size="small" @click="showTypeUsage(row)">使用情况</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="维度值和分组/层级" name="values">
        <div class="button-row">
          <el-select v-model="selectedDimCode" class="dimension-select" aria-label="辅助维度">
            <el-option v-for="item in dimensionTypes" :key="item.dimCode" :label="item.displayName" :value="item.dimCode" />
          </el-select>
          <el-button v-if="valueMutationPermissions.create" type="primary" @click="openValueDialog()">新增维度值</el-button>
          <el-button v-if="canUseGroupCreate && (pendingGroupCreate || (selectedType?.groupSupported && selectedType.groupEnabled))"
            @click="openGroupDialog('GROUP_CREATE')">{{ pendingGroupCreate ? '查询新增分组结果' : '新增分组' }}</el-button>
          <el-button v-if="canUseGroupRename && (pendingGroupRename || (selectedType?.groupSupported && selectedType.groupEnabled && groupParentOptions.length))"
            @click="openGroupDialog('GROUP_RENAME')">{{ pendingGroupRename ? '查询分组改名结果' : '分组改名' }}</el-button>
          <el-button v-if="canChangeValueStatus" :disabled="!selectedValues.length" :loading="savingValueStatus" @click="confirmBatchValueStatus(true)">
            批量启用
          </el-button>
          <el-button v-if="canChangeValueStatus" :disabled="!selectedValues.length" :loading="savingValueStatus" @click="confirmBatchValueStatus(false)">
            批量停用
          </el-button>
        </div>

        <el-form class="filter-bar" :inline="true" :model="valueFilters">
          <el-form-item label="编码">
            <el-input v-model.trim="valueFilters.code" clearable placeholder="编码关键词" />
          </el-form-item>
          <el-form-item :label="selectedDimCode === 'EMPLOYEE' ? '辅助核算名称' : '名称'">
            <el-input v-model="valueFilters.name" clearable placeholder="名称关键词" />
          </el-form-item>
          <el-form-item label="状态">
            <el-select v-model="valueFilters.status" class="status-select">
              <el-option label="全部" value="all" />
              <el-option label="启用" value="enabled" />
              <el-option label="停用" value="disabled" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="canFilterByParentGroup" label="上级分组">
            <el-select v-model="parentGroupFilter" class="dimension-select" clearable :value-on-clear="''"
              placeholder="全部分组" no-data-text="暂无可选分组">
              <el-option v-for="group in parentGroupFilterOptions" :key="group.id" :label="group.name"
                :value="group.id" :disabled="group.disabled" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="selectedDimCode === 'PROJECT'" label="显示方式">
            <el-radio-group v-model="projectTreeMode">
              <el-radio-button :value="false">平铺</el-radio-button>
              <el-radio-button :value="true">树形</el-radio-button>
            </el-radio-group>
          </el-form-item>
        </el-form>
        <el-alert v-if="valueListError" class="page-alert" type="error" show-icon :closable="false" :title="valueListError" />
        <el-table
          ref="valueTable"
          :key="`${selectedDimCode}-${showProjectTree}`"
          v-loading="loadingValues"
          :data="displayedValues"
          border
          :row-key="auxiliaryValueId"
          :default-expand-all="showProjectTree"
          :tree-props="{ children: 'children', checkStrictly: true }"
          :empty-text="valueList ? '没有符合条件的维度值' : '暂未取得维度值'"
          @selection-change="handleValueSelection"
        >
          <el-table-column v-if="canChangeValueStatus || canExportValues" type="selection" width="48" />
          <el-table-column prop="valueCode" label="编码" width="120" />
          <el-table-column prop="valueName" :label="selectedDimCode === 'EMPLOYEE' ? '辅助核算名称' : '名称'" min-width="180" />
          <el-table-column v-if="selectedDimCode === 'EMPLOYEE'" prop="employeeRealName" label="真实姓名" min-width="130" show-overflow-tooltip>
            <template #default="{ row }">{{ row.employeeRealName || '-' }}</template>
          </el-table-column>
          <el-table-column label="上级分组/层级" width="150">
            <template #default="{ row }">{{ row.groupName || '-' }}</template>
          </el-table-column>
          <el-table-column v-if="selectedDimCode === 'PROJECT'" label="上级项目" min-width="150" show-overflow-tooltip>
            <template #default="{ row }">{{ projectParentLabel(row) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'danger'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="是否已使用" width="110">
            <template #default="{ row }">{{ row.used ? '有使用记录' : '待核实' }}</template>
          </el-table-column>
          <el-table-column prop="remark" label="备注" min-width="160">
            <template #default="{ row }">{{ row.remark || '-' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="360" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button size="small" @click="openValueDetail(row)">详情</el-button>
                <el-button v-if="canViewValueUsage" size="small" @click="openValueDetail(row, true)">查看使用情况</el-button>
                <el-button v-if="valueMutationPermissions.edit" size="small" @click="openValueDialog(row)">编辑</el-button>
                <el-button v-if="canChangeValueStatus" size="small" :loading="savingValueStatus" @click="confirmSingleValueStatus(row)">
                  {{ row.enabled ? '停用' : '启用' }}
                </el-button>
                <el-button v-if="canDeleteValue" size="small" type="danger" :loading="deletingValueId === auxiliaryValueId(row)"
                  :disabled="Boolean(deletingValueId)" @click="confirmDeleteValue(row)">删除</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination v-if="valueList?.total !== undefined" :current-page="valuePage" :page-size="VALUE_PAGE_SIZE"
          :total="valueList.total" :disabled="loadingValues" layout="total, prev, pager, next" @current-change="changeValuePage" />
      </el-tab-pane>

      <el-tab-pane label="规则模板" name="rules">
        <section v-if="canViewRules" class="rule-section">
          <h3>企业规则</h3>
          <el-form inline @submit.prevent="loadRules">
            <el-form-item label="会计年度">
              <el-input v-model.trim="ruleYear" inputmode="numeric" maxlength="4" placeholder="输入四位会计年度" />
            </el-form-item>
            <el-form-item label="科目版本">
              <el-input v-model.trim="ruleVersionCode" placeholder="留空使用该年度启用版本" />
            </el-form-item>
            <el-form-item label="科目范围">
              <el-select v-model="ruleFilters.subjectScope" class="rule-filter-select" clearable filterable
                placeholder="全部科目范围" no-data-text="当前查询尚无科目范围">
                <el-option v-for="item in ruleScopeOptions" :key="item.value" :label="item.label" :value="item.value" />
              </el-select>
            </el-form-item>
            <el-form-item label="维度类型">
              <el-select v-model="ruleFilters.dimCode" class="rule-filter-select" clearable filterable
                placeholder="全部维度" no-data-text="当前查询尚无维度">
                <el-option v-for="code in ruleDimensionOptions" :key="code" :label="impactDimensionLabel(code)" :value="code" />
              </el-select>
            </el-form-item>
            <el-form-item label="填写要求">
              <el-select v-model="ruleFilters.required" class="rule-filter-select" clearable placeholder="全部要求">
                <el-option v-for="item in ['必填', '选填']" :key="item" :label="item" :value="item" />
              </el-select>
            </el-form-item>
            <el-form-item label="适用业务">
              <el-select v-model="ruleFilters.business" class="rule-filter-select" clearable placeholder="全部业务">
                <el-option v-for="item in ruleBusinessOptions" :key="item" :label="item" :value="item" />
              </el-select>
            </el-form-item>
            <el-form-item label="状态">
              <el-select v-model="ruleFilters.status" class="rule-filter-select" clearable placeholder="全部状态">
                <el-option v-for="item in ['草稿', '待校验', '启用', '停用']" :key="item" :label="item" :value="item" />
              </el-select>
            </el-form-item>
            <el-form-item label="关键词">
              <el-input v-model.trim="ruleFilters.keyword" clearable placeholder="输入规则名称关键词" />
            </el-form-item>
            <el-form-item>
              <el-button native-type="submit" :loading="loadingRules">查询</el-button>
              <el-button @click="resetRuleFilters">重置筛选</el-button>
              <el-button v-if="canRunRuleOperation('RULE_CREATE')" type="primary" :disabled="ruleOperationBlocked"
                @click="openRuleEditor()">新增规则</el-button>
            </el-form-item>
          </el-form>
          <div v-if="pendingRuleOperation && canRunRuleOperation(pendingRuleOperation.action)" class="row-actions">
            <span role="status">{{ ruleOperationMessage || '辅助核算规则操作结果待确认。' }}</span>
            <el-button size="small" :loading="resolvingRuleOperation === 'query'"
              :disabled="Boolean(resolvingRuleOperation)" @click="resolveRuleOperation('query')">查询原结果</el-button>
            <el-button size="small" :loading="resolvingRuleOperation === 'retry'"
              :disabled="Boolean(resolvingRuleOperation)" @click="resolveRuleOperation('retry')">重试原请求</el-button>
          </div>
          <div v-if="rulesLoaded && canSelectRules && selectedRules.length" class="row-actions">
            <span>已选 {{ selectedRules.length }} 条规则</span>
            <template v-if="canRunRuleOperation('RULE_STATUS')">
              <el-button size="small" :disabled="ruleOperationBlocked" @click="confirmRuleBatchStatus(true)">批量启用</el-button>
              <el-button size="small" :disabled="ruleOperationBlocked" @click="confirmRuleBatchStatus(false)">批量停用</el-button>
            </template>
            <el-button v-if="canRunRuleOperation('RULE_COPY')" size="small" :disabled="ruleOperationBlocked"
              @click="openRuleCopy">复制到下一年度</el-button>
          </div>
          <el-alert v-if="rulesLoadError" :title="rulesLoadError" type="warning" :closable="false" />
          <el-table v-else-if="rulesLoaded" ref="ruleTable" v-loading="loadingRules" :data="auxiliaryRules" border
            :row-key="auxiliaryRuleId" empty-text="暂无企业辅助核算规则" @selection-change="selectedRules = $event">
            <el-table-column v-if="canSelectRules" type="selection" width="44" :selectable="canSelectRuleForBatch" />
            <el-table-column prop="ruleName" label="规则名称" min-width="180" />
            <el-table-column prop="versionCode" label="科目版本" width="160" />
            <el-table-column label="科目范围" min-width="160">
              <template #default="{ row }">
                {{ ruleScopeText(row) }}
              </template>
            </el-table-column>
            <el-table-column label="维度" min-width="180">
              <template #default="{ row }">
                <template v-if="row.ruleDefinition">
                  <div v-for="dimension in row.ruleDefinition.dimensions" :key="dimension.dimTypeId">
                    {{ impactDimensionLabel(dimension.dimTypeId) }} · {{ dimension.required ? '必填' : '选填' }} · {{ dimension.multiValue ? '可多值' : '单值' }}
                  </div>
                </template>
                <template v-else>{{ row.dimTypes.map(impactDimensionLabel).join('、') || '-' }}</template>
              </template>
            </el-table-column>
            <el-table-column label="填写要求" width="100">
              <template #default="{ row }">{{ row.ruleDefinition ? '按维度' : row.required }}</template>
            </el-table-column>
            <el-table-column label="适用业务" width="130">
              <template #default="{ row }">{{ row.applicableBusinesses.join('、') }}</template>
            </el-table-column>
            <el-table-column prop="status" label="状态" width="90" />
            <el-table-column prop="sourceType" label="来源" width="130" />
            <el-table-column label="最近更新时间（北京时间）" min-width="190">
              <template #default="{ row }">{{ formatRuleUpdateTime(row.updatedAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="260" fixed="right">
              <template #default="{ row }">
                <div class="row-actions">
                  <el-button v-if="canValidateRules && auxiliaryRuleId(row)" size="small"
                    :loading="validatingRuleId === auxiliaryRuleId(row)" @click="openRuleImpact(row)">影响校验</el-button>
                  <template v-if="row.scopeKnown !== false && auxiliaryRuleId(row)">
                    <el-button v-if="row.ruleDefinition && canRunRuleOperation('RULE_EDIT')" size="small"
                      :disabled="ruleOperationBlocked" @click="openRuleEditor(row)">编辑</el-button>
                    <el-button v-if="canRunRuleOperation('RULE_STATUS')" size="small"
                      :loading="preparingRuleOperation?.action === 'RULE_STATUS' && preparingRuleOperation.ruleId === auxiliaryRuleId(row)"
                      :disabled="ruleOperationBlocked" @click="confirmRuleOperation(row, 'RULE_STATUS')">
                      {{ row.status === '启用' ? '停用' : '启用' }}
                    </el-button>
                    <el-button v-if="canRunRuleOperation('RULE_DELETE')" size="small" type="danger"
                      :loading="preparingRuleOperation?.action === 'RULE_DELETE' && preparingRuleOperation.ruleId === auxiliaryRuleId(row)"
                      :disabled="ruleOperationBlocked" @click="confirmRuleOperation(row, 'RULE_DELETE')">删除</el-button>
                  </template>
                </div>
              </template>
            </el-table-column>
          </el-table>
        </section>

        <section v-if="canViewRuleTemplates" class="rule-section">
          <h3>规则模板</h3>
          <div class="row-actions">
            <el-button :loading="loadingTemplates" @click="loadTemplates">刷新模板</el-button>
            <el-button v-if="canApplyRuleTemplates" type="primary" :disabled="!selectedRuleTemplates.length || loadingTemplates"
              @click="openTemplateApply">应用所选模板</el-button>
          </div>
          <el-alert v-if="templateListError" :title="templateListError" type="warning" :closable="false" />
          <el-table v-else v-loading="loadingTemplates" :data="ruleTemplates" border row-key="templateId"
            empty-text="暂无可用规则模板" @selection-change="selectRuleTemplates">
            <el-table-column v-if="canApplyRuleTemplates" type="selection" width="48" />
            <el-table-column prop="name" label="模板名称" min-width="180" />
            <el-table-column prop="version" label="版本" width="110" />
            <el-table-column label="来源科目范围" min-width="180">
              <template #default="{ row }">
                <div>{{ row.subjectRef.sourceYear }} · {{ row.subjectRef.sourceVersionCode }}</div>
                <div>{{ row.subjectRef.scopeKind === 'SUBJECT' ? '科目' : '类别' }} · {{ row.subjectRef.scopeRef }}</div>
              </template>
            </el-table-column>
            <el-table-column label="建议维度" min-width="190">
              <template #default="{ row }">
                <div v-for="dimension in row.dimensions" :key="dimension.dimCode">
                  {{ dimension.dimCode }} · {{ dimension.required ? '必填' : '选填' }} · {{ dimension.multiValue ? '可多值' : '单值' }}
                </div>
              </template>
            </el-table-column>
            <el-table-column label="适用业务" width="140">
              <template #default="{ row }">{{ row.applicableBusinesses.join('、') }}</template>
            </el-table-column>
            <el-table-column prop="description" label="说明" min-width="220" />
          </el-table>
        </section>
        <el-button v-if="canApplyRuleTemplates && pendingTemplateApply" @click="openTemplateApply">处理上次应用结果</el-button>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="typeDialogVisible" title="编辑维度类型" width="520px">
      <el-form :model="typeForm" label-width="110px">
        <el-form-item label="维度名称">
          <el-input v-model.trim="typeForm.displayName" :disabled="savingType || !canRenameType(editingType)" />
        </el-form-item>
        <el-form-item label="启用维度值分组/层级">
          <el-switch v-model="typeForm.groupEnabled" :disabled="savingType || !canSetTypeGrouping(editingType)" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="typeDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingType" @click="submitType">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="groupDialogVisible" :title="groupMode === 'GROUP_RENAME' ? '辅助分组改名' : '新增维度值分组'" width="480px">
      <el-alert v-if="pendingGroup" title="操作结果待确认，请查询原请求结果" type="warning" :closable="false" show-icon />
      <el-form :model="groupForm" label-width="100px">
        <el-form-item label="维度类型">
          <el-input :model-value="selectedType?.displayName || '-'" disabled />
        </el-form-item>
        <el-form-item v-if="groupMode === 'GROUP_RENAME' && !pendingGroup" label="分组" required>
          <el-select v-model="groupForm.groupId" filterable placeholder="选择要改名的分组" :disabled="savingGroup" @change="selectGroupForRename">
            <el-option v-for="option in groupParentOptions" :key="option.id" :label="option.name" :value="option.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="分组名称" required>
          <el-input v-model="groupForm.groupName" placeholder="请输入分组名称" :disabled="savingGroup || !!pendingGroup" />
        </el-form-item>
        <el-form-item v-if="groupMode === 'GROUP_CREATE'" label="上级分组">
          <el-select v-model="groupForm.parentGroupId" clearable filterable :value-on-clear="''" placeholder="顶级分组"
            :disabled="savingGroup || !!pendingGroup">
            <el-option v-for="option in groupParentOptions" :key="option.id" :label="option.name" :value="option.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="groupDialogVisible = false">取消</el-button>
        <el-button v-if="pendingGroup" type="primary" :loading="savingGroup" @click="lookupGroupOperation">查询原结果</el-button>
        <el-button v-else type="primary" :loading="savingGroup" @click="submitGroup">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="valueDialogVisible" :title="editingValue ? '编辑维度值' : '新增维度值'" width="560px">
      <el-form :model="valueForm" label-width="110px">
        <el-form-item label="维度类型">
          <el-input :model-value="selectedType?.displayName || '-'" disabled />
        </el-form-item>
        <el-form-item label="编码">
          <el-input v-model.trim="valueForm.valueCode" :disabled="Boolean(editingValue)" placeholder="不填写时由系统生成" />
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="valueForm.valueName" placeholder="请输入维度值名称" />
        </el-form-item>
        <el-form-item v-if="valueList?.groupEnabled" label="上级分组/层级">
          <el-select v-model="valueForm.parentGroupId" clearable :value-on-clear="''" placeholder="请选择分组" no-data-text="暂无可选分组">
            <el-option v-for="group in valueParentGroups" :key="group.id" :label="group.name" :value="group.id" :disabled="group.disabled" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="selectedDimCode === 'PROJECT'" label="上级项目">
          <el-select v-model="valueForm.projectParentChoice" filterable :loading="loadingProjectParents" placeholder="请选择上级项目">
            <el-option v-if="editingValue && editingValue.projectParentValueId === undefined"
              label="保留当前上级项目" :value="KEEP_PROJECT_PARENT" />
            <el-option label="根项目（无上级）" :value="ROOT_PROJECT_VALUE" />
            <el-option v-for="project in projectParentOptions" :key="project.id" :label="project.label" :value="project.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model.trim="valueForm.remark" type="textarea" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="valueDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingValue" @click="submitValue">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="detailVisible" :title="valueUsageMode ? '维度值使用情况' : '维度值详情'" width="520px">
      <el-alert v-if="valueDetailError" class="dialog-alert" type="error" show-icon :closable="false" :title="valueDetailError" />
      <p v-if="loadingValueDetail" role="status">{{ valueUsageMode ? '正在核对引用' : '正在读取维度值详情' }}</p>
      <p v-else-if="valueUsageMode && valueUsageStatus">
        {{ { USED: '已有使用记录', UNUSED: '当前未查到引用', UNKNOWN: '引用情况待核实' }[valueUsageStatus] }}
      </p>
      <el-descriptions v-if="!valueUsageMode && selectedValue" :column="2" border>
        <el-descriptions-item label="编码">{{ selectedValue.valueCode }}</el-descriptions-item>
        <el-descriptions-item :label="selectedValue.dimCode === 'EMPLOYEE' ? '辅助核算名称' : '名称'">{{ selectedValue.valueName }}</el-descriptions-item>
        <el-descriptions-item v-if="selectedValue.dimCode === 'EMPLOYEE'" label="真实姓名" :span="2">
          {{ selectedValue.employeeRealName || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="上级分组/层级">{{ selectedValue.groupName || '-' }}</el-descriptions-item>
        <el-descriptions-item v-if="selectedValue.dimCode === 'PROJECT'" label="上级项目">
          {{ selectedProjectParentLabel || projectParentLabel(selectedValue) }}
        </el-descriptions-item>
        <el-descriptions-item label="状态">{{ selectedValue.enabled ? '启用' : '停用' }}</el-descriptions-item>
        <el-descriptions-item label="是否已使用">{{ selectedValue.used ? '有使用记录' : '待核实' }}</el-descriptions-item>
        <el-descriptions-item label="备注">{{ selectedValue.remark || '-' }}</el-descriptions-item>
      </el-descriptions>
    </el-dialog>

    <el-dialog v-model="importDialogVisible" title="导入维度值" width="min(760px, 95vw)"
      :close-on-click-modal="!importingValues" :close-on-press-escape="!importingValues" :show-close="!importingValues">
      <el-alert v-if="valueImportMessage" class="dialog-alert" type="warning" show-icon :closable="false" :title="valueImportMessage" />
      <el-alert v-if="!pendingValueImport"
        class="dialog-alert"
        type="info"
        show-icon
        :closable="false"
        title="表头为分组、编码、维度值名称、状态、备注。编码留空时自动分配。启用分组后才填写已有分组名称。"
      />
      <template v-if="pendingValueImport">
        <p>维度 {{ pendingValueImport.dimCode }}，原批次 {{ pendingValueImport.operationId }}</p>
        <p v-if="!pendingValueImport.file">继续导入需要重新选择原文件或重新粘贴原 CSV 内容。</p>
        <div class="button-row">
          <el-button :disabled="importingValues" @click="runValueImport('query')">查询原批次</el-button>
          <el-button v-if="!pendingValueImport.file" :disabled="importingValues" @click="openValueImport">选择原文件</el-button>
          <el-button v-else type="primary" :loading="importingValues" @click="runValueImport('submit')">用原文件重试</el-button>
        </div>
      </template>
      <div v-else class="button-row">
        <el-button :disabled="importingValues" @click="openValueImport">选择 Excel / CSV 文件</el-button>
      </div>
      <el-input
        v-if="!pendingValueImport?.file"
        v-model="pasteImportText"
        type="textarea"
        :rows="8"
        :disabled="importingValues"
        placeholder="可直接粘贴 CSV 内容，例如：&#10;分组,编码,维度值名称,状态,备注&#10;华南区,,广州,启用,区域维度值"
      />
      <section v-if="valueImportResult" aria-live="polite">
        <p>{{ valueImportStatuses[valueImportResult.status] }}。共 {{ valueImportResult.inputCount }} 行，成功 {{ valueImportResult.successCount }} 行，
          失败 {{ valueImportResult.failureCount }} 行，未处理 {{ valueImportResult.unprocessedCount }} 行，结果待确认 {{ valueImportResult.unknownCount }} 行。</p>
        <p v-if="valueImportResult.status === 'COMPLETED_WITH_ERRORS' && valueImportResult.successCount">
          已导入成功的行已保存。修正失败行后可单独导入。
        </p>
        <el-table v-if="valueImportResult.errors.length" :data="valueImportResult.errors" max-height="240" border>
          <el-table-column prop="rowNumber" label="失败行号" width="100" />
          <el-table-column prop="message" label="原因" />
        </el-table>
      </section>
      <template #footer>
        <el-button :disabled="importingValues" @click="importDialogVisible = false">关闭</el-button>
        <el-button v-if="!pendingValueImport?.file" type="primary" :loading="importingValues" :disabled="!pasteImportText.trim()"
          @click="submitPasteImport">{{ pendingValueImport ? '用原粘贴内容重试' : '导入粘贴内容' }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="templateDialogVisible" title="应用规则模板" width="min(880px, 95vw)"
      :close-on-click-modal="!applyingTemplate" :close-on-press-escape="!applyingTemplate" :show-close="!applyingTemplate">
      <el-alert v-if="templateApplyMessage" :title="templateApplyMessage" type="warning" :closable="false" />
      <template v-if="!pendingTemplateApply">
        <el-form :model="templateForm" label-width="120px">
          <el-form-item label="会计年度" required>
            <el-input v-model.trim="templateForm.year" inputmode="numeric" maxlength="4" placeholder="输入四位会计年度"
              :disabled="previewingTemplate" />
          </el-form-item>
          <el-form-item label="企业科目版本" required>
            <el-select v-model="templateForm.versionCode" :loading="loadingTemplateVersions"
              :disabled="previewingTemplate || loadingTemplateVersions || !templateVersionOptions.length"
              placeholder="选择企业科目版本">
              <el-option v-for="version in templateVersionOptions" :key="version" :value="version" :label="version" />
            </el-select>
          </el-form-item>
        </el-form>
        <el-alert v-if="templateVersionsError" :title="templateVersionsError" type="info" :closable="false" />
        <el-table :data="templateDrafts" border row-key="templateId">
          <el-table-column label="选用" width="64">
            <template #default="{ row }">
              <el-checkbox v-model="row.selected" :aria-label="'选用' + row.name" :disabled="previewingTemplate" />
            </template>
          </el-table-column>
          <el-table-column prop="name" label="模板名称" min-width="150" />
          <el-table-column prop="version" label="版本" width="100" />
          <el-table-column label="目标规则名称" min-width="190">
            <template #default="{ row }">
              <el-input v-model="row.targetName" :aria-label="row.name + '的目标规则名称'"
                :disabled="previewingTemplate || !row.selected" />
            </template>
          </el-table-column>
          <el-table-column label="预览结果" min-width="180">
            <template #default="{ row }">{{ templatePreviewLabel(row.templateId) }}</template>
          </el-table-column>
        </el-table>
      </template>
      <template #footer>
        <el-button :disabled="applyingTemplate" @click="templateDialogVisible = false">关闭</el-button>
        <template v-if="pendingTemplateApply">
          <el-button :loading="applyingTemplate" @click="queryTemplateApply">查询原结果</el-button>
          <el-button v-if="pendingTemplateApply.payload" :loading="applyingTemplate" @click="retryTemplateApply">重试原请求</el-button>
        </template>
        <template v-else>
          <el-button :loading="previewingTemplate" :disabled="!templateSelection" @click="previewTemplateApply">预览</el-button>
          <el-button type="primary" :loading="applyingTemplate" :disabled="!templatePreviewReady || previewingTemplate"
            @click="submitTemplateApply">生成所选规则</el-button>
        </template>
      </template>
    </el-dialog>

    <el-dialog v-model="ruleImpactVisible" title="规则影响校验" width="min(1040px, 95vw)">
      <div v-if="ruleImpact" class="rule-impact-dialog">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="规则名称">{{ ruleImpact.ruleName }}</el-descriptions-item>
          <el-descriptions-item label="科目范围">
            {{ ruleScopeText(ruleImpactRule, ruleImpact.subjectScope) }}
          </el-descriptions-item>
          <el-descriptions-item label="科目版本">{{ ruleImpact.versionCode }}</el-descriptions-item>
          <el-descriptions-item label="校验结论">{{ ruleImpact.conclusion }}</el-descriptions-item>
        </el-descriptions>
        <el-alert v-if="ruleImpact.coverage !== 'COMPLETE'" type="warning" show-icon :closable="false"
          title="业务影响尚未核全。下方仅列出已取得的记录，表格为空时仍需核实。" />
        <el-form inline aria-label="规则影响筛选" @submit.prevent>
          <el-form-item label="年度">
            <el-select v-model="impactFilters.year" clearable placeholder="全部年度" class="impact-filter-select">
              <el-option v-for="year in impactYears" :key="year" :label="`${year} 年`" :value="year" />
            </el-select>
          </el-form-item>
          <el-form-item label="期间">
            <el-select v-model="impactFilters.periodId" clearable placeholder="全部期间" class="impact-filter-select">
              <el-option v-for="period in impactPeriods" :key="period" :label="period" :value="period" />
            </el-select>
          </el-form-item>
          <el-form-item label="科目编码">
            <el-input v-model.trim="impactFilters.subjectCode" clearable placeholder="输入科目编码" />
          </el-form-item>
          <el-form-item label="处理状态">
            <el-select v-model="impactFilters.status" clearable placeholder="全部状态" class="impact-filter-select">
              <el-option v-for="status in impactStatuses" :key="status" :label="status" :value="status" />
            </el-select>
          </el-form-item>
          <el-form-item label="缺失维度">
            <el-select v-model="impactFilters.dimTypeId" clearable placeholder="全部维度" class="impact-filter-select">
              <el-option v-for="dim in impactMissingDimensions" :key="dim" :label="impactDimensionLabel(dim)" :value="dim" />
            </el-select>
          </el-form-item>
          <el-form-item><el-button @click="resetImpactFilters">重置</el-button></el-form-item>
        </el-form>
        <el-table :data="filteredRuleImpacts" border
          :empty-text="ruleImpact.coverage === 'COMPLETE' ? '没有符合条件的影响记录' : '暂无可显示的影响记录'">
          <el-table-column prop="moduleName" label="影响模块" width="130" />
          <el-table-column prop="impactType" label="影响类型" width="130" />
          <el-table-column prop="status" label="处理状态" width="140" />
          <el-table-column prop="impactScope" label="影响范围" min-width="240" />
          <el-table-column prop="handlingSuggestion" label="处理建议" min-width="260">
            <template #default="{ row }">{{ formatRuleImpactSuggestion(row) }}</template>
          </el-table-column>
          <el-table-column v-if="hasStoredPermission('voucher:view')" label="原凭证" width="108">
            <template #default="{ row }">
              <el-button v-if="row.source?.voucherId" link type="primary" @click="openImpactVoucher(row)">
                查看凭证
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <AuxiliarySupplementCandidates
          v-if="ruleImpactVisible && ruleImpactRule && auxiliaryRuleId(ruleImpactRule) && ruleImpactRule.scopeKnown !== false && canViewSupplementCandidates"
          :key="auxiliaryRuleId(ruleImpactRule)"
          :tenant-code="tenantCode"
          :rule-id="auxiliaryRuleId(ruleImpactRule)"
          :initial-year="Number(ruleYear) || undefined"
          :businesses="ruleImpactRule.applicableBusinesses"
          :dimensions="dimensionTypes"
          @supplement-saved="result => { if (result.impact) ruleImpact = result.impact }"
        />
      </div>
      <template #footer>
        <el-button type="primary" @click="ruleImpactVisible = false">关闭</el-button>
      </template>
    </el-dialog>
    <el-dialog :model-value="Boolean(ruleEditor)" :title="ruleEditor?.ruleId ? '编辑辅助规则' : '新增辅助规则'"
      width="min(680px, 94vw)" @update:model-value="!$event && (ruleEditor = null)">
      <el-form v-if="ruleEditor" label-width="104px" :disabled="Boolean(pendingRuleOperation || resolvingRuleOperation)"
        @submit.prevent="submitRuleEditor">
        <el-form-item label="年度与版本"><span>{{ ruleEditor.year }} 年 · {{ ruleEditor.subjectVersionId }}</span></el-form-item>
        <el-form-item label="规则名称" required><el-input v-model="ruleEditor.name" /></el-form-item>
        <el-form-item label="科目范围" required>
          <el-select :model-value="ruleEditor.scopeKind" @update:model-value="changeRuleEditorScope">
            <el-option v-for="choice in ruleScopeKinds" :key="choice.value" :value="choice.value" :label="choice.label" />
          </el-select>
        </el-form-item>
        <el-form-item :label="ruleEditor.scopeKind === 'GROUP' ? '科目组成员' : '适用范围'" required>
          <el-select :key="ruleEditor.scopeKind" filterable :multiple="ruleEditor.scopeKind === 'GROUP'"
            :model-value="ruleEditor.scopeKind === 'GROUP' ? ruleEditor.scopeRefs : ruleEditor.scopeRefs[0]"
            @update:model-value="setRuleEditorScopeRefs">
            <el-option v-for="choice in ruleEditorScopeOptions" :key="choice.value" :value="choice.value" :label="choice.label" />
          </el-select>
        </el-form-item>
        <el-form-item label="辅助维度" required>
          <el-select multiple filterable :model-value="ruleEditor.dimensions.map(item => item.dimTypeId)"
            @update:model-value="setRuleEditorDimensions">
            <el-option v-for="type in ruleEditorDimensionOptions" :key="type.dimCode" :value="type.dimCode" :label="type.displayName" />
          </el-select>
        </el-form-item>
        <el-form-item v-for="dimension in ruleEditor.dimensions" :key="dimension.dimTypeId" :label="impactDimensionLabel(dimension.dimTypeId)">
          <el-checkbox v-model="dimension.required">必填</el-checkbox>
          <el-checkbox v-model="dimension.multiValue">允许多值</el-checkbox>
        </el-form-item>
        <el-form-item label="适用业务" required>
          <el-checkbox-group v-model="ruleEditor.businesses">
            <el-checkbox value="期初">期初</el-checkbox>
            <el-checkbox value="凭证">凭证</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="变更原因" :required="Boolean(ruleEditor.ruleId)">
          <el-input v-model="ruleEditor.changeReason" type="textarea" />
        </el-form-item>
      </el-form>
      <template #footer>
        <span v-if="pendingRuleOperation" role="status">结果待确认，关闭后可查询原结果或重试。</span>
        <el-button @click="ruleEditor = null">关闭</el-button>
        <el-button v-if="ruleEditor && !pendingRuleOperation" type="primary" :loading="resolvingRuleOperation === 'submit'"
          :disabled="ruleOperationBlocked" @click="submitRuleEditor">保存</el-button>
      </template>
    </el-dialog>
    <el-dialog :model-value="Boolean(ruleCopy)" title="复制辅助规则到下一年度" width="min(720px, 94vw)"
      @update:model-value="!$event && (ruleCopy = null)">
      <el-form v-if="ruleCopy" label-width="110px" :disabled="Boolean(pendingRuleOperation || resolvingRuleOperation)"
        @submit.prevent="submitRuleCopy">
        <el-form-item label="目标年度"><span>{{ ruleCopy.targetYear }} 年</span></el-form-item>
        <el-form-item label="目标科目版本" required>
          <el-select v-model="ruleCopy.targetVersion" filterable>
            <el-option v-for="version in ruleCopy.versions" :key="version" :value="version" :label="version" />
          </el-select>
        </el-form-item>
        <el-table :data="ruleCopy.rows" :row-key="(row: RuleCopyRow) => row.sourceRuleId" border>
          <el-table-column prop="sourceName" label="来源规则" min-width="160" />
          <el-table-column prop="sourceVersion" label="来源版本" min-width="125" />
          <el-table-column label="新规则名称" min-width="200">
            <template #default="{ row }">
              <el-input v-model="row.targetName" :aria-label="`${row.sourceName}的新规则名称`" />
            </template>
          </el-table-column>
        </el-table>
      </el-form>
      <template #footer>
        <span v-if="pendingRuleOperation" role="status">结果待确认，关闭后可查询原结果或重试。</span>
        <el-button @click="ruleCopy = null">关闭</el-button>
        <el-button v-if="ruleCopy && !pendingRuleOperation" type="primary" :loading="resolvingRuleOperation === 'submit'"
          :disabled="ruleOperationBlocked" @click="submitRuleCopy">复制</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import AuxiliarySupplementCandidates from './auxiliary-supplement-candidates.vue'
import PlatformAuxiliaryRuleTemplates from './platform-auxiliary-rule-templates.vue'
import { isAxiosError } from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  applyAuxiliaryRuleTemplates,
  checkAuxiliaryValueDeletion,
  copyAuxiliaryRules,
  createAuxiliaryGroup,
  createAuxiliaryRule,
  createAuxiliaryValue,
  deleteAuxiliaryRule,
  deleteAuxiliaryValue,
  downloadAuxiliaryValueTemplate,
  exportAuxiliaryValues,
  editAuxiliaryRule,
  getApiErrorMessage,
  getAuxiliaryGroupOperationResult,
  getAuxiliaryRule,
  getAuxiliaryRuleOperationResult,
  getAuxiliaryRuleTemplateApplyResult,
  renameAuxiliaryGroup,
  type AuxiliaryGroupAction,
  getAuxiliaryValue,
  getAuxiliaryValueImportResult,
  getAuxiliaryValueUsage,
  getPlatformAuxiliaryTypePresets,
  importAuxiliaryValues,
  listAccountingSubjects,
  listAccountingSubjectVersions,
  listAuxiliaryRuleTemplates,
  listAuxiliaryRules,
  listAuxiliaryTypes,
  listAuxiliaryValues,
  previewAuxiliaryRuleTemplates,
  setPlatformAuxiliaryTypeDefault,
  updateAuxiliaryValue,
  updateAuxiliaryRuleStatus,
  updateAuxiliaryValueStatus,
  updateAuxiliaryType,
  validateAuxiliaryRuleImpact,
  type AuxiliaryRule,
  type AuxiliaryRuleImpact,
  type AuxiliaryRuleImpactItem,
  type AuxiliaryRuleListFilters,
  type AuxiliaryRuleOperationInput,
  type AuxiliaryRuleOperationOutcome,
  type AuxiliaryRuleDraftInput,
  type AuxiliaryRuleCopyInput,
  type AuxiliaryRuleCopyResult,
  type AccountingSubject,
  type AuxiliaryRuleBatchStatusInput,
  type AuxiliaryRuleBatchStatusResult,
  updateAuxiliaryRuleBatchStatus,
  type AuxiliaryRuleStatusInput,
  type AuxiliaryRuleTemplate,
  type AuxiliaryRuleTemplateApplyOutcome,
  type AuxiliaryRuleTemplatePreviewItem,
  type AuxiliaryRuleTemplateSelection,
  type AuxiliaryType,
  type AuxiliaryValue,
  type AuxiliaryValueImportResult,
  type AuxiliaryValueList,
  type AuxiliaryValueUsageStatus,
  type PlatformAuxiliaryTypePreset,
  type PlatformAuxiliaryTypePresets
} from '../api/p1'
import { downloadFile } from '../utils/download'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

const tenantCode = window.localStorage.getItem('fms_tenant') || 'demo'
const router = useRouter()
const isPlatform = tenantCode === 'system'
const platformPresets = ref<PlatformAuxiliaryTypePresets | null>(null)
const loadingPresets = ref(false)
const savingPreset = ref('')
const presetError = ref('')
const canManagePlatformPresets = computed(() => {
  void tenantQueryContext.generation
  return isPlatform && hasStoredPermission('auxiliary:system_manage')
})
const canManagePlatformRuleTemplates = computed(() => {
  void tenantQueryContext.generation
  return isPlatform && !tenantQueryContext.changing && window.localStorage.getItem('fms_tenant') === 'system'
    && hasStoredPermission('auxiliary_rule_template:manage')
})
const activeTab = ref('types')
const apiError = ref('')
const loadingTypes = ref(false)
const typeListKnown = ref(false)
const loadingValues = ref(false)
const loadingTemplates = ref(false)
const loadingRules = ref(false)
const savingType = ref(false)
const savingGroup = ref(false)
const savingValue = ref(false)
const savingValueStatus = ref(false)
const deletingValueId = ref('')
const applyingTemplate = ref(false)
const validatingRuleId = ref('')
const downloadingTemplate = ref('')
const exportingFormat = ref('')
let valueExportController: AbortController | undefined
const importingValues = ref(false)
const typeSavingCode = ref('')
const dimensionTypes = ref<AuxiliaryType[]>([])
const valueList = ref<AuxiliaryValueList | null>(null)
const VALUE_PAGE_SIZE = 20
const ROOT_PROJECT_VALUE = 'root'
const KEEP_PROJECT_PARENT = 'keep'
const valuePage = ref(1)
const projectTreeMode = ref(false)
const projectParentRows = ref<AuxiliaryValue[]>([])
const loadingProjectParents = ref(false)
const selectedProjectParentLabel = ref('')
const valueListError = ref('')
const valueDetailError = ref('')
const loadingValueDetail = ref(false)
const valueUsageMode = ref(false)
const valueUsageStatus = ref<AuxiliaryValueUsageStatus | null>(null)
let valueListRequest = 0
let valueDetailRequest = 0
let projectParentsRequest = 0
let valuePageMounted = true
const ruleTemplates = ref<AuxiliaryRuleTemplate[]>([])
const selectedRuleTemplates = ref<AuxiliaryRuleTemplate[]>([])
const templateListError = ref('')
const canViewRuleTemplates = computed(() => templateSessionCurrent() && hasStoredPermission('auxiliary_rule_template:view'))
const canApplyRuleTemplates = computed(() => templateSessionCurrent() && hasStoredPermission('auxiliary_rule_template:apply'))
let templateListRequest = 0
const auxiliaryRules = ref<AuxiliaryRule[]>([])
const ruleScopeLabels: Record<NonNullable<AuxiliaryRule['ruleDefinition']>['scopeKind'], string> = {
  SUBJECT: '科目',
  CATEGORY: '类别',
  LEVEL: '层级',
  GROUP: '科目组'
}
const ruleYear = ref('')
const ruleVersionCode = ref('')
const emptyRuleFilters = (): { [Field in keyof AuxiliaryRuleListFilters]-?: AuxiliaryRuleListFilters[Field] | '' } =>
  ({ subjectScope: '', dimCode: '', required: '', business: '', status: '', keyword: '' })
const ruleFilters = reactive(emptyRuleFilters())
const ruleScopeOptions = ref<{ value: string; label: string }[]>([])
const ruleDimensionOptions = ref<string[]>([])
const ruleBusinessOptions = ref<string[]>([])
const rulesLoaded = ref(false)
const rulesLoadError = ref('')
const canViewRules = computed(() => templateSessionCurrent() && hasStoredPermission('auxiliary_rule:view'))
const canValidateRules = computed(() => canViewRules.value && hasStoredPermission('auxiliary_rule:validate'))
type PendingRuleOperation =
  | { kind?: never; action: 'RULE_STATUS'; ruleId: string; payload: AuxiliaryRuleStatusInput }
  | { kind?: never; action: 'RULE_DELETE'; ruleId: string; payload: AuxiliaryRuleOperationInput }
  | { kind: 'batch-status'; action: 'RULE_STATUS'; payload: AuxiliaryRuleBatchStatusInput }
  | { kind: 'create'; action: 'RULE_CREATE'; payload: AuxiliaryRuleDraftInput }
  | { kind: 'edit'; action: 'RULE_EDIT'; ruleId: string; payload: AuxiliaryRuleDraftInput & { expectedState: string } }
  | { kind: 'copy'; action: 'RULE_COPY'; payload: AuxiliaryRuleCopyInput }
type RuleOperationAction = PendingRuleOperation['action']
const pendingRuleOperation = ref<PendingRuleOperation | null>(null)
const preparingRuleOperation = ref<{ action: RuleOperationAction; ruleId?: string } | null>(null)
const selectedRules = ref<AuxiliaryRule[]>([])
const canSelectRules = computed(() => canRunRuleOperation('RULE_STATUS') || canRunRuleOperation('RULE_COPY'))
const ruleTable = ref<{ clearSelection: () => void } | null>(null)
const resolvingRuleOperation = ref<'submit' | 'query' | 'retry' | null>(null)
const ruleOperationBlocked = computed(() => Boolean(preparingRuleOperation.value || resolvingRuleOperation.value || pendingRuleOperation.value))
const ruleOperationMessage = ref('')
type RuleEditor = Omit<AuxiliaryRuleDraftInput, 'operationId'> & {
  year: number; ruleId?: string; expectedState?: string; originalName?: string; changeReason: string; subjects: AccountingSubject[]
}
const ruleEditor = ref<RuleEditor | null>(null)
type RuleCopyRow = AuxiliaryRuleCopyInput['items'][number] & { sourceName: string; sourceVersion: string }
const ruleCopy = ref<{ targetYear: number; targetVersion: string; versions: string[]; rows: RuleCopyRow[] } | null>(null)
const ruleScopeKinds = [
  { value: 'SUBJECT', label: '单个科目' }, { value: 'CATEGORY', label: '科目类别' },
  { value: 'LEVEL', label: '科目级次' }, { value: 'GROUP', label: '科目组' }
] as const
const ruleEditorDimensionOptions = computed(() => dimensionTypes.value.filter(type => type.tenantCode === tenantCode && type.enabled))
const ruleEditorScopeOptions = computed(() => {
  const editor = ruleEditor.value
  if (!editor) return []
  if (editor.scopeKind === 'CATEGORY') {
    return [...new Set(editor.subjects.map(subject => subject.category))].map(value => ({ value, label: value }))
  }
  if (editor.scopeKind === 'LEVEL') {
    return [...new Set(editor.subjects.map(subject => subject.level))].sort((a, b) => a - b)
      .map(level => ({ value: String(level), label: `第 ${level} 级` }))
  }
  const counts = new Map<string, number>()
  for (const subject of editor.subjects) {
    const id = positiveAuxiliaryId(subject.stableSubjectId)
    if (id) counts.set(id, 1 + (counts.get(id) ?? 0))
  }
  return editor.subjects.flatMap(subject => {
    const id = positiveAuxiliaryId(subject.stableSubjectId)
    return id && counts.get(id) === 1 ? [{ value: id, label: `${subject.subjectCode} ${subject.subjectName}` }] : []
  })
})
let pendingRuleStorageKey: string | null = null
let cancelRuleConfirmation: (() => void) | null = null
let ruleListRequest = 0
watch([ruleYear, ruleVersionCode, () => tenantQueryContext.generation], () => {
  ruleEditor.value = null
  ruleCopy.value = null
  Object.assign(ruleFilters, emptyRuleFilters())
  ruleScopeOptions.value = []
  ruleDimensionOptions.value = []
  ruleBusinessOptions.value = []
}, { flush: 'sync' })
watch([ruleYear, ruleVersionCode, ruleFilters, () => tenantQueryContext.generation], () => {
  ruleListRequest++
  selectedRules.value = []
  loadingRules.value = false
  rulesLoaded.value = false
  rulesLoadError.value = ''
  auxiliaryRules.value = []
}, { flush: 'sync' })
const selectedDimCode = ref('')
const selectedValue = ref<AuxiliaryValue | null>(null)
const selectedValues = ref<AuxiliaryValue[]>([])
const valueTable = ref<{ clearSelection: () => void } | null>(null)
const editingType = ref<AuxiliaryType | null>(null)
const editingValue = ref<AuxiliaryValue | null>(null)
const typeDialogVisible = ref(false)
const groupDialogVisible = ref(false)
const valueDialogVisible = ref(false)
const detailVisible = ref(false)
const templateDialogVisible = ref(false)
const ruleImpactVisible = ref(false)
const importDialogVisible = ref(false)
const ruleImpact = ref<AuxiliaryRuleImpact | null>(null)
const ruleImpactRule = ref<AuxiliaryRule | null>(null)
const canViewSupplementCandidates = computed(() => {
  void tenantQueryContext.generation
  const businesses = ruleImpactRule.value?.applicableBusinesses ?? []
  return businesses.includes('凭证') && hasStoredPermission('voucher:view')
    || businesses.includes('期初') && hasStoredPermission('balance:view')
})
let impactRequest = 0
const impactFilters = reactive({ year: undefined as number | undefined, periodId: '', subjectCode: '', status: '', dimTypeId: '' })
const impactRows = computed(() => ruleImpact.value?.impacts ?? [])
const impactYears = computed(() => [...new Set(impactRows.value.flatMap(row => row.source ? [row.source.year] : []))]
  .sort((left, right) => right - left))
const impactPeriods = computed(() => [...new Set(impactRows.value.flatMap(row => row.source ? [row.source.periodId] : []))].sort())
const impactStatuses = computed(() => [...new Set(impactRows.value.map(row => row.status))])
const impactMissingDimensions = computed(() => [...new Set(impactRows.value.flatMap(row =>
  (row.missingByCombination ?? []).flatMap(group => group.dimTypeIds)))].sort())
const filteredRuleImpacts = computed(() => impactRows.value.filter(row => {
  if (impactFilters.year && row.source?.year !== impactFilters.year) return false
  if (impactFilters.periodId && row.source?.periodId !== impactFilters.periodId) return false
  if (impactFilters.subjectCode && !row.source?.subjectCode.includes(impactFilters.subjectCode)) return false
  if (impactFilters.status && row.status !== impactFilters.status) return false
  return !impactFilters.dimTypeId || row.missingByCombination?.some(group => group.dimTypeIds.includes(impactFilters.dimTypeId))
}))
watch([ruleYear, ruleVersionCode, canValidateRules, () => tenantQueryContext.generation], () => {
  impactRequest++
  validatingRuleId.value = ''
  ruleImpactVisible.value = false
  ruleImpact.value = null
  ruleImpactRule.value = null
}, { flush: 'sync' })
const valueImportInputRef = ref<HTMLInputElement | null>(null)
const pasteImportText = ref('')
type PendingValueImport = { operationId: string; dimCode: string; file?: File }
const pendingValueImport = ref<PendingValueImport | null>(null)
const valueImportResult = ref<AuxiliaryValueImportResult | null>(null)
const valueImportMessage = ref('')
const valueImportStatuses: Record<AuxiliaryValueImportResult['status'], string> = {
  PROCESSING: '导入处理中',
  COMPLETED: '导入完成',
  COMPLETED_WITH_ERRORS: '导入完成，有失败行',
  FAILED: '导入已终止',
  UNKNOWN: '导入结果待确认'
}
let openedValueImportKey: string | null = null
let valueImportPicker: { key: string; generation: number; dimCode: string; operationId?: string } | null = null

watch(() => tenantQueryContext.generation, () => {
  importDialogVisible.value = false
  importingValues.value = false
  valueImportPicker = null
  pasteImportText.value = ''
  valueImportResult.value = null
  valueImportMessage.value = ''
  if (openedValueImportKey !== valueImportStorageKey()) {
    openedValueImportKey = null
    pendingValueImport.value = null
  }
}, { flush: 'sync' })

const filters = reactive({ keyword: '', status: 'all' })
const valueFilters = reactive<{ code: string; name: string; status: 'all' | 'enabled' | 'disabled' }>({
  code: '', name: '', status: 'all'
})
const selectedParentGroup = ref<{ id: string; name: string; dimCode: string; generation: number } | null>(null)
const valueFilterGroups = ref<{ id: string; name: string; disabled: boolean }[]>([])
const valueGroupingEnabled = ref<boolean | null>(null)
const typeForm = reactive({ displayName: '', groupEnabled: false })
const groupForm = reactive({ groupName: '', parentGroupId: '', groupId: '', expectedName: '' })
const groupParentOptions = computed(() => auxiliaryGroupOptions(valueList.value))
let groupFormContext: { dimCode: string; generation: number } | null = null
type PendingGroupOperation = { action: AuxiliaryGroupAction; operationId: string; groupName: string; parentGroupId: string }
const groupMode = ref<AuxiliaryGroupAction>('GROUP_CREATE')
const pendingGroup = ref<PendingGroupOperation | null>(null)
const pendingGroupsByDimension = reactive(new Map<string, PendingGroupOperation>())
const canUseGroupCreate = computed(() => {
  void tenantQueryContext.generation
  return !tenantQueryContext.changing && hasStoredPermission('auxiliary_group:create')
})
const canUseGroupRename = computed(() => {
  void tenantQueryContext.generation
  return !tenantQueryContext.changing && hasStoredPermission('auxiliary_group:edit')
})
const pendingGroupCreate = computed(() => findPendingGroup(selectedDimCode.value, 'GROUP_CREATE'))
const pendingGroupRename = computed(() => findPendingGroup(selectedDimCode.value, 'GROUP_RENAME'))
watch(() => tenantQueryContext.generation, () => {
  pendingGroupsByDimension.clear()
  pendingGroup.value = null
  groupDialogVisible.value = false
}, { flush: 'sync' })
const valueForm = reactive({ valueCode: '', valueName: '', parentGroupId: '', projectParentChoice: ROOT_PROJECT_VALUE, remark: '' })
type TemplateApplyPayload = AuxiliaryRuleTemplateSelection & { operationId: string }
type PendingTemplateApply = { operationId: string; payload?: TemplateApplyPayload }
const pendingTemplateApply = ref<PendingTemplateApply | null>(null)
let pendingTemplateStorageKey: string | null = null
const templateDrafts = ref<Array<AuxiliaryRuleTemplate & { targetName: string; selected: boolean }>>([])
const templateForm = reactive({ year: '', versionCode: '' })
const templateVersionOptions = ref<string[]>([])
const templateVersionsError = ref('')
const loadingTemplateVersions = ref(false)
const previewingTemplate = ref(false)
const templateApplyMessage = ref('')
const templatePreview = ref<{ selection: string; items: AuxiliaryRuleTemplatePreviewItem[] } | null>(null)
let templateVersionRequest = 0
let templatePreviewRequest = 0
const templateSelection = computed<AuxiliaryRuleTemplateSelection | null>(() => {
  if (!canApplyRuleTemplates.value || !/^[1-9]\d{3}$/.test(templateForm.year)
    || !templateVersionOptions.value.includes(templateForm.versionCode) || !templateDrafts.value.some(row => row.selected)
    || templateDrafts.value.some(row => row.selected && !row.targetName.trim())) return null
  return {
    tenantCode,
    year: Number(templateForm.year),
    versionCode: templateForm.versionCode,
    items: templateDrafts.value.map(row => ({
      templateId: row.templateId, version: row.version, versionNo: row.versionNo, expectedRevision: row.revision,
      selected: row.selected, targetName: row.selected ? row.targetName : undefined
    }))
  }
})
const templatePreviewReady = computed(() => {
  const selection = templateSelection.value
  const preview = templatePreview.value
  return !!selection && !!preview && preview.selection === JSON.stringify(selection)
    && preview.items.length === selection.items.length && preview.items.every((row, index) => {
      const item = selection.items[index]
      return row.selected === item.selected && row.templateId === item.templateId
        && row.status === (item.selected ? 'READY' : 'SKIPPED')
    })
})

watch([() => templateForm.year, templateDialogVisible], () => {
  if (templateDialogVisible.value && !pendingTemplateApply.value) void loadTemplateVersions()
})
watch(() => tenantQueryContext.generation, () => {
  templateListRequest++
  templateVersionRequest++
  templatePreviewRequest++
  ruleTemplates.value = []
  selectedRuleTemplates.value = []
  templateDrafts.value = []
  templateDialogVisible.value = false
  templatePreview.value = null
  loadingTemplates.value = false
  loadingTemplateVersions.value = false
  previewingTemplate.value = false
  applyingTemplate.value = false
  pendingTemplateApply.value = readPendingTemplateApply()
  cancelRuleConfirmation?.()
  preparingRuleOperation.value = null
  resolvingRuleOperation.value = null
  ruleOperationMessage.value = ''
  const ruleKey = ruleOperationStorageKey()
  pendingRuleOperation.value = readPendingRuleOperation(ruleKey)
  pendingRuleStorageKey = ruleKey
  if (canViewRuleTemplates.value) void loadTemplates()
}, { flush: 'sync' })

const typePermissions = computed(() => {
  void tenantQueryContext.generation
  return {
    rename: hasStoredPermission('auxiliary:custom_name_edit'),
    grouping: hasStoredPermission('auxiliary:group_setting'),
    status: hasStoredPermission('auxiliary:status')
  }
})

const valueMutationPermissions = computed(() => {
  void tenantQueryContext.generation
  return {
    create: !tenantQueryContext.changing && selectedDimCode.value !== 'EMPLOYEE' && hasStoredPermission('auxiliary_value:create'),
    edit: !tenantQueryContext.changing && hasStoredPermission('auxiliary_value:edit')
  }
})

const canChangeValueStatus = computed(() => {
  void tenantQueryContext.generation
  return !tenantQueryContext.changing && hasStoredPermission('auxiliary_value:status')
})

const canExportValues = computed(() => {
  void tenantQueryContext.generation
  return !tenantQueryContext.changing && hasStoredPermission('auxiliary_value:export')
})

const canViewValueUsage = computed(() => {
  void tenantQueryContext.generation
  return !tenantQueryContext.changing && hasStoredPermission('auxiliary_value:view') && hasStoredPermission('auxiliary:usage_view')
})

const canDeleteValue = computed(() => {
  void tenantQueryContext.generation
  return !tenantQueryContext.changing && hasStoredPermission('auxiliary_value:delete')
})

function canRenameType(type: AuxiliaryType | null) {
  return typePermissions.value.rename && type?.dimCode.startsWith('CUSTOM') === true
}

function canSetTypeGrouping(type: AuxiliaryType | null) {
  return typePermissions.value.grouping && type?.groupSupported === true
}

const selectedType = computed(() => dimensionTypes.value.find((item) => item.dimCode === selectedDimCode.value) || null)
const filteredTypes = computed(() => {
  const keyword = filters.keyword.toLowerCase()
  return dimensionTypes.value.filter((item) => {
    const matchesKeyword =
      !keyword || item.displayName.toLowerCase().includes(keyword) || item.dimName.toLowerCase().includes(keyword)
    const matchesStatus = filters.status === 'all' || (filters.status === 'enabled' ? item.enabled : !item.enabled)
    return matchesKeyword && matchesStatus
  })
})

function positiveAuxiliaryId(id: unknown) {
  return typeof id === 'string' && /^[1-9][0-9]{0,18}$/.test(id) && BigInt(id) <= 9223372036854775807n ? id : ''
}

function auxiliaryRuleId(rule: AuxiliaryRule) {
  if (rule.ruleId !== undefined) return positiveAuxiliaryId(rule.ruleId)
  return Number.isSafeInteger(rule.id) && rule.id > 0 ? String(rule.id) : ''
}

function auxiliaryValueId(value: AuxiliaryValue) {
  return positiveAuxiliaryId(value.id)
}

function validProjectParent(row: AuxiliaryValue) {
  return row.projectParentValueId == null || Boolean(positiveAuxiliaryId(row.projectParentValueId))
}

function indexProjectValues(rows: AuxiliaryValue[]) {
  const byId = new Map<string, AuxiliaryValue>()
  for (const row of rows) {
    if (row?.tenantCode !== tenantCode || row.dimCode !== 'PROJECT' || !validProjectParent(row)
      || typeof row.valueName !== 'string' || typeof row.valueCode !== 'string' || typeof row.enabled !== 'boolean') {
      throw new Error('项目值或上级项目不可核实')
    }
    const id = auxiliaryValueId(row)
    if (!id || byId.has(id) || row.projectParentValueId === id) throw new Error('项目值身份不可核实')
    byId.set(id, row)
  }
  return byId
}

function projectAncestorIds(row: AuxiliaryValue, byId: Map<string, AuxiliaryValue>) {
  const ancestors = new Set<string>()
  const id = auxiliaryValueId(row)
  let parentId = row.projectParentValueId
  while (parentId) {
    if (parentId === id || ancestors.has(parentId) || ancestors.size === 2) return null
    ancestors.add(parentId)
    parentId = byId.get(parentId)?.projectParentValueId
  }
  return ancestors
}

const showProjectTree = computed(() => selectedDimCode.value === 'PROJECT' && projectTreeMode.value)
const projectValuesOnPage = computed(() => selectedDimCode.value === 'PROJECT'
  ? indexProjectValues(valueList.value?.values ?? []) : new Map<string, AuxiliaryValue>())

type ProjectTreeRow = AuxiliaryValue & { children: ProjectTreeRow[] }

const displayedValues = computed(() => {
  if (!showProjectTree.value) return valueList.value?.values ?? []
  const byId = projectValuesOnPage.value
  const nodes = new Map<string, ProjectTreeRow>()
  for (const [id, row] of byId) nodes.set(id, { ...row, children: [] })
  const roots: ProjectTreeRow[] = []
  for (const row of nodes.values()) {
    const parent = row.projectParentValueId ? nodes.get(row.projectParentValueId) : undefined
    if (parent && projectAncestorIds(row, byId) !== null) parent.children.push(row)
    else roots.push(row)
  }
  return roots
})

function projectValueLabel(row: AuxiliaryValue) {
  return `${row.valueCode} ${row.valueName}`
}

function projectParentLabel(row: AuxiliaryValue) {
  const parentId = row.projectParentValueId
  if (parentId === null) return '根项目'
  if (parentId === undefined) return '上级项目未显示'
  const parent = projectValuesOnPage.value.get(parentId)
  return parent ? projectValueLabel(parent) : '上级项目不在本页'
}

const projectParentOptions = computed(() => {
  const byId = indexProjectValues(projectParentRows.value)
  const current = editingValue.value
  const currentId = current ? auxiliaryValueId(current) : ''
  const currentParent = current?.projectParentValueId
  const ancestorsById = new Map<string, Set<string> | null>()
  let subtreeHeight = 1
  for (const [id, row] of byId) {
    const ancestors = projectAncestorIds(row, byId)
    ancestorsById.set(id, ancestors)
    if (currentId && ancestors?.has(currentId)) subtreeHeight = Math.max(subtreeHeight, [...ancestors].indexOf(currentId) + 2)
  }
  const options = [...byId].flatMap(([id, row]) => {
    const ancestors = ancestorsById.get(id)
    if (id === currentId || (id !== currentParent && (!row.enabled || !ancestors
      || ancestors.has(currentId) || ancestors.size + 1 + subtreeHeight > 3))) return []
    return [{ id, label: projectValueLabel(row) }]
  })
  if (currentParent && currentParent !== currentId && !byId.has(currentParent)) {
    options.push({ id: currentParent, label: '当前上级项目' })
  }
  return options
})

function auxiliaryGroupId(exactId: string | null | undefined, legacyId: number | null) {
  if (exactId !== undefined) return exactId === null ? null : positiveAuxiliaryId(exactId) || undefined
  if (legacyId === null) return null
  return Number.isSafeInteger(legacyId) && legacyId > 0 ? String(legacyId) : undefined
}

function auxiliaryGroupOptions(list: AuxiliaryValueList | null) {
  if (!list?.groupEnabled || list.tenantCode !== tenantCode || list.dimCode !== selectedDimCode.value) return []
  return list.groups.flatMap((group) => {
    const id = auxiliaryGroupId(group.groupId, group.id)
    return id && group.tenantCode === tenantCode && group.dimCode === list.dimCode
      ? [{ id, name: group.groupName, disabled: false }] : []
  })
}

const valueParentGroups = computed(() => {
  const options = auxiliaryGroupOptions(valueList.value)
  const list = valueList.value
  if (!list?.groupEnabled || list.tenantCode !== tenantCode || list.dimCode !== selectedDimCode.value) return options
  const row = editingValue.value
  if (row && row.tenantCode === tenantCode && row.dimCode === list.dimCode) {
    const currentId = auxiliaryGroupId(row.parentGroupIdText, row.parentGroupId)
    if (currentId && !options.some((option) => option.id === currentId)) {
      options.push({ id: currentId, name: row.groupName || '当前分组', disabled: true })
    }
  }
  return options
})

const canFilterByParentGroup = computed(() => selectedType.value?.groupEnabled === true && valueGroupingEnabled.value !== false)
const parentGroupFilter = computed({
  get: () => {
    const group = selectedParentGroup.value
    return group && canFilterByParentGroup.value && group.dimCode === selectedDimCode.value
      && group.generation === tenantQueryContext.generation ? group.id : ''
  },
  set: (id: string) => {
    const group = valueFilterGroups.value.find((option) => option.id === id)
    selectedParentGroup.value = group
      ? { id: group.id, name: group.name, dimCode: selectedDimCode.value, generation: tenantQueryContext.generation }
      : null
  }
})
const parentGroupFilterOptions = computed(() => {
  const current = selectedParentGroup.value
  if (!parentGroupFilter.value || !current || valueFilterGroups.value.some((group) => group.id === current.id)) {
    return valueFilterGroups.value
  }
  return [...valueFilterGroups.value, { id: current.id, name: current.name, disabled: true }]
})

watch([selectedDimCode, () => tenantQueryContext.generation, () => tenantQueryContext.changing], cancelValueExport,
  { flush: 'sync' })

watch([selectedDimCode, () => tenantQueryContext.generation, () => valueFilters.name, () => valueFilters.code,
  () => valueFilters.status, parentGroupFilter],
  ([dimCode, generation], [previousDimCode, previousGeneration], onCleanup) => {
    clearValueReads()
    valuePage.value = 1
    const scopeChanged = dimCode !== previousDimCode || generation !== previousGeneration
    if (scopeChanged) {
      selectedParentGroup.value = null
      valueFilterGroups.value = []
      valueGroupingEnabled.value = null
      valueDialogVisible.value = false
      editingValue.value = null
    }
    if (!dimCode || !valueReadIsCurrent(generation, dimCode)) return
    if (scopeChanged) {
      void loadValues()
      return
    }
    loadingValues.value = true
    const timer = window.setTimeout(() => void loadValues(), 250)
    onCleanup(() => window.clearTimeout(timer))
  }, { flush: 'sync' })

watch(detailVisible, (visible) => {
  if (!visible) {
    valueDetailRequest++
    selectedValue.value = null
    selectedProjectParentLabel.value = ''
    valueUsageStatus.value = null
    loadingValueDetail.value = false
  }
}, { flush: 'sync' })

watch(showProjectTree, () => {
  selectedValues.value = []
  valueTable.value?.clearSelection()
})

watch(valueDialogVisible, (visible) => {
  if (visible) return
  projectParentsRequest++
  projectParentRows.value = []
  loadingProjectParents.value = false
}, { flush: 'sync' })

onUnmounted(() => {
  valuePageMounted = false
  cancelValueExport()
  cancelRuleConfirmation?.()
  ruleListRequest++
  impactRequest++
  valueListRequest++
  valueDetailRequest++
  templateListRequest++
  templateVersionRequest++
  templatePreviewRequest++
})

onMounted(async () => {
  if (isPlatform) {
    await loadPlatformPresets()
    return
  }
  pendingTemplateApply.value = readPendingTemplateApply()
  pendingRuleStorageKey = ruleOperationStorageKey()
  pendingRuleOperation.value = readPendingRuleOperation(pendingRuleStorageKey)
  await loadTypes()
  await loadTemplates()
  await loadRules()
})

async function loadPlatformPresets() {
  if (!canManagePlatformPresets.value || loadingPresets.value) return
  const generation = tenantQueryContext.generation
  loadingPresets.value = true
  presetError.value = ''
  try {
    const current = await getPlatformAuxiliaryTypePresets()
    if (generation === tenantQueryContext.generation) platformPresets.value = current
  } catch (error) {
    if (generation === tenantQueryContext.generation) {
      platformPresets.value = null
      presetError.value = getApiErrorMessage(error, '预置辅助维度暂不可读取。')
    }
  } finally {
    loadingPresets.value = false
  }
}

async function changePlatformPreset(row: PlatformAuxiliaryTypePreset) {
  const current = platformPresets.value
  if (!current || !canManagePlatformPresets.value || loadingPresets.value || savingPreset.value) return
  const generation = tenantQueryContext.generation
  const enabledByDefault = !row.enabledByDefault
  const status = enabledByDefault ? '启用' : '停用'
  savingPreset.value = row.dimCode
  try {
    try {
      await ElMessageBox.confirm(`将“${row.dimName}”改为默认${status}？该设置适用于后续新建企业。`, '修改预置维度默认状态', {
        confirmButtonText: '确认修改', cancelButtonText: '取消'
      })
    } catch { return }
    if (generation !== tenantQueryContext.generation || !canManagePlatformPresets.value) return
    const updated = await setPlatformAuxiliaryTypeDefault(row.dimCode, current.version, enabledByDefault)
    if (generation !== tenantQueryContext.generation) return
    platformPresets.value = updated
    ElMessage.success('预置维度默认状态已更新')
  } catch (error) {
    if (generation !== tenantQueryContext.generation) return
    if (isTypeStateConflict(error)) {
      await loadPlatformPresets()
      if (generation === tenantQueryContext.generation) ElMessage.warning('预置维度版本已变化，请核对后重新确认。')
    } else {
      ElMessage.error(getApiErrorMessage(error, '预置维度默认状态更新失败'))
    }
  } finally {
    savingPreset.value = ''
  }
}

async function loadTypes() {
  const generation = tenantQueryContext.generation
  if (tenantQueryContext.changing || window.localStorage.getItem('fms_tenant') !== tenantCode) return
  loadingTypes.value = true
  apiError.value = ''
  try {
    const rows = await listAuxiliaryTypes(tenantCode)
    if (generation !== tenantQueryContext.generation || window.localStorage.getItem('fms_tenant') !== tenantCode) return
    dimensionTypes.value = rows
    if (!rows.some(row => row.dimCode === selectedDimCode.value)) selectedDimCode.value = rows[0]?.dimCode || ''
    typeListKnown.value = true
  } catch (error) {
    if (generation !== tenantQueryContext.generation || window.localStorage.getItem('fms_tenant') !== tenantCode) return
    typeListKnown.value = false
    dimensionTypes.value = []
    selectedDimCode.value = ''
    apiError.value = getApiErrorMessage(error, '维度类型暂不可读取，请稍后重试。')
  } finally {
    loadingTypes.value = false
  }
}

function currentValueFilters() {
  return {
    nameKeyword: valueFilters.name || undefined,
    codeKeyword: valueFilters.code || undefined,
    status: valueFilters.status,
    parentGroupId: parentGroupFilter.value || undefined
  }
}

async function loadValues() {
  const dimCode = selectedDimCode.value
  if (!dimCode || tenantQueryContext.changing || window.localStorage.getItem('fms_tenant') !== tenantCode) return
  const request = ++valueListRequest
  const generation = tenantQueryContext.generation
  const page = valuePage.value
  const filters = currentValueFilters()
  const { parentGroupId } = filters
  valueListError.value = ''
  loadingValues.value = true
  try {
    const result = await listAuxiliaryValues(tenantCode, dimCode, {
      ...filters,
      page,
      pageSize: VALUE_PAGE_SIZE
    })
    if (request !== valueListRequest || !valueReadIsCurrent(generation, dimCode)) return
    if (result.tenantCode !== tenantCode || result.dimCode !== dimCode) throw new Error('返回的维度值范围不一致')
    if (!Array.isArray(result.groups)) throw new Error('维度值分组选项不可核实')
    const total = result.total
    if (typeof total !== 'number' || !Number.isSafeInteger(total) || total < 0
      || result.page !== page || result.pageSize !== VALUE_PAGE_SIZE || !Array.isArray(result.values)
      || result.values.length !== Math.max(0, Math.min(VALUE_PAGE_SIZE, total - (page - 1) * VALUE_PAGE_SIZE))) {
      throw new Error('维度值分页结果不可核实')
    }
    if (parentGroupId && result.values.some((row) => auxiliaryGroupId(row.parentGroupIdText, row.parentGroupId) !== parentGroupId)) {
      throw new Error('返回的维度值上级分组不一致')
    }
    if (dimCode === 'PROJECT') indexProjectValues(result.values)
    const lastPage = Math.max(1, Math.ceil(total / VALUE_PAGE_SIZE))
    if (page > lastPage) {
      valuePage.value = lastPage
      await loadValues()
      return
    }
    valueList.value = result
    valueFilterGroups.value = auxiliaryGroupOptions(result)
    valueGroupingEnabled.value = result.groupEnabled
    if (!result.groupEnabled) selectedParentGroup.value = null
  } catch (error) {
    if (request === valueListRequest && valueReadIsCurrent(generation, dimCode)) {
      valueList.value = null
      selectedValues.value = []
      valueListError.value = getApiErrorMessage(error, '查询维度值失败')
    }
  } finally {
    if (request === valueListRequest) loadingValues.value = false
  }
}

function changeValuePage(page: number) {
  if (loadingValues.value || !Number.isInteger(page) || page <= 0 || page === valuePage.value) return
  valuePage.value = page
  selectedValues.value = []
  valueTable.value?.clearSelection()
  void loadValues()
}

function valueReadIsCurrent(generation: number, dimCode: string) {
  return valuePageMounted && !tenantQueryContext.changing && generation === tenantQueryContext.generation
    && selectedDimCode.value === dimCode && window.localStorage.getItem('fms_tenant') === tenantCode
}

function clearValueReads() {
  valueListRequest++
  valueDetailRequest++
  valueList.value = null
  valueListError.value = ''
  valueDetailError.value = ''
  loadingValues.value = false
  loadingValueDetail.value = false
  selectedValues.value = []
  valueTable.value?.clearSelection()
  selectedValue.value = null
  selectedProjectParentLabel.value = ''
  detailVisible.value = false
}

async function loadTemplates() {
  if (!canViewRuleTemplates.value) return
  const request = ++templateListRequest
  const generation = tenantQueryContext.generation
  const isCurrent = () => request === templateListRequest && templateSessionCurrent(generation) && canViewRuleTemplates.value
  templateListError.value = ''
  ruleTemplates.value = []
  selectedRuleTemplates.value = []
  loadingTemplates.value = true
  try {
    const templates = await listAuxiliaryRuleTemplates(tenantCode)
    if (isCurrent()) ruleTemplates.value = templates
  } catch (error) {
    if (isCurrent()) templateListError.value = getApiErrorMessage(error, '查询规则模板失败')
  } finally {
    if (request === templateListRequest) loadingTemplates.value = false
  }
}

async function loadRules() {
  if (!canViewRules.value) return
  const request = ++ruleListRequest
  const generation = tenantQueryContext.generation
  const session = window.localStorage.getItem('fms_login_instance')
  const isCurrent = () => request === ruleListRequest && templateSessionCurrent(generation) && canViewRules.value
    && session === window.localStorage.getItem('fms_login_instance')
  const year = ruleYear.value
  const version = ruleVersionCode.value
  rulesLoaded.value = false
  rulesLoadError.value = ''
  auxiliaryRules.value = []
  if ((year && !/^[1-9]\d{3}$/.test(year)) || (version && !year)) {
    rulesLoadError.value = '请输入四位会计年度后查询科目版本'
    return
  }
  loadingRules.value = true
  try {
    const rules = await listAuxiliaryRules(tenantCode, year ? Number(year) : undefined, version || undefined, {
      subjectScope: ruleFilters.subjectScope || undefined, dimCode: ruleFilters.dimCode || undefined,
      required: ruleFilters.required || undefined, business: ruleFilters.business || undefined,
      status: ruleFilters.status || undefined, keyword: ruleFilters.keyword || undefined
    })
    if (!isCurrent()) return
    if (rules.some(rule => rule.tenantCode !== tenantCode || (version && rule.versionCode !== version))) {
      rulesLoadError.value = '查询结果与所选企业或科目版本不一致'
      return
    }
    auxiliaryRules.value = rules
    collectRuleOptions(rules)
    rulesLoaded.value = true
  } catch (error) {
    if (isCurrent()) rulesLoadError.value = getApiErrorMessage(error, '查询企业规则失败')
  } finally {
    if (request === ruleListRequest) loadingRules.value = false
  }
}

function collectRuleOptions(rules: AuxiliaryRule[]) {
  const scopes = new Map(ruleScopeOptions.value.map(item => [item.value, item.label]))
  const dimensions = new Set(ruleDimensionOptions.value)
  const businesses = new Set(ruleBusinessOptions.value)
  for (const rule of rules) {
    const definition = rule.ruleDefinition
    if (definition) {
      const members = verifiedGroupMembers(rule)
      const refs = Array.isArray(definition.scopeRefs) ? definition.scopeRefs : []
      for (const [index, ref] of refs.entries()) {
        if (definition.scopeKind === 'GROUP' && !positiveAuxiliaryId(ref)) continue
        const member = members?.[index]
        const label = member ? `科目组：${member.subjectCode} ${member.subjectName}`
          : definition.scopeKind === 'GROUP' ? `范围标识：${ref}` : `${ruleScopeLabels[definition.scopeKind]}：${ref}`
        const existing = scopes.get(ref)
        scopes.set(ref, !existing || existing === label ? label : `范围标识：${ref}`)
      }
      for (const item of definition.dimensions) dimensions.add(item.dimTypeId)
    } else {
      if (rule.subjectScope) {
        const existing = scopes.get(rule.subjectScope)
        scopes.set(rule.subjectScope, !existing || existing === rule.subjectScope ? rule.subjectScope : `范围标识：${rule.subjectScope}`)
      }
      for (const code of rule.dimTypes) dimensions.add(code)
    }
    for (const business of rule.applicableBusinesses) businesses.add(business)
  }
  ruleScopeOptions.value = Array.from(scopes, ([value, label]) => ({ value, label }))
  ruleDimensionOptions.value = [...dimensions]
  ruleBusinessOptions.value = [...businesses]
}

function resetRuleFilters() {
  Object.assign(ruleFilters, emptyRuleFilters())
  void loadRules()
}

function ruleScopeText(rule: AuxiliaryRule | null, originalScope?: string) {
  const definition = rule?.ruleDefinition
  if (definition?.scopeKind === 'GROUP') {
    const members = verifiedGroupMembers(rule)
    return members ? `科目组：${members.map(member => `${member.subjectCode} ${member.subjectName}`).join('、')}` : '科目组（成员待核实）'
  }
  if (originalScope) return originalScope
  const label = definition ? `${ruleScopeLabels[definition.scopeKind]}：${definition.scopeRefs.join('、')}` : rule?.subjectScope || '-'
  return rule?.scopeKnown === false ? `${label}（成员待核实）` : label
}

function verifiedGroupMembers(rule: AuxiliaryRule | null) {
  const definition = rule?.ruleDefinition
  if (rule?.scopeKnown !== true || definition?.scopeKind !== 'GROUP' || definition.formatVersion !== 1) return null
  const refs = definition.scopeRefs
  const members = rule.scopeMembers
  if (!Array.isArray(refs) || refs.length < 2 || new Set(refs).size !== refs.length
    || !Array.isArray(members) || members.length !== refs.length) return null
  return refs.every((ref, index) => {
    const member = members[index]
    return Boolean(positiveAuxiliaryId(ref)) && member?.stableSubjectId === ref
      && typeof member.subjectCode === 'string' && Boolean(member.subjectCode.trim())
      && typeof member.subjectName === 'string' && Boolean(member.subjectName.trim())
  }) ? members : null
}

function resetFilters() {
  filters.keyword = ''
  filters.status = 'all'
}

function groupStateText(row: AuxiliaryType) {
  if (row.dimCode === 'DEPARTMENT') {
    return '按组织层级'
  }
  if (!row.groupSupported) {
    return '默认不启用'
  }
  return row.groupEnabled ? '已启用' : '可启用'
}

function selectType(row: AuxiliaryType) {
  selectedDimCode.value = row.dimCode
  activeTab.value = 'values'
}

function openTypeDialog(row: AuxiliaryType) {
  if (!canRenameType(row) && !canSetTypeGrouping(row)) return
  editingType.value = row
  typeForm.displayName = row.displayName
  typeForm.groupEnabled = row.groupEnabled
  typeDialogVisible.value = true
}

function isTypeStateConflict(error: unknown) {
  return isAxiosError(error) && error.response?.status === 409 && error.response.data?.code === 52033
}

async function submitType() {
  const type = editingType.value
  if (!type || savingType.value) return
  if (!typeListKnown.value || !/^[a-f0-9]{64}$/.test(type.expectedState)
    || !dimensionTypes.value.some(row => row.dimCode === type.dimCode && row.expectedState === type.expectedState)) {
    ElMessage.warning('当前维度内容待核，请刷新后重新确认。')
    return
  }
  const displayName = canRenameType(type) && typeForm.displayName !== type.displayName ? typeForm.displayName : undefined
  const groupEnabled = canSetTypeGrouping(type) && typeForm.groupEnabled !== type.groupEnabled ? typeForm.groupEnabled : undefined
  if (displayName === '') {
    ElMessage.warning('请输入维度显示名称')
    return
  }
  if (displayName === undefined && groupEnabled === undefined) {
    typeDialogVisible.value = false
    return
  }
  savingType.value = true
  const generation = tenantQueryContext.generation
  try {
    if (displayName !== undefined) {
      try {
        await ElMessageBox.confirm(
          `确认将维度显示名称从“${type.displayName}”改为“${displayName}”？列表和选择器会显示新名称，已保存的历史记录仍按原业务信息追溯。`,
          '确认修改维度名称',
          { type: 'warning', confirmButtonText: '确认保存', cancelButtonText: '返回编辑' }
        )
      } catch { return }
      if (!canRenameType(type) || (groupEnabled !== undefined && !canSetTypeGrouping(type))) {
        ElMessage.warning('当前操作权限已变化，请重新打开编辑。')
        return
      }
    }
    if (generation !== tenantQueryContext.generation) return
    await updateAuxiliaryType(type.dimCode, { tenantCode, expectedState: type.expectedState, displayName, groupEnabled })
    ElMessage.success('维度类型已保存')
    typeDialogVisible.value = false
    await loadTypes()
    await loadValues()
  } catch (error) {
    if (generation !== tenantQueryContext.generation) return
    if (isTypeStateConflict(error)) {
      await loadTypes()
      if (generation !== tenantQueryContext.generation) return
      const refreshed = dimensionTypes.value.find(row => row.dimCode === type.dimCode)
      if (editingType.value === type && refreshed) {
        editingType.value = refreshed
        typeForm.displayName = displayName ?? refreshed.displayName
        typeForm.groupEnabled = groupEnabled ?? refreshed.groupEnabled
      }
      ElMessage.warning('维度已变化，已保留本次输入，请核对当前内容后重新确认。')
    } else {
      ElMessage.error(getApiErrorMessage(error, '保存维度类型失败'))
    }
  } finally {
    savingType.value = false
  }
}

async function confirmTypeStatus(row: AuxiliaryType) {
  if (!typePermissions.value.status || typeSavingCode.value) return
  if (!typeListKnown.value || !/^[a-f0-9]{64}$/.test(row.expectedState)) {
    ElMessage.warning('当前维度内容待核，请刷新后重新确认。')
    return
  }
  const generation = tenantQueryContext.generation
  const action = row.enabled ? '停用' : '启用'
  const message = row.enabled
    ? `确认停用维度“${row.displayName}”？停用后新业务不能继续使用该维度。`
    : `确认启用维度“${row.displayName}”？符合使用条件的新业务可以选择该维度。`
  try {
    await ElMessageBox.confirm(message, `${action}维度`, {
      type: row.enabled ? 'warning' : 'info',
      confirmButtonText: action,
      cancelButtonText: '取消'
    })
  } catch { return }
  if (!typePermissions.value.status || typeSavingCode.value || generation !== tenantQueryContext.generation) return
  typeSavingCode.value = row.dimCode
  try {
    await updateAuxiliaryType(row.dimCode, { tenantCode, expectedState: row.expectedState, enabled: !row.enabled })
    ElMessage.success(`维度已${action}`)
    await loadTypes()
  } catch (error) {
    if (generation !== tenantQueryContext.generation) return
    if (isTypeStateConflict(error)) {
      await loadTypes()
      if (generation === tenantQueryContext.generation) ElMessage.warning('维度状态已变化，请核对后重新确认。')
    } else {
      ElMessage.error(getApiErrorMessage(error, `${action}维度失败`))
    }
  } finally {
    typeSavingCode.value = ''
  }
}

function openGroupDialog(action: AuxiliaryGroupAction) {
  if (savingGroup.value || (action === 'GROUP_CREATE' ? !canUseGroupCreate.value : !canUseGroupRename.value)) return
  const type = selectedType.value
  const previous = action === 'GROUP_CREATE' ? pendingGroupCreate.value : pendingGroupRename.value
  if (!type || (!previous && !type.groupSupported)) {
    ElMessage.warning('当前维度不支持分组')
    return
  }
  if (!previous && !type.groupEnabled) {
    ElMessage.warning('请先在维度类型中启用维度值分组/层级')
    return
  }
  pendingGroup.value = previous
  groupMode.value = previous?.action ?? action
  if (previous) pendingGroupsByDimension.set(`${action}/${type.dimCode}`, previous)
  groupForm.groupName = pendingGroup.value?.groupName ?? ''
  groupForm.parentGroupId = pendingGroup.value?.parentGroupId ?? ''
  groupForm.groupId = ''
  groupForm.expectedName = ''
  groupFormContext = { dimCode: type.dimCode, generation: tenantQueryContext.generation }
  groupDialogVisible.value = true
}

function selectGroupForRename(id: string) {
  const group = groupParentOptions.value.find(option => option.id === id)
  groupForm.expectedName = group?.name ?? ''
  groupForm.groupName = groupForm.expectedName
}

async function submitGroup() {
  if (savingGroup.value || pendingGroup.value) return
  const context = groupFormContext
  if (!context || !valueReadIsCurrent(context.generation, context.dimCode)) {
    ElMessage.warning('当前维度或企业会话已变化，请重新打开新增分组')
    return
  }
  if (!groupForm.groupName.trim()) {
    ElMessage.error('请输入分组名称')
    return
  }
  const action = groupMode.value
  const groupId = groupForm.groupId
  if (action === 'GROUP_RENAME' && (!groupId || !groupForm.expectedName)) {
    ElMessage.warning('请选择要改名的分组')
    return
  }
  savingGroup.value = true
  try {
    const submitted = { action, operationId: crypto.randomUUID(), groupName: groupForm.groupName, parentGroupId: groupForm.parentGroupId }
    pendingGroup.value = submitted
    savePendingGroup(context.dimCode, action, submitted)
    const payload = { tenantCode, dimCode: context.dimCode, operationId: submitted.operationId, groupName: submitted.groupName }
    const result = action === 'GROUP_RENAME'
      ? await renameAuxiliaryGroup(groupId, { ...payload, expectedGroupName: groupForm.expectedName })
      : await createAuxiliaryGroup({ ...payload, parentGroupId: submitted.parentGroupId || null })
    if (!valueReadIsCurrent(context.generation, context.dimCode)) return
    if ('status' in result || result.operationId !== submitted.operationId || !/^[1-9][0-9]{0,18}$/.test(result.id)
      || result.dimCode !== context.dimCode || result.tenantCode !== tenantCode || result.groupName !== submitted.groupName
      || (action === 'GROUP_RENAME' ? result.id !== groupId : result.parentGroupId !== (submitted.parentGroupId || null))) return
    await completeGroupOperation(context.dimCode, action)
  } catch (error) {
    if (!valueReadIsCurrent(context.generation, context.dimCode)) return
    const status = (error as { response?: { status?: number } } | null)?.response?.status
    if (status && status >= 400 && status < 500 && status !== 408 && status !== 429) {
      pendingGroup.value = null
      savePendingGroup(context.dimCode, action, null)
    }
    if (!pendingGroup.value) ElMessage.error(getApiErrorMessage(error, action === 'GROUP_RENAME' ? '分组改名失败' : '新增分组失败'))
  } finally {
    savingGroup.value = false
  }
}

async function lookupGroupOperation() {
  const context = groupFormContext
  const submitted = pendingGroup.value
  if (savingGroup.value || !context || !submitted || !valueReadIsCurrent(context.generation, context.dimCode)) return
  savingGroup.value = true
  try {
    const result = await getAuxiliaryGroupOperationResult(submitted.operationId, submitted.action)
    if (!valueReadIsCurrent(context.generation, context.dimCode)) return
    if (result.operationId === submitted.operationId && (result.status === 'COMMITTED' || result.status === 'NO_CHANGE')
      && /^[1-9][0-9]{0,18}$/.test(result.result?.id ?? '')) await completeGroupOperation(context.dimCode, submitted.action)
    else ElMessage.warning('原请求结果仍待确认')
  } catch (error) {
    if (valueReadIsCurrent(context.generation, context.dimCode)) ElMessage.error(getApiErrorMessage(error, '查询原结果失败'))
  } finally {
    savingGroup.value = false
  }
}

async function completeGroupOperation(dimCode: string, action: AuxiliaryGroupAction) {
  pendingGroup.value = null
  savePendingGroup(dimCode, action, null)
  groupDialogVisible.value = false
  ElMessage.success(action === 'GROUP_CREATE' ? '分组已新增' : '分组名称已保存')
  await loadValues()
}

function groupReceiptStorageKey(dimCode: string, action: AuxiliaryGroupAction) {
  const instance = window.localStorage.getItem('fms_login_instance')
  const prefix = action === 'GROUP_CREATE' ? 'auxiliary-group-create' : 'auxiliary-group-rename'
  return instance && dimCode ? JSON.stringify([prefix, instance, tenantCode, dimCode]) : null
}

function findPendingGroup(dimCode: string, action: AuxiliaryGroupAction): PendingGroupOperation | null {
  const current = pendingGroupsByDimension.get(`${action}/${dimCode}`)
  if (current) return current
  try {
    const key = groupReceiptStorageKey(dimCode, action)
    const operationId = key ? window.sessionStorage.getItem(key) : null
    return operationId && /^[0-9a-f-]{36}$/.test(operationId)
      ? { operationId, action, groupName: '', parentGroupId: '' } : null
  } catch {
    return null
  }
}

function savePendingGroup(dimCode: string, action: AuxiliaryGroupAction, current: PendingGroupOperation | null) {
  try {
    const key = groupReceiptStorageKey(dimCode, action)
    if (key && current) window.sessionStorage.setItem(key, current.operationId)
    if (key && !current) window.sessionStorage.removeItem(key)
  } catch {
    // 浏览器禁止会话存储时，原请求在本页仍可回查。
  }
  if (current) pendingGroupsByDimension.set(`${action}/${dimCode}`, current)
  else pendingGroupsByDimension.delete(`${action}/${dimCode}`)
}

function openValueDialog(row?: AuxiliaryValue) {
  if (savingValue.value || !(row ? valueMutationPermissions.value.edit : valueMutationPermissions.value.create)) return
  const type = selectedType.value
  if (!type) {
    ElMessage.warning('请先选择维度类型')
    return
  }
  const generation = tenantQueryContext.generation
  if (!valueReadIsCurrent(generation, type.dimCode)
    || (row && (row.tenantCode !== tenantCode || row.dimCode !== type.dimCode))) return
  editingValue.value = row || null
  valueForm.valueCode = row?.valueCode || ''
  valueForm.valueName = row?.valueName || ''
  valueForm.parentGroupId = row ? auxiliaryGroupId(row.parentGroupIdText, row.parentGroupId) ?? '' : ''
  const projectParent = row ? row.projectParentValueId : null
  valueForm.projectParentChoice = projectParent === null ? ROOT_PROJECT_VALUE : projectParent ?? KEEP_PROJECT_PARENT
  valueForm.remark = row?.remark || ''
  valueDialogVisible.value = true
  if (type.dimCode === 'PROJECT') void loadProjectParents(generation)
}

async function loadProjectParents(generation: number) {
  const request = ++projectParentsRequest
  const isCurrent = () => request === projectParentsRequest
    && valueDialogVisible.value && valueReadIsCurrent(generation, 'PROJECT')
  projectParentRows.value = []
  loadingProjectParents.value = true
  try {
    const result = await listAuxiliaryValues(tenantCode, 'PROJECT')
    if (!isCurrent()) return
    if (result?.tenantCode !== tenantCode || result.dimCode !== 'PROJECT' || !Array.isArray(result.values) || result.page != null) {
      throw new Error('上级项目范围不可核实')
    }
    indexProjectValues(result.values)
    projectParentRows.value = result.values
  } catch (error) {
    if (isCurrent()) ElMessage.warning(getApiErrorMessage(error, '暂时无法读取上级项目列表'))
  } finally {
    if (isCurrent()) loadingProjectParents.value = false
  }
}

async function submitValue() {
  if (savingValue.value) return
  const dimCode = selectedType.value?.dimCode
  if (!dimCode || !valueForm.valueName) {
    ElMessage.error('请输入维度值名称')
    return
  }
  const generation = tenantQueryContext.generation
  const row = editingValue.value
  const action = row ? 'edit' : 'create'
  if (!valueReadIsCurrent(generation, dimCode) || !valueMutationPermissions.value[action]) return
  const id = row ? auxiliaryValueId(row) : ''
  if (row && (!id || row.tenantCode !== tenantCode || row.dimCode !== dimCode)) {
    ElMessage.error('维度值身份不可核实，请刷新后再操作')
    return
  }
  if (!row || valueForm.valueName !== row.valueName) {
    const length = Array.from(valueForm.valueName).length
    if (length > 128) {
      ElMessage.error(`维度值名称共 ${length} 个字符，最多允许 128 个 Unicode 码点`)
      return
    }
  }
  const previousParentGroupId = row ? auxiliaryGroupId(row.parentGroupIdText, row.parentGroupId) : null
  const selectedParentGroupId = valueForm.parentGroupId || null
  let parentGroupId: string | null | undefined
  if (selectedParentGroupId !== previousParentGroupId) {
    if (selectedParentGroupId) {
      if (!valueParentGroups.value.some((group) => group.id === selectedParentGroupId && !group.disabled)) {
        ElMessage.error('上级分组不可核实，请刷新后再操作')
        return
      }
      parentGroupId = selectedParentGroupId
    } else if (previousParentGroupId) {
      parentGroupId = null
    }
  }
  let projectParentValueId: string | null | undefined
  if (dimCode === 'PROJECT' && valueForm.projectParentChoice !== KEEP_PROJECT_PARENT) {
    const parentId = valueForm.projectParentChoice === ROOT_PROJECT_VALUE ? null : positiveAuxiliaryId(valueForm.projectParentChoice)
    if (parentId !== (row ? row.projectParentValueId : null)) {
      if (parentId !== null && !projectParentOptions.value.some((project) => project.id === parentId)) {
        ElMessage.error('上级项目不可核实，请重新选择')
        return
      }
      projectParentValueId = parentId
    }
  }
  const expectedProjectParent = dimCode === 'PROJECT' && !row ? projectParentValueId ?? null : projectParentValueId
  const payload = {
    tenantCode, valueName: valueForm.valueName, remark: valueForm.remark,
    ...(parentGroupId === undefined ? {} : { parentGroupId }),
    ...(projectParentValueId === undefined ? {} : { projectParentValueId })
  }
  savingValue.value = true
  try {
    const result = row ? await updateAuxiliaryValue(id, { ...payload, expectedValueName: row.valueName })
      : await createAuxiliaryValue({ ...payload, dimCode, valueCode: valueForm.valueCode })
    if (!valueReadIsCurrent(generation, dimCode) || !valueDialogVisible.value) return
    if (!result || result.tenantCode !== tenantCode || result.dimCode !== dimCode || !auxiliaryValueId(result)
      || result.valueName !== payload.valueName
      || (parentGroupId !== undefined && auxiliaryGroupId(result.parentGroupIdText, result.parentGroupId) !== parentGroupId)
      || (dimCode === 'PROJECT' && (!validProjectParent(result)
        || (expectedProjectParent !== undefined && result.projectParentValueId !== expectedProjectParent)))
      || (row && (auxiliaryValueId(result) !== id || result.valueCode !== row.valueCode))) {
      ElMessage.warning('维度值保存结果待核实，请重新读取列表核对')
      return
    }
    ElMessage.success(row ? '维度值已保存' : '维度值已新增')
    valueDialogVisible.value = false
    await loadTypes()
    await loadValues()
  } catch (error) {
    if (valueReadIsCurrent(generation, dimCode) && valueDialogVisible.value) {
      ElMessage.error(getApiErrorMessage(error, row ? '编辑维度值失败' : '新增维度值失败'))
    }
  } finally {
    savingValue.value = false
  }
}

function handleValueSelection(rows: AuxiliaryValue[]) {
  selectedValues.value = rows
}

async function confirmSingleValueStatus(row: AuxiliaryValue) {
  await confirmValueStatus([row], !row.enabled)
}

async function confirmBatchValueStatus(enabled: boolean) {
  await confirmValueStatus(selectedValues.value, enabled)
}

async function confirmValueStatus(rows: AuxiliaryValue[], enabled: boolean) {
  if (savingValueStatus.value || !canChangeValueStatus.value) return
  if (!rows.length) {
    ElMessage.warning('请先选择维度值')
    return
  }
  const generation = tenantQueryContext.generation
  const dimCode = selectedDimCode.value
  if (!valueReadIsCurrent(generation, dimCode)) return
  const ids = rows.map(auxiliaryValueId)
  if (rows.some((row, index) => row.tenantCode !== tenantCode || row.dimCode !== dimCode || !ids[index])) {
    ElMessage.error('维度值身份不可核实，请刷新后再操作')
    return
  }
  const action = enabled ? '启用' : '停用'
  savingValueStatus.value = true
  try {
    const confirmed = await ElMessageBox.confirm(
      `确认${action}选中的 ${rows.length} 个维度值？${enabled ? '' : '停用后不能用于新增业务，历史引用保留。'}`,
      `${action}维度值`,
      { type: enabled ? 'info' : 'warning', confirmButtonText: action, cancelButtonText: '取消' }
    ).then(() => true, () => false)
    if (!confirmed || !valueReadIsCurrent(generation, dimCode) || !canChangeValueStatus.value) return
    const result = await updateAuxiliaryValueStatus({ tenantCode, ids, enabled })
    if (!valueReadIsCurrent(generation, dimCode)) return
    if (!Array.isArray(result) || result.length !== ids.length || result.some((row, index) => row.tenantCode !== tenantCode
      || row.dimCode !== dimCode || auxiliaryValueId(row) !== ids[index] || row.enabled !== enabled)) {
      ElMessage.error('启停结果未能核实，正在重新读取维度值')
      await loadValues()
      return
    }
    ElMessage.success(`${result.length} 个维度值已${action}`)
    selectedValues.value = []
    valueTable.value?.clearSelection()
    await loadValues()
  } catch (error) {
    if (!valueReadIsCurrent(generation, dimCode)) return
    if (isAxiosError(error) && (!error.response || error.response.status >= 500)) {
      ElMessage.error('启停结果未确认，正在重新读取维度值')
      await loadValues()
    } else {
      ElMessage.error(getApiErrorMessage(error, `${action}维度值失败`))
    }
  } finally {
    savingValueStatus.value = false
  }
}

async function downloadValueTemplate(format: 'csv' | 'excel') {
  if (!selectedType.value) {
    ElMessage.warning('请先选择维度类型')
    return
  }
  const dimCode = selectedType.value.dimCode
  await downloadValueOutput(dimCode, format, true, signal => downloadAuxiliaryValueTemplate(dimCode, format, signal))
}

function handleTemplateCommand(command: string | number | object) {
  if (command === 'excel' || command === 'csv') {
    void downloadValueTemplate(command)
  }
}

async function exportValues(format: 'csv' | 'excel') {
  if (valueExportController || !canExportValues.value) return
  if (!selectedType.value) {
    ElMessage.warning('请先选择维度类型')
    return
  }
  const dimCode = selectedType.value.dimCode

  const rows = selectedValues.value
  const selectedIds = rows.map(auxiliaryValueId)
  if (rows.some((row, index) => row.tenantCode !== tenantCode || row.dimCode !== dimCode || !selectedIds[index])
    || new Set(selectedIds).size !== rows.length) {
    ElMessage.error('所选维度值身份不可核实，请刷新列表后重新选择')
    return
  }
  const scope = selectedIds.length ? { selectedIds } : currentValueFilters()
  await downloadValueOutput(dimCode, format, false,
    signal => exportAuxiliaryValues({ tenantCode, dimCode, format, ...scope }, signal))
}

async function downloadValueOutput(dimCode: string, format: 'csv' | 'excel', template: boolean,
  request: (signal: AbortSignal) => ReturnType<typeof downloadAuxiliaryValueTemplate>) {
  if (valueExportController || !canExportValues.value) return
  const generation = tenantQueryContext.generation
  const scopeIsCurrent = () => valueReadIsCurrent(generation, dimCode) && hasStoredPermission('auxiliary_value:export')
  if (!scopeIsCurrent()) return
  const controller = new AbortController()
  const isCurrent = () => !controller.signal.aborted && scopeIsCurrent()
  const busy = template ? downloadingTemplate : exportingFormat
  valueExportController = controller
  busy.value = format
  try {
    const result = await request(controller.signal)
    if (!isCurrent()) return
    if (typeof result?.content !== 'string' || !result.content) throw new Error('导出文件内容为空')
    const canChooseLocation = 'showSaveFilePicker' in window && typeof window.showSaveFilePicker === 'function'
    const fileName = await downloadFile({ ...result, signal: controller.signal })
    if (!isCurrent()) return
    ElMessage.success(canChooseLocation ? `文件已保存：${fileName}` : `已开始下载：${fileName}，请查看浏览器默认下载目录。`)
  } catch (error) {
    if (isCurrent() && !(error instanceof DOMException && error.name === 'AbortError')) {
      ElMessage.error(getApiErrorMessage(error, template ? '下载辅助值模板失败' : '导出或保存维度值文件失败'))
    }
  } finally {
    if (valueExportController === controller) {
      valueExportController = undefined
      busy.value = ''
    }
  }
}

function cancelValueExport() {
  valueExportController?.abort()
  valueExportController = undefined
  exportingFormat.value = ''
  downloadingTemplate.value = ''
}

function handleExportCommand(command: string | number | object) {
  if (command === 'excel' || command === 'csv') {
    void exportValues(command)
  }
}

function valueImportStorageKey() {
  if (!templateSessionCurrent()) return null
  return JSON.stringify(['auxiliary-value-import', tenantCode, window.localStorage.getItem('fms_login_instance')])
}

function readPendingValueImport(key: string): PendingValueImport | null {
  try {
    const raw = window.sessionStorage.getItem(key)
    if (!raw) return null
    const saved = JSON.parse(raw) as Partial<PendingValueImport> | null
    if (typeof saved?.operationId === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(saved.operationId)
      && typeof saved.dimCode === 'string' && saved.dimCode) {
      return { operationId: saved.operationId, dimCode: saved.dimCode }
    }
  } catch {
    // 会话存储不可用时，原批次仍保留在当前页面。
  }
  return null
}

function savePendingValueImport(key: string, batch: PendingValueImport | null) {
  pendingValueImport.value = batch
  try {
    if (batch) window.sessionStorage.setItem(key, JSON.stringify({ operationId: batch.operationId, dimCode: batch.dimCode }))
    else window.sessionStorage.removeItem(key)
  } catch {
    if (batch) ElMessage.warning('此标签页无法保存原批次编号，确认导入结果前请保持页面打开。')
  }
}

function openImportDialog() {
  if (importingValues.value) return
  const key = valueImportStorageKey()
  if (!key || !hasStoredPermission('auxiliary_value:import')) {
    ElMessage.warning('当前企业身份无权导入维度值')
    return
  }
  if (openedValueImportKey !== key) {
    openedValueImportKey = key
    pendingValueImport.value = readPendingValueImport(key)
  }
  if (!pendingValueImport.value && !selectedType.value) {
    ElMessage.warning('请先选择维度类型')
    return
  }
  if (!pendingValueImport.value) valueImportResult.value = null
  valueImportMessage.value = ''
  valueImportPicker = null
  pasteImportText.value = ''
  importDialogVisible.value = true
}

function openValueImport() {
  const key = valueImportStorageKey()
  const batch = pendingValueImport.value
  const dimCode = batch?.dimCode ?? selectedType.value?.dimCode
  if (!key || key !== openedValueImportKey || !dimCode || importingValues.value || batch?.file
    || !hasStoredPermission('auxiliary_value:import')) return
  valueImportPicker = { key, generation: tenantQueryContext.generation, dimCode, operationId: batch?.operationId }
  valueImportInputRef.value?.click()
}

async function handleValueImport(event: Event) {
  const picker = valueImportPicker
  valueImportPicker = null
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  const batch = pendingValueImport.value
  if (!file || !picker || picker.key !== valueImportStorageKey() || picker.generation !== tenantQueryContext.generation
    || picker.operationId !== batch?.operationId || !importDialogVisible.value || importingValues.value
    || !hasStoredPermission('auxiliary_value:import')) return
  if (!/\.(csv|xlsx)$/i.test(file.name)) {
    ElMessage.error('当前仅支持 CSV 或 Excel 文件')
    return
  }
  if (batch) {
    if (!batch.file) batch.file = file
  } else if (picker.dimCode === selectedDimCode.value) {
    await submitNewValueImport(file, picker.dimCode)
  }
}

async function submitPasteImport() {
  const key = valueImportStorageKey()
  const batch = pendingValueImport.value
  if (!key || key !== openedValueImportKey || importingValues.value || batch?.file || !pasteImportText.value.trim()
    || !hasStoredPermission('auxiliary_value:import')) return
  const file = new File([pasteImportText.value], 'auxiliary-values-paste.csv', { type: 'text/csv' })
  if (batch) {
    batch.file = file
    await runValueImport('submit')
  } else if (selectedType.value) {
    await submitNewValueImport(file, selectedType.value.dimCode)
  }
}

async function submitNewValueImport(file: File, dimCode: string) {
  const key = valueImportStorageKey()
  if (!key || key !== openedValueImportKey || importingValues.value || pendingValueImport.value) return
  if (!window.crypto?.randomUUID) {
    ElMessage.error('无法生成导入批次编号')
    return
  }
  savePendingValueImport(key, { operationId: window.crypto.randomUUID(), dimCode, file })
  valueImportResult.value = null
  await runValueImport('submit', true)
}

async function runValueImport(action: 'submit' | 'query', firstSubmit = false) {
  const key = valueImportStorageKey()
  const batch = pendingValueImport.value
  const file = batch?.file
  if (!key || key !== openedValueImportKey || !batch || importingValues.value || (action === 'submit' && !file)
    || !hasStoredPermission('auxiliary_value:import')) return
  const generation = tenantQueryContext.generation
  const isCurrent = () => generation === tenantQueryContext.generation && key === valueImportStorageKey()
  const canShowResult = () => isCurrent() && hasStoredPermission('auxiliary_value:import')
  const identity = { tenantCode, dimCode: batch.dimCode, operationId: batch.operationId }
  importingValues.value = true
  valueImportMessage.value = ''
  try {
    const result = action === 'submit' && file
      ? await importAuxiliaryValues({ ...identity, file })
      : await getAuxiliaryValueImportResult(identity)
    if (!canShowResult()) return
    if (result?.operationId !== batch.operationId || !Object.hasOwn(valueImportStatuses, result.status)
      || ![result.inputCount, result.successCount, result.failureCount, result.unprocessedCount, result.unknownCount]
        .every(count => Number.isSafeInteger(count) && count >= 0)
      || !Array.isArray(result.errors) || !Array.isArray(result.importedValues)) {
      valueImportMessage.value = '原导入结果尚未确认，请查询原批次。'
      return
    }
    valueImportResult.value = result
    if (result.status !== 'PROCESSING' && result.status !== 'UNKNOWN' && result.unknownCount === 0) {
      savePendingValueImport(key, null)
      pasteImportText.value = ''
    }
    if (result.successCount && valueReadIsCurrent(generation, batch.dimCode)) await loadValues()
  } catch (error) {
    if (!canShowResult()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (firstSubmit && status === 400) {
      savePendingValueImport(key, null)
      valueImportMessage.value = getApiErrorMessage(error, '导入文件校验失败')
    } else if (action === 'submit' && status === 409) {
      batch.file = undefined
      valueImportMessage.value = '本次文件与原批次不一致。请选择原文件，或查询原批次。'
    } else if (action === 'query' && status === 404) {
      valueImportMessage.value = '暂未查到原批次。可使用原文件和原批次编号重试。'
    } else {
      valueImportMessage.value = getApiErrorMessage(error, '原导入结果尚未确认，请查询原批次。')
    }
  } finally {
    if (isCurrent()) importingValues.value = false
  }
}

async function openValueDetail(row: AuxiliaryValue, readUsage = false) {
  const id = auxiliaryValueId(row)
  const generation = tenantQueryContext.generation
  if (!id || row.tenantCode !== tenantCode || !valueReadIsCurrent(generation, row.dimCode)
    || (readUsage && !canViewValueUsage.value)) return
  const request = ++valueDetailRequest
  selectedValue.value = null
  selectedProjectParentLabel.value = ''
  valueUsageMode.value = readUsage
  valueUsageStatus.value = null
  valueDetailError.value = ''
  loadingValueDetail.value = true
  detailVisible.value = true
  try {
    if (readUsage) {
      const result = await getAuxiliaryValueUsage(tenantCode, row.dimCode, id)
      if (request !== valueDetailRequest || !valueReadIsCurrent(generation, row.dimCode) || !canViewValueUsage.value) return
      if (result?.tenantCode !== tenantCode || result.dimCode !== row.dimCode || result.id !== id
        || !['USED', 'UNUSED', 'UNKNOWN'].includes(result.status)) {
        throw new Error('维度值使用情况不可核实')
      }
      valueUsageStatus.value = result.status
      return
    }
    const result = await getAuxiliaryValue(tenantCode, row.dimCode, id)
    if (request !== valueDetailRequest || !valueReadIsCurrent(generation, row.dimCode)) return
    if (result.tenantCode !== tenantCode || result.dimCode !== row.dimCode || auxiliaryValueId(result) !== id) {
      throw new Error('返回的维度值身份不一致')
    }
    if (row.dimCode === 'PROJECT') indexProjectValues([result])
    selectedValue.value = result
    const parentId = row.dimCode === 'PROJECT' ? result.projectParentValueId : undefined
    if (parentId && !projectValuesOnPage.value.has(parentId)) {
      try {
        const parent = await getAuxiliaryValue(tenantCode, row.dimCode, parentId)
        if (request !== valueDetailRequest || !valueReadIsCurrent(generation, row.dimCode)) return
        if (indexProjectValues([parent]).has(parentId)) selectedProjectParentLabel.value = projectValueLabel(parent)
      } catch {
        // 上级项目的读取失败时保留已核实的项目详情。
      }
    }
  } catch (error) {
    if (request === valueDetailRequest && valueReadIsCurrent(generation, row.dimCode)) {
      valueDetailError.value = getApiErrorMessage(error, readUsage ? '核实维度值使用情况失败' : '查询维度值详情失败')
    }
  } finally {
    if (request === valueDetailRequest) loadingValueDetail.value = false
  }
}

async function confirmDeleteValue(row: AuxiliaryValue) {
  if (deletingValueId.value || !canDeleteValue.value) return
  const generation = tenantQueryContext.generation
  const id = auxiliaryValueId(row)
  if (!id || row.tenantCode !== tenantCode || !valueReadIsCurrent(generation, row.dimCode)) return

  deletingValueId.value = id
  let deletionSubmitted = false
  try {
    await checkAuxiliaryValueDeletion(tenantCode, id)
    if (!valueReadIsCurrent(generation, row.dimCode) || !canDeleteValue.value) return
    const confirmed = await ElMessageBox.confirm(
      `确认永久删除维度值“${row.valueCode} ${row.valueName}”？提交时将重新检查引用。`, '删除维度值',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    ).then(() => true, () => false)
    if (!confirmed || !valueReadIsCurrent(generation, row.dimCode) || !canDeleteValue.value) return
    deletionSubmitted = true
    await deleteAuxiliaryValue(tenantCode, id)
    if (!valueReadIsCurrent(generation, row.dimCode)) return
    ElMessage.success('维度值已删除')
    await loadValues()
    if (valueReadIsCurrent(generation, row.dimCode)) await loadTypes()
  } catch (error) {
    if (!valueReadIsCurrent(generation, row.dimCode)) return
    if (!deletionSubmitted) {
      ElMessage.error(getApiErrorMessage(error, '无法核实维度值引用，未发起删除'))
    } else if (isAxiosError(error) && (!error.response || error.response.status >= 500)) {
      ElMessage.error('删除结果未确认，正在重新读取维度值')
      await loadValues()
    } else {
      ElMessage.error(getApiErrorMessage(error, '删除维度值失败'))
    }
  } finally {
    deletingValueId.value = ''
  }
}

function showTypeUsage(row: AuxiliaryType) {
  ElMessage.info(row.used ? '该维度已有引用，请先查看关联规则和业务数据。' : '该维度暂无引用')
}

function templateSessionCurrent(generation = tenantQueryContext.generation) {
  const storage = window.localStorage
  return valuePageMounted && !isPlatform && !tenantQueryContext.changing && generation === tenantQueryContext.generation
    && storage.getItem('fms_tenant') === tenantCode && !!storage.getItem('fms_login_instance')
    && storage.getItem(CROSS_SESSION_STORAGE_KEY) === null
}

function selectRuleTemplates(rows: AuxiliaryRuleTemplate[]) {
  if (canApplyRuleTemplates.value) selectedRuleTemplates.value = rows
}

function openTemplateApply() {
  if (!canApplyRuleTemplates.value || applyingTemplate.value) return
  templatePreviewRequest++
  previewingTemplate.value = false
  templateApplyMessage.value = ''
  if (pendingTemplateApply.value) {
    templateApplyMessage.value = '上次应用结果待确认，请查询原结果或重试原请求。'
  } else {
    if (!canViewRuleTemplates.value || !selectedRuleTemplates.value.length) return
    templatePreview.value = null
    templateDrafts.value = selectedRuleTemplates.value.map(row => ({ ...row, targetName: row.name, selected: true }))
    templateForm.year = ruleYear.value
    templateForm.versionCode = ''
    templateVersionOptions.value = []
    templateVersionsError.value = ''
  }
  templateDialogVisible.value = true
}

async function loadTemplateVersions() {
  const request = ++templateVersionRequest
  const generation = tenantQueryContext.generation
  const year = templateForm.year
  const chosenVersion = year === ruleYear.value ? ruleVersionCode.value : ''
  templateForm.versionCode = ''
  templateVersionOptions.value = []
  templatePreview.value = null
  templateVersionsError.value = ''
  loadingTemplateVersions.value = false
  if (!canApplyRuleTemplates.value || !/^[1-9]\d{3}$/.test(year)) return
  if (!hasStoredPermission('subject:version_view')) {
    if (chosenVersion) {
      templateVersionOptions.value = [chosenVersion]
      templateForm.versionCode = chosenVersion
    } else {
      templateVersionsError.value = '当前无法读取企业科目版本，请先在企业规则中选定年度和版本。'
    }
    return
  }

  const isCurrent = () => templateDialogVisible.value && request === templateVersionRequest
    && templateSessionCurrent(generation) && canApplyRuleTemplates.value
  loadingTemplateVersions.value = true
  try {
    const versions = await listAccountingSubjectVersions(tenantCode, Number(year))
    if (!isCurrent()) return
    const options = versions.filter(row => row.tenantCode === tenantCode && row.year === Number(year)
      && (row.lifecycleStatus === 'DRAFT' || row.lifecycleStatus === 'ACTIVE') && !!row.versionCode)
    templateVersionOptions.value = [...new Set(options.map(row => row.versionCode))]
    const available = templateVersionOptions.value
    if (available.includes(chosenVersion)) templateForm.versionCode = chosenVersion
    else if (available.length === 1) templateForm.versionCode = available[0]
    if (!available.length) templateVersionsError.value = '该年度暂无可维护的企业科目版本。'
  } catch (error) {
    if (isCurrent()) templateVersionsError.value = getApiErrorMessage(error, '查询企业科目版本失败')
  } finally {
    if (request === templateVersionRequest) loadingTemplateVersions.value = false
  }
}

function templatePreviewLabel(templateId: string) {
  if (templatePreview.value?.selection !== JSON.stringify(templateSelection.value)) return '待预览'
  const item = templatePreview.value?.items.find(row => row.templateId === templateId)
  if (item?.status === 'READY') return '可生成'
  if (item?.status === 'SKIPPED') return '已跳过'
  return item?.message || '暂不可生成'
}

async function previewTemplateApply() {
  const selection = templateSelection.value
  if (!selection || pendingTemplateApply.value || previewingTemplate.value) return
  const request = ++templatePreviewRequest
  const generation = tenantQueryContext.generation
  const fingerprint = JSON.stringify(selection)
  const isCurrent = () => request === templatePreviewRequest && templateSessionCurrent(generation)
    && templateDialogVisible.value && canApplyRuleTemplates.value && fingerprint === JSON.stringify(templateSelection.value)
  templatePreview.value = null
  templateApplyMessage.value = ''
  previewingTemplate.value = true
  try {
    const preview = await previewAuxiliaryRuleTemplates(selection)
    if (isCurrent()) templatePreview.value = { selection: fingerprint, items: preview.items }
  } catch (error) {
    if (isCurrent()) templateApplyMessage.value = getApiErrorMessage(error, '预览规则模板失败')
  } finally {
    if (request === templatePreviewRequest) previewingTemplate.value = false
  }
}

function templateReceiptStorageKey() {
  const instance = window.localStorage.getItem('fms_login_instance')
  return instance && window.localStorage.getItem('fms_tenant') === tenantCode
    ? JSON.stringify(['auxiliary-rule-template-apply', instance, tenantCode]) : null
}

function readPendingTemplateApply(): PendingTemplateApply | null {
  const key = templateReceiptStorageKey()
  if (!key) return null
  const current = key === pendingTemplateStorageKey ? pendingTemplateApply.value : null
  try {
    const raw = window.sessionStorage.getItem(key)
    if (!raw) return current
    const saved = JSON.parse(raw) as PendingTemplateApply | null
    if (!saved || !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(saved.operationId)) return current
    const payload = saved.payload
    if (!payload || payload.operationId !== saved.operationId || payload.tenantCode !== tenantCode || !Number.isInteger(payload.year)
      || typeof payload.versionCode !== 'string' || !payload.versionCode || !Array.isArray(payload.items) || !payload.items.length
      || !payload.items.every(row => row && positiveAuxiliaryId(row.templateId) === row.templateId
        && positiveAuxiliaryId(row.expectedRevision) === row.expectedRevision && typeof row.version === 'string'
        && row.version && (row.selected === false ? row.targetName === undefined
          : row.selected === true && typeof row.targetName === 'string' && row.targetName.trim()))) {
      return { operationId: saved.operationId }
    }
    pendingTemplateStorageKey = key
    return saved
  } catch {
    return current
  }
}

function savePendingTemplateApply(pending: PendingTemplateApply | null) {
  const key = templateReceiptStorageKey()
  pendingTemplateStorageKey = key
  pendingTemplateApply.value = pending
  if (!key) return
  try {
    if (pending) window.sessionStorage.setItem(key, JSON.stringify(pending))
    else window.sessionStorage.removeItem(key)
  } catch {
    // 浏览器禁用会话存储时，保留当前页面的原请求。
  }
}

async function submitTemplateApply() {
  const selection = templateSelection.value
  if (!selection || !templatePreviewReady.value || pendingTemplateApply.value || applyingTemplate.value) return
  const operationId = crypto.randomUUID()
  const payload = { ...selection, operationId }
  savePendingTemplateApply({ operationId, payload })
  await resolveTemplateApply(() => applyAuxiliaryRuleTemplates(payload), true)
}

async function retryTemplateApply() {
  const payload = pendingTemplateApply.value?.payload
  if (payload) await resolveTemplateApply(() => applyAuxiliaryRuleTemplates(payload), true)
}

async function queryTemplateApply() {
  const operationId = pendingTemplateApply.value?.operationId
  if (operationId) await resolveTemplateApply(() => getAuxiliaryRuleTemplateApplyResult(operationId), false)
}

async function resolveTemplateApply(request: () => Promise<AuxiliaryRuleTemplateApplyOutcome>, submitted: boolean) {
  const pending = pendingTemplateApply.value
  if (!pending || applyingTemplate.value || !canApplyRuleTemplates.value) return
  const generation = tenantQueryContext.generation
  const key = templateReceiptStorageKey()
  const isCurrent = () => templateSessionCurrent(generation) && key === templateReceiptStorageKey() && canApplyRuleTemplates.value
  applyingTemplate.value = true
  templateApplyMessage.value = ''
  try {
    const outcome = await request()
    if (!isCurrent()) return
    const result = outcome.result
    if (outcome.operationId !== pending.operationId || outcome.status !== 'COMMITTED' || !result
      || !Array.isArray(result.items) || !result.items.length || result.successCount !== result.items.length) {
      templateApplyMessage.value = '应用结果待确认，请按原请求查询。'
      return
    }
    savePendingTemplateApply(null)
    templateDialogVisible.value = false
    ElMessage.success(`已生成 ${result.successCount} 条企业辅助核算规则`)
    if (pending.payload && canViewRules.value) {
      ruleYear.value = String(pending.payload.year)
      ruleVersionCode.value = pending.payload.versionCode
    }
    await Promise.all([loadTemplates(), loadRules()])
  } catch (error) {
    if (!isCurrent()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (submitted && (status === 400 || status === 404 || status === 409 || status === 422)) {
      savePendingTemplateApply(null)
      templatePreview.value = null
      templateApplyMessage.value = getApiErrorMessage(error, '应用规则模板失败，请重新预览')
      if (isAxiosError(error) && status === 409 && (error.response?.data as { code?: number } | undefined)?.code === 52033) {
        templateDialogVisible.value = false
        ElMessage.warning(templateApplyMessage.value)
        await loadTemplates()
      }
    } else {
      templateApplyMessage.value = getApiErrorMessage(error, '应用结果待确认，请按原请求查询。')
    }
  } finally {
    if (isCurrent()) applyingTemplate.value = false
  }
}

function hasImpactDimensionIds(value: unknown): value is string[] {
  return Array.isArray(value) && value.length > 0
    && value.every(id => typeof id === 'string' && id.trim().length > 0)
}

function impactDimensionLabel(code: string) {
  return dimensionTypes.value.find(item => item.dimCode === code)?.displayName ?? code
}

function formatRuleUpdateTime(value: string | null | undefined) {
  if (!value) return '-'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '-' : date.toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hourCycle: 'h23' })
}

function formatRuleImpactSuggestion(item: AuxiliaryRuleImpactItem): string {
  if (item.status === '阻止启用' && item.impactType === '缺少必填维度') {
    const combinations = item.missingByCombination
    if (Array.isArray(combinations) && combinations.length > 0 && combinations.every(group =>
      group != null && Number.isSafeInteger(group.ordinal) && group.ordinal > 0 && hasImpactDimensionIds(group.dimTypeIds)
    )) {
      return combinations.map(group => `第 ${group.ordinal} 个组合缺少 ${group.dimTypeIds.map(impactDimensionLabel).join('、')}`).join('。')
    }
  }
  if (item.status === '阻止启用' && item.impactType === '维度值超出允许数量'
    && hasImpactDimensionIds(item.multipleValueDimTypeIds)) {
    return `同一凭证分录包含多个不同值的维度 ${item.multipleValueDimTypeIds.map(impactDimensionLabel).join('、')}`
  }
  return item.handlingSuggestion
}

async function openRuleImpact(row: AuxiliaryRule) {
  const ruleId = auxiliaryRuleId(row)
  if (!ruleId || !canValidateRules.value || row.tenantCode !== tenantCode) return
  const request = ++impactRequest
  const generation = tenantQueryContext.generation
  const session = window.localStorage.getItem('fms_login_instance')
  const isCurrent = () => request === impactRequest && templateSessionCurrent(generation) && canValidateRules.value
    && session === window.localStorage.getItem('fms_login_instance')
  validatingRuleId.value = ruleId
  ruleImpactVisible.value = false
  ruleImpact.value = null
  try {
    const impact = await validateAuxiliaryRuleImpact(tenantCode, ruleId)
    if (!isCurrent()) return
    const impactRuleId = impact.ruleIdText === undefined && Number.isSafeInteger(impact.ruleId)
      ? positiveAuxiliaryId(String(impact.ruleId)) : positiveAuxiliaryId(impact.ruleIdText)
    if (impactRuleId !== ruleId || impact.versionCode !== row.versionCode) {
      ElMessage.error('影响校验结果与所选企业规则不一致')
      return
    }
    ruleImpact.value = impact
    ruleImpactRule.value = row
    resetImpactFilters()
    ruleImpactVisible.value = true
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '规则影响校验失败'))
  } finally {
    if (request === impactRequest) validatingRuleId.value = ''
  }
}

function resetImpactFilters() {
  Object.assign(impactFilters, { year: undefined, periodId: '', subjectCode: '', status: '', dimTypeId: '' })
}

function openImpactVoucher(row: AuxiliaryRuleImpactItem) {
  if (!row.source?.voucherId) return
  void router.push({ name: 'vouchers', query: { voucherId: row.source.voucherId } })
}

function canRunRuleOperation(action: RuleOperationAction) {
  const permission = {
    RULE_STATUS: 'auxiliary_rule:status', RULE_DELETE: 'auxiliary_rule:delete',
    RULE_CREATE: 'auxiliary_rule:create', RULE_EDIT: 'auxiliary_rule:edit', RULE_COPY: 'auxiliary_rule:copy'
  }[action]
  return canViewRules.value && hasStoredPermission(permission)
}

async function openRuleEditor(row?: AuxiliaryRule) {
  const action = row ? 'RULE_EDIT' : 'RULE_CREATE'
  if (ruleOperationBlocked.value || !canRunRuleOperation(action)) return
  if (!/^[1-9][0-9]{3}$/.test(ruleYear.value)) {
    ElMessage.warning('请先输入要维护的会计年度。')
    return
  }
  const ruleId = row ? auxiliaryRuleId(row) : undefined
  if (row && (!ruleId || row.tenantCode !== tenantCode || row.scopeKnown !== true || !row.ruleDefinition)) return
  const year = Number(ruleYear.value)
  const version = row?.versionCode || ruleVersionCode.value || undefined
  const generation = tenantQueryContext.generation
  const listRequest = ruleListRequest
  const isCurrent = () => templateSessionCurrent(generation) && listRequest === ruleListRequest && canRunRuleOperation(action)
  preparingRuleOperation.value = { action, ruleId }
  try {
    const [tree, detail] = await Promise.all([
      listAccountingSubjects(tenantCode, year, version), ruleId ? getAuxiliaryRule(tenantCode, ruleId) : Promise.resolve(null)
    ])
    if (!isCurrent()) return
    if (tree.tenantCode !== tenantCode || tree.year !== year || !tree.versionCode || version && version !== tree.versionCode
      || tree.subjects.some(subject => subject.tenantCode !== tenantCode || subject.year !== year || subject.versionCode !== tree.versionCode)) {
      throw new Error('科目资料与当前年度版本不一致')
    }
    if (row && ruleId && (!sameRuleObservation(detail, row, ruleId) || !detail?.ruleDefinition
      || detail.scopeKnown !== true || !isRuleExpectedState(detail.expectedState))) {
      ElMessage.warning('规则或前序已变化，请刷新后重新选择。')
      await loadRules()
      return
    }
    const definition = detail?.ruleDefinition
    ruleEditor.value = {
      year, ruleId, expectedState: detail?.expectedState || undefined, originalName: detail?.ruleName,
      subjectVersionId: tree.versionCode, name: detail?.ruleName || '', scopeKind: definition?.scopeKind ?? 'SUBJECT',
      scopeRefs: [...(definition?.scopeRefs ?? [])], dimensions: definition?.dimensions.map(item => ({ ...item })) ?? [],
      businesses: [...(detail?.applicableBusinesses ?? [])], changeReason: '',
      subjects: tree.subjects.filter(subject => subject.enabled && subject.leaf)
    }
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '读取辅助规则编辑资料失败'))
  } finally {
    if (templateSessionCurrent(generation)) preparingRuleOperation.value = null
  }
}

function changeRuleEditorScope(kind: RuleEditor['scopeKind']) {
  if (!ruleEditor.value || ruleEditor.value.scopeKind === kind) return
  ruleEditor.value.scopeKind = kind
  ruleEditor.value.scopeRefs = []
}

function setRuleEditorScopeRefs(value: string | string[] | undefined) {
  if (!ruleEditor.value) return
  ruleEditor.value.scopeRefs = Array.isArray(value) ? value : value ? [value] : []
}

function setRuleEditorDimensions(codes: string[]) {
  const editor = ruleEditor.value
  if (!editor) return
  const existing = new Map(editor.dimensions.map(item => [item.dimTypeId, item]))
  editor.dimensions = codes.map(dimTypeId => existing.get(dimTypeId) ?? { dimTypeId, required: false, multiValue: false })
}

async function openRuleCopy() {
  const rows = [...selectedRules.value]
  if (ruleOperationBlocked.value || !canRunRuleOperation('RULE_COPY') || !rows.length
    || rows.some(row => !canSelectRuleForBatch(row))) return
  const sourceYear = Number(ruleYear.value)
  if (!/^[1-9][0-9]{3}$/.test(ruleYear.value) || sourceYear >= 9999) {
    ElMessage.warning('请先查询可复制到下一年度的来源会计年度。')
    return
  }
  const ids = rows.map(row => auxiliaryRuleId(row))
  if (new Set(ids).size !== ids.length) return
  const targetYear = sourceYear + 1
  const generation = tenantQueryContext.generation
  const listRequest = ruleListRequest
  const isCurrent = () => templateSessionCurrent(generation) && listRequest === ruleListRequest && canRunRuleOperation('RULE_COPY')
    && selectedRules.value.length === ids.length && selectedRules.value.every((row, index) => auxiliaryRuleId(row) === ids[index])
  preparingRuleOperation.value = { action: 'RULE_COPY' }
  try {
    const versionRows = await listAccountingSubjectVersions(tenantCode, targetYear)
    if (!isCurrent()) return
    if (versionRows.some(row => row.tenantCode !== tenantCode || row.year !== targetYear || !row.versionCode)) {
      throw new Error('目标科目版本与当前企业年度不一致')
    }
    const sourceVersions = new Set(rows.map(row => row.versionCode))
    const versions = [...new Set(versionRows.map(row => row.versionCode).filter(version => !sourceVersions.has(version)))]
    if (!versions.length) {
      ElMessage.warning('下一年度没有可选的不同科目版本。')
      return
    }
    const copiedRows: RuleCopyRow[] = []
    for (const row of rows) {
      const sourceRuleId = auxiliaryRuleId(row)
      const detail = await getAuxiliaryRule(tenantCode, sourceRuleId)
      if (!isCurrent()) return
      if (!sameRuleObservation(detail, row, sourceRuleId) || !canSelectRuleForBatch(detail)
        || !isRuleExpectedState(detail.expectedState)) {
        ElMessage.warning(`来源规则“${row.ruleName}”已变化或前序无法核实，请重新查询后选择。`)
        await loadRules()
        return
      }
      copiedRows.push({ sourceRuleId, sourceState: detail.expectedState, sourceName: detail.ruleName,
        sourceVersion: detail.versionCode, targetName: '' })
    }
    ruleCopy.value = { targetYear, targetVersion: versions.length === 1 ? versions[0] : '', versions, rows: copiedRows }
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '读取规则复制资料失败'))
  } finally {
    if (templateSessionCurrent(generation)) preparingRuleOperation.value = null
  }
}

async function submitRuleCopy() {
  const draft = ruleCopy.value
  const key = ruleOperationStorageKey()
  if (!draft || !key || ruleOperationBlocked.value || !canRunRuleOperation('RULE_COPY')) return
  if (!draft.versions.includes(draft.targetVersion)) {
    ElMessage.warning('请选择目标年度的科目版本。')
    return
  }
  if (draft.rows.some(row => !row.targetName.trim() || [...row.targetName].length > 128)) {
    ElMessage.warning('请逐条输入新规则名称，每个名称最多 128 个字符。')
    return
  }
  if (new Set(draft.rows.map(row => row.targetName)).size !== draft.rows.length) {
    ElMessage.warning('同批目标规则名称不能重复。')
    return
  }
  savePendingRuleOperation(key, { kind: 'copy', action: 'RULE_COPY', payload: {
    operationId: crypto.randomUUID(), targetYear: draft.targetYear, targetSubjectVersionId: draft.targetVersion,
    items: draft.rows.map(({ sourceRuleId, sourceState, targetName }) => ({ sourceRuleId, sourceState, targetName }))
  } })
  await resolveRuleOperation('submit')
}

async function submitRuleEditor() {
  const editor = ruleEditor.value
  const key = ruleOperationStorageKey()
  const action = editor?.ruleId ? 'RULE_EDIT' : 'RULE_CREATE'
  if (!editor || !key || ruleOperationBlocked.value || !canRunRuleOperation(action)) return
  if (!editor.name.trim() || (editor.name !== editor.originalName && [...editor.name].length > 128)) {
    ElMessage.warning('请输入规则名称。新增或改名最多 128 个字符。')
    return
  }
  const refs = new Set(editor.scopeRefs)
  const scopeOptions = new Set(ruleEditorScopeOptions.value.map(item => item.value))
  const scopeCountValid = editor.scopeKind === 'GROUP' ? refs.size >= 2 : refs.size === 1
  if (!scopeCountValid || refs.size !== editor.scopeRefs.length || [...refs].some(ref => !scopeOptions.has(ref))) {
    ElMessage.warning(editor.scopeKind === 'GROUP' ? '请选择至少两个不同的启用末级科目。' : '请选择可用的科目范围。')
    return
  }
  if (!editor.dimensions.length || !editor.businesses.length) {
    ElMessage.warning('请选择辅助维度和适用业务。')
    return
  }
  if (editor.ruleId && (!isRuleExpectedState(editor.expectedState) || !editor.changeReason.trim())) {
    ElMessage.warning('当前规则需要有效前序和变更原因。')
    return
  }
  const payload: AuxiliaryRuleDraftInput = {
    operationId: crypto.randomUUID(), subjectVersionId: editor.subjectVersionId, name: editor.name,
    scopeKind: editor.scopeKind, scopeRefs: [...editor.scopeRefs], dimensions: editor.dimensions.map(item => ({ ...item })),
    businesses: [...editor.businesses], changeReason: editor.changeReason.trim() ? editor.changeReason : undefined
  }
  if (editor.ruleId && isRuleExpectedState(editor.expectedState)) {
    savePendingRuleOperation(key, { kind: 'edit', action: 'RULE_EDIT', ruleId: editor.ruleId,
      payload: { ...payload, expectedState: editor.expectedState } })
  } else {
    savePendingRuleOperation(key, { kind: 'create', action: 'RULE_CREATE', payload })
  }
  await resolveRuleOperation('submit')
}

function ruleOperationStorageKey() {
  if (!templateSessionCurrent()) return null
  return JSON.stringify(['auxiliary-rule-operation', window.localStorage.getItem('fms_login_instance'), tenantCode])
}

function isRuleExpectedState(value: unknown): value is string {
  return typeof value === 'string' && /^[0-9a-f]{64}$/.test(value)
}

function canSelectRuleForBatch(row: AuxiliaryRule) {
  return row.tenantCode === tenantCode && row.scopeKnown === true && Boolean(row.ruleDefinition && auxiliaryRuleId(row))
}

function sameRuleObservation(current: AuxiliaryRule | null | undefined, row: AuxiliaryRule, ruleId: string) {
  return current && auxiliaryRuleId(current) === ruleId && current.tenantCode === tenantCode && current.versionCode === row.versionCode
    && current.status === row.status && current.ruleName === row.ruleName && current.updatedAt === row.updatedAt
    && (row.sourceRuleRevision === undefined || row.sourceRuleRevision === current.sourceRuleRevision)
    && (!isRuleExpectedState(row.expectedState) || row.expectedState === current.expectedState)
}

function readPendingRuleOperation(key: string | null): PendingRuleOperation | null {
  if (!key) return null
  const current = key === pendingRuleStorageKey ? pendingRuleOperation.value : null
  try {
    const raw = window.sessionStorage.getItem(key)
    if (!raw) return current
    const saved = JSON.parse(raw) as PendingRuleOperation | null
    if (!saved?.payload
      || typeof saved.payload.operationId !== 'string' || !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(saved.payload.operationId)
      || ('reason' in saved.payload && saved.payload.reason !== undefined && typeof saved.payload.reason !== 'string')) return current
    if (saved.kind === 'create' || saved.kind === 'edit') {
      const { payload } = saved
      const knownDraft = typeof payload.subjectVersionId === 'string' && Boolean(payload.subjectVersionId)
        && typeof payload.name === 'string' && ruleScopeKinds.some(choice => choice.value === payload.scopeKind)
        && Array.isArray(payload.scopeRefs) && payload.scopeRefs.every(ref => typeof ref === 'string')
        && Array.isArray(payload.dimensions) && payload.dimensions.every(item => item && typeof item.dimTypeId === 'string'
          && typeof item.required === 'boolean' && typeof item.multiValue === 'boolean')
        && Array.isArray(payload.businesses) && payload.businesses.every(item => item === '期初' || item === '凭证')
        && (payload.changeReason === undefined || typeof payload.changeReason === 'string')
      if (knownDraft && (saved.kind === 'create' ? saved.action === 'RULE_CREATE'
        : saved.action === 'RULE_EDIT' && positiveAuxiliaryId(saved.ruleId) && isRuleExpectedState(saved.payload.expectedState))) return saved
      return current
    }
    if (saved.kind === 'copy') {
      const { targetYear, targetSubjectVersionId, items } = saved.payload
      if (saved.action === 'RULE_COPY' && Number.isInteger(targetYear) && targetYear > 1000 && targetYear <= 9999
        && typeof targetSubjectVersionId === 'string' && Boolean(targetSubjectVersionId)
        && Array.isArray(items) && items.length > 0
        && items.every(item => item && positiveAuxiliaryId(item.sourceRuleId) && isRuleExpectedState(item.sourceState)
          && typeof item.targetName === 'string' && Boolean(item.targetName.trim()))
        && new Set(items.map(item => item.sourceRuleId)).size === items.length) return saved
      return current
    }
    if (saved.kind === 'batch-status') {
      const { items, enabled, confirmedImpact } = saved.payload
      if (saved.action === 'RULE_STATUS' && typeof enabled === 'boolean'
        && (confirmedImpact === undefined || typeof confirmedImpact === 'boolean')
        && Array.isArray(items) && items.length > 0
        && items.every(item => item && positiveAuxiliaryId(item.ruleId) && isRuleExpectedState(item.expectedState))
        && new Set(items.map(item => item.ruleId)).size === items.length) return saved
      return current
    }
    if (!positiveAuxiliaryId(saved.ruleId) || !isRuleExpectedState(saved.payload.expectedState)) return current
    if (saved.action === 'RULE_DELETE' || (saved.action === 'RULE_STATUS' && typeof saved.payload.enabled === 'boolean'
      && (saved.payload.confirmedImpact === undefined || typeof saved.payload.confirmedImpact === 'boolean'))) return saved
  } catch {
    // 浏览器禁用会话存储时，沿用当前页面中的原请求。
  }
  return current
}

function savePendingRuleOperation(key: string, pending: PendingRuleOperation | null) {
  pendingRuleStorageKey = key
  pendingRuleOperation.value = pending
  try {
    if (pending) window.sessionStorage.setItem(key, JSON.stringify(pending))
    else window.sessionStorage.removeItem(key)
  } catch {
    // 当前页面仍可按原请求回查或重试。
  }
}

function showRuleConfirmation(message: string, label: string) {
  return new Promise<boolean>((resolve) => {
    const settle = (confirmed: boolean) => {
      if (cancelRuleConfirmation === cancel) cancelRuleConfirmation = null
      resolve(confirmed)
    }
    const cancel = () => {
      settle(false)
      ElMessageBox.close()
    }
    cancelRuleConfirmation = cancel
    void ElMessageBox.confirm(message, `${label}辅助核算规则`, {
      type: 'warning', confirmButtonText: label, cancelButtonText: '取消'
    }).then(() => settle(true), () => settle(false))
  })
}

async function confirmRuleOperation(row: AuxiliaryRule, action: 'RULE_STATUS' | 'RULE_DELETE') {
  const ruleId = auxiliaryRuleId(row)
  const key = ruleOperationStorageKey()
  if (!key || !ruleId || row.tenantCode !== tenantCode || row.scopeKnown === false || !canRunRuleOperation(action)
    || ruleOperationBlocked.value) return

  const generation = tenantQueryContext.generation
  const listRequest = ruleListRequest
  const isSameSession = () => templateSessionCurrent(generation) && key === ruleOperationStorageKey()
  const canConfirm = () => isSameSession() && listRequest === ruleListRequest && canRunRuleOperation(action)
  const enabled = row.status !== '启用'
  const label = action === 'RULE_DELETE' ? '删除' : enabled ? '启用' : '停用'
  preparingRuleOperation.value = { action, ruleId }
  try {
    const rule = await getAuxiliaryRule(tenantCode, ruleId)
    if (!canConfirm()) return
    if (!sameRuleObservation(rule, row, ruleId)) {
      ElMessage.warning('规则已变化，请刷新后重新确认。')
      await loadRules()
      return
    }
    const { expectedState } = rule
    if (rule.scopeKnown === false || !isRuleExpectedState(expectedState)) {
      ElMessage.warning(`当前规则前序无法核实，暂不能${label}。`)
      return
    }
    if (action === 'RULE_DELETE' || !enabled) {
      const message = action === 'RULE_DELETE'
        ? `确认删除本企业规则“${rule.ruleName}”？已启用规则需要先停用。删除后保留历史记录，当前规则无法撤销删除。`
        : `停用本企业规则“${rule.ruleName}”会影响后续期初和凭证录入，历史数据继续保留。`
      const confirmed = await showRuleConfirmation(message, label)
      if (!confirmed) return
    }
    if (!canConfirm()) return
    const payload = { operationId: crypto.randomUUID(), expectedState }
    savePendingRuleOperation(key, action === 'RULE_STATUS'
      ? { action, ruleId, payload: { ...payload, enabled, confirmedImpact: !enabled } }
      : { action, ruleId, payload })
    await resolveRuleOperation('submit')
  } catch (error) {
    if (canConfirm()) ElMessage.error(getApiErrorMessage(error, `${label}规则失败`))
  } finally {
    if (isSameSession()) preparingRuleOperation.value = null
  }
}

async function confirmRuleBatchStatus(enabled: boolean) {
  const key = ruleOperationStorageKey()
  const rows = [...selectedRules.value]
  if (!key || !rows.length || ruleOperationBlocked.value || !canRunRuleOperation('RULE_STATUS')
    || rows.some(row => !canSelectRuleForBatch(row))) return
  const ids = rows.map(row => auxiliaryRuleId(row))
  if (new Set(ids).size !== rows.length) return

  const generation = tenantQueryContext.generation
  const listRequest = ruleListRequest
  const isSameSession = () => templateSessionCurrent(generation) && key === ruleOperationStorageKey()
  const isCurrent = () => isSameSession() && listRequest === ruleListRequest && canRunRuleOperation('RULE_STATUS')
    && selectedRules.value.length === ids.length && selectedRules.value.every((row, index) => auxiliaryRuleId(row) === ids[index])
  const label = enabled ? '启用' : '停用'
  preparingRuleOperation.value = { action: 'RULE_STATUS' }
  try {
    const items: AuxiliaryRuleBatchStatusInput['items'] = []
    for (const row of rows) {
      const ruleId = auxiliaryRuleId(row)
      const detail = await getAuxiliaryRule(tenantCode, ruleId)
      if (!isCurrent()) return
      if (!sameRuleObservation(detail, row, ruleId)) {
        ElMessage.warning('所选规则已变化，请刷新后重新选择。')
        await loadRules()
        return
      }
      if (!canSelectRuleForBatch(detail) || !isRuleExpectedState(detail.expectedState)) {
        ElMessage.warning(`规则“${row.ruleName}”前序无法核实，暂不能批量${label}。`)
        return
      }
      items.push({ ruleId, expectedState: detail.expectedState })
    }
    const message = enabled ? `确认启用所选 ${items.length} 条规则？`
      : `确认停用所选 ${items.length} 条规则？这会影响后续期初和凭证录入，历史数据继续保留。`
    if (!await showRuleConfirmation(message, label) || !isCurrent()) return
    savePendingRuleOperation(key, { kind: 'batch-status', action: 'RULE_STATUS',
      payload: { operationId: crypto.randomUUID(), enabled, confirmedImpact: !enabled, items } })
    await resolveRuleOperation('submit')
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, `批量${label}规则失败`))
  } finally {
    if (isSameSession()) preparingRuleOperation.value = null
  }
}

type ResolvedRuleOperation = AuxiliaryRuleOperationOutcome<NonNullable<AuxiliaryRuleOperationOutcome['result']> |
  AuxiliaryRuleBatchStatusResult | AuxiliaryRuleCopyResult>

function matchesRuleBatchResult(result: AuxiliaryRuleBatchStatusResult, pending: AuxiliaryRuleBatchStatusInput,
  desired: string, committed: boolean) {
  const count = pending.items.length
  return completeRuleBatchResult(result, count)
    && result.items.every((item, index) => item?.rowNumber === index + 1 && item.id === pending.items[index].ruleId
      && item.status === desired && typeof item.changed === 'boolean' && isRuleExpectedState(item.expectedState))
    && result.items.some(item => item.changed) === committed
}

function completeRuleBatchResult(result: AuxiliaryRuleBatchStatusResult, count: number) {
  return result.inputCount === count && result.successCount === count && result.failedCount === 0 && result.unknownCount === 0
    && Array.isArray(result.items) && result.items.length === count
}

function matchesRuleCopyResult(result: AuxiliaryRuleBatchStatusResult | AuxiliaryRuleCopyResult, pending: AuxiliaryRuleCopyInput) {
  if (!completeRuleBatchResult(result, pending.items.length)) return false
  const sources = new Set(pending.items.map(item => item.sourceRuleId))
  const targets = new Set<string>()
  for (const [index, item] of result.items.entries()) {
    if (!item || !('sourceRuleId' in item) || item.sourceRuleId !== pending.items[index].sourceRuleId
      || item.rowNumber !== index + 1 || item.changed !== true || item.status !== '草稿' || !isRuleExpectedState(item.expectedState)
      || !positiveAuxiliaryId(item.id) || sources.has(item.id) || targets.has(item.id)) return false
    targets.add(item.id)
  }
  return true
}

async function resolveRuleOperation(mode: 'submit' | 'query' | 'retry') {
  const pending = pendingRuleOperation.value
  const key = ruleOperationStorageKey()
  if (!pending || !key || key !== pendingRuleStorageKey || resolvingRuleOperation.value || !canRunRuleOperation(pending.action)) return

  const generation = tenantQueryContext.generation
  const isSameSession = () => templateSessionCurrent(generation) && key === ruleOperationStorageKey()
  const isCurrent = () => isSameSession() && canRunRuleOperation(pending.action)
  const desired = pending.action === 'RULE_STATUS' && pending.payload.enabled ? '启用' : '停用'
  const label = pending.action === 'RULE_DELETE' ? '删除' : pending.kind === 'edit' ? '编辑'
    : pending.kind === 'create' ? '新增' : pending.kind === 'copy' ? '复制' : desired
  resolvingRuleOperation.value = mode
  ruleOperationMessage.value = ''
  try {
    let outcome: ResolvedRuleOperation | null
    if (mode === 'query') {
      outcome = await getAuxiliaryRuleOperationResult<NonNullable<ResolvedRuleOperation['result']>>(pending.payload.operationId, pending.action)
    } else if (pending.kind === 'batch-status') {
      outcome = await updateAuxiliaryRuleBatchStatus(pending.payload)
    } else if (pending.kind === 'create') {
      outcome = await createAuxiliaryRule(pending.payload)
    } else if (pending.kind === 'edit') {
      outcome = await editAuxiliaryRule(pending.ruleId, pending.payload)
    } else if (pending.kind === 'copy') {
      outcome = await copyAuxiliaryRules(pending.payload)
    } else if (pending.action === 'RULE_STATUS') {
      outcome = await updateAuxiliaryRuleStatus(pending.ruleId, pending.payload)
    } else {
      outcome = await deleteAuxiliaryRule(tenantCode, pending.ruleId, pending.payload)
    }
    if (!isCurrent()) return
    const result = outcome?.result
    const terminal = outcome?.status === 'COMMITTED' || outcome?.status === 'NO_CHANGE'
    const committed = outcome?.status === 'COMMITTED'
    let matchesResult = false
    if (pending.kind === 'batch-status') {
      matchesResult = Boolean(result && 'items' in result && matchesRuleBatchResult(result, pending.payload, desired, committed))
    } else if (pending.kind === 'copy') {
      matchesResult = Boolean(committed && result && 'items' in result && matchesRuleCopyResult(result, pending.payload))
    } else if (result && 'id' in result) {
      if (pending.kind === 'create') {
        matchesResult = Boolean(positiveAuxiliaryId(result.id) && committed && result.changed === true
          && result.status === '草稿' && isRuleExpectedState(result.expectedState))
      } else if (result.id === pending.ruleId) {
        if (pending.action === 'RULE_DELETE') matchesResult = committed
        else matchesResult = result.changed === committed && isRuleExpectedState(result.expectedState)
          && (pending.kind === 'edit' ? ['草稿', '待校验', '启用', '停用'].includes(result.status ?? '') : result.status === desired)
      }
    }
    const directDeletion = pending.action === 'RULE_DELETE' && mode !== 'query' && outcome === null
    if (!directDeletion && (!terminal || outcome?.operationId !== pending.payload.operationId || !matchesResult)) {
      ruleOperationMessage.value = `${label}结果待确认，请查询原结果或重试原请求。`
      return
    }
    savePendingRuleOperation(key, null)
    if (pending.kind === 'batch-status' && result && 'items' in result) {
      const changed = result.items.filter(item => item.changed).length
      ElMessage.success(`批量${label}完成，${changed} 条状态变更，${result.items.length - changed} 条状态未变。`)
      ruleTable.value?.clearSelection()
      selectedRules.value = []
    } else if (pending.kind === 'create' || pending.kind === 'edit') {
      ruleEditor.value = null
      ElMessage.success(outcome?.status === 'NO_CHANGE' ? '规则内容未变化' : `规则已${label}`)
    } else if (pending.kind === 'copy') {
      ruleCopy.value = null
      ruleTable.value?.clearSelection()
      selectedRules.value = []
      ruleYear.value = String(pending.payload.targetYear)
      ruleVersionCode.value = pending.payload.targetSubjectVersionId
      ElMessage.success(`已复制 ${pending.payload.items.length} 条规则为草稿。`)
    } else {
      ElMessage.success(outcome?.status === 'NO_CHANGE' ? `规则已处于${desired}状态` : `规则已${label}`)
    }
    await loadRules()
  } catch (error) {
    if (!isCurrent()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (mode === 'submit' && status !== undefined && [400, 401, 403, 404, 409, 422].includes(status)) {
      savePendingRuleOperation(key, null)
      ElMessage.error(getApiErrorMessage(error, `${label}规则失败`))
      if (status === 409 && isAxiosError(error) && error.response?.data?.code === 52033) await loadRules()
    } else {
      ruleOperationMessage.value = getApiErrorMessage(error, `${label}结果待确认，请查询原结果或重试原请求。`)
    }
  } finally {
    if (isSameSession()) resolvingRuleOperation.value = null
  }
}

</script>

<style scoped>
.hidden-file-input {
  display: none;
}

.dimension-select {
  width: 220px;
}

.rule-section {
  display: grid;
  gap: 12px;
  margin-bottom: 20px;
}

.rule-section h3 {
  margin: 0;
  font-size: 16px;
}

.rule-filter-select {
  width: 180px;
  max-width: 62vw;
}

.rule-impact-dialog {
  display: grid;
  gap: 16px;
}
.impact-filter-select {
  width: 150px;
  max-width: 62vw;
}
</style>
