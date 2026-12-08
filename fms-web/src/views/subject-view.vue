<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>会计科目</h2>
        <p>维护企业年度科目版本、科目层级、启停状态和引用保护。</p>
      </div>
      <div class="header-actions">
        <span>会计年度</span>
        <el-input-number :model-value="currentYear" :min="1" :max="9999" :precision="0"
          :disabled="yearChangeBlocked" aria-label="会计年度" @change="changeYear" />
        <el-button v-if="canViewVersions() || canManageEnterpriseVersions() || canManageSystemPresets()" @click="openVersionOverview">
          {{ subjectYearVersionMissing && !canManageEnterpriseVersions() ? '查看科目版本' : '科目版本管理' }}
        </el-button>
        <el-dropdown v-if="!isSystemTenant && hasCurrentVersionIdentity('subject:export')"
          @command="handleTemplateCommand">
          <el-button :loading="Boolean(downloadingTemplate)">模板下载</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="excel">Excel 模板</el-dropdown-item>
              <el-dropdown-item command="csv">CSV 模板</el-dropdown-item>
              <el-dropdown-item command="csv-guide">CSV 字段说明</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button v-if="!isSystemTenant && !subjectYearVersionMissing && currentVersion?.lifecycleStatus !== 'ARCHIVED'
          && hasCurrentVersionIdentity('subject:import')" :loading="importingCsv" @click="openImportDialog">导入</el-button>
        <el-dropdown v-if="!isSystemTenant && hasCurrentVersionIdentity('subject:export')" @command="handleExportCommand">
          <el-button :loading="Boolean(exportingFormat)">导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="excel">Excel</el-dropdown-item>
              <el-dropdown-item command="csv">CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button v-if="canMaintainSubject('status')" :disabled="!selectedSubjects.some(row => !row.enabled) || actionPending"
          :loading="batchStatusChanging" @click="confirmBatchStatusChange(true)">批量启用</el-button>
        <el-button v-if="canMaintainSubject('status')" :disabled="!selectedSubjects.some(row => row.enabled) || actionPending"
          :loading="batchStatusChanging" @click="confirmBatchStatusChange(false)">批量停用</el-button>
        <el-button v-if="canMaintainSubject('create')" :disabled="!subjectTree || loading" type="primary" @click="openRootDialog">新增科目</el-button>
        <el-button v-if="canMaintainPresetDraft()" :disabled="savingPresetDraft" type="primary" @click="openPresetDraft('create')">新增预置科目</el-button>
      </div>
    </div>

    <input ref="csvInputRef" class="hidden-file-input" type="file" accept=".csv,.xlsx,text/csv,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" @change="handleCsvImport" />

    <el-alert v-if="apiError" class="page-alert" type="error" show-icon :closable="false" :title="apiError" />
    <el-alert v-else-if="subjectYearVersionMissing" class="page-alert" type="info" show-icon :closable="false"
      :title="`${currentYear} 年度尚无启用的科目版本`"
      :description="canManageEnterpriseVersions() ? '请在科目版本管理中维护本年度版本。' : '请联系有科目版本管理权限的成员维护本年度版本。'" />

    <el-row :gutter="12">
      <el-col :span="8">
        <el-card shadow="never">
          <template #header>科目总数</template>
          <strong class="metric">{{ subjectTree ? flattenedRows.length : '-' }}</strong>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card shadow="never">
          <template #header>{{ isSystemTenant ? '正在查看的预置版本' : '正在查看的科目版本' }}</template>
          <strong class="version-text">{{ selectedVersionCode || '-' }}</strong>
          <el-tag v-if="currentVersion?.lifecycleStatus === 'ARCHIVED'" type="info">已归档</el-tag>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card shadow="never">
          <template #header>末级科目</template>
          <strong class="metric">{{ subjectTree ? leafCount : '-' }}</strong>
        </el-card>
      </el-col>
    </el-row>

    <el-form class="filter-bar" :inline="true" :model="filters">
      <el-form-item label="关键词">
        <el-input v-model.trim="filters.keyword" clearable placeholder="科目编码或名称" />
      </el-form-item>
      <el-form-item label="科目类别">
        <el-select v-model="filters.category" class="status-select">
          <el-option label="全部" value="all" />
          <el-option v-for="item in categories" :key="item" :label="item" :value="item" />
        </el-select>
      </el-form-item>
      <el-form-item label="级次">
        <el-select v-model="filters.level" class="status-select">
          <el-option label="全部" value="all" />
          <el-option label="一级" value="1" />
          <el-option label="二级" value="2" />
          <el-option label="三级" value="3" />
          <el-option label="四级" value="4" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.status" class="status-select">
          <el-option label="全部" value="all" />
          <el-option label="启用" value="enabled" />
          <el-option label="停用" value="disabled" />
        </el-select>
      </el-form-item>
      <el-form-item label="来源">
        <el-select v-model="filters.source" class="status-select">
          <el-option label="全部" value="all" />
          <el-option label="系统预置" value="系统预置" />
          <el-option label="手工新增" value="手工新增" />
          <el-option label="导入生成" value="导入生成" />
        </el-select>
      </el-form-item>
      <el-form-item label="是否末级">
        <el-select v-model="filters.leaf" class="status-select">
          <el-option label="全部" value="all" />
          <el-option label="末级" value="yes" />
          <el-option label="非末级" value="no" />
        </el-select>
      </el-form-item>
      <el-form-item label="辅助核算规则">
        <el-select v-model="filters.auxiliaryRule" class="status-select">
          <el-option label="全部" value="all" />
          <el-option label="已配置" value="yes" />
          <el-option label="未配置" value="no" />
        </el-select>
      </el-form-item>
      <el-form-item><el-checkbox v-model="filters.showParents">显示父级链</el-checkbox></el-form-item>
      <el-form-item>
        <el-button @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <el-alert v-if="auxiliaryFilterHasUnknown" type="info" :closable="false" show-icon
      title="部分科目的辅助规则暂不可核实，筛选结果仅包含已核实的科目。" />

    <el-table
      ref="subjectTableRef"
      v-loading="loading"
      :data="filteredSubjects"
      border
      row-key="subjectCode"
      :tree-props="{ children: 'children' }"
      :expand-row-keys="matchedParentCodes"
      empty-text="暂无会计科目"
      @selection-change="handleSelectionChange"
    >
      <el-table-column v-if="canMaintainSubject('status')" type="selection" width="48" :selectable="canSelectRow" />
      <el-table-column prop="subjectCode" label="科目编码" width="130" />
      <el-table-column label="科目名称" min-width="180">
        <template #default="{ row }">
          {{ row.subjectName }}
          <el-tag v-if="row.contextOnly" size="small" type="info">父级</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="category" label="科目类别" width="110" />
      <el-table-column prop="levelText" label="级次" width="90" />
      <el-table-column prop="direction" label="借贷方向" width="100" />
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="row.enabled ? 'success' : 'danger'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="source" label="科目来源" width="120" />
      <el-table-column label="是否末级" width="100">
        <template #default="{ row }">{{ row.leaf ? '是' : '否' }}</template>
      </el-table-column>
      <el-table-column prop="auxiliaryRuleText" label="辅助核算规则" width="140" />
      <el-table-column prop="versionCode" label="版本号" width="160" />
      <el-table-column label="备注" min-width="120">
        <template #default="{ row }">{{ row.remark || '-' }}</template>
      </el-table-column>
      <el-table-column v-if="canMaintainPresetDraft()" label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <div v-if="!row.contextOnly" class="row-actions">
            <el-button size="small" :disabled="savingPresetDraft" @click="openPresetDraft('edit', row)">编辑</el-button>
            <el-button v-if="row.enabled && row.level < 4" size="small" :disabled="savingPresetDraft" @click="openPresetDraft('create', row)">新增下级</el-button>
            <el-button v-if="row.enabled" size="small" :disabled="savingPresetDraft" @click="openPresetDraft('disable', row)">停用</el-button>
          </div>
        </template>
      </el-table-column>
      <el-table-column v-if="!isSystemTenant" label="操作" width="360" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" @click="openDetail(row)">详情</el-button>
            <el-tooltip v-if="canMaintainSubject('edit') && !row.contextOnly" :content="subjectActionDisabledReason(row, 'edit')" placement="top" :disabled="!subjectActionDisabledReason(row, 'edit')">
              <span>
                <el-button size="small" :disabled="!!subjectActionDisabledReason(row, 'edit')" @click="openEditDialog(row)">编辑</el-button>
              </span>
            </el-tooltip>
            <el-tooltip v-if="canMaintainSubject('create') && !row.contextOnly && row.level < 4" :content="subjectActionDisabledReason(row, 'child')" placement="top" :disabled="!subjectActionDisabledReason(row, 'child')">
              <span>
                <el-button size="small" :disabled="!!subjectActionDisabledReason(row, 'child')" @click="openChildDialog(row)">新增下级</el-button>
              </span>
            </el-tooltip>
            <el-tooltip v-if="canMaintainSubject('status') && !row.contextOnly" :content="subjectActionDisabledReason(row, 'status')" placement="top" :disabled="!subjectActionDisabledReason(row, 'status')">
              <span>
                <el-button size="small" :disabled="actionPending || !!subjectActionDisabledReason(row, 'status')" :loading="statusChangingCode === row.subjectCode" @click="confirmStatusChange(row)">
                  {{ row.enabled ? '停用' : '启用' }}
                </el-button>
              </span>
            </el-tooltip>
            <el-button v-if="hasStoredPermission('subject:reference')" size="small" :loading="referenceCheckingCode === row.subjectCode" @click="showReference(row)">
              引用检查
            </el-button>
            <el-button v-if="canViewVersions()" size="small" :loading="versionLoadingCode === row.subjectCode" @click="showVersion(row)">查看版本</el-button>
            <el-tooltip v-if="canMaintainSubject('delete') && !row.contextOnly" :content="subjectActionDisabledReason(row, 'delete')" placement="top" :disabled="!subjectActionDisabledReason(row, 'delete')">
              <span>
                <el-button size="small" type="danger" :disabled="actionPending || !!subjectActionDisabledReason(row, 'delete')"
                  :loading="deletingSubjectCode === row.subjectCode" @click="confirmDelete(row)">删除</el-button>
              </span>
            </el-tooltip>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="detailVisible" title="科目详情" width="640px">
      <el-descriptions v-if="selectedSubject" :column="2" border>
        <el-descriptions-item label="科目编码">{{ selectedSubject.subjectCode }}</el-descriptions-item>
        <el-descriptions-item label="科目名称">{{ selectedSubject.subjectName }}</el-descriptions-item>
        <el-descriptions-item label="科目类别">{{ selectedSubject.category }}</el-descriptions-item>
        <el-descriptions-item label="级次">{{ selectedSubject.levelText }}</el-descriptions-item>
        <el-descriptions-item label="借贷方向">{{ selectedSubject.direction }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ selectedSubject.enabled ? '启用' : '停用' }}</el-descriptions-item>
        <el-descriptions-item label="科目来源">{{ selectedSubject.source }}</el-descriptions-item>
        <el-descriptions-item label="是否末级">{{ selectedSubject.leaf ? '是' : '否' }}</el-descriptions-item>
        <el-descriptions-item label="辅助核算规则">{{ selectedSubject.auxiliaryRuleText }}</el-descriptions-item>
        <el-descriptions-item label="版本号">{{ selectedSubject.versionCode }}</el-descriptions-item>
        <el-descriptions-item label="来源模板">{{ selectedSubject.sourceTemplateCode || '-' }}</el-descriptions-item>
        <el-descriptions-item label="来源版本">{{ selectedSubject.sourceTemplateVersion || '-' }}</el-descriptions-item>
        <el-descriptions-item label="生成时间">{{ displayGeneratedAt(selectedSubject.generatedAtUtc) }}</el-descriptions-item>
        <el-descriptions-item label="生成主体编号">{{ selectedSubject.generatedByUserId || '-' }}</el-descriptions-item>
        <el-descriptions-item label="年度关系">{{ subjectTree?.versionRelation?.status || '未取得' }}</el-descriptions-item>
        <el-descriptions-item label="适用年度">{{ subjectTree?.versionRelation?.effectiveYears || '-' }}</el-descriptions-item>
        <el-descriptions-item label="引用检查" :span="2">{{ detailReferenceText }}</el-descriptions-item>
        <el-descriptions-item label="备注">{{ selectedSubject.remark || '-' }}</el-descriptions-item>
      </el-descriptions>
      <template #footer>
        <el-button v-if="!isSystemTenant && selectedSubject && canViewVersions()"
          :loading="versionLoadingCode === selectedSubject.subjectCode"
          @click="showVersion(selectedSubject, true)">查看变更记录</el-button>
        <el-button @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editDialogVisible" title="编辑科目" width="560px">
      <el-form :model="editForm" label-width="110px">
        <el-form-item label="科目编码">
          <el-input :model-value="selectedSubject?.subjectCode || '-'" disabled />
        </el-form-item>
        <el-form-item label="科目类别">
          <el-input :model-value="selectedSubject?.category || '-'" disabled />
        </el-form-item>
        <el-form-item label="借贷方向">
          <el-input :model-value="selectedSubject?.direction || '-'" disabled />
        </el-form-item>
        <el-form-item label="科目名称" required>
          <el-input v-model.trim="editForm.subjectName" placeholder="请输入科目名称" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model.trim="editForm.remark" type="textarea" placeholder="请输入科目用途说明" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingEdit" @click="submitEdit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="rootDialogVisible" title="新增科目" width="560px">
      <el-form :model="rootForm" label-width="110px">
        <el-alert
          class="dialog-alert"
          type="info"
          show-icon
          :closable="false"
          :title="`新增科目将进入当前科目版本：${selectedVersionCode || subjectTree?.versionCode || '-'}`"
        />
        <el-form-item label="上级科目">
          <el-tree-select v-model="rootForm.parentCode" :data="parentOptions" clearable filterable check-strictly
            placeholder="未选择时新增一级科目" />
        </el-form-item>
        <el-form-item label="科目编码预览">
          <el-input :model-value="rootCodePreview || '暂无可用编码'" readonly />
          <small>保存时系统按当前可用编码重新分配。</small>
        </el-form-item>
        <el-form-item label="科目名称" required>
          <el-input v-model.trim="rootForm.subjectName" placeholder="请输入科目名称" />
        </el-form-item>
        <el-form-item label="科目类别" required>
          <el-input v-if="rootParent" :model-value="rootParent.category" readonly />
          <el-select v-else v-model="rootForm.category" placeholder="请选择科目类别">
            <el-option v-for="item in categories" :key="item" :label="item" :value="item" />
          </el-select>
        </el-form-item>
        <el-form-item label="借贷方向" required>
          <el-input v-if="rootParent" :model-value="rootParent.direction" readonly />
          <el-radio-group v-else v-model="rootForm.direction">
            <el-radio value="借">借</el-radio>
            <el-radio value="贷">贷</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="初始状态">
          <el-radio-group v-model="rootForm.enabled">
            <el-radio :value="true">启用</el-radio><el-radio :value="false">停用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model.trim="rootForm.remark" type="textarea" placeholder="请输入科目用途说明" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="rootDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingRoot" :disabled="!rootCodePreview" @click="submitRoot">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="importDialogVisible" title="导入科目" width="760px">
      <el-alert
        class="dialog-alert"
        type="info"
        show-icon
        :closable="false"
        title="字段示例：上级科目编码,科目名称,科目类别,借贷方向,状态,备注。科目编码由系统自动生成，不需要导入。"
      />
      <div class="button-row">
        <el-button :loading="importingCsv" :disabled="importTargetArchived || Boolean(importCommand)" @click="openCsvImport">选择 Excel / CSV 文件</el-button>
      </div>
      <template v-if="importCommand">
        <p role="status">{{ importCommand.year }} 年度 {{ importCommand.version }}，导入请求 {{ importCommand.requestKey }}。</p>
        <p v-if="!importCommand.file">继续导入需要重新提供原文件或原粘贴内容。</p>
        <div class="button-row">
          <el-button :loading="importingCsv" @click="runSubjectImport(importCommand, false)">查询原批次</el-button>
          <el-button v-if="!importCommand.file" :disabled="importTargetArchived || importingCsv" @click="openCsvImport">选择原文件</el-button>
          <el-button type="primary" :loading="importingCsv" :disabled="importTargetArchived || !importCommand.file" @click="runSubjectImport(importCommand, true)">继续原导入</el-button>
        </div>
      </template>
      <el-input
        v-model="pasteImportText"
        type="textarea"
        :rows="8"
        :disabled="importTargetArchived || importingCsv || Boolean(importCommand && (importCommand.file || importCommand.format !== 'csv'))"
        placeholder="可直接粘贴 CSV 内容，例如：&#10;上级科目编码,科目名称,科目类别,借贷方向,状态,备注&#10;1002,建设银行,资产,借,启用,银行存款下级科目"
      />
      <section v-if="importResult">
        <p v-if="importResult.status === 'PROCESSING'">批次 {{ importResult.batchId }} 尚未完成。以下为已确认的行结果。</p>
        <p v-else-if="importResult.status === 'FAILED'">{{ importResult.failureReason || '导入批次已终止' }}</p>
        <p role="status">成功 {{ importResult.successCount }} 行，失败 {{ importResult.failureCount }} 行。</p>
        <template v-if="importResult.errors.length">
          <p v-if="importResult.status === 'COMPLETED_WITH_ERRORS' && importResult.successCount">已提交成功的科目。请只修正失败行后再导入。</p>
          <div class="button-row">
            <el-button @click="copyImportErrors">复制错误明细</el-button>
            <el-button @click="downloadImportErrors">下载错误明细</el-button>
          </div>
          <el-table :data="importResult.errors" max-height="300" border>
            <el-table-column prop="rowNumber" label="行号" width="90" />
            <el-table-column prop="message" label="失败原因" />
          </el-table>
        </template>
      </section>
      <template #footer>
        <el-button @click="importDialogVisible = false">关闭</el-button>
        <el-button type="primary" :loading="importingCsv"
          :disabled="importTargetArchived || !pasteImportText.trim() || Boolean(importCommand && (importCommand.file || importCommand.format !== 'csv'))"
          @click="submitPasteImport">{{ importCommand ? '以原粘贴内容继续' : '导入粘贴内容' }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="versionOverviewVisible" :title="`${currentYear} 年度科目版本`" width="960px">
      <el-alert
        class="dialog-alert"
        type="info"
        show-icon
        :closable="false"
        :title="isSystemTenant ? '已发布版本可用于企业初始化；如需调整，请复制生成新版本后发布。取消发布不会影响已使用该版本的企业。' : '启用年度版本前，先查看各模块的影响和处理提示。'"
      />
      <div class="dialog-toolbar">
        <span>会计年度</span>
        <el-input-number :model-value="currentYear" :min="1" :max="9999" :precision="0"
          :disabled="yearChangeBlocked" aria-label="版本会计年度" @change="changeYear" />
        <el-button v-if="canManageEnterpriseVersions()" type="primary" @click="openVersionCreateDialog">创建新版本</el-button>
      </div>
      <template v-if="canManageSystemPresets()">
        <div class="dialog-toolbar">
          <el-button :loading="fixedDefinitionsLoading" :disabled="savingVersion" @click="loadFixedDefinitions">
            发布固定科目版本
          </el-button>
          <el-button v-for="definition in fixedDefinitions ?? []" :key="definition.versionCode"
            :disabled="savingVersion || fixedDefinitionsLoading" @click="confirmPublishFixedDefinition(definition)">
            {{ fixedDefinitionLabel(definition) }}
          </el-button>
        </div>
        <el-alert v-if="fixedDefinitionsError" type="error" :closable="false" :title="fixedDefinitionsError" />
        <p v-else-if="fixedDefinitions?.length === 0 && !fixedDefinitionsLoading">该年度没有随版登记的固定科目版本。</p>
      </template>
      <el-alert v-if="versionReadError" type="error" :closable="false" :title="versionReadError" />
      <p v-if="!isSystemTenant && canViewVersions() && !versionsLoading && !versionReadError
        && !subjectVersions.some(row => row.status === '启用')">该年度尚无启用版本。</p>
      <el-alert v-if="!canViewVersions()" type="info" :closable="false" title="暂无科目版本查看权限。" />
      <h3 v-if="!isSystemTenant && canViewVersions()" class="dialog-section-title">企业科目版本</h3>
      <el-table v-if="!isSystemTenant && canViewVersions()" v-loading="versionsLoading" :data="subjectVersions" border>
        <el-table-column prop="versionCode" label="版本号" min-width="180" />
        <el-table-column prop="status" label="年度状态" width="90" />
        <el-table-column label="版本状态" width="90">
          <template #default="{ row }">{{ versionLifecycleLabel(row.lifecycleStatus) }}</template>
        </el-table-column>
        <el-table-column prop="effectiveYears" label="适用年度" width="120" />
        <el-table-column prop="subjectCount" label="科目数" width="90" />
        <el-table-column label="操作" width="330" fixed="right">
          <template #default="{ row }">
            <div class="row-actions version-row-actions">
            <el-button v-if="row.versionCode === selectedVersionCode" size="small" disabled>已选择</el-button>
            <el-button v-else size="small" @click="selectVersion(row)">{{ row.lifecycleStatus === 'ARCHIVED' ? '查看科目' : '选择' }}</el-button>
            <el-button size="small" @click="showVersionDetail(row)">详情</el-button>
            <template v-if="canManageEnterpriseVersions() && isVersionObject(row, tenantCode) && row.lifecycleStatus !== 'ARCHIVED'">
              <el-tooltip :content="row.status === '启用' ? '正在使用中的版本只能维护科目，不能修改版本年度。' : ''" placement="top" :disabled="row.status !== '启用'">
                <span><el-button size="small" :disabled="row.status === '启用'" @click="showVersionEditRule(row)">编辑</el-button></span>
              </el-tooltip>
              <el-tooltip :content="row.status === '启用' ? '当前年度启用版本不能删除。' : ''" placement="top" :disabled="row.status !== '启用'">
                <span><el-button size="small" type="danger" :disabled="row.status === '启用'" @click="showVersionDeleteRule(row)">删除</el-button></span>
              </el-tooltip>
              <el-button v-if="row.lifecycleStatus === 'DRAFT' || row.lifecycleStatus === 'ACTIVE'" size="small"
                @click="openPresetSupplement(row)">从预置补齐</el-button>
              <el-tooltip content="当前来源科目版本状态不允许复制。" :disabled="isCopyableEnterpriseVersion(row)">
                <span><el-button size="small" :disabled="!isCopyableEnterpriseVersion(row)" @click="openVersionCopyDialog(row)">复制新建</el-button></span>
              </el-tooltip>
              <el-tooltip v-if="row.status !== '启用'" content="版本状态未确认，不能启用。" :disabled="canEnableVersion(row)">
                <span><el-button size="small" type="primary" :disabled="!canEnableVersion(row)" @click="confirmEnableVersion(row)">启用</el-button></span>
              </el-tooltip>
              <el-button v-else size="small" @click="confirmDisableVersion(row)">停用</el-button>
            </template>
            <el-button v-if="canArchiveVersion(row)" size="small" type="danger"
              :disabled="savingVersion" @click="confirmArchiveVersion(row)">归档</el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
      <h3 v-if="canViewVersions()" class="dialog-section-title">系统预置科目版本</h3>
      <el-table v-if="canViewVersions()" v-loading="versionsLoading" :data="systemPresetVersions" border>
        <el-table-column prop="versionCode" label="预置版本号" min-width="190" />
        <el-table-column prop="status" label="状态" width="90" />
        <el-table-column prop="effectiveYears" label="适用年度" width="120" />
        <el-table-column prop="subjectCount" label="科目数" width="90" />
        <el-table-column prop="boundaryNote" label="说明" min-width="260" />
        <el-table-column label="操作" width="280" fixed="right">
          <template #default="{ row }">
            <div class="row-actions preset-version-row-actions">
            <el-button size="small" @click="showVersionDetail(row)">详情</el-button>
            <el-button v-if="isSystemTenant" size="small" @click="selectVersion(row)">查看科目</el-button>
            <el-tooltip v-if="(canManageSystemPresets() || canManageEnterpriseVersions()) && isVersionObject(row, 'SYSTEM')" content="仅已发布的系统预置版本可复制为企业版本。" :disabled="isSystemTenant || row.status === '已发布'">
              <span><el-button size="small" type="primary" :disabled="!isSystemTenant && row.status !== '已发布'" @click="openSystemPresetCopyDialog(row)">
                {{ isSystemTenant ? '复制新建' : '复制为企业版本' }}
              </el-button></span>
            </el-tooltip>
            <el-button v-if="canManageSystemPresets() && isVersionObject(row, 'SYSTEM') && row.status !== '已发布'" size="small" type="primary" @click="confirmPublishSystemPreset(row)">发布</el-button>
            <el-button v-if="canManageSystemPresets() && isVersionObject(row, 'SYSTEM') && row.status === '已发布'" size="small" @click="confirmCancelPublishSystemPreset(row)">取消发布</el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button type="primary" @click="versionOverviewVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="presetDraftVisible" :title="presetDraftTitle" width="min(560px, 94vw)"
      :close-on-click-modal="!savingPresetDraft" :close-on-press-escape="!savingPresetDraft">
      <template v-if="presetDraftCommand">
        <p>{{ presetDraftCommand.year }} 年度 · {{ presetDraftCommand.version }}</p>
        <p v-if="presetDraftCommand.subject">
          {{ presetDraftCommand.action === 'create' ? '上级科目' : '目标科目' }}
          {{ presetDraftCommand.subject.subjectCode }} {{ presetDraftCommand.subject.subjectName }}
        </p>
        <el-alert v-if="presetDraftCommand.action === 'disable'" type="warning" :closable="false" show-icon
          title="停用仅影响这份草稿中的当前科目。若有启用中的下级，请先处理下级。" />
        <el-form label-width="100px" :disabled="savingPresetDraft">
          <template v-if="presetDraftCommand.action !== 'disable'">
            <el-form-item label="科目名称" required>
              <el-input v-model="presetDraftForm.subjectName" maxlength="128" />
            </el-form-item>
            <template v-if="presetDraftCommand.action === 'create'">
              <el-form-item label="科目类别" required>
                <el-select v-model="presetDraftForm.category" :disabled="!!presetDraftCommand.subject">
                  <el-option v-for="category in categories" :key="category" :label="category" :value="category" />
                </el-select>
              </el-form-item>
              <el-form-item label="借贷方向" required>
                <el-select v-model="presetDraftForm.direction">
                  <el-option label="借" value="借" /><el-option label="贷" value="贷" />
                </el-select>
              </el-form-item>
            </template>
            <el-form-item label="备注">
              <el-input v-model="presetDraftForm.remark" type="textarea" maxlength="512" />
            </el-form-item>
          </template>
          <el-form-item label="变更原因" required>
            <el-input v-model="presetDraftForm.changeReason" type="textarea" maxlength="1024" />
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button :disabled="savingPresetDraft" @click="presetDraftVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!canMaintainPresetDraft()" :loading="savingPresetDraft" @click="savePresetDraft">
          {{ presetDraftCommand?.action === 'disable' ? '确认停用' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <SubjectPresetSupplement v-if="supplementTarget" :target="supplementTarget" :tenant="tenantCode"
      :sources="systemPresetVersions.filter(row => isVersionObject(row, 'SYSTEM') && row.status === '已发布').map(row => row.versionCode)"
      :is-current="supplementIsCurrent" :can-enable="() => hasCurrentVersionIdentity('subject:status')"
      @close="supplementTarget = null" @applied="refreshSupplementTarget" />

    <el-dialog v-model="versionCreateVisible" :title="versionCopySource ? '复制新建科目版本' : '创建科目版本'" width="560px">
      <el-alert
        class="dialog-alert"
        type="warning"
        show-icon
        :closable="false"
        :title="versionCopySource ? `将基于 ${versionCopySource.versionCode} 复制科目结构。` : '创建空版本不会自动复制科目；如需基于旧版本修改，请在旧版本操作栏点击复制新建。'"
      />
      <el-form :model="versionForm" label-width="110px">
        <el-form-item label="版本号" required>
          <el-input v-model.trim="versionForm.versionCode" :placeholder="isSystemTenant ? `SYS-SMALL-${currentYear}-v2` : `${tenantCode}-${currentYear}-v2`" />
        </el-form-item>
        <el-form-item label="自动续用">
          <el-switch v-model="versionForm.autoReuse" active-text="是" inactive-text="否" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="versionCreateVisible = false">取消</el-button>
        <el-button v-if="versionCopySourceType === 'system-admin' ? canManageSystemPresets() : canManageEnterpriseVersions()" type="primary" :loading="savingVersion" @click="submitVersionCreate">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="versionEditVisible" title="编辑科目版本" width="520px">
      <el-alert
        class="dialog-alert"
        type="info"
        show-icon
        :closable="false"
        title="仅未启用且无业务引用的草稿版本可编辑。系统预置版本不可在企业侧直接编辑。"
      />
      <el-form :model="versionEditForm" label-width="110px">
        <el-form-item label="版本号">
          <el-input :model-value="versionEditTarget?.versionCode || '-'" disabled />
        </el-form-item>
        <el-form-item label="适用年度">
          <el-select v-model="versionEditForm.effectiveYear" class="form-control" placeholder="请选择适用年度">
            <el-option v-for="year in yearOptions" :key="year" :label="`${year} 年`" :value="String(year)" />
          </el-select>
        </el-form-item>
        <el-form-item label="自动续用">
          <el-switch v-model="versionEditForm.autoReuse" active-text="是" inactive-text="否" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="versionEditVisible = false">取消</el-button>
        <el-button v-if="canManageEnterpriseVersions()" type="primary" :loading="savingVersion" @click="submitVersionEdit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="childDialogVisible" title="新增下级科目" width="520px">
      <el-form :model="childForm" label-width="110px">
        <el-form-item label="上级科目">
          <el-input :model-value="selectedSubject ? `${selectedSubject.subjectCode} ${selectedSubject.subjectName}` : '-'" disabled />
        </el-form-item>
        <el-form-item label="科目名称" required>
          <el-input v-model.trim="childForm.subjectName" placeholder="请输入科目名称" />
        </el-form-item>
        <el-form-item label="初始状态">
          <el-radio-group v-model="childForm.enabled">
            <el-radio :value="true">启用</el-radio><el-radio :value="false">停用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model.trim="childForm.remark" type="textarea" placeholder="请输入科目用途说明" />
        </el-form-item>
        <el-form-item label="科目编码预览">
          <el-input :model-value="childCodePreview || '暂无可用编码'" readonly />
          <small>保存时系统按当前可用编码重新分配。</small>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="childDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingChild" :disabled="!childCodePreview" @click="submitChild">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="referenceDialogVisible" title="引用检查" width="760px">
      <div v-if="referenceResult" class="reference-dialog">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="科目编码">{{ referenceResult.subjectCode }}</el-descriptions-item>
          <el-descriptions-item label="科目名称">{{ referenceResult.subjectName }}</el-descriptions-item>
          <el-descriptions-item label="检查结论" :span="2">{{ referenceResult.conclusion }}</el-descriptions-item>
        </el-descriptions>
        <el-table
          v-if="referenceResult.references.length"
          class="reference-table"
          :data="referenceResult.references"
          border
        >
          <el-table-column prop="moduleName" label="影响模块" width="120" />
          <el-table-column prop="referenceType" label="引用类型" width="130" />
          <el-table-column prop="status" label="处理状态" width="110" />
          <el-table-column prop="impact" label="影响范围" min-width="220" />
          <el-table-column prop="handlingSuggestion" label="处理建议" min-width="220" />
        </el-table>
        <el-empty v-else description="暂无引用" />
      </div>
      <template #footer>
        <el-button type="primary" @click="referenceDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="versionDialogVisible" title="科目版本" width="980px">
      <div v-if="selectedSubject" class="version-dialog">
        <el-descriptions :column="3" border>
          <el-descriptions-item label="科目编码">{{ selectedSubject.subjectCode }}</el-descriptions-item>
          <el-descriptions-item label="科目名称">{{ selectedSubject.subjectName }}</el-descriptions-item>
          <el-descriptions-item label="当前版本">{{ selectedSubject.versionCode }}</el-descriptions-item>
        </el-descriptions>

        <section>
          <h3>年度版本</h3>
          <el-table :data="subjectVersions" border>
            <el-table-column prop="versionCode" label="版本号" width="180" />
            <el-table-column prop="status" label="年度状态" width="90" />
            <el-table-column label="版本状态" width="90">
              <template #default="{ row }">{{ versionLifecycleLabel(row.lifecycleStatus) }}</template>
            </el-table-column>
            <el-table-column prop="effectiveYears" label="适用年度" width="110" />
            <el-table-column label="自动续用" width="100">
              <template #default="{ row }">{{ row.autoReuse ? '是' : '否' }}</template>
            </el-table-column>
            <el-table-column prop="subjectCount" label="科目数" width="90" />
            <el-table-column prop="latestChangeAt" label="最近变更时间" min-width="170" />
          </el-table>
        </section>

        <section>
          <h3>变更记录</h3>
          <el-table :data="subjectChanges" border>
            <el-table-column prop="effectiveAt" label="生效时间" width="170" />
            <el-table-column prop="changeType" label="变更类型" width="120" />
            <el-table-column prop="changeSummary" label="变更摘要" min-width="220" />
            <el-table-column prop="subjectCode" label="科目编码" width="110" />
            <el-table-column prop="subjectName" label="科目名称" width="150" />
            <el-table-column prop="category" label="类别" width="80" />
            <el-table-column label="级次" width="70">
              <template #default="{ row }">{{ levelName(row.level) }}</template>
            </el-table-column>
            <el-table-column label="末级" width="70">
              <template #default="{ row }">{{ row.leaf ? '是' : '否' }}</template>
            </el-table-column>
            <el-table-column prop="status" label="状态" width="80" />
            <el-table-column prop="direction" label="方向" width="70" />
            <el-table-column prop="auxiliaryRule" label="辅助核算规则" width="130" />
            <el-table-column prop="operator" label="操作人" width="100" />
            <el-table-column prop="changeReason" label="变更原因" min-width="140" />
          </el-table>
          <el-empty v-if="!subjectChanges.length" description="暂无变更记录" />
        </section>
      </div>
      <template #footer>
        <el-button type="primary" @click="versionDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, h, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import SubjectPresetSupplement from '../components/subject-preset-supplement.vue'
import { useRouter } from 'vue-router'
import { isAxiosError } from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  archiveAccountingSubjectVersion,
  cancelPublishSystemPresetSubjectVersion,
  changeSystemPresetSubject,
  copyAccountingSubjectVersion,
  getAccountingSubjectCopySource,
  getSystemPresetSubjectCopySource,
  copySystemPresetDraftVersion,
  copySystemPresetSubjectVersion,
  createAccountingSubjectChild,
  createAccountingSubjectRoot,
  createAccountingSubjectVersion,
  checkAccountingSubjectReferences,
  precheckAccountingSubjectDeletion,
  deleteAccountingSubject,
  deleteAccountingSubjectVersion,
  disableAccountingSubjectVersion,
  downloadAccountingSubjectTemplate,
  enableAccountingSubjectVersion,
  precheckAccountingSubjectVersion,
  exportAccountingSubjects,
  getSystemPresetSubjectTree,
  getApiErrorMessage,
  getAccountingSubjectImportBatch,
  getCurrentUser,
  importAccountingSubjectsCsv,
  listAccountingSubjectChanges,
  listAccountingSubjects,
  listAccountingSubjectVersions,
  listFixedSystemPresetSubjectDefinitions,
  listSystemPresetSubjectVersions,
  publishSystemPresetSubjectVersion,
  updateAccountingSubject,
  updateAccountingSubjectVersion,
  updateAccountingSubjectStatus,
  type AccountingSubject,
  type AccountingSubjectChangeRecord,
  type AccountingSubjectFixedDefinition,
  type AccountingSubjectImportResult,
  type AccountingSubjectReferenceResult,
  type AccountingSubjectTree,
  type AccountingSubjectVersion,
  type CurrentUserResult
} from '../api/p1'
import { downloadFile, makeDownloadBlob } from '../utils/download'
import { hasStoredPermission } from '../utils/stored-permission'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { tenantQueryContext } from '../utils/tenant-query-context'

interface SubjectRow extends AccountingSubject {
  levelText: string
  auxiliaryRuleText: string
  contextOnly?: boolean
  children?: SubjectRow[]
}

const router = useRouter()
const defaultYear = Number(new Intl.DateTimeFormat('en', { timeZone: 'Asia/Shanghai', year: 'numeric' }).format(new Date()))
const currentYear = ref(defaultYear)
const tenantCode = window.localStorage.getItem('fms_tenant') || 'demo'
const isSystemTenant = tenantCode === 'system'
const versionIdentity = ref<CurrentUserResult | null>(null)
const loading = ref(false)
const savingChild = ref(false)
const savingEdit = ref(false)
const savingRoot = ref(false)
const statusChangingCode = ref('')
const referenceCheckingCode = ref('')
const versionLoadingCode = ref('')
const batchStatusChanging = ref(false)
const exportingFormat = ref('')
const downloadingTemplate = ref('')
const importingCsv = ref(false)
const savingVersion = ref(false)
const apiError = ref('')
const subjectTree = ref<AccountingSubjectTree | null>(null)
const presetDraftVisible = ref(false)
const savingPresetDraft = ref(false)
const presetDraftForm = reactive({ subjectName: '', category: '', direction: '', remark: '', changeReason: '' })
const presetDraftCommand = ref<{
  action: 'create' | 'edit' | 'disable'
  subject: AccountingSubject | null
  scope: SubjectPageScope
  version: string
  revision: string
  year: number
} | null>(null)
const presetDraftTitle = computed(() => presetDraftCommand.value?.action === 'disable' ? '停用预置科目'
  : presetDraftCommand.value?.action === 'edit' ? '编辑预置科目' : '新增预置科目')
const subjectTableRef = ref()
const csvInputRef = ref<HTMLInputElement | null>(null)
const detailVisible = ref(false)
const editDialogVisible = ref(false)
const rootDialogVisible = ref(false)
const childDialogVisible = ref(false)
const referenceDialogVisible = ref(false)
const versionDialogVisible = ref(false)
const versionOverviewVisible = ref(false)
const versionCreateVisible = ref(false)
const versionEditVisible = ref(false)
const importDialogVisible = ref(false)
const importResult = ref<AccountingSubjectImportResult | null>(null)
let importErrorDownload: AbortController | null = null
let subjectExportDownload: AbortController | null = null
const selectedSubject = ref<SubjectRow | null>(null)
const selectedSubjects = ref<SubjectRow[]>([])
const referenceResult = ref<AccountingSubjectReferenceResult | null>(null)
const detailReferenceText = ref('')
const subjectVersions = ref<AccountingSubjectVersion[]>([])
const fixedDefinitions = ref<AccountingSubjectFixedDefinition[] | null>(null)
const fixedDefinitionsError = ref('')
const fixedDefinitionsLoading = ref(false)
const systemPresetVersions = ref<AccountingSubjectVersion[]>([])
const subjectChanges = ref<AccountingSubjectChangeRecord[]>([])
const pasteImportText = ref('')
const selectedVersionCode = ref('')
const versionCopySource = ref<AccountingSubjectVersion | null>(null)
const versionCopySourceType = ref<'enterprise' | 'system' | 'system-admin' | ''>('')
const versionEditTarget = ref<AccountingSubjectVersion | null>(null)
const versionForm = reactive({ versionCode: '', autoReuse: true })
const versionEditForm = reactive({ effectiveYear: String(currentYear.value), autoReuse: true })
const editForm = reactive({ subjectName: '', remark: '' })
const editingVersionCode = ref('')
const rootForm = reactive({ subjectName: '', parentCode: '', category: '资产', direction: '借', remark: '', enabled: true })
const childForm = reactive({ subjectName: '', remark: '', enabled: true })
const filters = reactive({
  keyword: '',
  category: 'all',
  level: 'all',
  status: 'all',
  source: 'all',
  leaf: 'all',
  auxiliaryRule: 'all',
  showParents: false
})

const categories = ['资产', '负债', '共同', '权益', '成本', '损益']
const subjectRows = computed(() => buildTree(subjectTree.value?.subjects ?? []))
const flattenedRows = computed(() => flattenRows(subjectRows.value))
const auxiliaryFilterHasUnknown = computed(() => filters.auxiliaryRule !== 'all'
  && flattenedRows.value.some(row => typeof row.hasAuxiliaryRule !== 'boolean'))
const rootParent = computed(() => flattenedRows.value.find(row => row.subjectCode === rootForm.parentCode))
const parentOptions = computed(() => subjectParentOptions(subjectRows.value))
const issuedSubjectCodes = computed(() => new Set(flattenedRows.value.map(row => row.subjectCode)))
const rootCodePreview = computed(() => {
  if (rootForm.parentCode) return subjectChildCodePreview(rootParent.value)
  const number = categories.indexOf(rootForm.category) + 1
  return number ? nextDisplayedCode(String(number), 3) : ''
})
const childCodePreview = computed(() => subjectChildCodePreview(selectedSubject.value))
const leafCount = computed(() => flattenedRows.value.filter((subject) => subject.leaf).length)
const filteredSubjects = computed(() => {
  const { showParents, keyword, ...criteria } = filters
  if (showParents || (!keyword && Object.values(criteria).every(value => value === 'all'))) {
    return filterTree(subjectRows.value)
  }
  return flattenedRows.value.filter(matchesFilter).map(row => ({ ...row, children: [] }))
})
const matchedParentCodes = computed(() => filters.showParents
  ? flattenRows(filteredSubjects.value).filter(row => row.children?.length).map(row => row.subjectCode) : [])
const currentVersion = computed(() => subjectVersions.value.find((item) => item.versionCode === selectedVersionCode.value) ?? null)
const subjectYearVersionMissing = computed(() => {
  const tree = subjectTree.value
  // 只认当前默认科目树的成功空响应。筛选无结果和指定空版本不代表该年度未启用版本。
  return !isSystemTenant && !loading.value && !apiError.value && !selectedVersionCode.value
    && tree?.versionCode === '' && tree.subjects.length === 0
})
const yearOptions = computed(() => Array.from({ length: 8 }, (_, index) => currentYear.value - 1 + index)
  .filter(year => year >= 1 && year <= 9999))
const statusConfirming = ref(false)
const deletingSubjectCode = ref('')
const actionPending = computed(() => loading.value || statusConfirming.value || batchStatusChanging.value
  || !!statusChangingCode.value || !!deletingSubjectCode.value)
const yearChangeBlocked = computed(() => tenantQueryContext.changing || savingVersion.value || savingRoot.value
  || savingChild.value || savingEdit.value || savingPresetDraft.value || statusConfirming.value || batchStatusChanging.value
  || !!statusChangingCode.value || !!deletingSubjectCode.value || importingCsv.value
  || !!exportingFormat.value || !!downloadingTemplate.value)
let active = true
let subjectRequest = 0
let detailRequest = 0
let yearSelection = 0
let versionRequest = 0
const versionsLoading = ref(false)
const versionReadError = ref('')

function captureSubjectPage() {
  return { tenantGeneration: tenantQueryContext.generation, yearSelection }
}

type SubjectPageScope = ReturnType<typeof captureSubjectPage>
let pendingImport: { scope: SubjectPageScope; version: string; resumeKey?: string } | null = null
type SubjectImportRequest = { year: number; version: string; requestKey: string; format: 'csv' | 'xlsx' }
type SubjectImportCommand = SubjectImportRequest & { scope: SubjectPageScope; file: File | null; storageKey: string | null }
const importCommand = ref<SubjectImportCommand | null>(null)
const importTargetArchived = computed(() => isArchivedEnterpriseVersion(importCommand.value?.version || selectedVersionCode.value))

async function readActiveSubjectPage() {
  const generation = captureSubjectPage()
  await loadVersionIdentity()
  if (!subjectPageIsCurrent(generation)) return
  try {
    await loadSubjectVersions()
  } catch (error) {
    if (subjectPageIsCurrent(generation)) ElMessage.error(getApiErrorMessage(error, '读取科目版本失败'))
  }
  if (subjectPageIsCurrent(generation)) await loadSubjects()
}
onMounted(readActiveSubjectPage)

function subjectPageIsCurrent(scope: SubjectPageScope) {
  return active && !tenantQueryContext.changing && scope.tenantGeneration === tenantQueryContext.generation
    && scope.yearSelection === yearSelection
    && window.localStorage.getItem('fms_tenant') === tenantCode
}

function subjectWriteIsCurrent(scope: SubjectPageScope, version: string, action: 'create' | 'edit' | 'status' | 'delete') {
  return subjectPageIsCurrent(scope) && !!version && version === selectedVersionCode.value
    && version === subjectTree.value?.versionCode && canMaintainSubject(action)
}

function clearYearView() {
  yearSelection++
  versionRequest++
  subjectRequest++
  detailRequest++
  subjectTree.value = null
  selectedVersionCode.value = ''
  subjectVersions.value = []
  systemPresetVersions.value = []
  fixedDefinitions.value = null
  fixedDefinitionsError.value = ''
  fixedDefinitionsLoading.value = false
  versionsLoading.value = false
  versionReadError.value = ''
  versionLoadingCode.value = ''
  subjectChanges.value = []
  selectedSubjects.value = []
  selectedSubject.value = null
  referenceResult.value = null
  statusChangingCode.value = ''
  batchStatusChanging.value = false
  statusConfirming.value = false
  loading.value = false
  apiError.value = ''
  detailVisible.value = editDialogVisible.value = rootDialogVisible.value = childDialogVisible.value = false
  referenceDialogVisible.value = versionDialogVisible.value = versionOverviewVisible.value = false
  versionCreateVisible.value = versionEditVisible.value = importDialogVisible.value = false
  supplementTarget.value = null
  presetDraftVisible.value = false
  presetDraftCommand.value = null
  versionCopySource.value = null
  versionCopySourceType.value = ''
  versionEditTarget.value = null
  editingVersionCode.value = ''
  pasteImportText.value = ''
  pendingImport = null
  importCommand.value = null
  importResult.value = null
  importErrorDownload?.abort()
  subjectExportDownload?.abort()
}

function changeYear(value: number | undefined) {
  if (yearChangeBlocked.value || typeof value !== 'number' || !Number.isInteger(value)
    || value < 1 || value > 9999 || value === currentYear.value) return
  const keepVersionOverview = versionOverviewVisible.value
  clearYearView()
  currentYear.value = value
  versionOverviewVisible.value = keepVersionOverview
  void readActiveSubjectPage()
}

watch(() => tenantQueryContext.generation, () => {
  clearYearView()
  versionIdentity.value = null
  if (subjectPageIsCurrent(captureSubjectPage())) void readActiveSubjectPage()
}, { flush: 'sync' })

onUnmounted(() => {
  active = false
  importErrorDownload?.abort()
  subjectExportDownload?.abort()
  subjectRequest++
  detailRequest++
})

watch(filters, () => {
  selectedSubjects.value = []
  subjectTableRef.value?.clearSelection()
})

watch(selectedVersionCode, (version, previous) => {
  if (version === previous) return
  detailRequest++
  selectedSubjects.value = []
  selectedSubject.value = null
  detailVisible.value = editDialogVisible.value = rootDialogVisible.value = childDialogVisible.value = false
  referenceDialogVisible.value = false
})

async function loadVersionIdentity() {
  const generation = captureSubjectPage()
  if (!subjectPageIsCurrent(generation)) return
  versionIdentity.value = null
  try {
    const identity = await getCurrentUser()
    if (subjectPageIsCurrent(generation)) versionIdentity.value = identity
  } catch {
    if (subjectPageIsCurrent(generation)) ElMessage.warning('暂时无法确认当前科目操作权限。')
  }
}

function canViewVersions() {
  return hasStoredPermission('subject:version_view')
}

function hasCurrentVersionIdentity(permission: string) {
  // 本地只核验已有身份投影；真实角色、用户状态和归属仍由后端独立校验。
  try {
    const identity = versionIdentity.value
    return hasStoredPermission(permission)
      && window.localStorage.getItem(CROSS_SESSION_STORAGE_KEY) === null
      && window.localStorage.getItem('fms_tenant') === tenantCode
      && identity?.user.tenantCode === tenantCode
      && identity.permissions.includes(permission)
      && identity.tenants.some(item => item.tenantCode === tenantCode && item.status === 'enabled')
  } catch {
    return false
  }
}

function canManageEnterpriseVersions() {
  return tenantCode.toLowerCase() !== 'system' && hasCurrentVersionIdentity('subject:version_manage')
}

function canManageSystemPresets() {
  return isSystemTenant && hasCurrentVersionIdentity('subject:system_template_manage')
}

function canMaintainSubject(action: 'create' | 'edit' | 'status' | 'delete') {
  return !isSystemTenant && !subjectYearVersionMissing.value && currentVersion.value?.lifecycleStatus !== 'ARCHIVED'
    && hasCurrentVersionIdentity('subject:' + action)
}

function isVersionObject(row: AccountingSubjectVersion | null | undefined, owner: string) {
  return !!row && row.tenantCode === owner && row.year === currentYear.value && !!row.versionCode
}

function isCopyableEnterpriseVersion(row: AccountingSubjectVersion | null) {
  return isVersionObject(row, tenantCode) && row?.lifecycleStatus !== 'ARCHIVED'
    && !isArchivedEnterpriseVersion(row?.versionCode) && (row?.status === '启用' || row?.status === '停用')
}

function isArchivedEnterpriseVersion(versionCode: string | undefined) {
  return subjectVersions.value.some(row => row.versionCode === versionCode && row.lifecycleStatus === 'ARCHIVED')
}

function canArchiveVersion(row: AccountingSubjectVersion) {
  return tenantCode.toLowerCase() !== 'system' && isVersionObject(row, tenantCode)
    && !versionsLoading.value && !versionReadError.value
    && subjectVersions.value.some(version => version.versionCode === row.versionCode && version.lifecycleStatus === 'ACTIVE')
    && hasCurrentVersionIdentity('subject:version_archive')
}

function canEnableVersion(row: AccountingSubjectVersion) {
  const status = subjectVersions.value.find(version => version.versionCode === row.versionCode)?.lifecycleStatus
  return status === 'DRAFT' || status === 'ACTIVE'
}

function ensureEnterpriseVersionWrite(row?: AccountingSubjectVersion | null, expectedCode?: string) {
  if (row && (row.lifecycleStatus === 'ARCHIVED' || isArchivedEnterpriseVersion(row.versionCode))) {
    ElMessage.warning('已归档科目版本仅可查看。')
    return false
  }
  if (canManageEnterpriseVersions() && (!row || (isVersionObject(row, tenantCode)
    && (expectedCode === undefined || row.versionCode === expectedCode)))) return true
  ElMessage.warning('无本企业科目版本管理权限，或目标版本已变化、不属于当前企业年度。')
  return false
}

function ensureSystemPresetWrite(row: AccountingSubjectVersion | null, expectedCode?: string) {
  if (canManageSystemPresets() && isVersionObject(row, 'SYSTEM')
    && (expectedCode === undefined || row?.versionCode === expectedCode)) return true
  ElMessage.warning('无系统预置科目模板维护权限，或目标版本已变化、不属于当前年度。')
  return false
}

function canMaintainPresetDraft() {
  const tree = subjectTree.value
  return canManageSystemPresets() && !!tree?.contentRevision && tree.year === currentYear.value
    && tree.tenantCode === 'SYSTEM' && tree.versionCode === selectedVersionCode.value
}

function openPresetDraft(action: 'create' | 'edit' | 'disable', subject: AccountingSubject | null = null) {
  const tree = subjectTree.value
  if (!canMaintainPresetDraft() || !tree?.contentRevision || savingPresetDraft.value) return
  if (subject && (subject.versionCode !== tree.versionCode || subject.year !== tree.year)) return
  presetDraftCommand.value = { action, subject, scope: captureSubjectPage(),
    version: tree.versionCode, revision: tree.contentRevision, year: tree.year }
  Object.assign(presetDraftForm, {
    subjectName: action === 'edit' ? subject?.subjectName ?? '' : '',
    category: subject?.category ?? '资产', direction: subject?.direction ?? '借',
    remark: action === 'edit' ? subject?.remark ?? '' : '', changeReason: ''
  })
  presetDraftVisible.value = true
}

async function savePresetDraft() {
  const command = presetDraftCommand.value
  if (!command || !presetDraftVisible.value || savingPresetDraft.value || !canMaintainPresetDraft()) return
  // 确认期间可能切换年度、版本或退出，旧表单和迟到响应都不能作用于新范围。
  const current = () => presetDraftCommand.value === command && subjectPageIsCurrent(command.scope)
    && command.version === selectedVersionCode.value && canManageSystemPresets()
  if (!current() || command.revision !== subjectTree.value?.contentRevision) {
    ElMessage.warning('科目模板草稿已变化，请重新读取。')
    return
  }
  const name = presetDraftForm.subjectName.trim()
  const changeReason = presetDraftForm.changeReason.trim()
  if (!changeReason || (command.action !== 'disable' && !name)) {
    ElMessage.warning('请填写变更原因及适用的科目名称。')
    return
  }
  const payload = { expectedContentRevision: command.revision, changeReason,
    ...(command.action === 'disable' ? {} : { subjectName: name, remark: presetDraftForm.remark }),
    ...(command.action === 'create' ? { parentCode: command.subject?.subjectCode,
      category: presetDraftForm.category, direction: presetDraftForm.direction } : {}) }
  savingPresetDraft.value = true
  try {
    const result = await changeSystemPresetSubject(command.year, command.version, command.action,
      command.subject?.subjectCode ?? '', payload)
    if (!current()) return
    if (!isVersionObject(result, 'SYSTEM') || result.versionCode !== command.version || !result.contentRevision) {
      ElMessage.warning('保存结果的范围无法核实，请重新读取草稿。')
    } else {
      ElMessage.success('已保存预置科目草稿。')
    }
    presetDraftVisible.value = false
    await loadSubjects()
    if (current()) await loadSubjectVersions()
  } catch (error) {
    if (!current()) return
    ElMessage.error(getApiErrorMessage(error, '保存预置科目失败，请重新读取草稿。'))
    if (isAxiosError(error) && error.response?.status === 409) {
      presetDraftVisible.value = false
      await loadSubjects()
    }
  } finally {
    savingPresetDraft.value = false
  }
}

function ensurePublishedPresetSource(row: AccountingSubjectVersion | null) {
  if (isVersionObject(row, 'SYSTEM') && row?.status === '已发布') return true
  ElMessage.warning('只能复制当前年度已发布的系统预置科目版本。')
  return false
}

async function loadSubjects() {
  if (isSystemTenant && !canViewVersions()) {
    subjectTree.value = null
    selectedSubjects.value = []
    return
  }
  const request = ++subjectRequest
  const generation = captureSubjectPage()
  const version = selectedVersionCode.value
  if (!subjectPageIsCurrent(generation)) return
  loading.value = true
  apiError.value = ''
  subjectTree.value = null
  selectedSubjects.value = []
  try {
    let result: AccountingSubjectTree
    let requestedVersion = version
    if (isSystemTenant) {
      requestedVersion ||= systemPresetVersions.value[0]?.versionCode || ''
      if (!requestedVersion) return
      result = await getSystemPresetSubjectTree(currentYear.value, requestedVersion)
    } else {
      result = await listAccountingSubjects(tenantCode, currentYear.value, version || undefined)
    }
    if (request !== subjectRequest || !subjectPageIsCurrent(generation) || version !== selectedVersionCode.value) return
    if (result.tenantCode.toLowerCase() !== tenantCode.toLowerCase() || result.year !== currentYear.value
      || (requestedVersion && result.versionCode !== requestedVersion)) {
      apiError.value = '返回的科目范围与当前企业、年度或版本不一致。'
      return
    }
    subjectTree.value = result
    if (!version) selectedVersionCode.value = result.versionCode
  } catch (error) {
    if (request === subjectRequest && subjectPageIsCurrent(generation)) {
      apiError.value = getApiErrorMessage(error, '暂时无法读取科目。')
    }
  } finally {
    if (request === subjectRequest) loading.value = false
  }
}

async function loadSubjectVersions() {
  const generation = captureSubjectPage()
  const year = currentYear.value
  if (!subjectPageIsCurrent(generation)) return
  const request = ++versionRequest
  versionReadError.value = ''
  if (!canViewVersions()) {
    subjectVersions.value = []
    systemPresetVersions.value = []
    versionsLoading.value = false
    return
  }
  versionsLoading.value = true
  const current = () => request === versionRequest && subjectPageIsCurrent(generation)
  try {
    const [enterpriseVersions, presets] = await Promise.all([
      isSystemTenant ? Promise.resolve([]) : listAccountingSubjectVersions(tenantCode, year),
      listSystemPresetSubjectVersions(year)
    ])
    if (!current()) return
    if (enterpriseVersions.some(row => !isVersionObject(row, tenantCode))
      || presets.some(row => !isVersionObject(row, 'SYSTEM'))) throw new Error('科目版本返回范围不一致')
    const enabled = enterpriseVersions.filter(row => row.status === '启用')
    subjectVersions.value = enterpriseVersions
    systemPresetVersions.value = presets
    if (!selectedVersionCode.value) {
      if (isSystemTenant) selectedVersionCode.value = presets.find(row => row.status === '已发布')?.versionCode || presets[0]?.versionCode || ''
      else if (enabled.length === 1) selectedVersionCode.value = enabled[0].versionCode
    }
  } catch (error) {
    if (current()) {
      versionReadError.value = getApiErrorMessage(error, '读取科目版本失败')
      throw error
    }
  } finally {
    if (current()) versionsLoading.value = false
  }
}

function ensureEditableVersion() {
  if (!selectedVersionCode.value) {
    ElMessage.warning('请先选择科目版本')
    return false
  }
  if (currentVersion.value?.lifecycleStatus === 'ARCHIVED') {
    ElMessage.warning('已归档科目版本仅可查看。')
    return false
  }
  return true
}

function hasSubjectReferences(row: SubjectRow) {
  return Boolean(row.usedBy?.length)
}

function subjectActionDisabledReason(row: SubjectRow, action: 'edit' | 'delete' | 'status' | 'child') {
  if (loading.value || row.versionCode !== selectedVersionCode.value) return '请等待当前科目版本完成读取。'
  if (action === 'edit' && (!row.subjectId || !row.contentRevision)) return '未取得当前科目的身份和修订，请刷新后再编辑。'
  if (action === 'child') {
    if (row.level >= 4) {
      return '四级科目不能再新增下级。'
    }
    if (!row.enabled) return '停用科目不能新增下级。'
    return ''
  }
  if (action === 'delete' && (typeof row.subjectId !== 'string' || !/^[1-9]\d*$/.test(row.subjectId))) {
    return '无法核实所选科目，请刷新后重试。'
  }
  if (action === 'delete' && hasSubjectReferences(row)) return '该科目已有业务引用，不能删除。'
  if (action === 'delete' && !row.leaf) return '存在下级科目，不能删除。'
  return ''
}

function handleSelectionChange(rows: SubjectRow[]) {
  selectedSubjects.value = rows.filter(canSelectRow)
}

function canSelectRow(row: SubjectRow) {
  return !row.contextOnly && row.versionCode === selectedVersionCode.value
}

function nextDisplayedCode(prefix: string, digits: 2 | 3) {
  if (!subjectTree.value || subjectTree.value.versionCode !== selectedVersionCode.value) return ''
  for (let index = 1; index < 10 ** digits; index++) {
    const code = prefix + String(index).padStart(digits, '0')
    if (!issuedSubjectCodes.value.has(code)) return code
  }
  return ''
}

function subjectChildCodePreview(parent?: SubjectRow | null) {
  return parent?.enabled && parent.level < 4 ? nextDisplayedCode(parent.subjectCode, 2) : ''
}

type SubjectParentOption = { value: string; label: string; disabled: boolean; children: SubjectParentOption[] }
function subjectParentOptions(rows: SubjectRow[]): SubjectParentOption[] {
  return rows.map(row => ({
    value: row.subjectCode, label: row.subjectCode + ' ' + row.subjectName,
    disabled: !row.enabled || row.level >= 4, children: subjectParentOptions(row.children ?? [])
  }))
}

function buildTree(subjects: AccountingSubject[]) {
  const byCode = new Map<string, SubjectRow>()
  const roots: SubjectRow[] = []
  subjects.forEach((subject) => {
    byCode.set(subject.subjectCode, {
      ...subject,
      levelText: levelName(subject.level),
      auxiliaryRuleText: subject.hasAuxiliaryRule === true ? '已配置' : subject.hasAuxiliaryRule === false ? '未配置' : '暂未取得'
    })
  })
  byCode.forEach((subject) => {
    if (subject.parentCode && byCode.has(subject.parentCode)) {
      const parent = byCode.get(subject.parentCode)!
      parent.children = parent.children ?? []
      parent.children.push(subject)
    } else {
      roots.push(subject)
    }
  })
  return roots
}

function flattenRows(rows: SubjectRow[]): SubjectRow[] {
  return rows.flatMap((row) => [row, ...flattenRows(row.children ?? [])])
}

function levelName(level: number) {
  const names: Record<number, string> = {
    1: '一级',
    2: '二级',
    3: '三级',
    4: '四级'
  }
  return names[level] || `${level}级`
}

function filterTree(rows: SubjectRow[]): SubjectRow[] {
  const nextRows: SubjectRow[] = []
  rows.forEach((row) => {
    const children = filterTree(row.children ?? [])
    const matched = matchesFilter(row)
    if (matched || children.length > 0) {
      nextRows.push({ ...row, children, contextOnly: !matched })
    }
  })
  return nextRows
}

function matchesFilter(row: SubjectRow) {
  const keyword = filters.keyword.trim().toLowerCase()
  const matchesKeyword =
    !keyword || row.subjectCode.toLowerCase().includes(keyword) || row.subjectName.toLowerCase().includes(keyword)
  const matchesCategory = filters.category === 'all' || row.category === filters.category
  const matchesLevel = filters.level === 'all' || String(row.level) === filters.level
  const matchesStatus =
    filters.status === 'all' || (filters.status === 'enabled' ? row.enabled : !row.enabled)
  const matchesSource = filters.source === 'all' || row.source === filters.source
  const matchesLeaf = filters.leaf === 'all' || (filters.leaf === 'yes' ? row.leaf : !row.leaf)
  const matchesAuxiliary = filters.auxiliaryRule === 'all'
    || row.hasAuxiliaryRule === (filters.auxiliaryRule === 'yes')
  return matchesKeyword && matchesCategory && matchesLevel && matchesStatus && matchesSource && matchesLeaf && matchesAuxiliary
}

function resetFilters() {
  filters.keyword = ''
  filters.category = 'all'
  filters.level = 'all'
  filters.status = 'all'
  filters.source = 'all'
  filters.leaf = 'all'
  filters.auxiliaryRule = 'all'
  filters.showParents = false
}

function displayGeneratedAt(value?: string | null) {
  const time = value ? new Date(value) : null
  return time && Number.isFinite(time.getTime())
    ? time.toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hourCycle: 'h23' }) : '-'
}

async function openDetail(row: SubjectRow) {
  const generation = captureSubjectPage()
  if (!subjectPageIsCurrent(generation) || row.versionCode !== selectedVersionCode.value) return
  const request = ++detailRequest
  selectedSubject.value = row
  detailVisible.value = true
  detailReferenceText.value = '当前没有引用检查权限'
  if (!hasStoredPermission('subject:reference')) return
  detailReferenceText.value = '正在检查引用'
  try {
    const result = await checkAccountingSubjectReferences(tenantCode, currentYear.value, row.subjectCode, row.versionCode)
    if (request === detailRequest && subjectPageIsCurrent(generation) && detailVisible.value
      && row.versionCode === selectedVersionCode.value) detailReferenceText.value = result.conclusion || '暂未取得引用结论'
  } catch (error) {
    if (request === detailRequest && subjectPageIsCurrent(generation) && detailVisible.value
      && row.versionCode === selectedVersionCode.value) {
      detailReferenceText.value = getApiErrorMessage(error, '暂时无法读取引用结论')
    }
  }
}

function openRootDialog() {
  if (!canMaintainSubject('create') || !ensureEditableVersion()) {
    return
  }
  editingVersionCode.value = selectedVersionCode.value
  rootForm.subjectName = ''
  rootForm.parentCode = ''
  rootForm.enabled = true
  rootForm.category = '资产'
  rootForm.direction = '借'
  rootForm.remark = ''
  rootDialogVisible.value = true
}

const supplementTarget = ref<AccountingSubjectVersion | null>(null)
let supplementPage: SubjectPageScope
function openPresetSupplement(row: AccountingSubjectVersion) {
  if (!ensureEnterpriseVersionWrite(row) || !canEnableVersion(row)) return
  supplementPage = captureSubjectPage()
  supplementTarget.value = row
}
function supplementIsCurrent() {
  const target = supplementTarget.value
  return !!target && subjectPageIsCurrent(supplementPage) && canManageEnterpriseVersions()
    && isVersionObject(target, tenantCode) && canEnableVersion(target)
}
async function refreshSupplementTarget(version: string) {
  if (!supplementIsCurrent() || supplementTarget.value?.versionCode !== version) return
  const page = supplementPage
  supplementTarget.value = null
  selectedVersionCode.value = version
  try {
    await loadSubjectVersions()
    if (subjectPageIsCurrent(page)) await loadSubjects()
  } catch (error) {
    if (subjectPageIsCurrent(page)) ElMessage.warning(getApiErrorMessage(error, '已补齐，刷新科目版本失败'))
  }
}

async function openVersionOverview() {
  const generation = captureSubjectPage()
  if (!subjectPageIsCurrent(generation)) return
  if (!canViewVersions() && !canManageEnterpriseVersions() && !canManageSystemPresets()) {
    ElMessage.warning('无科目版本查看或管理权限。')
    return
  }
  versionLoadingCode.value = 'overview'
  try {
    await loadSubjectVersions()
    if (subjectPageIsCurrent(generation)) versionOverviewVisible.value = true
  } catch (error) {
    if (subjectPageIsCurrent(generation)) {
      if (canManageSystemPresets()) versionOverviewVisible.value = true
      else ElMessage.error(getApiErrorMessage(error, '读取年度适用版本失败'))
    }
  } finally {
    if (subjectPageIsCurrent(generation)) versionLoadingCode.value = ''
  }
}

function openVersionCreateDialog() {
  if (savingVersion.value || !ensureEnterpriseVersionWrite()) return
  const nextIndex = subjectVersions.value.length + 1
  versionForm.versionCode = `${tenantCode}-${currentYear.value}-v${nextIndex}`
  versionForm.autoReuse = true
  versionCopySource.value = null
  versionCopySourceType.value = ''
  versionCreateVisible.value = true
}

async function openVersionCopyDialog(row: AccountingSubjectVersion) {
  if (savingVersion.value || !ensureEnterpriseVersionWrite(row) || !isCopyableEnterpriseVersion(row)) return
  const scope = captureSubjectPage()
  const year = currentYear.value
  savingVersion.value = true
  try {
    const source = await getAccountingSubjectCopySource(tenantCode, year, row.versionCode)
    if (!subjectPageIsCurrent(scope) || !ensureEnterpriseVersionWrite(source) || !isCopyableEnterpriseVersion(source)) return
    const nextIndex = subjectVersions.value.length + 1
    versionCopySource.value = source
    versionCopySourceType.value = 'enterprise'
    versionForm.versionCode = `${tenantCode}-${year}-v${nextIndex}`
    versionForm.autoReuse = source.autoReuse
    versionCreateVisible.value = true
  } catch (error) {
    if (subjectPageIsCurrent(scope)) ElMessage.error(getApiErrorMessage(error, '来源科目版本读取失败'))
  } finally {
    savingVersion.value = false
  }
}

async function openSystemPresetCopyDialog(row: AccountingSubjectVersion) {
  if (savingVersion.value) return
  if (isSystemTenant) {
    if (!ensureSystemPresetWrite(row)) return
  } else if (!ensureEnterpriseVersionWrite() || !ensurePublishedPresetSource(row)) {
    return
  }
  const scope = captureSubjectPage()
  const year = currentYear.value
  savingVersion.value = true
  try {
    const source = await getSystemPresetSubjectCopySource(year, row.versionCode)
    if (!subjectPageIsCurrent(scope)) return
    if (isSystemTenant ? !ensureSystemPresetWrite(source) : !ensureEnterpriseVersionWrite() || !ensurePublishedPresetSource(source)) return
    const nextIndex = isSystemTenant ? systemPresetVersions.value.length + 1 : subjectVersions.value.length + 1
    versionCopySource.value = source
    versionCopySourceType.value = isSystemTenant ? 'system-admin' : 'system'
    versionForm.versionCode = isSystemTenant ? `SYS-SMALL-${year}-v${nextIndex}` : `${tenantCode}-${year}-v${nextIndex}`
    versionForm.autoReuse = true
    versionCreateVisible.value = true
  } catch (error) {
    if (subjectPageIsCurrent(scope)) ElMessage.error(getApiErrorMessage(error, '来源预置科目版本读取失败'))
  } finally {
    savingVersion.value = false
  }
}

async function selectVersion(row: AccountingSubjectVersion) {
  if (!canViewVersions() || !isVersionObject(row, isSystemTenant ? 'SYSTEM' : tenantCode)) {
    ElMessage.warning('无科目版本查看权限，或该版本不属于所选年度。')
    return
  }
  selectedVersionCode.value = row.versionCode
  versionOverviewVisible.value = false
  await loadSubjects()
}

function showVersionDetail(row: AccountingSubjectVersion) {
  if (!canViewVersions()) {
    ElMessage.warning('无科目版本查看权限。')
    return
  }
  ElMessageBox.alert(
    formatVersionDetail(row),
    '科目版本详情',
    { confirmButtonText: '关闭' }
  )
}

function formatVersionDetail(row: AccountingSubjectVersion) {
  return [
    `版本号：${row.versionCode}`,
    `${row.tenantCode === 'SYSTEM' ? '状态' : '年度状态'}：${row.status}`,
    ...(row.tenantCode === 'SYSTEM' ? [] : [`版本状态：${versionLifecycleLabel(row.lifecycleStatus)}`]),
    `适用年度：${row.effectiveYears || '-'}`,
    `科目数：${row.subjectCount}`,
    `最近变更：${formatDateTime(row.latestChangeAt)}`,
    `版本说明：${versionUserNote(row)}`
  ].join('\n')
}

function versionLifecycleLabel(status: AccountingSubjectVersion['lifecycleStatus']) {
  switch (status) {
    case 'DRAFT': return '草稿'
    case 'ACTIVE': return '曾启用'
    case 'ARCHIVED': return '已归档'
    default: return '未确认'
  }
}

function versionUserNote(row: AccountingSubjectVersion) {
  if (row.lifecycleStatus === 'ARCHIVED') return '该版本仅供历史查询。'
  if (row.versionCode.startsWith('SYS-')) {
    return '系统预置版本可复制为企业科目版本后使用。'
  }
  if (row.status === '启用') {
    return '该版本已作为当前年度科目版本使用。'
  }
  return '该版本可用于准备后续年度科目调整。'
}

function formatDateTime(value?: string) {
  if (!value) {
    return '-'
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return value
  }
  return date.toLocaleString('zh-CN', { hour12: false })
}

function showVersionEditRule(row: AccountingSubjectVersion) {
  if (!ensureEnterpriseVersionWrite(row)) return
  if (row.status === '启用') {
    ElMessage.warning('正在使用中的版本不能修改适用年度。')
    return
  }
  versionEditTarget.value = row
  versionEditForm.effectiveYear = firstEffectiveYear(row.effectiveYears)
  versionEditForm.autoReuse = row.autoReuse
  versionEditVisible.value = true
}

function firstEffectiveYear(value?: string) {
  const firstYear = String(value || currentYear.value).split(/[,，-]/)[0]?.trim()
  return /^\d{4}$/.test(firstYear) ? firstYear : String(currentYear.value)
}

async function showVersionDeleteRule(row: AccountingSubjectVersion) {
  const generation = captureSubjectPage()
  if (savingVersion.value || !subjectPageIsCurrent(generation) || !ensureEnterpriseVersionWrite(row)) return
  if (row.status === '启用') {
    ElMessage.warning('当前年度启用版本不能删除。')
    return
  }
  const versionCode = row.versionCode
  const confirmed = await ElMessageBox.confirm(
    `确认删除企业科目版本“${row.versionCode}”？删除只影响该草稿版本，不影响其他版本。系统会阻止删除已启用或已有业务引用的版本。`,
    '删除科目版本',
    { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
  ).then(() => true, () => false)
  if (!confirmed || savingVersion.value || !subjectPageIsCurrent(generation) || !ensureEnterpriseVersionWrite(row, versionCode)) return
  if (row.status === '启用') {
    ElMessage.warning('当前年度启用版本不能删除。')
    return
  }
  savingVersion.value = true
  try {
    await deleteAccountingSubjectVersion(tenantCode, currentYear.value, row.versionCode)
    if (!subjectPageIsCurrent(generation)) return
    ElMessage.success('科目版本已删除')
    if (selectedVersionCode.value === row.versionCode) {
      selectedVersionCode.value = ''
    }
    await loadSubjectVersions()
    if (subjectPageIsCurrent(generation)) await loadSubjects()
  } catch (error) {
    if (subjectPageIsCurrent(generation)) ElMessage.error(getApiErrorMessage(error, '删除科目版本失败'))
  } finally {
    savingVersion.value = false
  }
}

async function submitVersionEdit() {
  const generation = captureSubjectPage()
  if (savingVersion.value || !subjectPageIsCurrent(generation) || !versionEditTarget.value) {
    return
  }
  if (!ensureEnterpriseVersionWrite(versionEditTarget.value)) return
  if (versionEditTarget.value.status === '启用') {
    ElMessage.warning('正在使用中的版本不能修改适用年度。')
    return
  }
  savingVersion.value = true
  try {
    await updateAccountingSubjectVersion(tenantCode, currentYear.value, versionEditTarget.value.versionCode, {
      effectiveYears: versionEditForm.effectiveYear,
      autoReuse: versionEditForm.autoReuse
    })
    if (!subjectPageIsCurrent(generation)) return
    ElMessage.success('科目版本已保存')
    versionEditVisible.value = false
    await loadSubjectVersions()
  } catch (error) {
    if (subjectPageIsCurrent(generation)) ElMessage.error(getApiErrorMessage(error, '保存科目版本失败'))
  } finally {
    savingVersion.value = false
  }
}

async function submitVersionCreate() {
  const generation = captureSubjectPage()
  if (savingVersion.value || !subjectPageIsCurrent(generation)) return
  const source = versionCopySource.value
  const sourceType = versionCopySourceType.value
  if (sourceType === 'system-admin') {
    if (!ensureSystemPresetWrite(source)) return
  } else {
    if (!ensureEnterpriseVersionWrite(sourceType === 'enterprise' ? source : undefined)) return
    if (sourceType === 'system' && !ensurePublishedPresetSource(source)) return
    if ((sourceType === 'enterprise' && !source) || (sourceType === '' && source)) {
      ElMessage.warning('请选择有效的来源科目版本。')
      return
    }
    if (sourceType === 'enterprise' && !isCopyableEnterpriseVersion(source)) {
      ElMessage.warning('当前来源科目版本状态不允许复制。')
      return
    }
  }
  if (!versionForm.versionCode) {
    ElMessage.warning('请输入版本号')
    return
  }
  if (source && !source.copySourceRevision) {
    ElMessage.warning('请重新读取来源科目版本再复制。')
    return
  }
  savingVersion.value = true
  try {
    const createdVersionCode = versionForm.versionCode
    const payload = {
      versionCode: createdVersionCode,
      autoReuse: versionForm.autoReuse
    }
    const copyPayload = { ...payload, expectedSourceRevision: source?.copySourceRevision ?? '' }
    let savedVersion: AccountingSubjectVersion
    if (source && sourceType === 'system-admin') {
      savedVersion = await copySystemPresetDraftVersion(currentYear.value, source.versionCode, copyPayload)
    } else if (source && sourceType === 'system') {
      savedVersion = await copySystemPresetSubjectVersion(tenantCode, currentYear.value, source.versionCode, copyPayload)
    } else if (source) {
      savedVersion = await copyAccountingSubjectVersion(tenantCode, currentYear.value, source.versionCode, copyPayload)
    } else {
      savedVersion = await createAccountingSubjectVersion(tenantCode, currentYear.value, payload)
    }
    if (!subjectPageIsCurrent(generation)) return
    ElMessage.success('科目版本已创建')
    versionCreateVisible.value = false
    versionCopySource.value = null
    versionCopySourceType.value = ''
    await loadSubjectVersions()
    if (!subjectPageIsCurrent(generation)) return
    selectedVersionCode.value = savedVersion.versionCode
    await loadSubjects()
  } catch (error) {
    if (subjectPageIsCurrent(generation)) ElMessage.error(getApiErrorMessage(error, '创建科目版本失败'))
  } finally {
    savingVersion.value = false
  }
}

async function changeVersionStatus(generation: SubjectPageScope, write: () => Promise<unknown>,
  success: string, failure: string, refreshTree = false) {
  if (savingVersion.value || !subjectPageIsCurrent(generation)) return
  savingVersion.value = true
  try {
    await write()
    if (!subjectPageIsCurrent(generation)) return
    ElMessage.success(success)
    await loadSubjectVersions()
    if (refreshTree && subjectPageIsCurrent(generation)) await loadSubjects()
  } catch (error) {
    if (subjectPageIsCurrent(generation)) ElMessage.error(getApiErrorMessage(error, failure))
  } finally {
    savingVersion.value = false
  }
}

async function loadFixedDefinitions() {
  const scope = captureSubjectPage()
  if (fixedDefinitionsLoading.value || !subjectPageIsCurrent(scope) || !canManageSystemPresets()) return
  const year = currentYear.value
  fixedDefinitions.value = null
  fixedDefinitionsError.value = ''
  fixedDefinitionsLoading.value = true
  try {
    const options = await listFixedSystemPresetSubjectDefinitions(year)
    if (!subjectPageIsCurrent(scope) || !canManageSystemPresets()) return
    if (options.some(option => option.year !== year || !option.versionCode
      || !['enterprise', 'small'].includes(option.accountingStandard)
      || !/^[a-fA-F0-9]{64}$/.test(option.initialDefinitionSha256))) {
      throw new Error('固定科目版本返回范围或内容不一致')
    }
    fixedDefinitions.value = options
  } catch (error) {
    if (subjectPageIsCurrent(scope)) fixedDefinitionsError.value = getApiErrorMessage(error, '读取固定科目版本失败')
  } finally {
    if (subjectPageIsCurrent(scope)) fixedDefinitionsLoading.value = false
  }
}

function fixedDefinitionLabel(definition: AccountingSubjectFixedDefinition) {
  const standard = definition.accountingStandard === 'enterprise' ? '企业会计准则' : '小企业会计准则'
  return `${standard} · ${definition.versionCode}`
}

async function confirmPublishFixedDefinition(definition: AccountingSubjectFixedDefinition) {
  const scope = captureSubjectPage()
  const allowed = () => subjectPageIsCurrent(scope) && canManageSystemPresets()
    && definition.year === currentYear.value && (fixedDefinitions.value?.includes(definition) ?? false)
  if (!allowed() || savingVersion.value) return
  const confirmed = await ElMessageBox.confirm(
    `确认发布 ${definition.year} 年度“${fixedDefinitionLabel(definition)}”？`,
    '发布固定科目版本',
    { type: 'warning', confirmButtonText: '发布', cancelButtonText: '取消' }
  ).then(() => true, () => false)
  if (!confirmed || !allowed()) return
  await changeVersionStatus(scope, async () => {
    const published = await publishSystemPresetSubjectVersion(
      definition.year, definition.versionCode, definition.initialDefinitionSha256)
    if (!isVersionObject(published, 'SYSTEM') || published.versionCode !== definition.versionCode
      || published.status !== '已发布') throw new Error('固定科目版本发布回读不一致')
    if (subjectPageIsCurrent(scope) && canViewVersions()) selectedVersionCode.value = published.versionCode
  }, '固定科目版本已发布', '发布固定科目版本失败', canViewVersions())
}

async function confirmPublishSystemPreset(row: AccountingSubjectVersion) {
  const generation = captureSubjectPage()
  if (!subjectPageIsCurrent(generation) || !ensureSystemPresetWrite(row)) return
  const versionCode = row.versionCode
  const confirmed = await ElMessageBox.confirm(
    `确认发布系统预置科目版本“${row.versionCode}”？发布后可用于企业初始化或企业复制。`,
    '发布系统预置版本',
    { type: 'warning', confirmButtonText: '发布', cancelButtonText: '取消' }
  ).then(() => true, () => false)
  if (!confirmed || !subjectPageIsCurrent(generation) || !ensureSystemPresetWrite(row, versionCode)) return
  await changeVersionStatus(generation, () => publishSystemPresetSubjectVersion(row.year, versionCode),
    '系统预置版本已发布', '发布系统预置版本失败')
}

async function confirmCancelPublishSystemPreset(row: AccountingSubjectVersion) {
  const generation = captureSubjectPage()
  if (!subjectPageIsCurrent(generation) || !ensureSystemPresetWrite(row)) return
  if (row.status !== '已发布') {
    ElMessage.warning('只有已发布的系统预置版本可以取消发布。')
    return
  }
  const versionCode = row.versionCode
  const confirmed = await ElMessageBox.confirm(
    `确认取消发布系统预置科目版本“${row.versionCode}”？取消发布后不会影响已使用该版本初始化的企业。`,
    '取消发布系统预置版本',
    { type: 'warning', confirmButtonText: '取消发布', cancelButtonText: '返回' }
  ).then(() => true, () => false)
  if (!confirmed || !subjectPageIsCurrent(generation) || !ensureSystemPresetWrite(row, versionCode)) return
  if (row.status !== '已发布') {
    ElMessage.warning('只有已发布的系统预置版本可以取消发布。')
    return
  }
  await changeVersionStatus(generation, () => cancelPublishSystemPresetSubjectVersion(row.year, versionCode),
    '系统预置版本已取消发布', '取消发布系统预置版本失败')
}

async function confirmEnableVersion(row: AccountingSubjectVersion) {
  const generation = captureSubjectPage()
  if (savingVersion.value || !subjectPageIsCurrent(generation) || !ensureEnterpriseVersionWrite(row) || !canEnableVersion(row)) return
  const versionCode = row.versionCode
  savingVersion.value = true
  let precheck: Awaited<ReturnType<typeof precheckAccountingSubjectVersion>>
  try {
    precheck = await precheckAccountingSubjectVersion(tenantCode, row.year, versionCode)
  } catch (error) {
    if (subjectPageIsCurrent(generation)) ElMessage.error(getApiErrorMessage(error, '读取年度版本影响失败'))
    return
  } finally {
    savingVersion.value = false
  }
  if (!subjectPageIsCurrent(generation) || !ensureEnterpriseVersionWrite(row, versionCode) || !canEnableVersion(row)) return
  if (precheck.year !== row.year || precheck.targetVersionCode !== versionCode) {
    ElMessage.error('启用预检的年度或目标版本不一致，请刷新后重试')
    return
  }
  const moduleNames: Record<string, string> = {
    '04': '科目与版本', '05': '辅助核算', '06': '期初余额及迁移', '07': '凭证', '08': '会计期间',
    '09': '账簿', '10': '财务报表', '11': '固定资产', '12': '资金', '17': '外部接入'
  }
  const impact = h('div', { style: { maxHeight: '55vh', overflowY: 'auto' } }, [
    h('p', `${precheck.year} 年度  ${precheck.sourceVersionCode ?? '无唯一当前启用版本'} → ${precheck.targetVersionCode}`),
    h('ul', precheck.providers.map(provider => h('li',
      `${moduleNames[provider.module] ?? provider.module} · ${provider.completeness === 'COMPLETE' ? '来源已核实' : '来源待核实'}`))),
    h('ul', precheck.blockers.map(blocker => h('li',
      `${moduleNames[blocker.module] ?? blocker.module} · ${blocker.message}`)))
  ])
  if (!precheck.canEnable) {
    await ElMessageBox.alert(impact, '年度版本启用预检', { type: 'warning', confirmButtonText: '关闭' })
      .catch(() => undefined)
    return
  }
  const confirmed = await ElMessageBox.confirm(
    impact,
    '确认启用年度适用版本',
    { type: 'warning', confirmButtonText: '启用', cancelButtonText: '取消' }
  ).then(() => true, () => false)
  if (!confirmed || !subjectPageIsCurrent(generation) || !ensureEnterpriseVersionWrite(row, versionCode) || !canEnableVersion(row)) return
  await changeVersionStatus(generation, () => enableAccountingSubjectVersion(tenantCode, row.year, versionCode),
    '年度适用版本已启用', '启用年度适用版本失败', true)
}

async function confirmDisableVersion(row: AccountingSubjectVersion) {
  const generation = captureSubjectPage()
  if (!subjectPageIsCurrent(generation) || !ensureEnterpriseVersionWrite(row)) return
  const versionCode = row.versionCode
  const confirmed = await ElMessageBox.confirm(
    `确认停用 ${row.year} 年度的科目版本 ${row.versionCode}？停用后不会删除科目数据，可继续选择该版本维护科目。`,
    '停用科目版本',
    { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' }
  ).then(() => true, () => false)
  if (!confirmed || !subjectPageIsCurrent(generation) || !ensureEnterpriseVersionWrite(row, versionCode)) return
  await changeVersionStatus(generation, () => disableAccountingSubjectVersion(tenantCode, row.year, versionCode),
    '科目版本已停用', '停用科目版本失败', true)
}

async function confirmArchiveVersion(row: AccountingSubjectVersion) {
  const scope = captureSubjectPage()
  if (savingVersion.value || !subjectPageIsCurrent(scope) || !canArchiveVersion(row)) return
  savingVersion.value = true
  try {
    const confirmed = await ElMessageBox.confirm(
      `确认归档科目版本“${row.versionCode}”？归档后仅可按原权限查看历史，不能再启用、修改或用作复制来源，归档不可撤销。`,
      '归档科目版本',
      { type: 'warning', confirmButtonText: '归档', cancelButtonText: '取消' }
    ).then(() => true, () => false)
    if (!confirmed || !subjectPageIsCurrent(scope)) return
    await loadVersionIdentity()
    if (!subjectPageIsCurrent(scope)) return
    if (!canArchiveVersion(row)) {
      ElMessage.warning('当前权限或版本状态已变化，请刷新后确认。')
      return
    }
    const result = await archiveAccountingSubjectVersion(tenantCode, row.versionCode)
    if (!subjectPageIsCurrent(scope)) return
    if (result?.versionCode !== row.versionCode || result.lifecycleStatus !== 'ARCHIVED') {
      ElMessage.warning('归档结果未确认，请刷新版本列表。')
    } else {
      subjectVersions.value = subjectVersions.value.map(version => version.versionCode === row.versionCode
        ? { ...version, lifecycleStatus: result.lifecycleStatus } : version)
      ElMessage.success('科目版本已归档')
    }
    await loadSubjectVersions()
  } catch (error) {
    if (subjectPageIsCurrent(scope)) ElMessage.error(getApiErrorMessage(error, '归档科目版本失败'))
  } finally {
    savingVersion.value = false
  }
}

async function submitRoot() {
  const generation = captureSubjectPage()
  if (!subjectWriteIsCurrent(generation, editingVersionCode.value, 'create') || savingRoot.value || !rootCodePreview.value) return
  const version = editingVersionCode.value
  if (!rootForm.subjectName) {
    ElMessage.error('请输入科目名称')
    return
  }
  savingRoot.value = true
  try {
    if (rootParent.value) {
      await createAccountingSubjectChild(tenantCode, currentYear.value, version, rootParent.value.subjectCode, {
        subjectName: rootForm.subjectName, remark: rootForm.remark, enabled: rootForm.enabled
      })
    } else {
      await createAccountingSubjectRoot(tenantCode, currentYear.value, version, {
        subjectName: rootForm.subjectName,
        category: rootForm.category,
        direction: rootForm.direction,
        remark: rootForm.remark,
        enabled: rootForm.enabled
      })
    }
    if (!subjectPageIsCurrent(generation) || selectedVersionCode.value !== version) return
    ElMessage.success('科目已新增')
    rootDialogVisible.value = false
    await loadSubjects()
  } catch (error) {
    if (subjectPageIsCurrent(generation)) showSubjectMaintenanceError(error, '新增科目失败')
  } finally {
    savingRoot.value = false
  }
}

function openEditDialog(row: SubjectRow) {
  if (!canMaintainSubject('edit')) return
  const reason = subjectActionDisabledReason(row, 'edit')
  if (reason) {
    ElMessage.warning(reason)
    return
  }
  selectedSubject.value = row
  editingVersionCode.value = row.versionCode
  editForm.subjectName = row.subjectName
  editForm.remark = row.remark || ''
  editDialogVisible.value = true
}

async function submitEdit() {
  const generation = captureSubjectPage()
  const version = editingVersionCode.value
  if (!subjectWriteIsCurrent(generation, version, 'edit') || savingEdit.value) return
  if (!selectedSubject.value?.subjectId || !selectedSubject.value.contentRevision) {
    ElMessage.warning('未取得当前科目的身份和修订，请刷新后再编辑。')
    return
  }
  if (!editForm.subjectName) {
    ElMessage.error('请输入科目名称')
    return
  }
  savingEdit.value = true
  try {
    await updateAccountingSubject(tenantCode, currentYear.value, version, selectedSubject.value.subjectCode, {
      subjectName: editForm.subjectName,
      remark: editForm.remark,
      changeReason: '科目资料维护',
      expectedContentRevision: selectedSubject.value.contentRevision,
      expectedSubjectId: selectedSubject.value.subjectId
    })
    if (!subjectPageIsCurrent(generation) || selectedVersionCode.value !== version) return
    ElMessage.success('科目已保存')
    editDialogVisible.value = false
    await loadSubjects()
  } catch (error) {
    if (subjectPageIsCurrent(generation)) ElMessage.error(getApiErrorMessage(error, '保存科目失败'))
  } finally {
    savingEdit.value = false
  }
}

function openChildDialog(row: SubjectRow) {
  if (!canMaintainSubject('create')) return
  const reason = subjectActionDisabledReason(row, 'child')
  if (reason) {
    ElMessage.warning(reason)
    return
  }
  selectedSubject.value = row
  editingVersionCode.value = row.versionCode
  childForm.subjectName = ''
  childForm.remark = ''
  childForm.enabled = true
  childDialogVisible.value = true
}

async function submitChild() {
  const generation = captureSubjectPage()
  const version = editingVersionCode.value
  if (!subjectWriteIsCurrent(generation, version, 'create') || savingChild.value || !childCodePreview.value) return
  if (!selectedSubject.value || !childForm.subjectName) {
    ElMessage.error('请输入科目名称')
    return
  }
  savingChild.value = true
  try {
    await createAccountingSubjectChild(tenantCode, currentYear.value, version, selectedSubject.value.subjectCode, {
      subjectName: childForm.subjectName, remark: childForm.remark, enabled: childForm.enabled
    })
    if (!subjectPageIsCurrent(generation) || selectedVersionCode.value !== version) return
    ElMessage.success('下级科目已新增')
    childDialogVisible.value = false
    await loadSubjects()
  } catch (error) {
    if (subjectPageIsCurrent(generation)) showSubjectMaintenanceError(error, '新增下级科目失败')
  } finally {
    savingChild.value = false
  }
}

async function confirmDelete(row: SubjectRow) {
  if (actionPending.value) return
  const generation = captureSubjectPage()
  const year = currentYear.value
  const version = row.versionCode
  if (!canSelectRow(row) || !subjectWriteIsCurrent(generation, version, 'delete')) return
  const reason = subjectActionDisabledReason(row, 'delete')
  if (reason) {
    ElMessage.warning(reason)
    return
  }
  const subjectId = row.subjectId
  if (typeof subjectId !== 'string') return
  const subjectCode = row.subjectCode
  const isCurrentTarget = () => subjectWriteIsCurrent(generation, version, 'delete')
    && flattenedRows.value.some(item => item.versionCode === version && item.subjectCode === subjectCode && item.subjectId === subjectId)
  deletingSubjectCode.value = subjectCode
  try {
    const precheck = await precheckAccountingSubjectDeletion(tenantCode, year, subjectCode, version, subjectId)
    if (!isCurrentTarget()) return
    if (precheck.canDelete !== true || precheck.reason !== null || precheck.message !== null) {
      ElMessage.warning(precheck.message || '科目引用暂无法完整核实')
      return
    }
    await ElMessageBox.confirm(`确认删除科目“${row.subjectCode} ${row.subjectName}”？提交时系统将再次核对下级科目和引用。`, '删除科目', {
      type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消'
    })
    if (!isCurrentTarget()) return
    await deleteAccountingSubject(tenantCode, year, version, subjectCode, subjectId)
    if (!subjectPageIsCurrent(generation) || selectedVersionCode.value !== version) return
    ElMessage.success('科目已删除')
    await loadSubjects()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close' && subjectPageIsCurrent(generation)) {
      ElMessage.error(getApiErrorMessage(error, '删除科目失败'))
    }
  } finally {
    deletingSubjectCode.value = ''
  }
}

function showSubjectMaintenanceError(error: unknown, fallback: string) {
  const message = getApiErrorMessage(error, fallback)
  const canOpenRules = () => hasStoredPermission('auxiliary:view') && hasStoredPermission('auxiliary_rule:view')
  if (!message.startsWith('启用或待校验的辅助规则科目组') || !canOpenRules()) {
    ElMessage.error(message)
    return
  }
  const scope = captureSubjectPage()
  void ElMessageBox.confirm(message, '辅助核算规则仍在使用', {
    confirmButtonText: '前往辅助核算', cancelButtonText: '关闭', type: 'warning'
  }).then(() => {
    if (subjectPageIsCurrent(scope) && canOpenRules()) void router.push('/auxiliary')
  }, () => {})
}

function confirmStatusChange(row: SubjectRow) {
  return changeSubjectStatus([row], !row.enabled, false)
}

function confirmBatchStatusChange(enabled: boolean) {
  return changeSubjectStatus(selectedSubjects.value, enabled, true)
}

async function changeSubjectStatus(candidateRows: SubjectRow[], enabled: boolean, batch: boolean) {
  if (actionPending.value) return
  const generation = captureSubjectPage()
  const version = selectedVersionCode.value
  if (!subjectWriteIsCurrent(generation, version, 'status')
    || candidateRows.some(row => !canSelectRow(row))) return
  const rows = candidateRows.filter(row => row.enabled !== enabled)
  if (!rows.length) return

  const action = enabled ? '启用' : '停用'
  const target = batch ? rows.length + ' 个科目' : '科目“' + rows[0].subjectCode + ' ' + rows[0].subjectName + '”'
  const impact = enabled ? '启用后仍须符合后续业务的科目使用条件。' : '停用只影响后续使用，原有历史记录保留。'
  statusConfirming.value = true
  try {
    const { value: reason } = await ElMessageBox.prompt('确认' + action + target + '？' + impact + ' 请填写原因。',
      (batch ? '批量' : '') + action + '科目', {
        type: enabled ? 'info' : 'warning', confirmButtonText: action, cancelButtonText: '取消',
        inputType: 'textarea',
        inputValidator: value => {
          const text = value?.trim()
          if (!text) return '请输入操作原因'
          return Array.from(text).length <= 1024 || '操作原因不超过1024个字符'
        }
      })
    if (!subjectWriteIsCurrent(generation, version, 'status')) return
    if (batch) batchStatusChanging.value = true
    else statusChangingCode.value = rows[0].subjectCode
    await updateAccountingSubjectStatus({
      tenantCode, year: currentYear.value, versionCode: version, subjectCodes: rows.map(row => row.subjectCode),
      enabled, confirmedImpact: true, changeReason: reason.trim()
    })
    if (!subjectPageIsCurrent(generation) || selectedVersionCode.value !== version) return
    ElMessage.success('科目已' + action)
    await loadSubjects()
    subjectTableRef.value?.clearSelection()
  } catch (error) {
    if (error !== 'close' && error !== 'cancel' && subjectPageIsCurrent(generation)) {
      showSubjectMaintenanceError(error, action + '科目失败')
    }
  } finally {
    if (subjectPageIsCurrent(generation)) {
      statusConfirming.value = false
      statusChangingCode.value = ''
      batchStatusChanging.value = false
    }
  }
}

async function downloadTemplate(format: 'csv' | 'excel' | 'csv-guide') {
  const generation = captureSubjectPage()
  const current = () => subjectPageIsCurrent(generation) && hasCurrentVersionIdentity('subject:export')
  if (!current() || downloadingTemplate.value) return
  downloadingTemplate.value = format
  try {
    const result = format === 'csv-guide'
      ? {
          fileName: '会计科目CSV导入字段说明.txt',
          contentType: 'text/plain;charset=utf-8',
          content: [
            '使用 UTF-8 保存 CSV。保留表头，导入前替换或删除模板中的示例行。',
            '上级科目编码（选填）：填写已有上级科目的编码。新增一级科目时留空。',
            '科目名称（必填）：填写科目名称。',
            '科目类别（必填）：资产、负债、共同、权益、成本、损益。新增下级须与上级一致。',
            '借贷方向（必填）：借或贷。新增下级须与上级一致。',
            '状态（选填）：启用或停用，留空时默认启用。',
            '备注（选填）：值包含逗号、换行或双引号时，用双引号包裹，字段中的双引号写成两个。',
            '科目编码由系统生成，请勿添加科目编码列。'
          ].join('\r\n')
        }
      : await downloadAccountingSubjectTemplate(format)
    if (!current()) return
    const fileName = await downloadFile(result)
    if (current()) ElMessage.success(`${fileName} 已开始下载`)
  } catch (error) {
    if (current()) ElMessage.error(getApiErrorMessage(error, '下载模板失败'))
  } finally {
    downloadingTemplate.value = ''
  }
}

function handleTemplateCommand(command: string | number | object) {
  if (command === 'excel' || command === 'csv' || command === 'csv-guide') {
    void downloadTemplate(command)
  }
}

async function exportSubjects(format: 'csv' | 'excel') {
  const generation = captureSubjectPage()
  if (!subjectPageIsCurrent(generation) || exportingFormat.value || !hasCurrentVersionIdentity('subject:export')) return
  const download = new AbortController()
  subjectExportDownload = download
  exportingFormat.value = format
  try {
    const selectedCodes = selectedSubjects.value.map((row) => row.subjectCode)
    const payload = {
      tenantCode,
      year: currentYear.value,
      versionCode: selectedVersionCode.value,
      format,
      subjectCodes: selectedCodes.length ? selectedCodes : undefined,
      keyword: filters.keyword,
      category: filters.category,
      level: filters.level,
      status: filters.status,
      source: filters.source,
      leaf: filters.leaf,
      auxiliaryRule: filters.auxiliaryRule,
      showParents: !selectedCodes.length && filters.showParents
    }
    if (!selectedCodes.length) {
      const confirmed = await ElMessageBox.confirm('未勾选科目。是否导出当前筛选范围内的全部科目？', '确认导出范围', {
        confirmButtonText: '导出当前筛选结果', cancelButtonText: '取消'
      }).then(() => true, () => false)
      if (!confirmed) return
    }
    const current = () => subjectPageIsCurrent(generation) && payload.versionCode === selectedVersionCode.value
      && hasCurrentVersionIdentity('subject:export')
    if (!current()) return
    const suggestedName = `${tenantCode}-${payload.year}-accounting-subjects.${format === 'excel' ? 'xlsx' : 'csv'}`
    const fileName = await downloadFile({
      fileName: suggestedName, signal: download.signal, loadBlob: async () => {
        if (!current()) throw new DOMException('页面或导出范围已变化', 'AbortError')
        const result = await exportAccountingSubjects(payload)
        if (!current()) throw new DOMException('页面或导出范围已变化', 'AbortError')
        if (result.fileName !== suggestedName || !result.contentType || !result.content) throw new Error('科目导出文件结果不完整')
        return makeDownloadBlob(result)
      }
    })
    if (current()) ElMessage.success(`已生成${selectedCodes.length ? '选中科目' : '当前筛选结果'}文件并发起下载 ${fileName}`)
  } catch (error) {
    if (!download.signal.aborted && subjectPageIsCurrent(generation) && !(error instanceof DOMException && error.name === 'AbortError')) {
      ElMessage.error(getApiErrorMessage(error, '导出科目失败'))
    }
  } finally {
    if (subjectExportDownload === download) {
      subjectExportDownload = null
      exportingFormat.value = ''
    }
  }
}

function handleExportCommand(command: string | number | object) {
  if (command === 'excel' || command === 'csv') {
    void exportSubjects(command)
  }
}

function subjectImportStorageKey() {
  try {
    const instance = window.localStorage.getItem('fms_login_instance')
    return instance && hasCurrentVersionIdentity('subject:import')
      ? `fms_subject_import_pending:${tenantCode}:${instance}` : null
  } catch {
    return null
  }
}

function restoreSubjectImport(): SubjectImportCommand | null {
  const storageKey = subjectImportStorageKey()
  if (!storageKey) return null
  try {
    const serialized = window.sessionStorage.getItem(storageKey)
    if (!serialized) return null
    const request: Partial<SubjectImportRequest> | null = JSON.parse(serialized)
    if (!request || typeof request.year !== 'number' || !Number.isInteger(request.year)
      || request.year < 1 || request.year > 9999 || typeof request.version !== 'string'
      || !request.version || request.version.length > 64 || typeof request.requestKey !== 'string'
      || !/^[0-9a-f]{32}$/.test(request.requestKey) || (request.format !== 'csv' && request.format !== 'xlsx')) return null
    return { year: request.year, version: request.version, requestKey: request.requestKey, format: request.format,
      scope: captureSubjectPage(), file: null, storageKey }
  } catch {
    return null
  }
}

function clearSubjectImport(command: SubjectImportCommand) {
  if (command.storageKey) {
    try {
      if (restoreSubjectImport()?.requestKey === command.requestKey) window.sessionStorage.removeItem(command.storageKey)
    } catch { /* 原批次已由服务端确认。 */ }
  }
  importCommand.value = null
}

function openCsvImport() {
  if (importingCsv.value || importTargetArchived.value || !hasCurrentVersionIdentity('subject:import')) return
  if (importCommand.value) {
    if (importCommand.value.file) return
    pendingImport = { scope: importCommand.value.scope, version: importCommand.value.version,
      resumeKey: importCommand.value.requestKey }
  } else {
    if (!ensureEditableVersion()) return
    pendingImport = { scope: captureSubjectPage(), version: selectedVersionCode.value }
  }
  csvInputRef.value?.click()
}

function openImportDialog() {
  if (subjectYearVersionMissing.value || !hasCurrentVersionIdentity('subject:import')) return
  if (!importCommand.value) importCommand.value = restoreSubjectImport()
  if (importCommand.value) {
    importDialogVisible.value = true
    return
  }
  if (!ensureEditableVersion()) {
    return
  }
  pasteImportText.value = ''
  importResult.value = null
  importDialogVisible.value = true
}

async function submitPasteImport() {
  if (importTargetArchived.value) return
  if (!pasteImportText.value.trim()) {
    ElMessage.warning('请先粘贴 CSV 内容')
    return
  }
  const file = new File([pasteImportText.value], `subjects-paste-${Date.now()}.csv`, { type: 'text/csv' })
  const command = importCommand.value
  if (command) {
    if (command.file || command.format !== 'csv' || importingCsv.value || !subjectPageIsCurrent(command.scope)
      || !hasCurrentVersionIdentity('subject:import')) return
    command.file = file
    await runSubjectImport(command, true)
    return
  }
  await submitSubjectImport(file, { scope: captureSubjectPage(), version: selectedVersionCode.value })
}

async function handleCsvImport(event: Event) {
  const target = pendingImport
  pendingImport = null
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || !target || !subjectPageIsCurrent(target.scope) || importingCsv.value) {
    return
  }
  if (!file.name.toLowerCase().endsWith('.csv') && !file.name.toLowerCase().endsWith('.xlsx')) {
    ElMessage.error('当前仅支持 CSV 或 Excel 文件')
    return
  }
  if (target.resumeKey) {
    const command = importCommand.value
    if (!command || command.requestKey !== target.resumeKey || importTargetArchived.value
      || !hasCurrentVersionIdentity('subject:import')) return
    if (!file.name.toLowerCase().endsWith(`.${command.format}`)) {
      ElMessage.warning('请选择原导入格式的文件')
      return
    }
    command.file = file
  } else if (target.version === selectedVersionCode.value) {
    await submitSubjectImport(file, target)
  }
}

async function submitSubjectImport(file: File, target: { scope: SubjectPageScope; version: string }) {
  if (!target.version || !subjectPageIsCurrent(target.scope) || target.version !== selectedVersionCode.value
    || isArchivedEnterpriseVersion(target.version) || importCommand.value || importingCsv.value
    || !hasCurrentVersionIdentity('subject:import')) return
  if (!window.crypto?.getRandomValues) {
    ElMessage.error('无法生成导入请求编号')
    return
  }
  const bytes = window.crypto.getRandomValues(new Uint8Array(16))
  const request: SubjectImportRequest = { year: currentYear.value, version: target.version,
    format: file.name.toLowerCase().endsWith('.xlsx') ? 'xlsx' : 'csv',
    requestKey: Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('') }
  const storageKey = subjectImportStorageKey()
  if (storageKey) {
    try {
      window.sessionStorage.setItem(storageKey, JSON.stringify(request))
    } catch {
      ElMessage.warning('此标签页无法保存原请求编号，导入结束前请保持页面打开。')
    }
  }
  importCommand.value = { ...request, scope: target.scope, file, storageKey }
  importResult.value = null
  await runSubjectImport(importCommand.value, true)
}

async function runSubjectImport(command: SubjectImportCommand, submit: boolean) {
  const file = command.file
  if (importingCsv.value || (submit && (!file || isArchivedEnterpriseVersion(command.version))) || !subjectPageIsCurrent(command.scope)
    || !hasCurrentVersionIdentity('subject:import')) return
  importingCsv.value = true
  try {
    const result = submit && file
      ? await importAccountingSubjectsCsv({ tenantCode, year: command.year, versionCode: command.version,
        requestKey: command.requestKey, file })
      : await getAccountingSubjectImportBatch(tenantCode, command.requestKey)
    if (!subjectPageIsCurrent(command.scope) || importCommand.value?.requestKey !== command.requestKey) return
    if (!result || typeof result.batchId !== 'string' || !/^[1-9][0-9]*$/.test(result.batchId)
      || !Array.isArray(result.importedSubjects) || !Array.isArray(result.errors)
      || result.importedSubjects.length !== result.successCount || result.errors.length !== result.failureCount
      || !['PROCESSING', 'FAILED', 'COMPLETED', 'COMPLETED_WITH_ERRORS'].includes(result.status)) {
      ElMessage.warning('原导入批次结果未确认，请沿原请求继续查询。')
      importDialogVisible.value = true
      return
    }
    importResult.value = result
    if (result.status !== 'PROCESSING') clearSubjectImport(command)
    importDialogVisible.value = true
    if (result.successCount && command.year === currentYear.value && command.version === selectedVersionCode.value) {
      await loadSubjects()
    }
  } catch (error) {
    if (!subjectPageIsCurrent(command.scope) || importCommand.value?.requestKey !== command.requestKey) return
    importDialogVisible.value = true
    const status = isAxiosError(error) ? error.response?.status : undefined
    const code = isAxiosError(error) ? error.response?.data?.code : undefined
    if (submit && status === 409 && code === 409101) {
      command.file = null
      ElMessage.warning('文件或参数与原导入不一致。原请求已保留，请换回原文件或查询原批次。')
    } else if (!submit && status === 404) {
      ElMessage.warning('暂未查到原批次，可继续使用原请求编号和原文件。')
    } else {
      ElMessage.warning(getApiErrorMessage(error, '原导入结果尚未确认，请查询原批次。'))
    }
  } finally {
    importingCsv.value = false
  }
}

async function copyImportErrors() {
  const scope = captureSubjectPage()
  const errors = importResult.value?.errors
  if (!subjectPageIsCurrent(scope) || !errors?.length) return
  try {
    await navigator.clipboard.writeText(errors.map(row => `第${row.rowNumber}行：${row.message}`).join('\n'))
    if (subjectPageIsCurrent(scope)) ElMessage.success('错误明细已复制')
  } catch {
    if (subjectPageIsCurrent(scope)) ElMessage.error('未能复制错误明细，可下载查看')
  }
}

async function downloadImportErrors() {
  const scope = captureSubjectPage()
  const errors = importResult.value?.errors
  if (!subjectPageIsCurrent(scope) || !errors?.length || importErrorDownload) return
  const content = ['行号,失败原因', ...errors.map(row => {
    const message = /^[\s]*[=+@-]/.test(row.message) ? "'" + row.message : row.message
    return `${row.rowNumber},"${message.replaceAll('"', '""')}"`
  })].join('\r\n')
  const request = new AbortController()
  importErrorDownload = request
  try {
    await downloadFile({
      fileName: '科目导入错误明细.csv', signal: request.signal,
      loadBlob: async () => new Blob(['\uFEFF', content], { type: 'text/csv;charset=utf-8' })
    })
  } catch (error) {
    if (subjectPageIsCurrent(scope) && !(error instanceof DOMException && error.name === 'AbortError')) {
      ElMessage.error('未能下载科目导入错误明细')
    }
  } finally {
    if (importErrorDownload === request) importErrorDownload = null
  }
}

async function showReference(row: SubjectRow) {
  const generation = captureSubjectPage()
  if (referenceCheckingCode.value || !hasStoredPermission('subject:reference')
    || !subjectPageIsCurrent(generation) || row.versionCode !== selectedVersionCode.value) return
  referenceCheckingCode.value = row.subjectCode
  try {
    const result = await checkAccountingSubjectReferences(tenantCode, currentYear.value, row.subjectCode, row.versionCode)
    if (!subjectPageIsCurrent(generation) || row.versionCode !== selectedVersionCode.value) return
    referenceResult.value = result
    referenceDialogVisible.value = true
  } catch (error) {
    if (subjectPageIsCurrent(generation)) ElMessage.error(getApiErrorMessage(error, '引用检查失败'))
  } finally {
    referenceCheckingCode.value = ''
  }
}

async function showVersion(row: SubjectRow, fromDetail = false) {
  const generation = captureSubjectPage()
  if (versionLoadingCode.value || !subjectPageIsCurrent(generation)
    || row.versionCode !== selectedVersionCode.value) return
  if (!canViewVersions()) {
    ElMessage.warning('无科目版本查看权限。')
    return
  }
  selectedSubject.value = row
  versionLoadingCode.value = row.subjectCode
  try {
    const [, changes] = await Promise.all([
      loadSubjectVersions(),
      listAccountingSubjectChanges(tenantCode, currentYear.value, row.subjectCode)
    ])
    if (!subjectPageIsCurrent(generation) || row.versionCode !== selectedVersionCode.value
      || (fromDetail && (!detailVisible.value || selectedSubject.value !== row))) return
    subjectChanges.value = changes.filter(change => change.tenantCode === tenantCode && change.year === row.year
      && change.versionCode === row.versionCode && change.subjectCode === row.subjectCode)
    if (fromDetail) detailVisible.value = false
    versionDialogVisible.value = true
  } catch (error) {
    if (subjectPageIsCurrent(generation)) ElMessage.error(getApiErrorMessage(error, '查看版本失败'))
  } finally {
    if (subjectPageIsCurrent(generation)) versionLoadingCode.value = ''
  }
}
</script>

<style scoped>
.hidden-file-input {
  display: none;
}

.reference-dialog {
  display: grid;
  gap: 16px;
}

.reference-table {
  width: 100%;
}

.version-text {
  display: block;
  min-height: 32px;
  line-height: 32px;
  font-size: 18px;
  font-weight: 600;
  color: #1f2937;
  overflow-wrap: anywhere;
}

.version-dialog {
  display: grid;
  gap: 18px;
}

.version-dialog h3 {
  margin: 0 0 10px;
  font-size: 16px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-start;
  gap: 8px;
}

:deep(.row-actions .el-button) {
  margin-left: 0;
}

.version-row-actions,
.preset-version-row-actions {
  min-width: 0;
}

.form-control {
  width: 100%;
}

.dialog-section-title {
  margin: 16px 0 10px;
  font-size: 15px;
  font-weight: 600;
  color: #1f2937;
}
</style>
