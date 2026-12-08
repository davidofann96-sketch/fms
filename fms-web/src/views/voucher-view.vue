<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>凭证管理</h2>
        <p>录入、复核和记账会计凭证，已关账或已结账期间禁止影响账务结果的操作。</p>
      </div>
      <div class="button-row action-wrap">
        <el-dropdown v-if="!crossTenantReviewMode" @command="downloadTemplate">
          <el-button :loading="Boolean(downloadingTemplate)">模板下载</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="excel">Excel</el-dropdown-item>
              <el-dropdown-item command="csv">CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button v-if="canImportVouchers" :loading="importingVoucher" @click="openImportDialog">导入</el-button>
        <el-button v-if="canSubmitVoucher" :disabled="loading || batchRunning || !selectedVoucherIds.length" @click="runBatch('submit')">批量提交复核</el-button>
        <el-button v-if="canReviewVoucher" :disabled="loading || batchRunning || !(crossTenantReviewMode ? selectedPendingVoucherIds : selectedVoucherIds).length" @click="runBatch('review')">批量复核</el-button>
        <el-button v-if="!crossTenantReviewMode && canPostVoucher" :disabled="loading || batchRunning || !selectedVoucherIds.length" @click="runBatch('post')">批量记账</el-button>
        <el-button v-if="!crossTenantReviewMode && canVoidVoucher" :disabled="loading || batchRunning || !selectedVoucherIds.length" type="danger" plain @click="runBatch('void')">批量作废</el-button>
        <el-button v-if="canRestoreVoucher" :disabled="loading || batchRunning || !selectedVoucherIds.length" @click="runBatch('restore')">批量恢复</el-button>
        <el-button v-if="canBatchPreviewVouchers" :disabled="loading || !selectedVoucherIds.length"
          @click="openPrintDialog(selectedVoucherIds, true)">批量打印预览</el-button>
        <el-dropdown v-if="canExportVouchers" :disabled="loading || Boolean(exportingFormat) || !selectedVoucherIds.length"
          @command="exportCurrentVouchers">
          <el-button :loading="Boolean(exportingFormat)" :disabled="loading || !selectedVoucherIds.length">导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="excel">Excel</el-dropdown-item>
              <el-dropdown-item command="csv">CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button v-if="canViewVoucherTemplates" @click="openTemplateDialog(true)">凭证模板</el-button>
        <el-button @click="loadPage">刷新</el-button>
        <el-button v-if="!crossTenantReviewMode && canCreateVoucher" type="primary" @click="openCreateDialog">新增凭证</el-button>
      </div>
    </div>

    <el-alert v-if="apiError" class="page-alert" type="error" show-icon :closable="false" :title="apiError" />
    <el-alert v-if="crossTenantReviewMode" class="page-alert" type="info" show-icon :closable="false" title="跨企业复核仅显示待复核凭证" />

    <el-form class="filter-bar" :inline="true" :model="filters">
      <el-form-item label="年度">
        <el-input v-model.trim="yearInput" inputmode="numeric" class="year-input" placeholder="1 至 9999"
          aria-label="会计年度" @keydown.enter.prevent="queryVoucherList" />
      </el-form-item>
      <el-form-item label="期间">
        <el-select v-model="filters.month" class="filter-select">
          <el-option label="全部" :value="0" />
          <el-option v-for="period in accountingPeriods" :key="period.id" :label="`${period.month}月`" :value="period.month" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="!crossTenantReviewMode" label="凭证类型">
        <el-select v-model="filters.type" class="filter-select" clearable filterable placeholder="全部">
          <el-option-group v-if="voucherTypes.length" label="按类型">
            <el-option v-for="type in voucherTypes" :key="`code:${type.typeCode}`" :value="`code:${type.typeCode}`"
              :label="`${type.voucherWord} · ${type.typeName}（${type.typeCode}）${type.enabled ? '' : '（已停用）'}`" />
          </el-option-group>
          <el-option-group v-if="voucherPage?.types.length" label="按凭证字">
            <el-option v-for="word in voucherPage?.types ?? []" :key="`word:${word}`" :label="word" :value="`word:${word}`" />
          </el-option-group>
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <span v-if="crossTenantReviewMode">待复核</span>
        <el-select v-else v-model="filters.statuses" class="status-select" multiple collapse-tags clearable placeholder="全部">
          <el-option label="草稿" value="草稿" />
          <el-option label="待复核" value="待复核" />
          <el-option label="已复核" value="已审核" />
          <el-option label="已记账" value="已记账" />
          <el-option label="已作废" value="已作废" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="!crossTenantReviewMode" label="凭证日期">
        <el-date-picker v-model="filters.dates" type="daterange" value-format="YYYY-MM-DD"
          start-placeholder="起始日期" end-placeholder="截止日期" />
      </el-form-item>
      <el-form-item v-if="!crossTenantReviewMode" label="摘要">
        <el-input v-model.trim="filters.summary" clearable placeholder="摘要关键词" class="keyword-input" />
      </el-form-item>
      <el-form-item v-if="!crossTenantReviewMode" label="科目">
        <el-input v-model.trim="filters.subject" clearable placeholder="科目编码或名称" class="keyword-input" />
      </el-form-item>
      <el-form-item label="凭证来源">
        <el-select v-model="filters.source" class="source-select">
          <el-option label="全部" value="all" />
          <el-option v-for="source in sourceOptions" :key="source" :label="source" :value="source" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词">
        <el-input v-model.trim="filters.keyword" clearable placeholder="凭证编号或摘要" class="keyword-input" />
      </el-form-item>
      <el-form-item v-if="!crossTenantReviewMode" label="排序">
        <el-select v-model="voucherSort" class="filter-select" @change="queryVoucherList">
          <el-option label="默认" value="" />
          <el-option label="凭证日期" value="voucherDate" />
          <el-option label="记账时间" value="postedAt" />
          <el-option label="业务编号" value="businessNo" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" @click="queryVoucherList">查询</el-button>
        <el-button v-if="!crossTenantReviewMode" @click="resetVoucherFilters">重置</el-button>
        <el-button v-if="!crossTenantReviewMode && hasStoredPermission('voucher:view')" :disabled="!filters.month"
          @click="numberCheckVisible = true">编号核对</el-button>
      </el-form-item>
    </el-form>

    <div class="summary-grid">
      <div class="summary-item">
        <span>凭证数量</span>
        <strong>{{ voucherPage?.total ?? filteredVouchers.length }}</strong>
      </div>
      <div class="summary-item">
        <span>草稿</span>
        <strong>{{ countByStatus('草稿') }}</strong>
      </div>
      <div class="summary-item">
        <span>待复核</span>
        <strong>{{ countByStatus('待复核') }}</strong>
      </div>
      <div class="summary-item">
        <span>已复核</span>
        <strong>{{ countByStatus('已审核') }}</strong>
      </div>
      <div class="summary-item">
        <span>已记账</span>
        <strong>{{ countByStatus('已记账') }}</strong>
      </div>
    </div>

    <el-table v-loading="loading" :data="filteredVouchers" border row-key="voucherId" empty-text="暂无凭证" @selection-change="onSelectionChange">
      <el-table-column type="selection" width="48" />
      <el-table-column prop="internalNo" label="内部编号" min-width="150">
        <template #default="{ row }">
          <el-button v-if="row.internalNo" link type="primary" @click="openDetail(row)">{{ row.internalNo }}</el-button>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column prop="formalNo" label="正式编号" min-width="150">
        <template #default="{ row }">
          <el-button v-if="row.formalNo" link type="primary" @click="openDetail(row)">{{ row.formalNo }}</el-button>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column prop="voucherDate" label="凭证日期" width="120" />
      <el-table-column prop="voucherType" label="凭证字" width="90" />
      <el-table-column prop="summary" label="摘要" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">{{ row.summary || '-' }}</template>
      </el-table-column>
      <el-table-column prop="source" label="凭证来源" width="120" />
      <el-table-column prop="createdBy" label="制单人" width="115" v-if="!crossTenantReviewMode">
        <template #default="{ row }">{{ row.createdBy || '-' }}</template>
      </el-table-column>
      <el-table-column label="借方合计" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.totalDebit) }}</template>
      </el-table-column>
      <el-table-column label="贷方合计" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.totalCredit) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="voucherStatusType(row.status)">{{ displayVoucherStatus(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="320" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" @click="openDetail(row)">详情</el-button>
            <el-button v-if="!crossTenantReviewMode && canCreateVoucher && canUseAsDraft(row, true)" size="small" @click="openCopyDialog(row)">复制</el-button>
            <el-button v-if="!crossTenantReviewMode && row.status === '草稿' && canEditVoucher && canUseAsDraft(row)" size="small" @click="openEditDialog(row)">编辑</el-button>
            <el-button v-if="row.status === '草稿' && canSubmitVoucher" size="small" type="primary" @click="submitForReview(row)">提交复核</el-button>
            <el-button v-if="row.status === '待复核' && canReviewVoucher" size="small" type="primary" @click="review(row)">复核通过</el-button>
            <el-button v-if="!crossTenantReviewMode && row.status === '草稿' && canVoidVoucher" size="small" type="danger" @click="voidCurrentVoucher(row)">作废</el-button>
            <el-button v-if="canReviewVoucher && (row.status === '待复核' || (!crossTenantReviewMode && row.status === '已审核'))" size="small" :disabled="returningVoucher" @click="returnToDraft(row)">{{ row.status === '已审核' ? '取消复核' : '退回' }}</el-button>
            <el-button v-if="!crossTenantReviewMode && row.status === '已审核' && canPostVoucher" size="small" type="primary" @click="post(row)">记账</el-button>
            <el-button v-if="!crossTenantReviewMode && row.status === '已记账'" size="small" type="danger" @click="redReversal(row)">红字冲销</el-button>
            <el-button v-if="row.status === '已作废' && canRestoreVoucher" size="small" @click="restoreCurrentVoucher(row)">恢复</el-button>
            <el-button v-if="row.status === '已作废' && canDeleteVoucher && row.tenantCode === tenantCode"
              size="small" type="danger" plain :disabled="deleteDialogVisible || deletingVoucher" @click="openVoucherDeletion(row)">永久删除</el-button>
            <el-button v-if="canPreviewVoucher" size="small" @click="openPrintDialog([row.voucherId])">打印预览</el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>
    <el-pagination v-if="!crossTenantReviewMode && voucherPage" :current-page="voucherPage.page"
      :page-size="voucherPage.pageSize" :total="voucherPage.total" :disabled="loading"
      layout="total, prev, pager, next" @current-change="changeVoucherPage" />

    <el-dialog v-model="dialogVisible" :title="templateEditSession ? '编辑凭证模板' : editingVoucherId ? '编辑凭证' : copyingVoucher ? '复制为新凭证' : '新增凭证'" width="860px"
      :before-close="requestCloseVoucherForm"
      :close-on-click-modal="!saving && !templateSaving && !attachmentMutating"
      :close-on-press-escape="!saving && !templateSaving && !attachmentMutating"
      :show-close="!saving && !templateSaving && !attachmentMutating">
      <el-form v-if="templateEditSession" label-width="100px" :disabled="templateSaving" @submit.prevent>
        <el-form-item label="模板名称" required>
          <el-input v-model.trim="templateEditSession.templateName" />
        </el-form-item>
        <el-form-item label="所属年度">{{ templateEditSession.year }} 年</el-form-item>
      </el-form>
      <el-form ref="voucherFormRef" :model="voucherForm" :rules="voucherRules" label-width="100px" :disabled="saving || templateSaving">
        <template v-if="!templateEditSession">
          <div class="voucher-head-row">
            <el-form-item label="凭证日期" prop="voucherDate">
              <el-date-picker v-model="voucherForm.voucherDate" type="date" value-format="YYYY-MM-DD" class="form-control"
                :disabled-date="isUnavailableVoucherDate" />
              <small v-if="voucherEditSession" class="voucher-date-hint">跨年请使用复制为新凭证</small>
            </el-form-item>
            <el-form-item label="凭证类型" prop="voucherTypeId">
              <el-select v-model="voucherForm.voucherTypeId" class="voucher-type-select">
                <el-option v-for="item in voucherTypes.filter((type: VoucherTypeRecord) => type.enabled)" :key="item.typeCode" :label="`${item.voucherWord} · ${item.typeName}`" :value="item.typeCode" />
              </el-select>
            </el-form-item>
          </div>
          <el-form-item label="凭证摘要">
            <el-autocomplete
              v-model.trim="voucherForm.summary"
              class="form-control"
              :fetch-suggestions="voucherSummarySuggestions(voucherForm)"
              placeholder="请输入凭证摘要（选填）"
            />
          </el-form-item>
          <div class="voucher-source-row">
            <el-form-item label="凭证来源"><el-input :model-value="voucherEditSession ? voucherEditSession.originalSource : '手工录入'" disabled /></el-form-item>
            <el-form-item label="来源单号"><el-input v-model.trim="voucherForm.sourceNo" :disabled="!!voucherEditSession"
              placeholder="请输入来源单号（选填）" /></el-form-item>
          </div>
          <el-form-item v-if="voucherEditSession?.attachmentCountReadable !== false" label="附单据数" prop="attachmentCount">
            <el-input v-model.trim="voucherForm.attachmentCount" inputmode="numeric" class="attachment-count-input" />
          </el-form-item>
        </template>

        <div class="section-title">凭证分录</div>
        <el-alert v-if="appliedTemplateOutsideYear" type="warning" :closable="false"
          :title="`已选模板属于 ${selectedDraftTemplateYear} 年。请选择该年度的凭证日期，或重新加载当前年度的模板。`" />
        <el-alert v-if="!formEntryOptions" type="info" :closable="false"
          :title="optionsError || (entryYear === null ? '请选择目标凭证日期' : '正在加载目标年度的科目和辅助核算规则')">
          <el-button v-if="optionsError" link type="primary" @click="refreshEntryOptions">重试</el-button>
        </el-alert>
        <el-alert v-else-if="templateEditSession && !templateEditReady" type="warning" :closable="false"
          title="模板与当前年度科目版本不一致，请返回模板列表核对" />
        <el-alert v-for="issue in copyIssues" :key="issue" :title="issue" type="warning" :closable="false" />
        <el-table :data="voucherForm.entries" border row-key="lineNo">
          <el-table-column label="科目" min-width="220">
            <template #default="{ row }">
              <el-select v-model="row.subjectCode" filterable class="form-control" placeholder="请选择末级科目"
                :disabled="!formEntryOptions || !!row.exactAmounts" @change="onSubjectChange(row)">
                <el-option
                  v-for="subject in selectableSubjects"
                  :key="subject.subjectCode"
                  :label="`${subject.subjectCode} ${subject.subjectName}`"
                  :value="subject.subjectCode"
                />
              </el-select>
            </template>
          </el-table-column>
          <el-table-column label="辅助核算" min-width="260">
            <template #default="{ row }">
              <span v-if="!formEntryOptions" class="muted-text">等待加载目标年度资料</span>
              <span v-else-if="auxiliaryIssue(row)" role="alert">{{ auxiliaryIssue(row) }}</span>
              <div v-else-if="row.combinations" class="aux-entry-fields">
                <el-button link type="primary" @click="openCombinationEditor(row)">编辑组合（{{ row.combinations.length }}）</el-button>
              </div>
              <div v-else-if="auxiliaryRequirements(row).length" class="aux-entry-fields">
                <div v-for="requirement in auxiliaryRequirements(row)" :key="requirement.dimCode">
                  <span>{{ requirement.dimName }}（{{ requirement.required ? '必填' : '选填' }}{{ requirement.allowMulti ? '，可跨组合多选' : '，单值' }}）</span>
                  <small class="aux-rule-source">{{ auxiliaryRuleSource(requirement) }}</small>
                  <el-select
                    :model-value="auxiliaryValue(row, requirement.dimCode)"
                    filterable
                    class="aux-select"
                    :aria-label="requirement.dimName"
                    :placeholder="`请选择${requirement.dimName}`"
                    @update:model-value="setAuxiliaryValue(row, requirement.dimCode, $event)"
                  >
                    <el-option
                      v-for="value in requirement.values"
                      :key="value.valueCode"
                      :label="`${value.valueCode} ${value.valueName}`"
                      :value="value.valueCode"
                    >{{ auxiliaryValueOptionLabel(value) }}</el-option>
                  </el-select>
                </div>
                <el-button link type="primary" @click="openCombinationEditor(row)">分配组合</el-button>
              </div>
              <span v-else class="muted-text">该科目未配置辅助核算</span>
              <el-button v-if="(copyingVoucher || templateEditSession) && formEntryOptions && invalidCopiedAuxiliaries(row).length" link type="danger" @click="clearInvalidCopiedAuxiliaries(row)">清除失效辅助值</el-button>
            </template>
          </el-table-column>
          <el-table-column label="摘要" min-width="180">
            <template #default="{ row }">
              <el-autocomplete
                v-model.trim="row.summary"
                :fetch-suggestions="voucherSummarySuggestions(row)"
                :placeholder="templateEditSession ? '请输入分录摘要（选填）' : '请输入分录摘要'"
              />
            </template>
          </el-table-column>
          <el-table-column v-if="templateEditSession" label="方向" width="100">
            <template #default="{ row }">
              <el-select :model-value="row.templateDirection" @change="changeTemplateDirection(row, $event)">
                <el-option label="借" value="借" />
                <el-option label="贷" value="贷" />
              </el-select>
            </template>
          </el-table-column>
          <el-table-column label="借方金额" width="160">
            <template #default="{ row }">
              <span v-if="row.exactAmounts">{{ formatCombinationAmount(row.exactAmounts.debit) }}</span>
              <el-input v-else v-model.trim="row.debitAmount" inputmode="decimal" class="money-input"
                :disabled="Boolean(templateEditSession && row.templateDirection !== '借')"
                :placeholder="row.templateDirection === '借' ? '请输入借方金额' : undefined" @focus="selectAmount" />
            </template>
          </el-table-column>
          <el-table-column label="贷方金额" width="160">
            <template #default="{ row }">
              <span v-if="row.exactAmounts">{{ formatCombinationAmount(row.exactAmounts.credit) }}</span>
              <el-input v-else v-model.trim="row.creditAmount" inputmode="decimal" class="money-input"
                :disabled="Boolean(templateEditSession && row.templateDirection !== '贷')"
                :placeholder="row.templateDirection === '贷' ? '请输入贷方金额' : undefined" @focus="selectAmount" />
            </template>
          </el-table-column>
          <el-table-column v-if="!templateEditSession" label="现金流量项目" min-width="190">
            <template #default="{ row }">
              <el-select v-if="isCashSubject(row.subjectCode)" v-model="row.cashFlowItemKey" clearable placeholder="未关联" class="form-control">
                <el-option v-for="item in cashFlowItems" :key="item.itemKey" :label="item.itemName" :value="item.itemKey" />
              </el-select>
              <span v-else class="muted-text">仅现金/银行科目可关联</span>
              <el-button v-if="copyingVoucher && invalidCopiedCashFlow(row)" link type="danger" @click="row.cashFlowItemKey = null">清除失效关联</el-button>
            </template>
          </el-table-column>
          <el-table-column label="操作" :width="templateEditSession ? 90 : 144">
            <template #default="{ row, $index }">
              <el-button v-if="!templateEditSession" size="small" :disabled="!row.subjectCode || !formEntryOptions"
                @click="copyEntry(row)">复制</el-button>
              <el-button size="small" type="danger"
                :disabled="voucherForm.entries.length <= (templateEditSession ? 1 : 2) || $index <= lastExactAmountRow"
                @click="removeEntry($index)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
        <div class="entry-actions">
          <el-button @click="addEntry">新增分录</el-button>
          <el-button v-if="!templateEditSession && canManageVoucherTemplates" :loading="templateSaving"
            :disabled="!formEntryOptions || lastExactAmountRow >= 0" @click="saveCurrentAsTemplate">保存为模板</el-button>
          <el-button v-if="canViewVoucherTemplates && canApplyVoucherTemplate" :disabled="!formEntryOptions || lastExactAmountRow >= 0" @click="openTemplateDialog()">加载模板</el-button>
          <span v-if="templateEditSession">借方合计：{{ formatDraftTotal(totalDebit, true) }}　贷方合计：{{ formatDraftTotal(totalCredit, true) }}</span>
        </div>
        <template v-if="!templateEditSession">
          <div class="entry-totals">
            <span>借方合计：{{ formatDraftTotal(totalDebit) }}</span>
            <span>贷方合计：{{ formatDraftTotal(totalCredit) }}</span>
            <span>分录 {{ voucherForm.entries.length }} 行</span>
            <span aria-live="polite">
              <template v-if="draftAmountIssue">{{ draftAmountIssue }}</template>
              <template v-else-if="draftDifference === null">金额待核</template>
              <template v-else-if="draftDifference === 0n">借贷平衡</template>
              <template v-else>
                借贷不平衡，{{ draftDifference > 0n ? '借方' : '贷方' }}多
                {{ formatDraftTotal(draftDifference > 0n ? draftDifference : -draftDifference, true) }}
              </template>
            </span>
          </div>
          <details v-if="draftDifference !== null" class="entry-exact-totals">
            <summary>查看精确合计</summary>
            <span>借方 {{ formatDraftTotal(totalDebit, true) }}，贷方 {{ formatDraftTotal(totalCredit, true) }}</span>
          </details>
        </template>
      </el-form>
      <VoucherAttachments :context="dialogVisible && !templateEditSession ? voucherEditSession : null"
        :editable="canEditVoucher" :disabled="saving || confirmingDraftDiscard" :format-time="formatVoucherOperationTime"
        @blocked="attachmentWriteBlocked = $event" @mutating="attachmentMutating = $event" @revision="acceptAttachmentRevision" />
      <template #footer>
        <el-button :disabled="saving || templateSaving || attachmentMutating" @click="requestCloseVoucherForm()">取消</el-button>
        <el-button v-if="templateEditSession && canViewVoucherTemplates && canManageVoucherTemplates" type="primary"
          :loading="templateSaving" :disabled="!templateEditReady" @click="submitTemplateEdit">保存修改</el-button>
        <el-button v-else-if="!templateEditSession && (editingVoucherId ? canEditVoucher : canCreateVoucher)"
          type="primary" :loading="saving" :disabled="templateSaving || attachmentWriteBlocked || !formEntryOptions || appliedTemplateOutsideYear"
          @click="submitVoucher">{{ editingVoucherId ? '保存修改' : '保存草稿' }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="templateDialogVisible" :title="templateListContext?.management ? `${templateListContext.year} 年凭证模板` : '凭证模板'" width="760px">
      <div v-if="templateListContext?.management" class="button-row">
        <el-button :type="templateListContext.archived ? 'default' : 'primary'" @click="openTemplateDialog(true)">
          可用模板
        </el-button>
        <el-button :type="templateListContext.archived ? 'primary' : 'default'" @click="openTemplateDialog(true, true)">
          已归档
        </el-button>
      </div>
      <el-alert v-if="templateListError" type="error" show-icon :closable="false" :title="templateListError" />
      <el-table v-else v-loading="templateLoading" :data="displayedVoucherTemplates" border
        :empty-text="templateListContext?.archived ? '暂无已归档模板' : '暂无凭证模板'">
        <el-table-column prop="templateName" label="模板名称" min-width="180" />
        <el-table-column v-if="templateListContext?.archived" label="末版" min-width="110">
          <template #default="{ row }">{{ row.entryTemplateRef?.templateVersionNo ?? '待核实' }}</template>
        </el-table-column>
        <el-table-column v-if="!templateListContext?.archived" prop="versionCode" label="科目版本" min-width="180" />
        <el-table-column v-if="!templateListContext?.archived" label="分录数" width="90">
          <template #default="{ row }">{{ row.entries?.length ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="操作" width="240" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button v-if="!templateListContext?.management && canViewVoucherTemplates && canApplyVoucherTemplate" size="small" type="primary" @click="loadVoucherTemplate(row)">加载</el-button>
              <el-button v-if="templateListContext?.management && canViewVoucherTemplates" size="small"
                @click="openTemplateHistory(row)">版本</el-button>
              <el-button v-if="templateListContext?.management && !templateListContext.archived && canViewVoucherTemplates && canManageVoucherTemplates"
                size="small" :disabled="!canEditTemplate(row)" @click="openTemplateEditor(row)">编辑</el-button>
              <el-button v-if="templateListContext?.management && !templateListContext.archived && canManageVoucherTemplates"
                size="small" type="danger" @click="deleteCurrentTemplate(row)">删除</el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button v-if="templateListError && templateListContext"
          @click="openTemplateDialog(templateListContext.management, templateListContext.archived)">重试</el-button>
        <el-button type="primary" @click="templateDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="templateHistoryVisible" title="凭证模板版本" width="min(980px, 94vw)" append-to-body>
      <template v-if="templateHistory">
        <p v-if="templateHistory.lastVersion === null">原模板版次待核实</p>
        <div v-else v-loading="templateHistoryLoading">
          <div class="row-actions">
            <el-button :disabled="templateHistoryLoading || templateHistoryVersion === '1'"
              @click="moveTemplateHistory(-1n)">上一版</el-button>
            <span>第 {{ templateHistoryVersion }} 版</span>
            <el-button :disabled="templateHistoryLoading || templateHistoryVersion === templateHistory.lastVersion"
              @click="moveTemplateHistory(1n)">下一版</el-button>
            <el-button v-if="!templateHistoryLoading && !templateHistoryRecord"
              @click="readTemplateHistory(templateHistoryVersion)">重试</el-button>
          </div>
          <template v-if="templateHistoryRecord">
            <p>{{ templateHistoryRecord.templateName }} · 科目版本 {{ templateHistoryRecord.versionCode }}</p>
            <p>保存时间 {{ formatVoucherOperationTime(templateHistoryRecord.updatedAt) }}</p>
            <p v-if="templateHistoryRecord.sourcePreset">
              平台来源 {{ templateHistoryRecord.sourcePreset.templateId }} · 第 {{ templateHistoryRecord.sourcePreset.versionNo }} 版
            </p>
            <VoucherEntryTemplateEntries :entries="templateHistoryRecord.entries" />
          </template>
        </div>
      </template>
      <template #footer><el-button @click="templateHistoryVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="combinationEditorVisible" title="辅助核算组合" width="720px" @closed="combinationEntry = null">
      <p v-if="combinationEntry && auxiliaryIssue(combinationEntry)" role="alert">{{ auxiliaryIssue(combinationEntry) }}</p>
      <template v-else-if="combinationEntry">
        <p>
          原分录借方 {{ formatDraftTotal(combinationUnits(draftAmountText(combinationEntry, 'debit')), true) }}，
          贷方 {{ formatDraftTotal(combinationUnits(draftAmountText(combinationEntry, 'credit')), true) }}
        </p>
        <el-form v-for="(group, index) in editedCombinations" :key="index" label-width="110px">
          <div class="section-title">组合 {{ index + 1 }}</div>
          <el-form-item v-for="requirement in auxiliaryRequirements(combinationEntry)" :key="requirement.dimCode"
            :label="requirement.allowMulti ? `${requirement.dimName}（可跨组合多选）` : requirement.dimName" :required="requirement.required">
            <small class="aux-rule-source">{{ auxiliaryRuleSource(requirement) }}</small>
            <el-select :model-value="combinationValue(group, requirement.dimCode)"
              filterable clearable class="form-control" :aria-label="requirement.dimName"
              @update:model-value="setCombinationValue(group, requirement.dimCode, $event)">
              <el-option v-for="value in stableValues(requirement)" :key="value.valueId"
                :label="`${value.valueCode} ${value.valueName}`" :value="value.valueId"
              >{{ auxiliaryValueOptionLabel(value) }}</el-option>
            </el-select>
          </el-form-item>
          <el-form-item v-for="item in unavailableDimensions(combinationEntry, group)" :key="item.dimTypeId" :label="item.dimTypeId">
            <el-button link type="danger" @click="setCombinationValue(group, item.dimTypeId)">移除不适用维度</el-button>
          </el-form-item>
          <el-form-item label="借方金额">
            <el-input v-model.trim="group.debit" inputmode="decimal" :aria-label="`组合 ${index + 1} 借方金额`" />
          </el-form-item>
          <el-form-item label="贷方金额">
            <el-input v-model.trim="group.credit" inputmode="decimal" :aria-label="`组合 ${index + 1} 贷方金额`" />
          </el-form-item>
          <el-form-item>
            <el-button link type="danger" :disabled="editedCombinations.length <= 1" @click="editedCombinations.splice(index, 1)">删除组合</el-button>
          </el-form-item>
        </el-form>
        <el-button @click="editedCombinations.push(emptyCombination())">新增组合</el-button>
      </template>
      <template #footer>
        <el-button @click="combinationEditorVisible = false">取消</el-button>
        <el-button type="primary" @click="applyCombinations">确定</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="numberCheckVisible" :title="`${filters.year}年${filters.month}月凭证编号核对`" width="600px">
      <el-form inline>
        <el-form-item label="凭证类型">
          <el-select v-model="numberCheckType" class="filter-select" placeholder="选择凭证类型">
            <el-option v-for="type in voucherTypes" :key="type.typeCode"
              :label="`${type.voucherWord} · ${type.typeName}${type.enabled ? '' : '（已停用）'}`" :value="type.typeCode" />
          </el-select>
        </el-form-item>
        <el-button :disabled="!numberCheckType || !filters.month" :loading="checkingNumbers" @click="loadNumberCheck">核对</el-button>
      </el-form>
      <div v-if="numberCheck">
        <p>{{ numberCheck.unknown.length ? '按已核实号码计算的缺号' : '缺号' }}：{{ numberCheck.missing.map(gap => gap.first === gap.last ? gap.first : `${gap.first}–${gap.last}`).join('、') || '无' }}</p>
        <p v-if="!numberCheck.duplicates.length && !numberCheck.duplicateFormalNumbers?.length">
          重号：{{ numberCheck.unknown.length ? '仍有号码待核实' : '无' }}
        </p>
        <div v-for="duplicate in numberCheck.duplicates" :key="duplicate.sequence">
          重号 {{ duplicate.sequence }}
          <el-button v-for="voucher in duplicate.vouchers" :key="voucher.voucherId" link @click="openDetail(voucher)">
            {{ voucher.formalNo }}（{{ voucher.businessNo || voucher.voucherId }}）
          </el-button>
        </div>
        <div v-for="duplicate in numberCheck.duplicateFormalNumbers" :key="duplicate.formalNo">
          正式号重复 {{ duplicate.formalNo }}
          <el-button v-for="voucher in duplicate.vouchers" :key="voucher.voucherId" link @click="openDetail(voucher)">
            {{ voucher.businessNo || voucher.voucherId }}
          </el-button>
        </div>
        <p>待核实：<span v-if="!numberCheck.unknown.length">无</span>
          <el-button v-for="voucher in numberCheck.unknown" :key="voucher.voucherId" link @click="openDetail(voucher)">
            {{ voucher.formalNo || voucher.businessNo || voucher.voucherId }}
          </el-button>
        </p>
      </div>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="凭证详情" width="960px">
      <el-descriptions v-if="currentVoucher" :column="2" border>
        <el-descriptions-item v-if="currentVoucher.businessNo" label="业务编号">{{ currentVoucher.businessNo }}</el-descriptions-item>
        <el-descriptions-item label="内部编号">{{ currentVoucher.internalNo }}</el-descriptions-item>
        <el-descriptions-item label="正式编号">{{ currentVoucher.formalNo || '-' }}</el-descriptions-item>
        <el-descriptions-item label="凭证日期">{{ currentVoucher.voucherDate }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ displayVoucherStatus(currentVoucher.status) }}</el-descriptions-item>
        <el-descriptions-item label="凭证字">{{ currentVoucher.voucherType }}</el-descriptions-item>
        <template v-if="!crossTenantReviewMode">
          <el-descriptions-item v-if="canReadAttachmentCount(currentVoucher.attachmentCount)" label="附单据数">
            {{ currentVoucher.attachmentCount ?? '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="制单人">{{ currentVoucher.createdBy || '-' }}</el-descriptions-item>
          <el-descriptions-item label="制单时间">{{ currentVoucher.createdAt || '-' }}</el-descriptions-item>
          <el-descriptions-item label="复核人">{{ currentVoucher.reviewedBy || '-' }}</el-descriptions-item>
          <el-descriptions-item label="复核时间">{{ currentVoucher.reviewedAt || '-' }}</el-descriptions-item>
          <el-descriptions-item label="记账人">{{ currentVoucher.postedBy || '-' }}</el-descriptions-item>
          <el-descriptions-item label="记账时间">{{ currentVoucher.postedAt || '-' }}</el-descriptions-item>
          <el-descriptions-item v-if="currentVoucher.entryTemplateRef" label="制单模板">
            {{ currentVoucher.entryTemplateRef.templateId }}
            <template v-if="currentVoucher.entryTemplateRef.templateVersionNo">（第 {{ currentVoucher.entryTemplateRef.templateVersionNo }} 版）</template>
            <template v-else>（版次待核实）</template>
            <el-button v-if="canReadEntryTemplateSnapshot(currentVoucher)" link type="primary"
              :loading="entrySnapshotLoading" @click="loadEntryTemplateSnapshot">查看采用快照</el-button>
          </el-descriptions-item>
        </template>
        <el-descriptions-item label="来源系统">{{ currentVoucher.source ?? '-' }}</el-descriptions-item>
        <el-descriptions-item label="外部单据编号">{{ currentVoucher.sourceNo || '-' }}</el-descriptions-item>
        <el-descriptions-item label="外部版本">{{ displaySourceVersion(currentVoucher.sourceVersion) }}</el-descriptions-item>
        <el-descriptions-item label="外部单据类型">{{ externalDocumentTypeName(currentVoucher.sourceDocumentType) }}</el-descriptions-item>
        <el-descriptions-item label="来源请求号">{{ currentVoucher.sourceRequestId || '-' }}</el-descriptions-item>
        <el-descriptions-item label="查看外部单据">
          <el-button v-if="canOpenExternalDocument(currentVoucher)" link type="primary" @click="openExternalDocumentFromVoucher">查看外部单据</el-button>
          <span v-else>-</span>
        </el-descriptions-item>
        <el-descriptions-item label="摘要" :span="2">{{ currentVoucher.summary }}</el-descriptions-item>
      </el-descriptions>
      <el-table v-if="currentVoucher" class="detail-table" :data="Array.isArray(currentVoucher.entries) ? currentVoucher.entries : []" border>
        <el-table-column prop="subjectCode" label="科目编码" width="120" />
        <el-table-column prop="subjectName" label="科目名称" min-width="160" />
        <el-table-column label="辅助核算" min-width="180">
          <template #default="{ row }">
            <ul v-if="Array.isArray(row.combinations)" class="voucher-combination-summary">
              <li v-for="(group, index) in row.combinations" :key="index">
                {{ formatAuxiliaries(group.items) || '无辅助项目' }}
                <span v-if="group.debit !== undefined">，借 {{ formatCombinationAmount(group.debit) }}</span>
                <span v-if="group.credit !== undefined">，贷 {{ formatCombinationAmount(group.credit) }}</span>
              </li>
            </ul>
            <span v-else-if="Array.isArray(row.auxiliaries) && row.auxiliaries.length">
              {{ formatAuxiliaries(row.auxiliaries) }}
            </span>
            <span v-else>{{ row.auxiliaries === '***' ? '***' : '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="summary" label="摘要" min-width="160" />
        <el-table-column label="外部来源明细" min-width="230">
          <template #default="{ row }">{{ externalEntryTrace(row) }}</template>
        </el-table-column>
        <el-table-column label="借方金额" width="120">
          <template #default="{ row }">{{ formatMoney(row.debitAmount, row.debitAmountText) }}</template>
        </el-table-column>
        <el-table-column label="贷方金额" width="120">
          <template #default="{ row }">{{ formatMoney(row.creditAmount, row.creditAmountText) }}</template>
        </el-table-column>
      </el-table>
      <VoucherAttachments :context="voucherDetailAttachmentContext" :format-time="formatVoucherOperationTime" />
      <section v-if="visibleEntryTemplateSnapshot" class="voucher-operation-history" aria-labelledby="voucher-template-snapshot-title">
        <h3 id="voucher-template-snapshot-title">制单模板采用快照</h3>
        <p v-if="visibleEntryTemplateSnapshot.templateVersionNo === null">原模板版次待核实</p>
        <el-collapse v-else>
          <el-collapse-item v-for="(application, index) in visibleEntryTemplateSnapshot.applications"
            :key="`${application.historyId}-${index}`" :name="index"
            :title="`${application.templateName} · 第 ${application.templateVersionNo} 版`">
            <p>采用时间 {{ application.appliedAt || '-' }} · 科目版本 {{ application.versionBody.template.versionCode || '-' }}</p>
            <p v-if="application.versionBody.sourcePreset">
              平台来源 {{ application.versionBody.sourcePreset.templateId }} · 第 {{ application.versionBody.sourcePreset.versionNo }} 版
            </p>
            <VoucherEntryTemplateEntries :entries="application.versionBody.template.entries" />
          </el-collapse-item>
        </el-collapse>
      </section>
      <section v-if="voucherOperationHistory !== undefined" class="voucher-operation-history" aria-labelledby="voucher-operation-history-title">
        <h3 id="voucher-operation-history-title">操作记录</h3>
        <el-table :data="voucherOperationHistory" row-key="eventId" border empty-text="暂无操作记录">
          <el-table-column label="操作时间" width="185">
            <template #default="{ row }">{{ formatVoucherOperationTime(row.occurredAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" min-width="115">
            <template #default="{ row }">{{ voucherOperationActionLabels.get(row.actionType) || row.actionType || '-' }}</template>
          </el-table-column>
          <el-table-column label="变更摘要" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">{{ row.changeSummary || '-' }}</template>
          </el-table-column>
          <el-table-column label="操作人" min-width="150">
            <template #default="{ row }">{{ row.operatorName || row.operatorUsername || voucherOperationActorLabels.get(row.actorKind ?? '') || '-' }}</template>
          </el-table-column>
        </el-table>
      </section>
      <template #footer>
        <el-button v-if="!crossTenantReviewMode && currentVoucher?.status === '草稿' && canEditVoucher && canUseAsDraft(currentVoucher)" @click="openEditFromDetail">编辑</el-button>
        <el-button v-if="currentVoucher?.status === '草稿' && canSubmitVoucher" type="primary" @click="submitForReview(currentVoucher)">提交复核</el-button>
        <el-button v-if="currentVoucher?.status === '待复核' && canReviewVoucher && crossTenantReviewMode" type="primary" @click="review(currentVoucher)">复核通过</el-button>
        <el-button v-if="!crossTenantReviewMode && currentVoucher?.status === '待复核' && canReviewVoucher" type="primary" @click="review(currentVoucher)">复核通过</el-button>
        <el-button v-if="currentVoucher && canReviewVoucher && (currentVoucher.status === '待复核' || (!crossTenantReviewMode && currentVoucher.status === '已审核'))" :disabled="returningVoucher" @click="returnToDraft(currentVoucher)">{{ currentVoucher.status === '已审核' ? '取消复核' : '退回' }}</el-button>
        <el-button v-if="!crossTenantReviewMode && currentVoucher?.status === '已审核' && canPostVoucher" type="primary" @click="post(currentVoucher)">记账</el-button>
        <el-button v-if="!crossTenantReviewMode && canCreateVoucher && currentVoucher && canUseAsDraft(currentVoucher, true)" @click="openCopyDialog(currentVoucher)">复制</el-button>
        <el-button type="primary" @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="deleteDialogVisible" title="永久删除凭证" width="min(640px, calc(100% - 32px))"
      :close-on-click-modal="false" :close-on-press-escape="!deletingVoucher" :show-close="!deletingVoucher">
      <p v-if="!deletePrecheck" role="status">正在检查凭证及关联影响…</p>
      <template v-else>
        <el-descriptions :column="1" border>
          <el-descriptions-item label="凭证 ID">{{ deletePrecheck.voucherId }}</el-descriptions-item>
          <el-descriptions-item label="永久业务编号">{{ deletePrecheck.businessNo || '-' }}</el-descriptions-item>
          <el-descriptions-item label="凭证状态">{{ displayVoucherStatus(deletePrecheck.status) }}</el-descriptions-item>
          <el-descriptions-item label="引用核验">{{ deletePrecheck.coverage === 'COMPLETE' ? '已核齐' : '尚未核齐' }}</el-descriptions-item>
        </el-descriptions>
        <el-table v-if="deletePrecheck.references.length" :data="deletePrecheck.references" max-height="240" border>
          <el-table-column prop="moduleCode" label="来源模块" width="100" />
          <el-table-column label="关联对象" min-width="150">
            <template #default="{ row }">{{ voucherDeleteCategoryLabels.get(row.objectType) ?? row.objectType }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">{{ voucherDeleteReferenceStatuses.get(row.status) ?? row.status }}</template>
          </el-table-column>
          <el-table-column label="数量" width="100" align="right">
            <template #default="{ row }">{{ row.count ?? '未核定' }}</template>
          </el-table-column>
          <el-table-column label="删除资格" width="110">
            <template #default="{ row }">{{ row.blocking ? '阻断' : '可保留' }}</template>
          </el-table-column>
        </el-table>
        <el-table v-if="deletePrecheck.impact.length" :data="deletePrecheck.impact" max-height="300" border>
          <el-table-column label="影响对象" min-width="140">
            <template #default="{ row }">{{ voucherDeleteCategoryLabels.get(row.category) ?? row.category }}</template>
          </el-table-column>
          <el-table-column label="拟处置" width="100">
            <template #default="{ row }">{{ voucherDeleteDispositions.get(row.disposition) ?? row.disposition }}</template>
          </el-table-column>
          <el-table-column label="数量" width="100" align="right">
            <template #default="{ row }">{{ row.count ?? '未核定' }}</template>
          </el-table-column>
        </el-table>
        <el-alert v-if="!voucherDeleteDigest" title="当前凭证未通过永久删除预检" type="warning" :closable="false" />
        <ul v-if="deletePrecheck.blockers.length">
          <li v-for="(blocker, index) in deletePrecheck.blockers" :key="index">
            {{ voucherDeleteCategoryLabels.get(blocker.category) ?? blocker.category }}：{{ blocker.message }}
          </li>
        </ul>
      </template>
      <template #footer>
        <el-button :disabled="deletingVoucher" @click="closeVoucherDeletion">{{ voucherDeleteDigest ? '取消' : '关闭' }}</el-button>
        <el-button v-if="voucherDeleteDigest && canDeleteVoucher" type="danger" :loading="deletingVoucher"
          @click="confirmVoucherDeletion">确认永久删除</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="importDialogVisible" :title="`导入 ${importContext?.year ?? filters.year} 年 ${importContext?.month ?? filters.month} 月凭证`"
      width="880px" :show-close="!importingVoucher" :close-on-click-modal="!importingVoucher" :close-on-press-escape="!importingVoucher">
      <el-alert
        class="page-alert"
        type="info"
        show-icon
        :closable="false"
        title="使用当前 Excel 或 CSV 模板。按 import_group_no 分组，source_line_no 在文件内唯一。任一组有错，整批入库为零。"
      />
      <template v-if="!voucherImportBatchId && !pendingVoucherImport">
        <div class="import-actions">
          <el-button @click="openVoucherFileImport">选择 Excel / CSV 文件</el-button>
          <span v-if="selectedImportFile">已选择：{{ selectedImportFile.name }}</span>
        </div>
        <el-input v-model="pasteContent" type="textarea" :rows="8" aria-label="粘贴 CSV 内容"
          placeholder="可粘贴带模板表头的 CSV 内容" @input="selectedImportFile = null" />
      </template>
      <p v-if="pendingVoucherImport && !importResult" role="status">
        {{ importingVoucher ? '正在提交导入' : '导入结果待确认，请重试原请求' }}
        <span v-if="'file' in pendingVoucherImport">（{{ pendingVoucherImport.file.name }}）</span>
      </p>
      <p v-else-if="voucherImportBatchId && !importResult" role="status">当前无法读取导入结果</p>
      <template v-if="importResult">
        <p role="status">批次 {{ importResult.batchId }} · {{ voucherImportStatuses[importResult.status] }}</p>
        <div v-if="importResult.status !== 'PROCESSING'" class="import-result">
          <el-tag type="info">校验通过 {{ importResult.validatedGroupCount }} 组 / {{ importResult.validatedRowCount }} 行</el-tag>
          <el-tag :type="importResult.status === 'COMPLETED' ? 'success' : 'info'">
            实际入库 {{ importResult.successCount }} 张 / {{ importResult.importedRowCount }} 行
          </el-tag>
          <el-tag v-if="importResult.failureCount > 0" type="danger">错误 {{ importResult.failureCount }} 项</el-tag>
        </div>
        <el-table v-if="importResult.groups.length" :data="importResult.groups" row-key="ordinal" border aria-label="导入组结果">
          <el-table-column type="expand">
            <template #default="{ row }">
              <el-table :data="row.rows" row-key="rowNumber" size="small" aria-label="组内来源行">
                <el-table-column v-if="row.rows[0]?.worksheet" prop="worksheet" label="工作表" min-width="120" show-overflow-tooltip />
                <el-table-column prop="rowNumber" label="文件行号" width="90" />
                <el-table-column prop="sourceLineNo" label="来源行编号" min-width="150" show-overflow-tooltip />
                <el-table-column label="行校验" min-width="125">
                  <template #default="{ row: line }">{{ line.validated ? '已通过' : '未确认通过' }}</template>
                </el-table-column>
              </el-table>
            </template>
          </el-table-column>
          <el-table-column prop="ordinal" label="顺序" width="70" />
          <el-table-column prop="importGroupNo" label="分组编号" min-width="125" show-overflow-tooltip />
          <el-table-column label="结果" min-width="135">
            <template #default="{ row }">{{ voucherImportGroupStatuses.get(row.status) ?? '-' }}</template>
          </el-table-column>
          <el-table-column prop="validatedRowCount" label="校验通过行" width="110" />
          <el-table-column prop="importedRowCount" label="实际入库行" width="110" />
          <el-table-column label="凭证 ID" min-width="155" show-overflow-tooltip>
            <template #default="{ row }">{{ row.voucherId ?? '-' }}</template>
          </el-table-column>
        </el-table>
      </template>
      <el-table v-if="importResult?.errors.length" :data="importResult.errors" border empty-text="无失败行">
        <el-table-column label="文件行号" width="90">
          <template #default="{ row }">{{ row.rowNumber || '-' }}</template>
        </el-table-column>
        <el-table-column label="分组编号" min-width="125" show-overflow-tooltip>
          <template #default="{ row }">{{ row.importGroupNo ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="来源行编号" min-width="125" show-overflow-tooltip>
          <template #default="{ row }">{{ row.sourceLineNo ?? '-' }}</template>
        </el-table-column>
        <el-table-column prop="message" label="失败原因" min-width="240" />
      </el-table>
      <template #footer>
        <el-button :disabled="importingVoucher" @click="importDialogVisible = false">关闭</el-button>
        <el-button v-if="voucherImportBatchId" :disabled="importingVoucher" @click="runVoucherImport('query')">查询原结果</el-button>
        <el-button v-if="pendingVoucherImport" type="primary" :loading="importingVoucher"
          @click="runVoucherImport('submit')">重试原请求</el-button>
        <el-button v-else-if="!voucherImportBatchId" type="primary" :disabled="!selectedImportFile && !pasteContent.trim()"
          @click="submitVoucherImport">导入</el-button>
      </template>
    </el-dialog>

    <el-dialog :model-value="Boolean(preparedVoucherExport)" title="保存凭证导出文件"
      width="min(420px, calc(100% - 32px))" :show-close="!exportingFormat"
      :close-on-click-modal="!exportingFormat" :close-on-press-escape="!exportingFormat"
      @update:model-value="!$event && cancelVoucherExport()">
      <p v-if="preparedVoucherExport">{{ preparedVoucherExport.fileName }}</p>
      <p v-if="!canChooseVoucherExportLocation">文件由浏览器保存到默认下载目录。</p>
      <template #footer>
        <el-button :disabled="Boolean(exportingFormat)" @click="cancelVoucherExport">关闭</el-button>
        <el-button type="primary" :loading="Boolean(exportingFormat)" @click="saveVoucherExport">保存文件</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="batchResultVisible" :title="batchResultTitle" width="640px">
      <el-table :data="batchResultRows" row-key="voucherId" max-height="420">
        <el-table-column prop="voucherLabel" label="凭证" min-width="140" />
        <el-table-column prop="outcomeLabel" label="结果" width="108" />
        <el-table-column prop="message" label="原因" min-width="260" />
      </el-table>
    </el-dialog>

    <el-dialog :model-value="Boolean(printContext)" title="凭证打印预览" width="min(820px, calc(100% - 32px))"
      @update:model-value="!$event && closePrintDialog()">
      <p v-if="printContext">
        已选 {{ printContext.voucherIds.length }} 张凭证<span v-if="printContext.voucherWords.length">，凭证字 {{ printContext.voucherWords.join('、') }}</span>
      </p>
      <el-form class="print-form" label-width="90px">
        <el-form-item label="打印模板">
          <el-select v-model="printTemplateCode" class="form-control" placeholder="请选择打印模板"
            :loading="printTemplatesLoading" :disabled="printTemplatesLoading || !enabledPrintTemplates.length">
            <el-option
              v-for="template in enabledPrintTemplates"
              :key="template.templateCode"
              :label="`${template.templateName || template.templateCode} · ${template.voucherType}${template.defaultTemplate ? '（默认）' : ''}`"
              :value="template.templateCode"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <el-alert v-if="printPreviewError" type="error" show-icon :closable="false" :title="printPreviewError" />
      <section v-if="printPreviewData" aria-label="预览结果">
        <p role="status">{{ printPreviewData.templateName }} · 版本 {{ printPreviewData.templateVersionNo }} · 共 {{ printPreviewData.pageCount }} 页</p>
        <div class="print-preview">
          <figure v-for="page in printPreviewData.pages" :key="page.pageNumber" class="print-preview-page">
            <img :src="`data:image/png;base64,${page.imageBase64}`" :alt="`凭证打印预览第 ${page.pageNumber} 页`"
              @error="showPrintPreviewImageError(page)">
            <figcaption>第 {{ page.pageNumber }} 页</figcaption>
          </figure>
        </div>
      </section>
      <template #footer>
        <el-button @click="closePrintDialog">关闭</el-button>
        <el-button type="primary" :disabled="!printTemplateCode" :loading="printPreviewLoading" @click="loadPrintPreview">预览</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { isAxiosError } from 'axios'
import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef, toRef, watch } from 'vue'
import VoucherAttachments from './voucher-attachments.vue'
import VoucherEntryTemplateEntries from './voucher-entry-template-entries.vue'
import { useRoute, useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createVoucher,
  batchPostVouchers,
  batchRestoreVouchers,
  batchReviewVouchers,
  batchSubmitVouchers,
  batchVoidVouchers,
  cancelVoucherReview,
  checkVoucherNumbers,
  createVoucherExport,
  deleteVoucherTemplate,
  downloadVoucherExport,
  downloadVoucherTemplate,
  getApiErrorMessage,
  getVoucherDetail,
  getVoucherImport,
  importVouchers,
  listPrintTemplates,
  listAuxiliaryRules,
  listAuxiliaryTypes,
  listAuxiliaryValues,
  listAccountingSubjects,
  listAccountingPeriods,
  listCashFlowItems,
  listVoucherSummaries,
  listVoucherTemplates,
  listArchivedVoucherTemplates,
  getVoucherEntryTemplateSnapshot,
  listVoucherTypes,
  listVouchers,
  pageVouchers,
  pasteVouchersCsv,
  permanentlyDeleteVoucher,
  precheckVoucherDeletion,
  previewPrintTemplate,
  postVoucher,
  redReversalVoucher,
  returnVoucher,
  restoreVoucher,
  reviewVoucher,
  saveVoucherTemplate,
  submitVoucher as submitVoucherApi,
  updateVoucher,
  voidVoucher,
  type AccountingPeriod,
  type AuxiliaryValue,
  type CashFlowItemOption,
  type VoucherImportResult,
  type VoucherBatchItemResult,
  type VoucherCombinationInput,
  type VoucherDeletePrecheck,
  type VoucherEntryCombination,
  type VoucherEntryTemplateReference,
  type VoucherEntryTemplateSnapshot,
  type VoucherExportReceipt,
  type VoucherExportRequest,
  type PrintTemplatePreview,
  type PrintTemplateListRecord,
  type VoucherRecord,
  type VoucherPage,
  type VoucherNumberCheck,
  type VoucherTemplateCreatePayload,
  type VoucherTemplateRecord,
  type VoucherArchivedTemplate,
  type VoucherTypeRecord
} from '../api/p1'
import { auxiliaryValueOptionLabel } from '../utils/auxiliary-value-option-label'
import { downloadFile } from '../utils/download'
import { hasStoredPermission } from '../utils/stored-permission'
import { isCrossTenantSession } from '../utils/cross-tenant-session'
import { tenantQueryContext } from '../utils/tenant-query-context'
import { resolveVoucherRequirements, type AuxiliaryRequirement, type VoucherEntryOptions } from '../utils/voucher-auxiliary-requirements'
import { loadVoucherPageData } from '../utils/voucher-page-loading'

interface VoucherEntryForm {
  lineNo: number
  subjectCode: string
  summary: string
  debitAmount: string | undefined
  creditAmount: string | undefined
  exactAmounts?: { debit: string; credit: string }
  copiedDebit?: string
  copiedCredit?: string
  templateDirection?: '借' | '贷'
  auxiliaries: Array<{ dimCode: string; valueCode: string }>
  combinations?: VoucherCombinationInput[]
  hasUnallocatedHistoricalAuxiliaries?: boolean
  cashFlowItemKey: string | null
}

interface TemplateListContext {
  tenant: string
  generation: number
  loginInstance: string | null
  year: number
  management: boolean
  archived: boolean
}

interface TemplateEditSession {
  tenant: string
  generation: number
  year: number
  versionCode: string
  templateId: string
  expectedVersionNo: string
  templateName: string
}

const firstVoucherYear = 1
const lastVoucherYear = 9999
const firstStoredVoucherYear = 1000
const currentYear = Number(new Intl.DateTimeFormat('en', { year: 'numeric', timeZone: 'Asia/Shanghai' }).format())
const route = useRoute()
const router = useRouter()
const moneyFormatter = new Intl.NumberFormat('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const tenantCode = toRef(() => window.localStorage.getItem('fms_tenant') || 'demo')
const crossTenantReviewMode = toRef(() => isCrossTenantSession(window.localStorage))
const filters = reactive({
  year: currentYear,
  month: 0,
  type: '',
  statuses: [] as VoucherRecord['status'][],
  dates: null as [string, string] | null,
  summary: '',
  subject: '',
  source: 'all',
  keyword: ''
})
const yearInput = ref(String(filters.year))
watch(() => filters.year, year => { yearInput.value = String(year) }, { flush: 'sync' })
const vouchers = ref<VoucherRecord[]>([])
const voucherPage = ref<VoucherPage | null>(null)
const voucherSort = ref<'' | 'voucherDate' | 'postedAt' | 'businessNo'>('')
const numberCheckVisible = ref(false)
const numberCheckType = ref('')
const checkingNumbers = ref(false)
const numberCheck = ref<VoucherNumberCheck | null>(null)
let numberCheckRequest = 0
watch([numberCheckVisible, numberCheckType, () => filters.year, () => filters.month, () => tenantQueryContext.generation], () => {
  numberCheckRequest++
  numberCheck.value = null
  checkingNumbers.value = false
}, { flush: 'sync' })
const accountingPeriods = ref<AccountingPeriod[]>([])
const voucherTypes = ref<VoucherTypeRecord[]>([])
const selectedVoucherIds = ref<string[]>([])
const selectedVoucherRows = ref<VoucherRecord[]>([])
const cashFlowItems = ref<CashFlowItemOption[]>([])
const loading = ref(false)
const saving = ref(false)
const returningVoucher = ref(false)
const apiError = ref('')
const dialogVisible = ref(false)
const detailVisible = ref(false)
const currentVoucher = ref<VoucherRecord | null>(null)
const voucherDetailAttachmentContext = computed(() => {
  const voucher = currentVoucher.value
  return detailVisible.value && voucher ? { voucherId: voucher.voucherId, tenant: voucher.tenantCode } : null
})
const entryTemplateSnapshot = shallowRef<VoucherEntryTemplateSnapshot | null>(null)
const entrySnapshotLoading = ref(false)
let entrySnapshotSequence = 0
const visibleEntryTemplateSnapshot = computed(() => detailVisible.value && canReadEntryTemplateSnapshot(currentVoucher.value)
  ? entryTemplateSnapshot.value : null)
watch(detailVisible, visible => {
  if (!visible) ++voucherReadSequence
}, { flush: 'sync' })
watch([detailVisible, currentVoucher, () => tenantQueryContext.generation], () => {
  ++entrySnapshotSequence
  entryTemplateSnapshot.value = null
  entrySnapshotLoading.value = false
}, { flush: 'sync' })
type VoucherDeleteTarget = { voucherId: string; tenant: string; generation: number; loginInstance: string | null }
const voucherDeleteTarget = shallowRef<VoucherDeleteTarget | null>(null)
const deletePrecheck = shallowRef<VoucherDeletePrecheck | null>(null)
const deletingVoucher = ref(false)
const deleteDialogVisible = computed({
  get: () => voucherDeleteTarget.value !== null,
  set: (visible) => { if (!visible) closeVoucherDeletion() },
})
const voucherDeleteDigest = computed(() => {
  const target = voucherDeleteTarget.value
  const result = deletePrecheck.value
  const businessNo = result?.businessNo?.trim()
  return target && result && result.voucherId === target.voucherId && result.canDelete === true
    && result.coverage === 'COMPLETE' && result.status === '已作废'
    && !result.blockers.length && !result.references.some(reference => reference.blocking || reference.status === 'UNKNOWN')
    && businessNo && businessNo !== '***' && businessNo !== '-'
    && result.impact.filter(item => item.category === 'VOUCHER').length === 1
    && result.impact.some(item => item.category === 'VOUCHER' && item.disposition === 'DELETE' && item.count === 1)
    && result.impact.every(item => item.disposition === 'KEEP' || (item.disposition === 'DELETE' && item.count !== null))
    && typeof result.expectedImpact === 'string' && /^[0-9a-f]{64}$/.test(result.expectedImpact)
    ? result.expectedImpact : null
})
const voucherDeleteCategoryLabels = new Map([
  ['VOUCHER', '凭证'], ['ENTRIES', '分录'], ['AUXILIARIES', '分录辅助项'], ['ENTRY_SOURCE_LINES', '分录来源行'],
  ['COMBINATIONS', '辅助组合'], ['COMBINATION_VALUES', '辅助组合值'], ['BUSINESS_NUMBER', '永久业务编号'],
  ['AUDIT_HISTORY', '操作审计'], ['STATUS', '凭证状态'], ['POSTING_HISTORY', '记账历史'], ['PERIOD', '会计期间'],
  ['VOUCHER_IDENTITY', '凭证身份'], ['BUSINESS_LINK', '业务关联'], ['REFERENCE_COVERAGE', '引用核验'],
  ['CORRECTION_REFERENCE', '更正关联'], ['GENERATION_SOURCE', '生成来源'], ['GENERATION_SNAPSHOT', '模板及生成快照'],
  ['FORMAL_PRINT', '正式打印'], ['ATTACHMENT_REFERENCE', '附件与文件引用'],
])
const voucherDeleteDispositions = new Map([['DELETE', '删除'], ['KEEP', '保留']])
const voucherDeleteReferenceStatuses = new Map([['PRESENT', '存在'], ['UNKNOWN', '待核实']])
const voucherOperationHistory = computed(() => {
  if (!detailVisible.value || crossTenantReviewMode.value || tenantQueryContext.changing
      || currentVoucher.value?.tenantCode !== tenantCode.value || !hasStoredPermission('voucher:view')) return undefined
  const history = currentVoucher.value.operationHistory
  return Array.isArray(history) ? history : undefined
})
const voucherOperationActionLabels = new Map([
  ['CREATE', '新增'], ['UPDATE', '修改'], ['STATUS', '状态变更'], ['POST', '记账'], ['DELETE', '删除'],
])
const voucherOperationActorLabels = new Map([
  ['SYSTEM', '系统'], ['SYSTEM_TASK', '系统任务'], ['EXTERNAL_API', '外部系统'],
])
let voucherReadSequence = 0
let draftReadSequence = 0
let voucherPageActive = true
interface VoucherEditSession {
  voucherId: string
  tenant: string
  generation: number
  draftRevision: string
  originalYear: number
  originalSummary: string | null
  originalSource: string
  attachmentCountReadable: boolean
}
const voucherEditSession = ref<VoucherEditSession | null>(null)
const attachmentWriteBlocked = ref(false)
const attachmentMutating = ref(false)
const editingVoucherId = computed(() => voucherEditSession.value?.voucherId ?? null)
const copyingVoucher = ref(false)
const templateEditSession = ref<TemplateEditSession | null>(null)
const templateSaving = ref(false)
const combinationEditorVisible = ref(false)
const combinationEntry = ref<VoucherEntryForm | null>(null)
const editedCombinations = ref<VoucherCombinationInput[]>([])
const voucherFormRef = ref<FormInstance>()
const businessDateFormat = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit'
})
const voucherForm = reactive({
  voucherDate: todayString(),
  voucherTypeId: '',
  summary: '',
  sourceNo: '',
  attachmentCount: '0',
  entryTemplateRef: undefined as VoucherEntryTemplateReference | undefined,
  entries: defaultEntries()
})
let initialDraftForm: string | null = null
const confirmingDraftDiscard = ref(false)
const entryYear = computed(() => templateEditSession.value?.year
  ?? voucherEditSession.value?.originalYear
  ?? (/^\d{4}-\d{2}-\d{2}$/.test(voucherForm.voucherDate || '') ? periodFromDate(voucherForm.voucherDate).year : null))
const selectedDraftTemplateYear = ref<number | null>(null)
const appliedTemplateOutsideYear = computed(() => Boolean(voucherForm.entryTemplateRef)
  && entryYear.value !== null && selectedDraftTemplateYear.value !== entryYear.value)
interface LoadedEntryOptions {
  generation: number
  options: VoucherEntryOptions
}
const pageEntryOptions = ref<LoadedEntryOptions | null>(null)
const dialogEntryOptions = ref<LoadedEntryOptions | null>(null)
const optionsError = ref('')
let optionsRequest = 0
function currentEntryOptions(loaded: LoadedEntryOptions | null) {
  if (!loaded || loaded.generation !== tenantQueryContext.generation || tenantQueryContext.changing) return null
  const tree = loaded.options.subjectTree
  return tree.tenantCode === tenantCode.value && tree.year === entryYear.value ? loaded.options : null
}
const formEntryOptions = computed(() => {
  if (!dialogVisible.value) return null
  return currentEntryOptions(dialogEntryOptions.value)
    ?? (copyingVoucher.value || templateEditSession.value ? null : currentEntryOptions(pageEntryOptions.value))
})
const templateEditReady = computed(() => {
  const session = templateEditSession.value
  return session !== null && isCurrentTemplateEdit(session)
    && formEntryOptions.value?.subjectTree.versionCode === session.versionCode
})
watch(dialogVisible, visible => {
  if (visible) return
  ++draftReadSequence
  initialDraftForm = null
  voucherEditSession.value = null
  combinationEditorVisible.value = false
  combinationEntry.value = null
  editedCombinations.value = []
  templateEditSession.value = null
  templateSaving.value = false
}, { flush: 'sync' })
watch([dialogVisible, copyingVoucher, entryYear, () => tenantQueryContext.generation], () => void refreshEntryOptions())

const crossYearEditMessage = '编辑日期须在原会计年度内，跨年请使用复制为新凭证'

const voucherRules: FormRules = {
  voucherDate: [
    { required: true, message: '请选择凭证日期', trigger: 'change' },
    { validator: (_rule, value: string, callback) => {
      if (!value) return callback()
      const year = Number(value.slice(0, 4))
      const date = new Date(`${value}T00:00:00Z`)
      if (!/^[0-9]{4}-[0-9]{2}-[0-9]{2}$/.test(value) || year < firstStoredVoucherYear || year > lastVoucherYear
        || Number.isNaN(date.getTime()) || date.toISOString().slice(0, 10) !== value) {
        return callback(new Error('请选择 1000 年至 9999 年之间的有效凭证日期'))
      }
      const edit = voucherEditSession.value
      if (edit && year !== edit.originalYear) {
        return callback(new Error(crossYearEditMessage))
      }
      if (value > todayString()) return callback(new Error('凭证日期不能晚于当前业务日期'))
      callback()
    }, trigger: 'change' }
  ],
  voucherTypeId: [{ required: true, message: '请选择凭证类型', trigger: 'change' }],
  attachmentCount: [{
    validator: (_rule, value: string, callback) => {
      if (parseAttachmentCountInput(value) === null) callback(new Error('附单据数须为 0 至 999 的整数'))
      else callback()
    },
    trigger: 'blur'
  }]
}

const selectableSubjects = computed(() => (formEntryOptions.value?.subjectTree.subjects ?? [])
  .filter(subject => subject.enabled && subject.leaf))
const lastExactAmountRow = computed(() => voucherForm.entries.reduce(
  (last, entry, index) => entry.exactAmounts ? index : last, -1
))
const totalDebit = computed(() => draftTotal('debit'))
const totalCredit = computed(() => draftTotal('credit'))
const draftAmountIssue = computed(() => voucherForm.entries.map(entry => entryAmountIssue(entry)).find(Boolean) ?? '')
const draftDifference = computed(() => {
  const debit = totalDebit.value
  const credit = totalCredit.value
  return debit === null || credit === null ? null : debit - credit
})
const downloadingTemplate = ref('')
const exportingFormat = ref('')
let voucherExportController: AbortController | undefined
const voucherExportRequests = new Map<string, string>()
const preparedVoucherExport = shallowRef<{
  signature: string
  receipt: VoucherExportReceipt
  format: VoucherExportRequest['format']
  fileName: string
  isCurrent: () => boolean
} | null>(null)
const canChooseVoucherExportLocation = 'showSaveFilePicker' in window && typeof window.showSaveFilePicker === 'function'
interface VoucherImportContext {
  tenantCode: string
  year: number
  month: number
  session: string
}
type PendingVoucherImport = { requestKey: string } & ({ file: File } | { content: string })

const voucherImportRequest = shallowRef<AbortController | null>(null)
const importingVoucher = computed(() => voucherImportRequest.value !== null)
const importDialogVisible = ref(false)
const importContext = shallowRef<VoucherImportContext | null>(null)
const pasteContent = ref('')
const selectedImportFile = shallowRef<File | null>(null)
const pendingVoucherImport = shallowRef<PendingVoucherImport | null>(null)
const voucherImportBatchId = ref<string | null>(null)
const importResult = shallowRef<VoucherImportResult | null>(null)
const voucherImportStatuses: Record<VoucherImportResult['status'], string> = {
  PROCESSING: '处理中', COMPLETED: '导入完成', COMPLETED_WITH_ERRORS: '校验有误，整批未入库', FAILED: '导入已终止'
}
const voucherImportGroupStatuses = new Map<VoucherImportResult['groups'][number]['status'], string>([
  ['IMPORTED', '已入库'], ['VALIDATED', '已校验，未入库'], ['INVALID', '校验未通过'], ['NOT_VALIDATED', '未完成校验'],
])
const batchRunning = ref(false)
const batchResultVisible = ref(false)
const batchResultTitle = ref('')
const batchResultRows = ref<Array<VoucherBatchItemResult & { voucherLabel: string; outcomeLabel: string }>>([])
const batchOutcomeLabels: Record<VoucherBatchItemResult['outcome'], string> = {
  SUCCESS: '成功', FAILED: '失败', UNKNOWN: '待确认', NOT_ATTEMPTED: '未执行'
}
const voucherTemplates = ref<VoucherTemplateRecord[]>([])
const archivedVoucherTemplates = ref<VoucherArchivedTemplate[]>([])
const templateDialogVisible = ref(false)
const templateLoading = ref(false)
const templateListError = ref('')
const templateListContext = ref<TemplateListContext | null>(null)
const displayedVoucherTemplates = computed(() => templateListContext.value?.archived
  ? archivedVoucherTemplates.value : voucherTemplates.value)
const templateHistoryVisible = ref(false)
const templateHistory = shallowRef<{ context: TemplateListContext; id: string; lastVersion: string | null } | null>(null)
const templateHistoryVersion = ref('')
const templateHistoryRecord = shallowRef<VoucherTemplateRecord | null>(null)
const templateHistoryLoading = ref(false)
watch(templateHistoryVisible, visible => {
  if (visible) return
  templateHistory.value = null
  templateHistoryVersion.value = ''
  templateHistoryRecord.value = null
  templateHistoryLoading.value = false
}, { flush: 'sync' })
watch(templateDialogVisible, visible => {
  if (visible) return
  templateHistoryVisible.value = false
  templateListContext.value = null
  voucherTemplates.value = []
  archivedVoucherTemplates.value = []
  templateListError.value = ''
  templateLoading.value = false
}, { flush: 'sync' })
watch(() => filters.year, () => {
  if (templateListContext.value?.management) templateDialogVisible.value = false
  if (templateEditSession.value) dialogVisible.value = false
}, { flush: 'sync' })
watch([() => filters.year, () => filters.month, selectedVoucherIds, loading],
  cancelVoucherExport, { flush: 'sync' })
watch([() => tenantQueryContext.generation, () => tenantQueryContext.changing], () => {
  cancelVoucherExport()
  voucherExportRequests.clear()
}, { flush: 'sync' })
onBeforeUnmount(() => {
  voucherPageActive = false
  document.removeEventListener('visibilitychange', onPrintPageVisibilityChange)
  window.removeEventListener('pagehide', closePrintDialog)
  closePrintDialog()
  cancelVoucherExport()
  cancelVoucherImportRequest()
  ++voucherReadSequence
  ++numberCheckRequest
  closeVoucherDeletion()
  templateDialogVisible.value = false
  if (templateEditSession.value) dialogVisible.value = false
})
watch(() => tenantQueryContext.generation, () => {
  closeVoucherDeletion()
  suspendVoucherImport()
  numberCheckVisible.value = false
  numberCheckType.value = ''
  filters.type = ''
  voucherSort.value = ''
  vouchers.value = []
  voucherPage.value = null
  accountingPeriods.value = []
  voucherTypes.value = []
  cashFlowItems.value = []
  pageEntryOptions.value = null
  selectedVoucherRows.value = []
  selectedVoucherIds.value = []
  currentVoucher.value = null
  detailVisible.value = false
  batchResultVisible.value = false
  batchResultRows.value = []
  templateDialogVisible.value = false
  if (dialogVisible.value) {
    dialogVisible.value = false
    combinationEditorVisible.value = false
    copyingVoucher.value = false
  }
}, { flush: 'sync' })
type VoucherPrintContext = {
  tenantCode: string
  loginInstance: string
  authSource: string | null
  generation: number
  batch: boolean
  voucherIds: string[]
  voucherWords: string[]
}
const printContext = shallowRef<VoucherPrintContext | null>(null)
const printTemplates = shallowRef<PrintTemplateListRecord[]>([])
const printTemplatesLoading = ref(false)
const printTemplateCode = ref('')
const printPreviewData = shallowRef<PrintTemplatePreview | null>(null)
const printPreviewError = ref('')
const printPreviewLoading = ref(false)
let printPreviewRequest = 0
const canPreviewVoucher = toRef(() => canUseVoucherPrintPreview(false))
const canBatchPreviewVouchers = toRef(() => canUseVoucherPrintPreview(true))
const enabledPrintTemplates = computed(() => printTemplates.value.filter(template => template.enabled
  && template.tenantCode === printContext.value?.tenantCode && isPositiveBigintText(template.currentVersionId)
  && isPositiveBigintText(template.currentVersionNo)))
watch(printTemplateCode, clearPrintPreview, { flush: 'sync' })
watch([() => tenantQueryContext.generation, () => tenantQueryContext.changing, () => route.fullPath,
  () => filters.year, () => filters.month, selectedVoucherIds, loading], closePrintDialog, { flush: 'sync' })
const sourceOptions = computed(() => (voucherPage.value?.sources
  ?? Array.from(new Set(vouchers.value.map((item) => item.source).filter(Boolean))))
  .slice().sort((a, b) => a.localeCompare(b, 'zh-CN')))
const selectedPendingVoucherIds = computed(() => selectedVoucherRows.value
  .filter((row) => row.status === '待复核')
  .map((row) => row.voucherId))
const canCreateVoucher = toRef(() => !tenantQueryContext.changing && hasStoredPermission('voucher:create'))
const canSubmitVoucher = toRef(() => !crossTenantReviewMode.value && !tenantQueryContext.changing
  && hasStoredPermission('voucher:submit'))
const canEditVoucher = toRef(() => !tenantQueryContext.changing && hasStoredPermission('voucher:edit'))
const canReviewVoucher = hasStoredPermission('voucher:review')
const canPostVoucher = hasStoredPermission('voucher:post')
const canExportVouchers = toRef(() => !crossTenantReviewMode.value && !tenantQueryContext.changing
  && hasStoredPermission('voucher:export'))
const canImportVouchers = toRef(() => !crossTenantReviewMode.value && !tenantQueryContext.changing
  && hasStoredPermission('voucher:import'))
const canVoidVoucher = computed(() => canChangeVoucherState('void'))
const canRestoreVoucher = computed(() => canChangeVoucherState('restore'))
const canDeleteVoucher = toRef(canDeleteCurrentTenantVoucher)
const canViewVoucherTemplates = computed(() => !crossTenantReviewMode.value && !tenantQueryContext.changing
  && hasStoredPermission('voucher_template:view'))
const canManageVoucherTemplates = computed(() => !crossTenantReviewMode.value && !tenantQueryContext.changing
  && hasStoredPermission('voucher_template:manage'))
const canApplyVoucherTemplate = computed(() => dialogVisible.value && !templateEditSession.value
  && hasStoredPermission(editingVoucherId.value ? 'voucher:edit' : 'voucher:create'))

const filteredVouchers = computed(() => {
  if (!crossTenantReviewMode.value) return vouchers.value
  const keyword = filters.keyword.trim()
  return vouchers.value.filter((item) => {
    if (item.status !== '待复核') {
      return false
    }
    if (filters.source !== 'all' && item.source !== filters.source) {
      return false
    }
    if (!keyword) {
      return true
    }
    return [item.businessNo, item.internalNo, item.formalNo, item.summary, item.sourceNo]
      .filter(Boolean)
      .some((value) => String(value).includes(keyword))
  })
})

async function loadNumberCheck() {
  if (!numberCheckVisible.value || !voucherPageActive || crossTenantReviewMode.value || tenantQueryContext.changing
    || !hasStoredPermission('voucher:view') || !filters.month || !numberCheckType.value) return
  const request = ++numberCheckRequest
  const params = { tenantCode: tenantCode.value, year: filters.year, month: filters.month, typeCode: numberCheckType.value }
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const isCurrent = () => request === numberCheckRequest && voucherPageActive && numberCheckVisible.value
    && params.tenantCode === tenantCode.value && !crossTenantReviewMode.value && !tenantQueryContext.changing
    && loginInstance === window.localStorage.getItem('fms_login_instance') && hasStoredPermission('voucher:view')
  checkingNumbers.value = true
  numberCheck.value = null
  try {
    const result = await checkVoucherNumbers(params)
    if (isCurrent()) numberCheck.value = result
  } catch (error) {
    if (isCurrent()) {
      ElMessage.error(getApiErrorMessage(error, '凭证编号核对失败'))
    }
  } finally {
    if (request === numberCheckRequest) checkingNumbers.value = false
  }
}

onMounted(async () => {
  document.addEventListener('visibilitychange', onPrintPageVisibilityChange)
  window.addEventListener('pagehide', closePrintDialog)
  const queryKeyword = route.query.q
  const queryYear = parseVoucherYear(route.query.year)
  const queryMonth = Number(route.query.month)
  const explicitMonth = Number.isInteger(queryMonth) && queryMonth >= 1 && queryMonth <= 12
  filters.keyword = typeof queryKeyword === 'string' ? queryKeyword : ''
  if (queryYear !== null) {
    filters.year = queryYear
  }
  if (explicitMonth) {
    filters.month = queryMonth
  }
  await fetchVoucherPage(1, true, !explicitMonth)
  await openVoucherFromRoute(route.query.voucherId)
})

watch(() => route.query.voucherId, queryVoucherId => {
  if (route.name !== 'vouchers') return
  ++voucherReadSequence
  closeVoucherDeletion()
  detailVisible.value = false
  currentVoucher.value = null
  void openVoucherFromRoute(queryVoucherId)
})

async function openVoucherFromRoute(queryVoucherId: unknown) {
  if (queryVoucherId !== undefined) {
    try {
      if (!isPositiveBigintText(queryVoucherId)) throw new Error('凭证编号无效')
      await showVoucherDetail(queryVoucherId)
    } catch (error) {
      apiError.value = getApiErrorMessage(error, '凭证详情加载失败')
    }
  }
}

async function loadVoucherEntryOptions(tenant: string, year: number): Promise<VoucherEntryOptions> {
  const generation = tenantQueryContext.generation
  function checkContext() {
    if (tenantQueryContext.changing || generation !== tenantQueryContext.generation || tenant !== tenantCode.value) {
      throw new Error('凭证录入的企业会话已变化')
    }
  }
  checkContext()
  const subjectTree = await listAccountingSubjects(tenant, year)
  checkContext()
  const version = subjectTree.versionCode
  if (subjectTree.tenantCode !== tenant || subjectTree.year !== year || !version?.trim()
    || subjectTree.subjects.some(row => row.tenantCode !== tenant || row.year !== year || row.versionCode !== version)) {
    throw new Error('凭证科目资料与当前企业年度版本不一致')
  }
  const [ruleRows, typeRows] = await Promise.all([listAuxiliaryRules(tenant, year, version), listAuxiliaryTypes(tenant)])
  checkContext()
  if (ruleRows.some(rule => rule.tenantCode !== tenant || rule.versionCode !== version)
    || typeRows.some(type => type.tenantCode !== tenant)) throw new Error('凭证辅助规则或维度与当前企业年度版本不一致')
  const valueRows = Object.fromEntries(await Promise.all(typeRows.filter(type => type.enabled).map(async type => {
    const list = await listAuxiliaryValues(tenant, type.dimCode)
    if (list.tenantCode !== tenant || list.dimCode !== type.dimCode
      || list.values.some(value => value.tenantCode !== tenant || value.dimCode !== type.dimCode)) {
      throw new Error('辅助核算值与当前企业维度不一致')
    }
    return [type.dimCode, list.values.filter(value => value.enabled)] as const
  })))
  checkContext()
  return { subjectTree, ruleRows, typeRows, valueRows }
}

async function refreshEntryOptions() {
  const request = ++optionsRequest
  dialogEntryOptions.value = null
  optionsError.value = ''
  const year = entryYear.value
  if (!dialogVisible.value) return
  combinationEditorVisible.value = false
  templateDialogVisible.value = false
  if (year === null || tenantQueryContext.changing || formEntryOptions.value) return
  const tenant = tenantCode.value
  const generation = tenantQueryContext.generation
  const isCurrent = () => request === optionsRequest && dialogVisible.value
    && year === entryYear.value && tenant === tenantCode.value && generation === tenantQueryContext.generation
    && !tenantQueryContext.changing
  try {
    const options = await loadVoucherEntryOptions(tenant, year)
    if (isCurrent()) dialogEntryOptions.value = { generation, options }
  } catch (error) {
    if (isCurrent()) optionsError.value = getApiErrorMessage(error, `目标年度 ${year} 的科目和辅助核算规则加载失败`)
  }
}

let pageLoadSequence = 0
type VoucherPageRequest = Parameters<typeof pageVouchers>[0]
let appliedVoucherQuery: VoucherPageRequest | null = null

function loadPage() {
  return fetchVoucherPage(voucherPage.value?.page ?? 1, true)
}

function parseVoucherYear(value: unknown) {
  if (typeof value !== 'string' || !/^[0-9]{1,4}$/.test(value)) return null
  const year = Number(value)
  return year >= firstVoucherYear && year <= lastVoucherYear ? year : null
}

function queryVoucherList() {
  const year = parseVoucherYear(yearInput.value)
  if (year === null) {
    ElMessage.warning('会计年度须为 1 至 9999 的整数')
    return
  }
  yearInput.value = String(year)
  if (year === filters.year) return fetchVoucherPage(1, true)
  filters.year = year
  filters.month = 0
  accountingPeriods.value = []
  vouchers.value = []
  voucherPage.value = null
  appliedVoucherQuery = null
  selectedVoucherRows.value = []
  selectedVoucherIds.value = []
  return fetchVoucherPage(1, true, true)
}

function changeVoucherPage(page: number) {
  if (page === voucherPage.value?.page || tenantQueryContext.changing) return
  return fetchVoucherPage(page, false)
}

function resetVoucherFilters() {
  Object.assign(filters, { type: '', statuses: [], dates: null, summary: '', subject: '', source: 'all', keyword: '' })
  voucherSort.value = ''
  yearInput.value = String(filters.year)
  return queryVoucherList()
}

async function fetchVoucherPage(page: number, withConfiguration: boolean, preferCurrentPeriod = false) {
  if (tenantQueryContext.changing) return
  const request = ++pageLoadSequence
  const tenant = tenantCode.value
  const generation = tenantQueryContext.generation
  const crossTenant = crossTenantReviewMode.value
  const typeFilter = filters.type || ''
  const query: VoucherPageRequest = !withConfiguration && appliedVoucherQuery?.tenantCode === tenant
    ? { ...appliedVoucherQuery, page }
    : {
        tenantCode: tenant, year: filters.year, month: filters.month || undefined, page, pageSize: 20,
        type: typeFilter.startsWith('word:') ? typeFilter.slice('word:'.length) : undefined,
        typeCode: typeFilter.startsWith('code:') ? typeFilter.slice('code:'.length) : undefined,
        statuses: filters.statuses.join(',') || undefined,
        fromDate: filters.dates?.[0], toDate: filters.dates?.[1],
        summary: filters.summary || undefined, subject: filters.subject || undefined,
        source: filters.source === 'all' ? undefined : filters.source,
        keyword: filters.keyword || undefined, sort: voucherSort.value || undefined
      }
  const { year } = query
  const isCurrent = () => request === pageLoadSequence && tenant === tenantCode.value
    && generation === tenantQueryContext.generation && !tenantQueryContext.changing
  if (withConfiguration) pageEntryOptions.value = null
  loading.value = true
  apiError.value = ''
  try {
    const periodRequest = !crossTenant && withConfiguration
      ? listAccountingPeriods({ tenantCode: tenant, year }).catch(() => null)
      : null
    const { voucherRows, configuration } = await loadVoucherPageData(crossTenant, {
      loadVouchers: async (): Promise<{ records: VoucherRecord[]; page: VoucherPage | null }> => {
        if (crossTenant) {
          return { records: await listVouchers({ tenantCode: tenant, year, month: query.month }), page: null }
        }
        if (preferCurrentPeriod && periodRequest) {
          query.month = (await periodRequest)?.periods.find(period => period.current)?.month
        }
        if (!isCurrent()) return { records: [], page: null }
        let result = await pageVouchers(query)
        const lastPage = Math.max(1, Math.ceil(result.total / result.pageSize))
        if (isCurrent() && query.page > lastPage) result = await pageVouchers({ ...query, page: lastPage })
        return { records: result.records, page: result }
      },
      loadConfiguration: () => periodRequest
        ? Promise.allSettled([periodRequest, loadVoucherEntryOptions(tenant, year), listVoucherTypes(tenant), listCashFlowItems(tenant)] as const)
        : Promise.resolve(null)
    })
    if (!isCurrent()) return
    vouchers.value = crossTenant ? voucherRows.records.filter((item) => item.status === '待复核') : voucherRows.records
    voucherPage.value = voucherRows.page
    appliedVoucherQuery = voucherRows.page ? { ...query, page: voucherRows.page.page } : null
    if (preferCurrentPeriod && query.month !== undefined && filters.month === 0) filters.month = query.month
    if (crossTenant && filters.source !== 'all' && !voucherRows.records.some((item) => item.source === filters.source)) {
      filters.source = 'all'
    }
    if (configuration === null) return

    const [periodResult, entryOptions, voucherTypeRows, cashFlowItemRows] = configuration
    const periods = periodResult.status === 'fulfilled' ? periodResult.value : null
    accountingPeriods.value = periods?.periods.slice().sort((a, b) => a.month - b.month) ?? []
    if (periods && filters.year === year && filters.month !== 0
      && !accountingPeriods.value.some(period => period.month === filters.month)) {
      filters.month = 0
    }
    pageEntryOptions.value = entryOptions.status === 'fulfilled' ? { generation, options: entryOptions.value } : null
    voucherTypes.value = voucherTypeRows.status === 'fulfilled' ? voucherTypeRows.value : []
    cashFlowItems.value = cashFlowItemRows.status === 'fulfilled' ? cashFlowItemRows.value : []
  } catch (error) {
    if (isCurrent()) apiError.value = getApiErrorMessage(error, '凭证数据加载失败')
  } finally {
    if (request === pageLoadSequence) loading.value = false
  }
}

function openCreateDialog() {
  if (!canOpenDraft('voucher:create')) return
  ++draftReadSequence
  copyingVoucher.value = false
  voucherEditSession.value = null
  voucherForm.voucherDate = todayString()
  voucherForm.voucherTypeId = voucherTypes.value.find(type => type.enabled && type.defaultType)?.typeCode ?? ''
  voucherForm.summary = ''
  voucherForm.sourceNo = ''
  voucherForm.attachmentCount = '0'
  voucherForm.entryTemplateRef = undefined
  voucherForm.entries = defaultEntries()
  showDraftForm()
}

function showDraftForm() {
  selectedDraftTemplateYear.value = null
  initialDraftForm = JSON.stringify(voucherForm)
  dialogVisible.value = true
}

async function requestCloseVoucherForm(close = () => { dialogVisible.value = false }) {
  if (!dialogVisible.value || saving.value || templateSaving.value || attachmentMutating.value || confirmingDraftDiscard.value) return
  if (templateEditSession.value || JSON.stringify(voucherForm) === initialDraftForm) {
    close()
    return
  }
  const sequence = draftReadSequence
  const generation = tenantQueryContext.generation
  confirmingDraftDiscard.value = true
  try {
    await ElMessageBox.confirm('未保存的凭证内容将丢失，确定放弃修改吗？', '放弃未保存内容', {
      type: 'warning',
      confirmButtonText: '放弃',
      cancelButtonText: '继续编辑'
    })
    if (voucherPageActive && dialogVisible.value && sequence === draftReadSequence
      && generation === tenantQueryContext.generation && !tenantQueryContext.changing && !saving.value && !attachmentMutating.value) {
      close()
    }
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') throw error
  } finally {
    confirmingDraftDiscard.value = false
  }
}

function acceptAttachmentRevision(context: Pick<VoucherEditSession, 'voucherId' | 'tenant'>, expected: string, next: string) {
  const edit = voucherEditSession.value
  if (edit && edit === context && edit.draftRevision === expected && dialogVisible.value && !templateEditSession.value
    && edit.generation === tenantQueryContext.generation && edit.tenant === tenantCode.value) {
    edit.draftRevision = next
  }
}

function canOpenDraft(permission: 'voucher:create' | 'voucher:edit') {
  return !saving.value && !templateSaving.value && !attachmentMutating.value && !templateEditSession.value
    && !templateListContext.value?.management
    && !tenantQueryContext.changing && !crossTenantReviewMode.value && hasStoredPermission(permission)
}

function beginDraftRead(permission: 'voucher:create' | 'voucher:edit') {
  const tenant = tenantCode.value
  const generation = tenantQueryContext.generation
  const sequence = ++draftReadSequence
  return () => sequence === draftReadSequence && tenant === tenantCode.value && generation === tenantQueryContext.generation
    && canOpenDraft(permission)
}

async function openEditDialog(row: VoucherRecord) {
  if (!canOpenDraft('voucher:edit')) return
  const tenant = tenantCode.value
  const generation = tenantQueryContext.generation
  const isCurrent = beginDraftRead('voucher:edit')
  try {
    const latest = await readCurrentVoucher(row.voucherId)
    if (!latest || !isCurrent()) return
    if (latest.status !== '草稿' || !canUseAsDraft(latest)) {
      ElMessage.warning('当前凭证状态或字段权限不允许编辑')
      return
    }
    if (!isPositiveBigintText(latest.draftRevision)) {
      ElMessage.warning('无法确认草稿修订，请重新读取凭证后编辑')
      return
    }
    voucherEditSession.value = {
      voucherId: latest.voucherId, tenant, generation, draftRevision: latest.draftRevision, originalSummary: latest.summary,
      originalYear: latest.year,
      originalSource: latest.source ?? '',
      attachmentCountReadable: canReadAttachmentCount(latest.attachmentCount)
    }
    copyingVoucher.value = false
    fillVoucherForm(latest)
    detailVisible.value = false
    showDraftForm()
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '凭证加载失败'))
  }
}

async function openCopyDialog(row: VoucherRecord) {
  if (!canOpenDraft('voucher:create')) return
  const isCurrent = beginDraftRead('voucher:create')
  try {
    const latest = await readCurrentVoucher(row.voucherId)
    if (!latest || !isCurrent()) return
    if (!canUseAsDraft(latest, true)) {
      ElMessage.warning('凭证分录缺少可复制的明文数据')
      return
    }
    voucherEditSession.value = null
    copyingVoucher.value = true
    fillVoucherForm(latest, true)
    detailVisible.value = false
    showDraftForm()
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '凭证加载失败'))
  }
}

function canUseAsDraft(row: VoucherRecord, copying = false) {
  const own = (value: object, name: string) => Object.prototype.hasOwnProperty.call(value, name)
  const text = (value: unknown) => typeof value === 'string' && value !== '***'
  if (!text(row.voucherDate) || !text(row.voucherType) || (row.summary !== null && !text(row.summary))
      || (!copying && (!own(row, 'sourceNo') || row.sourceNo === '***')) || !Array.isArray(row.entries)) return false
  return row.entries.every((entry) => typeof entry.lineNo === 'number' && text(entry.subjectCode)
    && text(entry.summary) && typeof entry.debitAmount === 'number' && Number.isFinite(entry.debitAmount)
    && typeof entry.creditAmount === 'number' && Number.isFinite(entry.creditAmount)
    && (!copying || (text(entry.debitAmountText) && text(entry.creditAmountText)))
    && own(entry, 'auxiliaries') && (entry.auxiliaries === null || Array.isArray(entry.auxiliaries))
    && (entry.combinations == null || combinationsHaveAmounts(entry.combinations))
    && own(entry, 'cashFlowItemKey') && entry.cashFlowItemKey !== '***')
}

function fillVoucherForm(row: VoucherRecord, copying = false) {
  voucherForm.voucherDate = row.voucherDate
  voucherForm.voucherTypeId = row.voucherTypeId ?? ''
  voucherForm.summary = row.summary ?? ''
  voucherForm.sourceNo = copying ? '' : row.sourceNo
  voucherForm.attachmentCount = isAttachmentCount(row.attachmentCount)
    ? String(row.attachmentCount)
    : copying ? '0' : ''
  voucherForm.entryTemplateRef = undefined
  voucherForm.entries = row.entries.map((entry) => ({
    lineNo: entry.lineNo,
    subjectCode: entry.subjectCode,
    summary: entry.summary,
    debitAmount: copying ? manualCopiedAmount(entry.debitAmountText) : entry.debitAmountText ?? String(entry.debitAmount || 0),
    creditAmount: copying ? manualCopiedAmount(entry.creditAmountText) : entry.creditAmountText ?? String(entry.creditAmount || 0),
    exactAmounts: copying ? undefined : exactDraftAmounts(entry),
    copiedDebit: copying ? entry.debitAmountText : undefined,
    copiedCredit: copying ? entry.creditAmountText : undefined,
    auxiliaries: entry.auxiliaries?.map((item) => ({ dimCode: item.dimCode, valueCode: item.valueCode })) || [],
    combinations: combinationsHaveAmounts(entry.combinations) ? copyCombinationInputs(entry.combinations) : undefined,
    hasUnallocatedHistoricalAuxiliaries: entry.combinations == null && entry.auxiliaries?.some(item => Boolean(item.valueCode)),
    cashFlowItemKey: entry.cashFlowItemKey || null
  }))
}

function isAttachmentCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= 999
}

function canReadAttachmentCount(value: unknown): boolean {
  return value === null || isAttachmentCount(value)
}

function parseAttachmentCountInput(value: string): number | null | undefined {
  if (value === '') return undefined
  const count = Number(value)
  return /^[0-9]+$/.test(value) && isAttachmentCount(count) ? count : null
}

function exactDraftAmounts(entry: VoucherRecord['entries'][number]) {
  const debit = entry.debitAmountText ?? String(entry.debitAmount)
  const credit = entry.creditAmountText ?? String(entry.creditAmount)
  const debitUnits = combinationUnits(debit)
  const creditUnits = combinationUnits(credit)
  if (debitUnits === null || creditUnits === null || (debitUnits % 10000n === 0n && creditUnits % 10000n === 0n)) {
    return undefined
  }
  return { debit, credit }
}

function manualCopiedAmount(text?: string) {
  if (text === undefined) return undefined
  const units = combinationUnits(text)
  return units !== null && units % 10000n === 0n ? text : undefined
}

function invalidCopiedAuxiliaries(row: VoucherEntryForm) {
  if (!row.subjectCode || auxiliaryIssue(row)) return []
  const requirements = auxiliaryRequirements(row)
  return row.auxiliaries.filter(item => item.valueCode && !requirements.some(requirement =>
    requirement.dimCode === item.dimCode && requirement.values.some(value => value.valueCode === item.valueCode)))
}

function clearInvalidCopiedAuxiliaries(row: VoucherEntryForm) {
  const invalid = new Set(invalidCopiedAuxiliaries(row))
  row.auxiliaries = row.auxiliaries.filter(item => !invalid.has(item))
}

function invalidCopiedCashFlow(row: VoucherEntryForm) {
  return Boolean(row.cashFlowItemKey && (!isCashSubject(row.subjectCode)
    || !cashFlowItems.value.some(item => item.itemKey === row.cashFlowItemKey)))
}

const copyIssues = computed(() => {
  if (!copyingVoucher.value || !formEntryOptions.value) return []
  const issues: string[] = []
  if (!voucherTypes.value.some(type => type.enabled && type.typeCode === voucherForm.voucherTypeId)) {
    issues.push('原凭证类型未核实或已停用，请重新选择')
  }
  for (const entry of voucherForm.entries) {
    const line = `第 ${entry.lineNo} 条分录`
    if (!selectableSubjects.value.some(subject => subject.subjectCode === entry.subjectCode)) {
      issues.push(`${line}的科目不可用，请重新选择`)
      continue
    }
    const issue = auxiliaryIssue(entry)
    if (issue) {
      issues.push(`${line}：${issue}`)
      continue
    }
    if (entry.copiedDebit !== undefined && !entry.debitAmount) {
      issues.push(`${line}的原借方金额 ${entry.copiedDebit}，请重新填写本次手工凭证金额`)
    }
    if (entry.copiedCredit !== undefined && !entry.creditAmount) {
      issues.push(`${line}的原贷方金额 ${entry.copiedCredit}，请重新填写本次手工凭证金额`)
    }
    if (invalidCopiedAuxiliaries(entry).length) issues.push(`${line}含失效辅助值，请重新选择或清除`)
    if (invalidCopiedCashFlow(entry)) issues.push(`${line}的现金流量关联不可用，请重新选择或清除`)
    if (entry.combinations) {
      const issue = combinationError(entry, entry.combinations)
      if (issue) issues.push(`${line}：${issue}`)
    }
  }
  return issues
})

function defaultEntries(): VoucherEntryForm[] {
  return [
    { lineNo: 1, subjectCode: '', summary: '', debitAmount: '0', creditAmount: '0', auxiliaries: [], cashFlowItemKey: null },
    { lineNo: 2, subjectCode: '', summary: '', debitAmount: '0', creditAmount: '0', auxiliaries: [], cashFlowItemKey: null }
  ]
}

function addEntry() {
  const lineNo = voucherForm.entries.reduce((last, entry) => Math.max(last, entry.lineNo), 0) + 1
  voucherForm.entries.push({ lineNo, subjectCode: '', summary: '', debitAmount: '0', creditAmount: '0',
    auxiliaries: [], cashFlowItemKey: null, templateDirection: templateEditSession.value ? '借' : undefined })
}

function copyEntry(source: VoucherEntryForm) {
  if (templateEditSession.value || saving.value || templateSaving.value || !formEntryOptions.value || !source.subjectCode) return
  const lineNo = voucherForm.entries.reduce((last, entry) => Math.max(last, entry.lineNo), 0) + 1
  const debitAmount = manualCopiedAmount(draftAmountText(source, 'debit'))
  const creditAmount = manualCopiedAmount(draftAmountText(source, 'credit'))
  voucherForm.entries.push({
    lineNo,
    subjectCode: source.subjectCode,
    summary: source.summary,
    debitAmount,
    creditAmount,
    auxiliaries: source.auxiliaries.map(item => ({ ...item })),
    combinations: source.combinations ? copyCombinationInputs(source.combinations) : undefined,
    hasUnallocatedHistoricalAuxiliaries: source.hasUnallocatedHistoricalAuxiliaries,
    cashFlowItemKey: source.cashFlowItemKey
  })
  if (debitAmount === undefined || creditAmount === undefined) {
    ElMessage.warning(`第 ${lineNo} 条分录有金额不符合手工录入要求，请重新填写`)
  }
}

function removeEntry(index: number) {
  if (index <= lastExactAmountRow.value) return
  voucherForm.entries.splice(index, 1)
  voucherForm.entries.forEach((entry, nextIndex) => {
    entry.lineNo = nextIndex + 1
  })
}

function onSubjectChange(row: VoucherEntryForm) {
  if (!row.subjectCode || auxiliaryIssue(row)) return
  const allowed = new Set(auxiliaryRequirements(row).map((item) => item.dimCode))
  row.auxiliaries = row.auxiliaries.filter((item) => allowed.has(item.dimCode))
  if (!isCashSubject(row.subjectCode)) row.cashFlowItemKey = null
}

function changeTemplateDirection(row: VoucherEntryForm, direction: '借' | '贷') {
  if (!templateEditReady.value || templateSaving.value || direction === row.templateDirection) return
  const debit = row.debitAmount
  row.debitAmount = row.creditAmount
  row.creditAmount = debit
  row.templateDirection = direction
  if (row.combinations) {
    row.combinations = row.combinations.map(group => ({ ...group, debit: group.credit, credit: group.debit }))
  }
}

function isCashSubject(subjectCode: string) {
  return ['1001', '1002', '1012'].includes(subjectCode)
}

const resolvedRequirements = computed(() => {
  const options = formEntryOptions.value
  const results = new Map<string, AuxiliaryRequirement[] | string>()
  if (options) {
    for (const { subjectCode } of voucherForm.entries) {
      if (subjectCode && !results.has(subjectCode)) results.set(subjectCode, resolveVoucherRequirements(options, subjectCode))
    }
  }
  return results
})

function auxiliaryIssue(row: VoucherEntryForm) {
  if (!row.subjectCode) return ''
  const result = requirementsForSubject(row.subjectCode)
  if (result === undefined) return '目标年度的科目和辅助核算规则尚未加载'
  return typeof result === 'string' ? result : ''
}

function auxiliaryRequirements(row: VoucherEntryForm): AuxiliaryRequirement[] {
  const result = requirementsForSubject(row.subjectCode)
  return Array.isArray(result) ? result : []
}

function requirementsForSubject(subjectCode: string) {
  const options = formEntryOptions.value
  return resolvedRequirements.value.get(subjectCode) ?? (options && resolveVoucherRequirements(options, subjectCode)) ?? undefined
}

function auxiliaryRuleSource(requirement: AuxiliaryRequirement): string {
  const revision = requirement.sourceRuleRevision ? `修订 ${requirement.sourceRuleRevision}` : '修订未核实'
  return `规则 ${requirement.sourceRuleName}（${revision}）`
}

function auxiliaryValue(row: VoucherEntryForm, dimCode: string) {
  return row.auxiliaries.find((item) => item.dimCode === dimCode)?.valueCode || ''
}

function setAuxiliaryValue(row: VoucherEntryForm, dimCode: string, valueCode: string) {
  const requirement = auxiliaryRequirements(row).find(item => item.dimCode === dimCode)
  if (!requirement?.values.some(value => value.valueCode === valueCode)) return
  const existing = row.auxiliaries.find((item) => item.dimCode === dimCode)
  if (existing) {
    existing.valueCode = valueCode
    return
  }
  row.auxiliaries.push({ dimCode, valueCode })
}

function emptyCombination(): VoucherCombinationInput {
  return { debit: '0', credit: '0', items: [] }
}

function copyCombinationInputs(groups: VoucherCombinationInput[]) {
  return groups.map(({ debit, credit, items }) => ({
    debit, credit, items: items.map(({ dimTypeId, valueId }) => ({ dimTypeId, valueId }))
  }))
}

function combinationsHaveAmounts(groups: VoucherEntryCombination[] | null | undefined): groups is (VoucherEntryCombination & VoucherCombinationInput)[] {
  return Array.isArray(groups) && groups.every(group => typeof group.debit === 'string' && combinationUnits(group.debit) !== null
    && typeof group.credit === 'string' && combinationUnits(group.credit) !== null)
}

function openCombinationEditor(row: VoucherEntryForm) {
  if (auxiliaryIssue(row)) return
  const groups = completeCombinationInputs(row)
  if (!groups) {
    ElMessage.warning('已选辅助值的稳定身份无法核实，请先核对分录')
    return
  }
  combinationEntry.value = row
  editedCombinations.value = groups
  combinationEditorVisible.value = true
}

function completeCombinationInputs(row: VoucherEntryForm): VoucherCombinationInput[] | null {
  if (row.combinations) return copyCombinationInputs(row.combinations)
  const group = { ...emptyCombination(), debit: draftAmountText(row, 'debit'), credit: draftAmountText(row, 'credit') }
  const requirements = auxiliaryRequirements(row)
  for (const selected of row.auxiliaries.filter(item => item.valueCode)) {
    const requirement = requirements.find(item => item.dimCode === selected.dimCode)
    const matches = requirement && stableValues(requirement).filter(value => value.valueCode === selected.valueCode)
    if (matches?.length !== 1) return null
    group.items.push({ dimTypeId: selected.dimCode, valueId: matches[0].valueId })
  }
  return [group]
}

function stableValues(requirement: AuxiliaryRequirement) {
  return requirement.values.filter((value): value is AuxiliaryValue & { valueId: string } =>
    typeof value.valueId === 'string' && /^[1-9][0-9]{0,18}$/.test(value.valueId))
}

function combinationValue(group: VoucherCombinationInput, dimTypeId: string) {
  return group.items.find((item) => item.dimTypeId === dimTypeId)?.valueId || ''
}

function setCombinationValue(group: VoucherCombinationInput, dimTypeId: string, valueId?: string) {
  if (!combinationEntry.value || auxiliaryIssue(combinationEntry.value)) return
  const index = group.items.findIndex((item) => item.dimTypeId === dimTypeId)
  if (index !== -1) group.items.splice(index, 1)
  if (valueId) group.items.push({ dimTypeId, valueId })
}

function unavailableDimensions(row: VoucherEntryForm, group: VoucherCombinationInput) {
  if (auxiliaryIssue(row)) return []
  const available = new Set(auxiliaryRequirements(row).map((requirement) => requirement.dimCode))
  return group.items.filter((item) => !available.has(item.dimTypeId))
}

function combinationUnits(value: string) {
  const amount = /^([0-9]{1,12})(?:\.([0-9]{1,6}))?$/.exec(value)
  return amount ? BigInt(amount[1]) * 1000000n + BigInt((amount[2] ?? '').padEnd(6, '0')) : null
}

function draftAmountText(entry: VoucherEntryForm, side: 'debit' | 'credit') {
  return entry.exactAmounts?.[side] ?? ((side === 'debit' ? entry.debitAmount : entry.creditAmount)?.trim() || '0')
}

function entryAmountIssue(entry: VoucherEntryForm, allowZero = false) {
  const debit = combinationUnits(draftAmountText(entry, 'debit'))
  const credit = combinationUnits(draftAmountText(entry, 'credit'))
  const label = `第 ${entry.lineNo} 条分录`
  if (debit === null || credit === null || (!entry.exactAmounts && (debit % 10000n !== 0n || credit % 10000n !== 0n))) {
    return `${label}金额须在可保存范围内，新录入须为非负金额且最多保留两位小数`
  }
  if (debit > 0n && credit > 0n) return `${label}不能同时填写借方和贷方金额`
  if (!allowZero && debit === 0n && credit === 0n) return `${label}须填写借方或贷方金额`
  return ''
}

function draftTotal(side: 'debit' | 'credit') {
  let total = 0n
  for (const entry of voucherForm.entries) {
    const amount = combinationUnits(draftAmountText(entry, side))
    if (amount === null) return null
    total += amount
  }
  return total
}

function formatDraftTotal(units: bigint | null, exact = false) {
  if (units === null) return '-'
  if (!exact) {
    const cents = (units + 5000n) / 10000n
    return `${cents / 100n}.${String(cents % 100n).padStart(2, '0')}`
  }
  const whole = units / 1000000n
  const fractional = String(units % 1000000n).padStart(6, '0')
  return formatCombinationAmount(`${whole}.${fractional}`)
}

function formatCombinationAmount(value: string | null) {
  if (value === null) return '-'
  if (value === '***') return value
  const [whole, decimal = ''] = value.split('.')
  return `${whole}.${decimal.replace(/0+$/, '').padEnd(2, '0')}`
}

function combinationError(row: VoucherEntryForm, groups: VoucherCombinationInput[]) {
  const issue = auxiliaryIssue(row)
  if (issue) return issue
  if (!groups.length) return '请明确录入至少一个组合'
  const requirements = new Map(auxiliaryRequirements(row).map((requirement) => [requirement.dimCode, requirement]))
  const usedValues = new Map<string, string>()
  const keys = new Set<string>()
  let debit = 0n
  let credit = 0n
  for (const group of groups) {
    const allocatedDebit = combinationUnits(group.debit)
    const allocatedCredit = combinationUnits(group.credit)
    if (allocatedDebit === null || allocatedCredit === null || (allocatedDebit > 0n && allocatedCredit > 0n)) {
      return '每组金额须为非负且最多六位小数，并且只填借方或贷方'
    }
    const items = new Map<string, string>()
    for (const item of group.items) {
      const requirement = requirements.get(item.dimTypeId)
      if (!requirement || !stableValues(requirement).some((value) => value.valueId === item.valueId)) {
        return '组合中有不适用或已停用的辅助值，请重新选择'
      }
      if (items.has(item.dimTypeId)) return '同一组合不能重复选择维度'
      items.set(item.dimTypeId, item.valueId)
      const previous = usedValues.get(item.dimTypeId)
      if (previous && previous !== item.valueId && !requirement.allowMulti) {
        return `${requirement.dimName}不允许选择多个值`
      }
      usedValues.set(item.dimTypeId, item.valueId)
    }
    for (const requirement of requirements.values()) {
      if (requirement.required && !items.has(requirement.dimCode)) return `每组都须填写${requirement.dimName}`
    }
    const key = JSON.stringify([...items].sort(([left], [right]) => left.localeCompare(right)))
    if (keys.has(key)) return '同一分录不能重复分配相同组合'
    keys.add(key)
    debit += allocatedDebit
    credit += allocatedCredit
  }
  if (debit !== combinationUnits(draftAmountText(row, 'debit')) || credit !== combinationUnits(draftAmountText(row, 'credit'))) {
    return '组合借方、贷方合计须分别等于分录原金额'
  }
  return ''
}

function applyCombinations() {
  const row = combinationEntry.value
  if (!row) return
  const error = combinationError(row, editedCombinations.value)
  if (error) {
    ElMessage.error(error)
    return
  }
  row.combinations = editedCombinations.value
  row.auxiliaries = []
  combinationEditorVisible.value = false
}

const summaryRequest = new WeakMap<{ summary: string }, number>()

function voucherSummarySuggestions(field: typeof voucherForm | VoucherEntryForm) {
  return (query: string, done: (items: Array<{ value: string }>) => void) => queryVoucherSummaries(query, done, field)
}

async function queryVoucherSummaries(query: string, cb: (items: Array<{ value: string }>) => void,
  field: typeof voucherForm | VoucherEntryForm) {
  const tenant = tenantCode.value
  const generation = tenantQueryContext.generation
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const edit = voucherEditSession.value
  const permission = edit ? 'voucher:edit' : 'voucher:create'
  const entries = voucherForm.entries
  const sequence = (summaryRequest.get(field) ?? 0) + 1
  summaryRequest.set(field, sequence)
  const isCurrent = () => voucherPageActive && dialogVisible.value && !crossTenantReviewMode.value && !tenantQueryContext.changing
    && loginInstance !== null && window.localStorage.getItem('fms_login_instance') === loginInstance
    && tenant === tenantCode.value && generation === tenantQueryContext.generation && entries === voucherForm.entries
    && voucherEditSession.value === edit
    && (field === voucherForm || entries.some((entry) => entry === field))
    && summaryRequest.get(field) === sequence && field.summary.trim() === query.trim()
    && hasStoredPermission(permission)
  if (!isCurrent()) {
    cb([])
    return
  }
  try {
    const rows = await listVoucherSummaries({ tenantCode: tenant, keyword: query })
    if (isCurrent()) cb(rows.filter((item) => item.tenantCode === tenant && item.enabled)
      .map((item) => ({ value: item.summaryText })))
  } catch {
    if (isCurrent()) cb([])
  }
}

function isCurrentTemplateList(context: TemplateListContext) {
  return context === templateListContext.value && templateDialogVisible.value
    && canViewVoucherTemplates.value && hasStoredPermission('voucher_template:view')
    && context.tenant === tenantCode.value && context.generation === tenantQueryContext.generation
    && context.loginInstance === window.localStorage.getItem('fms_login_instance')
    && (context.management
      ? !dialogVisible.value && context.year === filters.year
      : !saving.value && canApplyVoucherTemplate.value && context.year === entryYear.value)
}

async function openTemplateDialog(management = false, archived = false) {
  const year = management ? filters.year : entryYear.value
  if (!canViewVoucherTemplates.value || !hasStoredPermission('voucher_template:view') || year === null) return
  if (management ? dialogVisible.value
    : archived || saving.value || !canApplyVoucherTemplate.value || !formEntryOptions.value) return
  templateHistoryVisible.value = false
  templateListContext.value = {
    tenant: tenantCode.value, year, generation: tenantQueryContext.generation,
    loginInstance: window.localStorage.getItem('fms_login_instance'), management, archived
  }
  const context = templateListContext.value
  templateDialogVisible.value = true
  templateLoading.value = true
  templateListError.value = ''
  voucherTemplates.value = []
  archivedVoucherTemplates.value = []
  try {
    const query = { tenantCode: context.tenant, year }
    if (archived) {
      const rows = await listArchivedVoucherTemplates(query)
      if (isCurrentTemplateList(context)) {
        if (rows.some(row => row.tenantCode !== context.tenant || row.year !== context.year
          || !isPositiveBigintText(row.entryTemplateRef?.templateId)
          || (row.entryTemplateRef.templateVersionNo !== null && !isPositiveBigintText(row.entryTemplateRef.templateVersionNo)))) {
          templateListError.value = '归档模板结果与查询范围不一致，请重试'
          return
        }
        archivedVoucherTemplates.value = rows
      }
    } else {
      const rows = await listVoucherTemplates(query)
      if (isCurrentTemplateList(context)) {
        voucherTemplates.value = rows.filter(row => row.tenantCode === context.tenant && row.year === context.year)
      }
    }
  } catch (error) {
    if (isCurrentTemplateList(context)) templateListError.value = getApiErrorMessage(error,
      archived ? '归档模板读取失败' : '凭证模板加载失败')
  } finally {
    if (context === templateListContext.value) templateLoading.value = false
  }
}

function isPositiveBigintText(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value) && BigInt(value) <= 9223372036854775807n
}

function openTemplateHistory(row: VoucherTemplateRecord | VoucherArchivedTemplate) {
  const context = templateListContext.value
  const reference = row.entryTemplateRef
  if (!context?.management || !isCurrentTemplateList(context)
    || !displayedVoucherTemplates.value.some(template => template === row)) return
  if (!reference || !isPositiveBigintText(reference.templateId)) {
    ElMessage.warning('原模板版次待核实')
    return
  }
  const lastVersion = isPositiveBigintText(reference.templateVersionNo) ? reference.templateVersionNo : null
  templateHistory.value = { context, id: reference.templateId, lastVersion }
  templateHistoryVisible.value = true
  if (lastVersion !== null) void readTemplateHistory(lastVersion)
}

async function readTemplateHistory(version: string) {
  const history = templateHistory.value
  if (!history?.lastVersion || !isPositiveBigintText(version) || BigInt(version) > BigInt(history.lastVersion)
    || !templateHistoryVisible.value || templateHistoryLoading.value || !isCurrentTemplateList(history.context)) return
  const isCurrent = () => templateHistory.value === history && templateHistoryVisible.value
    && templateHistoryVersion.value === version && voucherPageActive && isCurrentTemplateList(history.context)
  templateHistoryVersion.value = version
  templateHistoryRecord.value = null
  templateHistoryLoading.value = true
  try {
    const { tenant, year } = history.context
    const rows = await listVoucherTemplates({ tenantCode: tenant, year, templateId: history.id, templateVersionNo: version })
    if (!isCurrent()) return
    const row = rows[0]
    if (rows.length !== 1 || !row || row.tenantCode !== tenant || row.year !== year || row.entryTemplateRef?.templateId !== history.id
      || row.entryTemplateRef.templateVersionNo !== version) {
      ElMessage.warning('模板版次不一致，请重新读取')
      return
    }
    templateHistoryRecord.value = row
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '模板版本读取失败'))
  } finally {
    if (templateHistory.value === history) templateHistoryLoading.value = false
  }
}

function moveTemplateHistory(step: bigint) {
  const version = templateHistoryVersion.value
  if (isPositiveBigintText(version)) void readTemplateHistory((BigInt(version) + step).toString())
}

function canEditTemplate(template: VoucherTemplateRecord) {
  const context = templateListContext.value
  const reference = template.entryTemplateRef
  return Boolean(context?.management && !context.archived && isCurrentTemplateList(context) && voucherTemplates.value.includes(template)
    && canManageVoucherTemplates.value && hasStoredPermission('voucher_template:manage')
    && template.tenantCode === context.tenant && template.year === context.year && template.versionCode?.trim()
    && isPositiveBigintText(reference?.templateId)
    && (reference.templateVersionNo === null || isPositiveBigintText(reference.templateVersionNo)))
}

function editableTemplateAmount(value: unknown): number | null {
  if (typeof value !== 'number' && typeof value !== 'string') return null
  const units = combinationUnits(String(value))
  if (units === null || units % 10000n !== 0n) return null
  const amount = Number(value)
  return combinationUnits(String(amount)) === units ? amount : null
}

function editableTemplateEntries(template: VoucherTemplateRecord): VoucherEntryForm[] | null {
  if (!Array.isArray(template.entries) || !template.entries.length) return null
  const rows: VoucherEntryForm[] = []
  const lineNumbers = new Set<number>()
  for (const entry of template.entries) {
    if (!entry || !Number.isSafeInteger(entry.lineNo) || entry.lineNo < 1 || lineNumbers.has(entry.lineNo)
      || typeof entry.subjectCode !== 'string' || !entry.subjectCode || entry.subjectCode === '***'
      || typeof entry.summary !== 'string' || entry.summary === '***' || (entry.direction !== '借' && entry.direction !== '贷')
      || !Array.isArray(entry.auxiliaries)) return null
    const amount = editableTemplateAmount(entry.amount)
    if (amount === null) return null
    const auxiliaries: VoucherEntryForm['auxiliaries'] = []
    for (const item of entry.auxiliaries) {
      if (!item || typeof item.dimCode !== 'string' || typeof item.valueCode !== 'string'
        || !item.dimCode || !item.valueCode || item.dimCode === '***' || item.valueCode === '***'
        || auxiliaries.some(previous => previous.dimCode === item.dimCode)) return null
      auxiliaries.push({ dimCode: item.dimCode, valueCode: item.valueCode })
    }
    let combinations: VoucherCombinationInput[] | undefined
    if (entry.combinations != null) {
      if (!Array.isArray(entry.combinations) || !entry.combinations.length || auxiliaries.length) return null
      combinations = []
      for (const group of entry.combinations) {
        if (!group || typeof group.debit !== 'string' || typeof group.credit !== 'string'
          || combinationUnits(group.debit) === null || combinationUnits(group.credit) === null || !Array.isArray(group.items)
          || group.items.some(item => !item || typeof item.dimTypeId !== 'string' || !item.dimTypeId || item.dimTypeId === '***'
            || !isPositiveBigintText(item.valueId))) return null
        combinations.push({ debit: group.debit, credit: group.credit,
          items: group.items.map(({ dimTypeId, valueId }) => ({ dimTypeId, valueId })) })
      }
    }
    lineNumbers.add(entry.lineNo)
    rows.push({ lineNo: entry.lineNo, subjectCode: entry.subjectCode, summary: entry.summary, templateDirection: entry.direction,
      debitAmount: entry.direction === '借' ? String(amount) : '0',
      creditAmount: entry.direction === '贷' ? String(amount) : '0',
      auxiliaries, combinations, cashFlowItemKey: null })
  }
  return rows
}

function openTemplateEditor(template: VoucherTemplateRecord) {
  const context = templateListContext.value
  const reference = template.entryTemplateRef
  if (saving.value || !context || !reference || !hasStoredPermission('voucher_template:manage') || !canEditTemplate(template)) return
  const entries = editableTemplateEntries(template)
  if (!entries || typeof template.templateName !== 'string' || !template.templateName.trim() || template.templateName === '***') {
    ElMessage.warning('模板名称、分录金额或辅助核算资料未完整显示，无法编辑')
    return
  }
  ++draftReadSequence
  templateEditSession.value = { tenant: context.tenant, generation: context.generation, year: context.year,
    versionCode: template.versionCode, templateId: reference.templateId, expectedVersionNo: reference.templateVersionNo ?? '0',
    templateName: template.templateName }
  voucherForm.entries = entries
  voucherForm.entryTemplateRef = undefined
  copyingVoucher.value = false
  voucherEditSession.value = null
  templateDialogVisible.value = false
  dialogVisible.value = true
}

function isCurrentTemplateEdit(session: TemplateEditSession) {
  return templateEditSession.value === session && dialogVisible.value
    && canViewVoucherTemplates.value && canManageVoucherTemplates.value
    && hasStoredPermission('voucher_template:view') && hasStoredPermission('voucher_template:manage')
    && session.tenant === tenantCode.value && session.generation === tenantQueryContext.generation && session.year === filters.year
}

async function submitTemplateEdit() {
  const session = templateEditSession.value
  if (!session || !templateEditReady.value || templateSaving.value) return
  const templateName = session.templateName.trim()
  if (!templateName || !voucherForm.entries.length) {
    ElMessage.warning('请填写模板名称和分录')
    return
  }
  const entries: VoucherTemplateCreatePayload['entries'] = []
  for (const entry of voucherForm.entries) {
    if (!selectableSubjects.value.some(subject => subject.subjectCode === entry.subjectCode)) {
      ElMessage.warning(`请为第 ${entry.lineNo} 条分录选择可用科目`)
      return
    }
    const direction = entry.templateDirection
    const amount = editableTemplateAmount(direction === '借' ? entry.debitAmount : entry.creditAmount)
    if (!direction || amount === null) {
      ElMessage.warning(`请为第 ${entry.lineNo} 条分录填写正确方向及金额`)
      return
    }
    const issue = auxiliaryIssue(entry) || (entry.combinations
      ? combinationError(entry, entry.combinations)
      : invalidCopiedAuxiliaries(entry).length || auxiliaryRequirements(entry).some(req => req.required && !auxiliaryValue(entry, req.dimCode))
        ? '请核对辅助核算值并补齐必填项' : '')
    if (issue) {
      ElMessage.warning(`第 ${entry.lineNo} 条分录：${issue}`)
      return
    }
    entries.push({ subjectCode: entry.subjectCode, direction, amount, summary: entry.summary,
      auxiliaries: entry.combinations ? undefined : entry.auxiliaries.map(item => ({ ...item })),
      combinations: entry.combinations ? copyCombinationInputs(entry.combinations) : undefined })
  }
  templateSaving.value = true
  try {
    await saveVoucherTemplate({ tenantCode: session.tenant, year: session.year, versionCode: session.versionCode, templateName,
      templateId: session.templateId, expectedVersionNo: session.expectedVersionNo, entries })
    if (!isCurrentTemplateEdit(session)) return
    dialogVisible.value = false
    ElMessage.success('凭证模板已更新')
    await openTemplateDialog(true)
  } catch (error) {
    if (isCurrentTemplateEdit(session)) ElMessage.error(getApiErrorMessage(error, '凭证模板保存失败，请返回模板列表核对'))
  } finally {
    if (templateEditSession.value === session) templateSaving.value = false
  }
}

async function saveCurrentAsTemplate() {
  const year = entryYear.value
  const options = formEntryOptions.value
  const versionCode = options?.subjectTree.versionCode
  if (templateSaving.value || saving.value || confirmingDraftDiscard.value || templateEditSession.value
    || !canManageVoucherTemplates.value || year === null || !versionCode || copyIssues.value.length) return
  const tenant = tenantCode.value
  const generation = tenantQueryContext.generation
  const sequence = draftReadSequence
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const isCurrent = () => voucherPageActive && dialogVisible.value && !templateEditSession.value
    && sequence === draftReadSequence && canManageVoucherTemplates.value && hasStoredPermission('voucher_template:manage')
    && options === formEntryOptions.value && tenant === tenantCode.value
    && year === entryYear.value
    && generation === tenantQueryContext.generation && !tenantQueryContext.changing
    && loginInstance === window.localStorage.getItem('fms_login_instance')
  if (!isCurrent()) return
  const validEntries = voucherForm.entries.filter((entry) => entry.subjectCode)
  if (!validEntries.length) {
    ElMessage.warning('请先录入模板分录')
    return
  }
  const issue = validEntries.map(auxiliaryIssue).find(Boolean)
  if (issue) {
    ElMessage.warning(issue)
    return
  }
  const templateAmountIssue = validEntries.map(entry => entryAmountIssue(entry, true)).find(Boolean)
  if (templateAmountIssue) {
    ElMessage.warning(templateAmountIssue)
    return
  }
  for (const entry of validEntries) {
    if (!entry.combinations) continue
    const problem = combinationError(entry, entry.combinations)
    if (problem) {
      ElMessage.warning(problem)
      return
    }
  }
  const entries = validEntries.map((entry): VoucherTemplateCreatePayload['entries'][number] => {
    const debit = Number(entry.debitAmount || 0)
    const credit = Number(entry.creditAmount || 0)
    return {
      subjectCode: entry.subjectCode,
      summary: entry.summary || voucherForm.summary,
      direction: credit > 0 || (debit === 0 && entry.templateDirection === '贷') ? '贷' : '借',
      amount: credit > 0 ? credit : debit,
      auxiliaries: entry.combinations ? undefined : entry.auxiliaries.filter(item => item.valueCode).map(item => ({ ...item })),
      combinations: entry.combinations ? copyCombinationInputs(entry.combinations) : undefined
    }
  })
  templateSaving.value = true
  try {
    const { value } = await ElMessageBox.prompt('请输入模板名称', '保存凭证模板', {
      confirmButtonText: '保存',
      cancelButtonText: '取消',
      inputPattern: /\S+/,
      inputErrorMessage: '模板名称不能为空'
    })
    if (!isCurrent()) return
    await saveVoucherTemplate({
      tenantCode: tenant,
      year,
      versionCode,
      templateName: String(value).trim(),
      entries
    })
    if (!isCurrent()) return
    ElMessage.success('凭证模板已保存')
    await openTemplateDialog()
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '凭证模板保存失败'))
  } finally {
    if (draftReadSequence === sequence) templateSaving.value = false
  }
}

function loadVoucherTemplate(template: VoucherTemplateRecord) {
  const context = templateListContext.value
  if (!context || context.management || !isCurrentTemplateList(context) || !voucherTemplates.value.includes(template)) return
  const tree = formEntryOptions.value?.subjectTree
  if (!tree || tree.tenantCode !== template.tenantCode || tree.year !== template.year || tree.versionCode !== template.versionCode) {
    ElMessage.warning('模板与当前企业年度版本不一致')
    return
  }
  const entries = template.entries
  if (!entries?.length) {
    ElMessage.warning('模板没有可加载的分录')
    return
  }
  const reference = template.entryTemplateRef
  const selectedVersion = reference?.templateVersionNo
  if (entries.some((entry) => {
    if (Array.isArray(entry.auxiliaries)) return false
    const requirements = requirementsForSubject(entry.subjectCode)
    return entry.auxiliaries !== null || selectedVersion != null
      || !Array.isArray(requirements) || requirements.length > 0
  })) {
    ElMessage.warning('模板的辅助核算资料未完整显示，无法加载')
    return
  }
  if (selectedVersion != null && (!isPositiveBigintText(reference?.templateId) || !isPositiveBigintText(selectedVersion))) {
    ElMessage.warning('所选凭证模板的版本无法核实，请重新选择')
    return
  }
  if (entries.some((entry) => !selectableSubjects.value.some((subject) => subject.subjectCode === entry.subjectCode)
    || (entry.direction !== '借' && entry.direction !== '贷'))) {
    ElMessage.warning('模板中有失效科目或无效借贷方向，请重新选择')
    return
  }
  const loaded: VoucherEntryForm[] = entries.map((entry) => ({
    lineNo: entry.lineNo,
    subjectCode: entry.subjectCode,
    summary: entry.summary ?? '',
    debitAmount: undefined,
    creditAmount: undefined,
    templateDirection: entry.direction,
    auxiliaries: entry.auxiliaries?.map((item) => ({ dimCode: item.dimCode, valueCode: item.valueCode })) || [],
    combinations: entry.combinations?.map((group) => ({
      debit: '', credit: '', items: group.items.map(({ dimTypeId, valueId }) => ({ dimTypeId, valueId }))
    })),
    cashFlowItemKey: null
  }))
  for (const row of loaded) {
    const problem = auxiliaryIssue(row) || (row.combinations
      ? combinationError(row, row.combinations.map((group) => ({ ...group, debit: '0', credit: '0' })))
      : invalidCopiedAuxiliaries(row).length ? '模板中有不适用或已停用的辅助值，请重新选择' : '')
    if (problem) {
      ElMessage.warning(problem)
      return
    }
  }
  voucherForm.entries = loaded
  voucherForm.entryTemplateRef = reference && selectedVersion != null
    ? { templateId: reference.templateId, templateVersionNo: selectedVersion } : undefined
  selectedDraftTemplateYear.value = voucherForm.entryTemplateRef ? context.year : null
  templateDialogVisible.value = false
  ElMessage.success('凭证模板已加载')
}

async function deleteCurrentTemplate(template: VoucherTemplateRecord) {
  const context = templateListContext.value
  const isCurrent = () => context?.management && !context.archived && isCurrentTemplateList(context)
    && canManageVoucherTemplates.value && hasStoredPermission('voucher_template:manage') && context.tenant === template.tenantCode
    && context.year === template.year && voucherTemplates.value.includes(template)
  if (!context || !isCurrent()) return
  const reference = template.entryTemplateRef?.templateId
  const templateId = isPositiveBigintText(reference) ? reference : template.templateId
  if (typeof templateId === 'number' && (!Number.isSafeInteger(templateId) || templateId < 1)) {
    ElMessage.warning('模板编号无法核实，请重新加载列表')
    return
  }
  try {
    await ElMessageBox.confirm(`确认删除模板“${template.templateName}”？`, '删除凭证模板', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    if (!isCurrent()) return
    await deleteVoucherTemplate(templateId, context.tenant)
    if (!isCurrent()) return
    voucherTemplates.value = voucherTemplates.value.filter(item => item !== template)
    ElMessage.success('凭证模板已删除')
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '凭证模板删除失败'))
  }
}

async function submitVoucher() {
  if (templateEditSession.value || !voucherFormRef.value || saving.value || templateSaving.value
    || attachmentWriteBlocked.value || confirmingDraftDiscard.value) return
  const generation = tenantQueryContext.generation
  const tenant = tenantCode.value
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const edit = voucherEditSession.value
  const entries = voucherForm.entries
  const isCurrent = () => dialogVisible.value && !templateEditSession.value && !crossTenantReviewMode.value
    && tenant === tenantCode.value && voucherEditSession.value === edit && voucherForm.entries === entries
    && generation === tenantQueryContext.generation && !tenantQueryContext.changing
    && window.localStorage.getItem('fms_login_instance') === loginInstance
    && (!edit || (edit.tenant === tenant && edit.generation === generation))
    && hasStoredPermission(edit ? 'voucher:edit' : 'voucher:create')
  if (!isCurrent()) return
  const valid = await voucherFormRef.value.validate().catch(() => false)
  if (!valid || !isCurrent() || saving.value || templateSaving.value || attachmentWriteBlocked.value || confirmingDraftDiscard.value
    || !formEntryOptions.value || appliedTemplateOutsideYear.value) return
  if (copyIssues.value.length) {
    ElMessage.warning(copyIssues.value[0])
    return
  }
  const voucherType = voucherTypes.value.find(type => type.typeCode === voucherForm.voucherTypeId && type.enabled)
  if (!voucherType) {
    ElMessage.warning('请选择当前可用的凭证类型')
    return
  }
  if (draftAmountIssue.value) {
    ElMessage.error(draftAmountIssue.value)
    return
  }
  if (totalDebit.value !== totalCredit.value) {
    ElMessage.error('借方合计和贷方合计必须相等')
    return
  }
  if (voucherForm.entries.some((entry) => !entry.subjectCode)) {
    ElMessage.error('请选择每条分录的科目')
    return
  }
  const missingSummary = voucherForm.entries.findIndex(entry => !entry.summary.trim())
  if (missingSummary !== -1) {
    ElMessage.error(`请填写第 ${missingSummary + 1} 条分录的摘要`)
    return
  }
  const issue = voucherForm.entries.map(auxiliaryIssue).find(Boolean)
  if (issue) {
    ElMessage.error(issue)
    return
  }
  const missingAuxiliary = voucherForm.entries
    .filter((entry) => !entry.combinations)
    .flatMap((entry) => auxiliaryRequirements(entry)
      .filter((requirement) => requirement.required && !auxiliaryValue(entry, requirement.dimCode))
      .map((requirement) => requirement.dimName))
    .at(0)
  if (missingAuxiliary) {
    ElMessage.error(`请填写辅助核算：${missingAuxiliary}`)
    return
  }
  const hasCombinations = voucherForm.entries.some((entry) => entry.combinations)
  const combinationEntries: VoucherCombinationInput[][] = []
  if (hasCombinations) {
    for (const [index, entry] of voucherForm.entries.entries()) {
      if (entry.hasUnallocatedHistoricalAuxiliaries && !entry.combinations && entry.auxiliaries.some(item => item.valueCode)) {
        ElMessage.error(`请为第 ${index + 1} 条分录明确分配辅助组合`)
        return
      }
      const groups = completeCombinationInputs(entry)
      if (!groups) {
        ElMessage.error(`第 ${index + 1} 条分录的已选辅助值无法核实，请重新选择`)
        return
      }
      const error = combinationError(entry, groups)
      if (error) {
        ElMessage.error(`第 ${index + 1} 条分录：${error}`)
        return
      }
      combinationEntries.push(groups)
    }
  }
  const attachmentCount = edit?.attachmentCountReadable === false ? undefined : parseAttachmentCountInput(voucherForm.attachmentCount)
  if (attachmentCount === null) return
  saving.value = true
  try {
    const voucherPeriod = periodFromDate(voucherForm.voucherDate)
    const payload = {
      tenantCode: tenant,
      year: voucherPeriod.year,
      month: voucherPeriod.month,
      voucherType: voucherType.voucherWord,
      voucherTypeId: voucherType.typeCode,
      voucherDate: voucherForm.voucherDate,
      summary: !voucherForm.summary && edit?.originalSummary === null ? null : voucherForm.summary,
      source: edit ? undefined : '手工录入',
      sourceNo: edit ? undefined : voucherForm.sourceNo,
      attachmentCount,
      entryTemplateRef: voucherForm.entryTemplateRef,
      entries: voucherForm.entries.map((entry, index) => ({
        subjectCode: entry.subjectCode,
        summary: entry.summary,
        debitAmount: draftAmountText(entry, 'debit'),
        creditAmount: draftAmountText(entry, 'credit'),
        auxiliaries: hasCombinations ? undefined : entry.auxiliaries.filter((item) => item.valueCode),
        combinations: combinationEntries[index],
        cashFlowItemKey: entry.cashFlowItemKey || null
      }))
    }
    if (edit) {
      await updateVoucher(edit.voucherId, { ...payload, expectedDraftRevision: edit.draftRevision })
      if (!isCurrent()) return
      ElMessage.success('凭证修改已保存')
    } else {
      await createVoucher(payload)
      if (!isCurrent()) return
      ElMessage.success('凭证草稿已保存')
    }
    dialogVisible.value = false
    copyingVoucher.value = false
    filters.year = voucherPeriod.year
    filters.month = voucherPeriod.month
    await loadPage()
  } catch (error) {
    if (!isCurrent()) return
    if (isAxiosError(error) && error.response?.status === 409) {
      const message = getApiErrorMessage(error, '凭证保存有冲突，请核对后再试')
      ElMessage.warning(`${message}。当前输入已保留。`)
    } else {
      ElMessage.error(getApiErrorMessage(error, '凭证保存失败'))
    }
  } finally {
    saving.value = false
  }
}

async function returnToDraft(row: VoucherRecord) {
  if (tenantQueryContext.changing || returningVoucher.value) return
  const generation = tenantQueryContext.generation
  const isCurrent = () => generation === tenantQueryContext.generation && !tenantQueryContext.changing
  const cancelReview = row.status === '已审核'
  returningVoucher.value = true
  try {
    const version = requireReviewVersion(row)
    if (cancelReview) {
      await ElMessageBox.confirm('取消复核后，凭证将退回草稿并需要重新提交。', '取消复核')
      if (!isCurrent()) return
      await cancelVoucherReview(row.voucherId, version)
    } else {
      const { value } = await ElMessageBox.prompt('请填写原因', '复核退回', {
        inputType: 'textarea',
        inputPattern: /\S/,
        inputErrorMessage: '请填写复核退回原因'
      })
      if (!isCurrent()) return
      await returnVoucher(row.voucherId, version, value)
    }
    if (!isCurrent()) return
    if (currentVoucher.value?.voucherId === row.voucherId) detailVisible.value = false
    ElMessage.success(cancelReview ? '已取消复核，凭证已退回草稿' : '凭证已退回草稿')
    await loadPage()
  } catch (error) {
    if (error === 'cancel' || error === 'close' || !isCurrent()) return
    ElMessage.error(getApiErrorMessage(error, cancelReview ? '取消凭证复核失败' : '凭证退回失败'))
  } finally {
    returningVoucher.value = false
  }
}

async function submitForReview(row: VoucherRecord) {
  if (!canSubmitVoucher.value || row.status !== '草稿') return
  const generation = tenantQueryContext.generation
  const current = () => voucherPageActive && generation === tenantQueryContext.generation && canSubmitVoucher.value
  try {
    await submitVoucherApi(row.voucherId)
    if (!current()) return
    ElMessage.success('凭证已提交复核')
    await loadPage()
  } catch (error) {
    if (current()) ElMessage.error(getApiErrorMessage(error, '凭证提交复核失败'))
  }
}

async function review(row: VoucherRecord) {
  try {
    await reviewVoucher(row.voucherId, requireReviewVersion(row))
    ElMessage.success('凭证已复核')
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '凭证复核失败'))
  }
}

function requireReviewVersion(row: VoucherRecord) {
  const version = row.submissionVersion
  if (typeof version !== 'number' || !Number.isInteger(version) || version < 0 || version > 2147483647) {
    throw new Error('凭证提交版本无效，请刷新后再操作')
  }
  return version
}

async function voidCurrentVoucher(row: VoucherRecord) {
  const isCurrent = beginVoucherStateConfirmation('void', [row])
  if (!isCurrent() || row.status !== '草稿') return
  try {
    await ElMessageBox.confirm('作废后该凭证不再参与后续账务处理。确认作废？', '作废凭证', {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消',
    })
    if (!isCurrent()) return
    await voidVoucher(row.voucherId)
    if (!isCurrent()) return
    ElMessage.success('凭证已作废')
    await loadPage()
  } catch (error) {
    if (error === 'cancel' || error === 'close' || !isCurrent()) return
    ElMessage.error(getApiErrorMessage(error, '凭证作废失败'))
  }
}

function canChangeVoucherState(action: 'void' | 'restore') {
  return !tenantQueryContext.changing && !crossTenantReviewMode.value && hasStoredPermission(`voucher:${action}`)
}

function beginVoucherStateConfirmation(action: 'void' | 'restore', rows: readonly VoucherRecord[]) {
  const tenant = tenantCode.value
  const generation = tenantQueryContext.generation
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const sameTenant = rows.every(row => row.tenantCode === tenant)
  return () => sameTenant && voucherPageActive && tenant === tenantCode.value
    && generation === tenantQueryContext.generation
    && loginInstance === window.localStorage.getItem('fms_login_instance')
    && canChangeVoucherState(action)
}

async function restoreCurrentVoucher(row: VoucherRecord) {
  const isCurrent = beginVoucherStateConfirmation('restore', [row])
  if (!isCurrent() || row.status !== '已作废') return
  try {
    await ElMessageBox.confirm('恢复后凭证回到草稿状态，需要重新复核和记账。确认恢复？', '恢复凭证', {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消',
    })
    if (!isCurrent()) return
    await restoreVoucher(row.voucherId)
    if (!isCurrent()) return
    ElMessage.success('凭证已恢复为草稿')
    await loadPage()
  } catch (error) {
    if (error === 'cancel' || error === 'close' || !isCurrent()) return
    ElMessage.error(getApiErrorMessage(error, '凭证恢复失败'))
  }
}

function canDeleteCurrentTenantVoucher() {
  return !tenantQueryContext.changing && !crossTenantReviewMode.value && hasStoredPermission('voucher:delete')
}

function isCurrentVoucherDeletion(target: VoucherDeleteTarget) {
  return voucherDeleteTarget.value === target && target.tenant === tenantCode.value
    && target.generation === tenantQueryContext.generation
    && target.loginInstance === window.localStorage.getItem('fms_login_instance')
    && canDeleteCurrentTenantVoucher()
}

function closeVoucherDeletion() {
  voucherDeleteTarget.value = null
  deletePrecheck.value = null
}

async function openVoucherDeletion(row: VoucherRecord) {
  if (voucherDeleteTarget.value || deletingVoucher.value || !canDeleteCurrentTenantVoucher()
      || row.tenantCode !== tenantCode.value || row.status !== '已作废' || !isPositiveBigintText(row.voucherId)) return
  const displayedBusinessNo = row.businessNo
  const target = {
    voucherId: row.voucherId,
    tenant: row.tenantCode,
    generation: tenantQueryContext.generation,
    loginInstance: window.localStorage.getItem('fms_login_instance'),
  }
  voucherDeleteTarget.value = target
  try {
    const result = await precheckVoucherDeletion(target.voucherId)
    if (!isCurrentVoucherDeletion(target)) return
    if (!result || result.voucherId !== target.voucherId
        || (displayedBusinessNo && displayedBusinessNo !== '***' && result.businessNo && result.businessNo !== displayedBusinessNo)
        || (result.businessNo !== null && typeof result.businessNo !== 'string')
        || typeof result.status !== 'string' || typeof result.canDelete !== 'boolean'
        || (result.coverage !== 'COMPLETE' && result.coverage !== 'UNKNOWN')
        || !Array.isArray(result.references) || result.references.some(item => !item || typeof item.moduleCode !== 'string'
          || typeof item.objectType !== 'string' || typeof item.status !== 'string' || typeof item.blocking !== 'boolean'
          || (item.count !== null && (!Number.isSafeInteger(item.count) || item.count < 0)))
        || !Array.isArray(result.impact) || result.impact.some(item => !item || typeof item.category !== 'string'
          || typeof item.disposition !== 'string' || (item.count !== null && (!Number.isSafeInteger(item.count) || item.count < 0)))
        || !Array.isArray(result.blockers) || result.blockers.some(item => !item || typeof item.category !== 'string'
          || typeof item.message !== 'string')) {
      closeVoucherDeletion()
      ElMessage.error('无法核对本次删除影响，请刷新凭证后重新预检')
      return
    }
    deletePrecheck.value = result
  } catch (error) {
    if (!isCurrentVoucherDeletion(target)) return
    closeVoucherDeletion()
    ElMessage.error(getApiErrorMessage(error, '凭证删除预检失败'))
  }
}

async function confirmVoucherDeletion() {
  const target = voucherDeleteTarget.value
  const digest = voucherDeleteDigest.value
  if (!target || !digest || deletingVoucher.value || !isCurrentVoucherDeletion(target)) return
  deletingVoucher.value = true
  try {
    await permanentlyDeleteVoucher(target.voucherId, digest)
    if (!isCurrentVoucherDeletion(target)) return
    if (currentVoucher.value?.voucherId === target.voucherId) {
      detailVisible.value = false
      currentVoucher.value = null
    }
    selectedVoucherIds.value = selectedVoucherIds.value.filter(id => id !== target.voucherId)
    selectedVoucherRows.value = selectedVoucherRows.value.filter(row => row.voucherId !== target.voucherId)
    closeVoucherDeletion()
    ElMessage.success('凭证已永久删除')
    await loadPage()
  } catch (error) {
    if (!isCurrentVoucherDeletion(target)) return
    closeVoucherDeletion()
    if (isAxiosError(error) && error.response?.status === 409) {
      ElMessage.warning('删除条件或影响已变化，请重新预检')
    } else if (!isAxiosError(error) || !error.response || error.response.status >= 500) {
      ElMessage.warning('删除结果待核实，请刷新凭证并核对操作记录')
    } else {
      ElMessage.error(getApiErrorMessage(error, '凭证永久删除失败'))
    }
  } finally {
    deletingVoucher.value = false
  }
}

async function redReversal(row: VoucherRecord) {
  try {
    await ElMessageBox.confirm('系统将生成一张反向草稿凭证，原凭证保持已记账状态。确认红字冲销？', '红字冲销', {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消',
    })
    const result = await redReversalVoucher(row.voucherId)
    ElMessage.success(result.internalNo ? `已生成红字冲销草稿：${result.internalNo}` : '已生成红字冲销草稿')
    await loadPage()
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    ElMessage.error(getApiErrorMessage(error, '红字冲销失败'))
  }
}

async function post(row: VoucherRecord) {
  try {
    await postVoucher(row.voucherId)
    ElMessage.success('凭证已记账')
    await loadPage()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '凭证记账失败'))
  }
}

async function readCurrentVoucher(voucherId: string) {
  if (!voucherPageActive || tenantQueryContext.changing) return null
  const tenant = tenantCode.value
  const generation = tenantQueryContext.generation
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const sequence = ++voucherReadSequence
  const current = () => voucherPageActive && sequence === voucherReadSequence && tenant === tenantCode.value
    && generation === tenantQueryContext.generation && !tenantQueryContext.changing
    && loginInstance === window.localStorage.getItem('fms_login_instance')
  try {
    const target = await getVoucherDetail(voucherId)
    if (!current()) return null
    if (target.voucherId !== voucherId || target.tenantCode !== tenant) throw new Error('凭证目标不一致')
    return target
  } catch (error) {
    if (!current()) return null
    throw error
  }
}

async function showVoucherDetail(voucherId: string) {
  const target = await readCurrentVoucher(voucherId)
  if (!target) return
  currentVoucher.value = target
  detailVisible.value = true
}

async function openDetail(row: Pick<VoucherRecord, 'voucherId'>) {
  try {
    await showVoucherDetail(row.voucherId)
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '凭证详情加载失败'))
  }
}

function canOpenExternalDocument(row: VoucherRecord | null) {
  if (!row || tenantQueryContext.changing || crossTenantReviewMode.value || row.tenantCode !== tenantCode.value
    || !hasStoredPermission('external:document:view')) return false
  return [row.sourceRequestId, row.source, row.sourceNo].every(value =>
    typeof value === 'string' && value.trim().length > 0 && value !== '***')
}

const externalDocumentTypeLabels: Record<string, string> = {
  PURCHASE_IN: '采购入库', PURCHASE_RETURN: '采购退货', SALE_OUT: '销售出库', SALE_RETURN: '销售退货',
  RECEIPT: '收款到账', PAYMENT: '付款支出', EXPENSE: '费用类单据', OTHER_INCOME: '其他收入',
  OTHER_EXPENSE: '其他支出', TRANSFER: '内部转账', GENERAL_JOURNAL: '总账分录',
  INVENTORY_OTHER_RECEIPT: '库存其他入库', INVENTORY_OTHER_ISSUE: '库存其他出库',
  CUSTOMER_REFUND: '客户退款', SUPPLIER_REFUND: '供应商退款', INVENTORY_TRANSFER: '库存调拨',
  PURCHASE_ORDER: '采购订单', SALES_ORDER: '销售订单', QUOTATION: '报价单', PURCHASE_INVOICE: '采购发票',
  SALES_INVOICE: '销售发票', PURCHASE_CREDIT_NOTE: '采购贷项通知', SALES_CREDIT_NOTE: '销售贷项通知'
}
function externalDocumentTypeName(value?: string | null) {
  return value === '***' ? '***' : value ? (externalDocumentTypeLabels[value] || `企业自定义类型（${value}）`) : '-'
}
function externalEntryTrace(row: VoucherRecord['entries'][number]) {
  const parts: string[] = []
  if (row.sourceRuleEntrySequence) parts.push(`规则分录 ${row.sourceRuleEntrySequence}`)
  if (row.sourceAggregationKey === 'DOCUMENT') parts.push('整单汇总')
  else if (row.sourceAggregationKey) parts.push(`聚合键：${row.sourceAggregationKey}`)
  const lines = Array.isArray(row.sourceLineNos) && row.sourceLineNos.length ? row.sourceLineNos : row.sourceLineNo ? [row.sourceLineNo] : []
  if (lines.length) parts.push(`来源行：${lines.join('、')}`)
  return parts.length ? parts.join('；') : '-'
}

function openExternalDocumentFromVoucher() {
  if (!currentVoucher.value || !canOpenExternalDocument(currentVoucher.value)) return
  void router.push({
    path: '/external-documents',
    query: {
      source: currentVoucher.value.source,
      sourceNo: currentVoucher.value.sourceNo
    }
  })
  detailVisible.value = false
}

function canReadEntryTemplateSnapshot(voucher: VoucherRecord | null) {
  return voucher !== null && voucher.tenantCode === tenantCode.value && !crossTenantReviewMode.value
    && !tenantQueryContext.changing && isPositiveBigintText(voucher.entryTemplateRef?.templateId)
    && hasStoredPermission('voucher:view') && hasStoredPermission('voucher_template:view')
}

async function loadEntryTemplateSnapshot() {
  const voucher = currentVoucher.value
  const reference = voucher?.entryTemplateRef
  if (!voucher || !reference || !detailVisible.value || entrySnapshotLoading.value || !canReadEntryTemplateSnapshot(voucher)) return
  const sequence = ++entrySnapshotSequence
  const generation = tenantQueryContext.generation
  const loginInstance = window.localStorage.getItem('fms_login_instance')
  const isCurrent = () => voucherPageActive && detailVisible.value && sequence === entrySnapshotSequence
    && currentVoucher.value === voucher && generation === tenantQueryContext.generation
    && loginInstance === window.localStorage.getItem('fms_login_instance') && canReadEntryTemplateSnapshot(voucher)
  entryTemplateSnapshot.value = null
  entrySnapshotLoading.value = true
  try {
    const snapshot = await getVoucherEntryTemplateSnapshot(voucher.voucherId)
    if (!isCurrent()) return
    if (snapshot?.templateSourceKind !== 'ENTRY' || snapshot.voucherId !== voucher.voucherId
      || snapshot.templateId !== reference.templateId || snapshot.templateVersionNo !== reference.templateVersionNo
      || !Array.isArray(snapshot.applications)) {
      ElMessage.warning('采用快照与当前详情不一致，请刷新凭证后再核对')
      return
    }
    entryTemplateSnapshot.value = snapshot
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '制单模板采用快照读取失败'))
  } finally {
    if (sequence === entrySnapshotSequence) entrySnapshotLoading.value = false
  }
}

function openEditFromDetail() {
  if (!currentVoucher.value) return
  void openEditDialog(currentVoucher.value)
}

function onSelectionChange(rows: VoucherRecord[]) {
  selectedVoucherRows.value = rows
  selectedVoucherIds.value = rows.map((row) => row.voucherId)
}

async function runBatch(action: 'submit' | 'review' | 'post' | 'void' | 'restore') {
  if (tenantQueryContext.changing || loading.value || batchRunning.value || !voucherPageActive) return
  if (action === 'submit' && !canSubmitVoucher.value) return
  const generation = tenantQueryContext.generation
  const requestPage = pageLoadSequence
  const voucherIds = [...selectedVoucherIds.value]
  const selectedRows = [...selectedVoucherRows.value]
  const isCurrentStateAction = action === 'void' || action === 'restore'
    ? beginVoucherStateConfirmation(action, selectedRows) : undefined
  if (isCurrentStateAction && !isCurrentStateAction()) return
  if (!voucherIds.length) {
    ElMessage.warning('请先勾选凭证')
    return
  }
  const labels = { submit: '提交复核', review: '复核', post: '记账', void: '作废', restore: '恢复' }
  const crossTenantReview = action === 'review' && crossTenantReviewMode.value
  if (crossTenantReview && selectedRows.some(row => row.status !== '待复核')) {
    ElMessage.warning('批量复核只能处理待复核凭证')
    return
  }
  batchRunning.value = true
  const isCurrent = () => voucherPageActive && generation === tenantQueryContext.generation && !tenantQueryContext.changing
    && (isCurrentStateAction?.() ?? true)
  try {
    const expectedVersions = action === 'review'
      ? Object.fromEntries(selectedRows.map(row => [row.voucherId, requireReviewVersion(row)])) : undefined
    await ElMessageBox.confirm(`确认批量${labels[action]}已选择的 ${voucherIds.length} 张凭证？`, `批量${labels[action]}`)
    if (!isCurrent()) return
    if (loading.value || requestPage !== pageLoadSequence || voucherIds.length !== selectedVoucherIds.value.length
      || voucherIds.some((id, index) => id !== selectedVoucherIds.value[index])) {
      ElMessage.warning('凭证列表或勾选已变化，请重新确认')
      return
    }
    const items = action === 'review'
      ? await batchReviewVouchers(voucherIds, expectedVersions)
      : await { submit: batchSubmitVouchers, post: batchPostVouchers, void: batchVoidVouchers, restore: batchRestoreVouchers }[action](voucherIds)
    if (!isCurrent()) return
    if (crossTenantReview) {
      ElMessage.success(`批量${labels[action]}完成`)
    } else {
      const results = items.filter((item): item is VoucherBatchItemResult => 'outcome' in item)
      if (results.length !== voucherIds.length || results.some((item, index) => item.voucherId !== voucherIds[index]
        || !Object.prototype.hasOwnProperty.call(batchOutcomeLabels, item.outcome))) {
        throw new Error('批量结果与原选中凭证不一致')
      }
      const voucherLabels = new Map(selectedRows.map(row => [row.voucherId, row.formalNo || row.internalNo || row.voucherId]))
      batchResultRows.value = results.map(item => ({
        ...item,
        voucherLabel: item.formalNo || voucherLabels.get(item.voucherId) || item.voucherId,
        outcomeLabel: batchOutcomeLabels[item.outcome]
      }))
      batchResultTitle.value = `批量${labels[action]}结果`
      batchResultVisible.value = true
    }
    selectedVoucherIds.value = []
    selectedVoucherRows.value = []
    await loadPage()
  } catch (error) {
    if (error === 'cancel' || error === 'close' || !isCurrent()) return
    const fallback = crossTenantReview ? '批量复核失败' : '未收到逐张结果，请刷新凭证状态后再处理'
    ElMessage.error(getApiErrorMessage(error, fallback))
  } finally {
    batchRunning.value = false
  }
}

function canUseVoucherPrintPreview(batch: boolean) {
  return !crossTenantReviewMode.value && !tenantQueryContext.changing && hasStoredPermission('print_template:view')
    && hasStoredPermission('print_template:use') && hasStoredPermission('voucher:print')
    && (!batch || hasStoredPermission('print:batch'))
}

function clearPrintPreview() {
  ++printPreviewRequest
  printPreviewData.value = null
  printPreviewError.value = ''
  printPreviewLoading.value = false
}

function closePrintDialog() {
  if (!printContext.value) return
  printContext.value = null
  printTemplates.value = []
  printTemplatesLoading.value = false
  printTemplateCode.value = ''
  clearPrintPreview()
}

function onPrintPageVisibilityChange() {
  if (document.hidden) closePrintDialog()
}

function isCurrentPrintContext(context: VoucherPrintContext) {
  const storage = window.localStorage
  // 服务端逐项核权。前端同时丢弃旧会话、旧选择及已离开页面的响应，避免上次预览重现。
  return voucherPageActive && !document.hidden && printContext.value === context
    && context.generation === tenantQueryContext.generation && canUseVoucherPrintPreview(context.batch)
    && context.tenantCode === storage.getItem('fms_tenant') && context.loginInstance === storage.getItem('fms_login_instance')
    && context.authSource === storage.getItem('fms_auth_source') && Boolean(storage.getItem('fms_token'))
}

async function openPrintDialog(voucherIds: string[], batch = false) {
  const requiresBatchPermission = batch || voucherIds.length > 1
  if (!voucherPageActive || document.hidden || loading.value || !canUseVoucherPrintPreview(requiresBatchPermission)) return
  if (!voucherIds.length) {
    ElMessage.warning('请先选择需要预览的凭证')
    return
  }
  if (voucherIds.length > 50) {
    ElMessage.warning('单次最多打印 50 张凭证')
    return
  }
  const storage = window.localStorage
  const tenant = storage.getItem('fms_tenant')
  const loginInstance = storage.getItem('fms_login_instance')
  if (!tenant || !loginInstance || !storage.getItem('fms_token')) return
  const visibleVouchers = new Map(vouchers.value.map(row => [row.voucherId, row]))
  const rows = voucherIds.map(id => visibleVouchers.get(id))
  if (new Set(voucherIds).size !== voucherIds.length || !voucherIds.every(isPositiveBigintText)
    || rows.some(row => row?.tenantCode !== tenant)) {
    ElMessage.warning('所选凭证已变更，请刷新列表后重新选择')
    return
  }
  closePrintDialog()
  const context: VoucherPrintContext = {
    tenantCode: tenant, loginInstance, authSource: storage.getItem('fms_auth_source'),
    generation: tenantQueryContext.generation, batch: requiresBatchPermission, voucherIds: [...voucherIds],
    voucherWords: [...new Set(rows.map(row => row?.voucherType).filter((word): word is string => Boolean(word)))]
  }
  printContext.value = context
  printTemplatesLoading.value = true
  try {
    const templates = await listPrintTemplates(context.tenantCode)
    if (!isCurrentPrintContext(context)) return
    printTemplates.value = templates
    if (!enabledPrintTemplates.value.length) printPreviewError.value = '当前企业没有可用的打印模板，请在打印模板中启用有效版本后重试'
  } catch (error) {
    if (isCurrentPrintContext(context)) printPreviewError.value = getApiErrorMessage(error, '打印模板加载失败，请关闭预览后重试')
  } finally {
    if (printContext.value === context) printTemplatesLoading.value = false
  }
}

async function loadPrintPreview() {
  const context = printContext.value
  const template = enabledPrintTemplates.value.find(item => item.templateCode === printTemplateCode.value)
  if (!context || !template || printPreviewLoading.value || !isCurrentPrintContext(context)) return
  clearPrintPreview()
  const request = printPreviewRequest
  const isCurrent = () => request === printPreviewRequest && printTemplateCode.value === template.templateCode
    && isCurrentPrintContext(context)
  printPreviewLoading.value = true
  try {
    const result = await previewPrintTemplate({
      tenantCode: context.tenantCode,
      templateCode: template.templateCode,
      voucherIds: context.voucherIds
    })
    if (!isCurrent()) return
    if (!hasCompletePrintPreview(result, context.voucherIds)) {
      printPreviewError.value = '返回的预览页与所选凭证不一致，请重新预览'
      return
    }
    if (result.templateCode !== template.templateCode || result.templateVersionId !== template.currentVersionId
      || result.templateVersionNo !== template.currentVersionNo) {
      printPreviewError.value = '打印模板版本已变更，请关闭预览后重新选择模板'
      return
    }
    printPreviewData.value = result
  } catch (error) {
    if (isCurrent()) printPreviewError.value = getApiErrorMessage(error, '打印预览失败，请核对所选凭证和模板后重试')
  } finally {
    if (request === printPreviewRequest) printPreviewLoading.value = false
  }
}

function hasCompletePrintPreview(result: PrintTemplatePreview, voucherIds: string[]) {
  if (!Array.isArray(result?.pages) || result.pageCount !== result.pages.length || result.pageCount < voucherIds.length) return false
  let voucherIndex = 0
  for (const [index, page] of result.pages.entries()) {
    if (!page || page.pageNumber !== index + 1 || page.contentType !== 'image/png'
      || typeof page.imageBase64 !== 'string' || !page.imageBase64.startsWith('iVBORw0KGgo')) return false
    if (page.voucherId === voucherIds[voucherIndex]) continue
    if (index === 0) return false
    voucherIndex++
    if (voucherIndex >= voucherIds.length || page.voucherId !== voucherIds[voucherIndex]) return false
  }
  return voucherIndex === voucherIds.length - 1
}

function showPrintPreviewImageError(page: PrintTemplatePreview['pages'][number]) {
  if (!printPreviewData.value?.pages.includes(page)) return
  printPreviewData.value = null
  printPreviewError.value = `无法显示第 ${page.pageNumber} 页，请重新预览`
}

function selectAmount(event: FocusEvent) {
  ;(event.target as HTMLInputElement | null)?.select()
}

function openImportDialog() {
  const session = currentVoucherImportSession()
  if (!session || !canImportVouchers.value || importingVoucher.value) return
  if (pendingVoucherImport.value && importContext.value?.session === session) {
    importDialogVisible.value = true
    return
  }
  if (parseVoucherYear(yearInput.value) !== filters.year) {
    ElMessage.warning('请先查询所填年度，再选择导入期间')
    return
  }
  if (filters.month === 0) {
    ElMessage.warning('请先选择具体期间再导入凭证')
    return
  }
  clearVoucherImport()
  importContext.value = { tenantCode: tenantCode.value, year: filters.year, month: filters.month, session }
  importDialogVisible.value = true
}

function currentVoucherImportSession() {
  const storage = window.localStorage
  const login = storage.getItem('fms_login_instance')
  const tenant = storage.getItem('fms_tenant')
  return login && tenant && storage.getItem('fms_token') && !isCrossTenantSession(storage)
    ? JSON.stringify([tenant, login, storage.getItem('fms_auth_source')]) : null
}

function clearVoucherImport() {
  importContext.value = null
  pendingVoucherImport.value = null
  voucherImportBatchId.value = null
  importResult.value = null
  selectedImportFile.value = null
  pasteContent.value = ''
}

function cancelVoucherImportRequest() {
  voucherImportRequest.value?.abort()
  voucherImportRequest.value = null
}

function suspendVoucherImport() {
  cancelVoucherImportRequest()
  importDialogVisible.value = false
  const context = importContext.value
  if (!pendingVoucherImport.value || !context || context.session !== currentVoucherImportSession()) clearVoucherImport()
}

function isCurrentVoucherImport(context: VoucherImportContext) {
  return voucherPageActive && importDialogVisible.value && importContext.value === context
    && canImportVouchers.value && context.tenantCode === tenantCode.value && context.session === currentVoucherImportSession()
}

function openVoucherFileImport() {
  const context = importContext.value
  if (!context || !isCurrentVoucherImport(context) || pendingVoucherImport.value || voucherImportBatchId.value) return
  const generation = tenantQueryContext.generation
  const input = document.createElement('input')
  input.type = 'file'
  input.accept = '.csv,.xlsx'
  input.onchange = () => {
    const file = input.files?.[0]
    if (!file || !isCurrentVoucherImport(context) || generation !== tenantQueryContext.generation
      || pendingVoucherImport.value || voucherImportBatchId.value) return
    selectedImportFile.value = file
    pasteContent.value = ''
  }
  input.click()
}

function submitVoucherImport() {
  const context = importContext.value
  if (!context || !isCurrentVoucherImport(context) || importingVoucher.value
    || pendingVoucherImport.value || voucherImportBatchId.value) return
  const file = selectedImportFile.value
  const content = pasteContent.value
  if (!file && !content.trim()) {
    ElMessage.warning('请先选择文件或粘贴导入内容')
    return
  }
  const requestKey = crypto.randomUUID()
  pendingVoucherImport.value = file ? { requestKey, file } : { requestKey, content }
  void runVoucherImport('submit', true)
}

function validVoucherImportResult(result: VoucherImportResult, expectedBatchId: string | null) {
  if (!result || !isPositiveBigintText(result.batchId) || (expectedBatchId && result.batchId !== expectedBatchId)
    || !Object.prototype.hasOwnProperty.call(voucherImportStatuses, result.status)
    || !Array.isArray(result.errors) || result.failureCount !== result.errors.length
    || result.errors.some(error => !error || !Number.isSafeInteger(error.rowNumber) || typeof error.message !== 'string')
    || !Array.isArray(result.voucherIds) || result.successCount !== result.voucherIds.length
    || !result.voucherIds.every(isPositiveBigintText) || !Array.isArray(result.groups)) return false
  if (result.status === 'PROCESSING') {
    return result.successCount === 0 && result.failureCount === 0 && result.groups.length === 0
      && result.validatedGroupCount === 0 && result.validatedRowCount === 0 && result.importedRowCount === 0
  }
  if (result.status === 'COMPLETED' ? result.successCount < 1 || result.failureCount !== 0 : result.successCount !== 0) return false
  if (![result.validatedGroupCount, result.validatedRowCount, result.importedRowCount]
    .every(count => Number.isSafeInteger(count) && count >= 0)
    || (result.status !== 'COMPLETED' && result.importedRowCount !== 0)
    || result.groups.some((group, index) => !group || group.ordinal !== index + 1 || typeof group.importGroupNo !== 'string'
      || !voucherImportGroupStatuses.has(group.status) || !Array.isArray(group.rows)
      || group.rows.some(row => !row || !Number.isSafeInteger(row.rowNumber) || row.rowNumber < 1
        || (row.worksheet !== null && typeof row.worksheet !== 'string')
        || typeof row.sourceLineNo !== 'string' || typeof row.validated !== 'boolean'))) return false
  const imported = result.groups.filter(group => group.status === 'IMPORTED')
  return imported.length === result.voucherIds.length && imported.every((group, index) => group.voucherId === result.voucherIds[index])
}

async function runVoucherImport(action: 'submit' | 'query', firstSubmit = false) {
  const context = importContext.value
  const pending = pendingVoucherImport.value
  const batchId = voucherImportBatchId.value
  if (!context || !isCurrentVoucherImport(context) || importingVoucher.value) return
  if (action === 'query' ? !batchId : !pending) return
  const generation = tenantQueryContext.generation
  const request = new AbortController()
  voucherImportRequest.value = request
  const isCurrent = () => voucherImportRequest.value === request && !request.signal.aborted
    && generation === tenantQueryContext.generation && isCurrentVoucherImport(context)
  try {
    let result: VoucherImportResult
    if (action === 'query' && batchId) {
      result = await getVoucherImport(context.tenantCode, batchId, request.signal)
    } else if (action === 'submit' && pending) {
      const { tenantCode, year, month } = context
      const payload = { tenantCode, year, month, requestKey: pending.requestKey }
      result = 'file' in pending
        ? await importVouchers({ ...payload, file: pending.file }, request.signal)
        : await pasteVouchersCsv({ ...payload, content: pending.content }, request.signal)
    } else return
    if (!isCurrent()) return
    const previous = importResult.value
    if (!validVoucherImportResult(result, batchId) || (previous && previous.status !== 'PROCESSING'
      && previous.status !== result.status)) throw new Error('无法确认原导入批次')
    voucherImportBatchId.value = result.batchId
    importResult.value = result
    if (result.status !== 'PROCESSING') {
      pendingVoucherImport.value = null
      selectedImportFile.value = null
      pasteContent.value = ''
      if (result.status === 'COMPLETED' && previous?.status !== 'COMPLETED'
        && context.year === filters.year && context.month === filters.month) void loadPage()
    }
  } catch (error) {
    if (!isCurrent()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (status === 401 || status === 403 || status === 404) importResult.value = null
    if (firstSubmit && status !== undefined && status >= 400 && status < 499
      && ![401, 403, 404, 408].includes(status)) {
      pendingVoucherImport.value = null
      ElMessage.error(getApiErrorMessage(error, '导入请求未完成'))
    } else {
      ElMessage.warning(getApiErrorMessage(error, action === 'query'
        ? '暂时无法读取原批次结果' : '导入结果待确认，请重试原请求'))
    }
  } finally {
    if (voucherImportRequest.value === request) voucherImportRequest.value = null
  }
}

async function downloadTemplate(command: string | number | object) {
  const format = normalizeFileFormat(command)
  if (!format) return
  downloadingTemplate.value = format
  try {
    const fileName = await downloadFile(await downloadVoucherTemplate(format))
    ElMessage.success(`模板文件已生成，请在浏览器下载记录或默认下载目录查看：${fileName}`)
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '模板下载失败'))
  } finally {
    downloadingTemplate.value = ''
  }
}

async function exportCurrentVouchers(command: string | number | object) {
  const format = normalizeFileFormat(command)
  if (!format || voucherExportController || preparedVoucherExport.value || loading.value || !canExportVouchers.value) return
  const storage = window.localStorage
  const tenant = storage.getItem('fms_tenant')
  const loginInstance = storage.getItem('fms_login_instance')
  const authSource = storage.getItem('fms_auth_source')
  if (!tenant || !loginInstance || !storage.getItem('fms_token')) return

  const { year, month } = filters
  const rows = selectedVoucherRows.value
  const voucherIds = rows.map(row => row.voucherId)
  if (!voucherIds.length) return
  const visibleIds = new Set(vouchers.value.map(row => row.voucherId))
  if (new Set(voucherIds).size !== voucherIds.length || rows.some(row => !isPositiveBigintText(row.voucherId)
    || !visibleIds.has(row.voucherId) || row.tenantCode !== tenant || row.year !== year || (month !== 0 && row.month !== month))) {
    ElMessage.warning('所选凭证与当前企业或期间不一致，请重新查询并勾选')
    return
  }

  const controller = new AbortController()
  const generation = tenantQueryContext.generation
  const pageRequest = pageLoadSequence
  const isCurrent = () => voucherPageActive && canExportVouchers.value && !loading.value
    && generation === tenantQueryContext.generation && year === filters.year && month === filters.month
    && pageRequest === pageLoadSequence && voucherIds.length === selectedVoucherIds.value.length
    && voucherIds.every((id, index) => id === selectedVoucherIds.value[index])
    && tenant === storage.getItem('fms_tenant') && loginInstance === storage.getItem('fms_login_instance')
    && authSource === storage.getItem('fms_auth_source') && Boolean(storage.getItem('fms_token'))
  const signature = JSON.stringify([loginInstance, authSource, tenant, year, month, format, voucherIds])
  voucherExportController = controller
  exportingFormat.value = format
  try {
    const requestKey = voucherExportRequests.get(signature) ?? crypto.randomUUID()
    voucherExportRequests.set(signature, requestKey)
    const receipt = await createVoucherExport({ tenantCode: tenant, year, month: month || undefined, format, voucherIds,
      requestKey }, controller.signal)
    if (controller.signal.aborted || !isCurrent()) return
    if (Date.parse(receipt.expiresAt) <= Date.now()) {
      expireVoucherExport(signature)
      return
    }
    // 下载要求先让用户选择保存位置，建议名沿正式文件命名约定。
    const period = month ? String(month).padStart(2, '0') : '-all'
    const fileName = `vouchers-${tenant}-${year}${period}.${format === 'excel' ? 'xlsx' : 'csv'}`
    preparedVoucherExport.value = { signature, receipt, format, fileName, isCurrent }
  } catch (error) {
    if (controller.signal.aborted || !isCurrent()) return
    if (isAxiosError(error) && error.response?.status === 410) expireVoucherExport(signature)
    else ElMessage.error(getApiErrorMessage(error, '导出生成结果尚未确认，请保持原条件重试'))
  } finally {
    if (voucherExportController === controller) {
      voucherExportController = undefined
      exportingFormat.value = ''
    }
  }
}

async function saveVoucherExport() {
  const prepared = preparedVoucherExport.value
  if (!prepared || voucherExportController) return
  const { receipt, signature, format } = prepared
  if (!prepared.isCurrent()) {
    cancelVoucherExport()
    ElMessage.warning('当前会话或所选凭证已变化，请重新勾选后导出')
    return
  }
  if (Date.parse(receipt.expiresAt) <= Date.now()) {
    expireVoucherExport(signature)
    return
  }
  const controller = new AbortController()
  const isCurrent = () => !controller.signal.aborted && prepared.isCurrent()
  voucherExportController = controller
  exportingFormat.value = format
  try {
    const fileName = await downloadFile({
      fileName: prepared.fileName,
      signal: controller.signal,
      async loadBlob() {
        if (!isCurrent()) throw new DOMException('当前会话或所选凭证已变化', 'AbortError')
        const blob = await downloadVoucherExport(receipt.exportId, format, prepared.fileName, controller.signal)
        if (!isCurrent()) throw new DOMException('当前会话或所选凭证已变化', 'AbortError')
        return blob
      }
    })
    if (isCurrent()) {
      voucherExportRequests.delete(signature)
      preparedVoucherExport.value = null
      ElMessage.success(canChooseVoucherExportLocation ? `文件已保存：${fileName}` : `已开始下载：${fileName}，请查看浏览器默认下载目录。`)
    }
  } catch (error) {
    if (!isCurrent() || (error instanceof DOMException && error.name === 'AbortError')) return
    if (isAxiosError(error) && error.response?.status === 410) expireVoucherExport(signature)
    else ElMessage.error(getApiErrorMessage(error, '下载或保存失败，请确认当前导出权限及保存位置后重试'))
  } finally {
    if (voucherExportController === controller) {
      voucherExportController = undefined
      exportingFormat.value = ''
    }
  }
}

function expireVoucherExport(signature: string) {
  voucherExportRequests.delete(signature)
  cancelVoucherExport()
  ElMessage.warning('导出文件已过期，请重新生成')
}

function cancelVoucherExport() {
  voucherExportController?.abort()
  voucherExportController = undefined
  exportingFormat.value = ''
  preparedVoucherExport.value = null
}

function normalizeFileFormat(command: string | number | object): 'csv' | 'excel' | null {
  if (command === 'csv' || command === 'excel') return command
  return null
}

function todayString() {
  const parts = businessDateFormat.formatToParts(new Date())
  return ['year', 'month', 'day'].map(type => parts.find(part => part.type === type)?.value).join('-')
}

function isUnavailableVoucherDate(date: Date) {
  const year = date.getFullYear()
  if (year < firstStoredVoucherYear || year > lastVoucherYear) return true
  const edit = voucherEditSession.value
  if (edit && year !== edit.originalYear) return true
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}` > todayString()
}

function countByStatus(status: VoucherRecord['status']) {
  if (voucherPage.value) return voucherPage.value.statusTotals[status] ?? 0
  return vouchers.value.filter((item) => item.status === status).length
}

function displayVoucherStatus(status: VoucherRecord['status']) {
  return status === '已审核' ? '已复核' : status
}

function voucherStatusType(status: VoucherRecord['status']) {
  if (status === '已记账') return 'success'
  if (status === '待复核') return 'warning'
  if (status === '已审核') return 'primary'
  if (status === '已作废') return 'danger'
  return 'info'
}

function displaySourceVersion(value: unknown) {
  return value === '***' ? '***' : typeof value === 'number' ? `V${value}` : '-'
}

function formatMoney(value: unknown, exactAmount?: string) {
  if (value === '***') return '***'
  if (typeof value !== 'number' || !Number.isFinite(value)) return '-'
  const units = typeof exactAmount === 'string' ? combinationUnits(exactAmount) : null
  // 先按原值舍入到分，避免大额分录在二进制浮点转换时越过半分界线。
  return moneyFormatter.format(units === null ? value : Number(formatDraftTotal(units)))
}

function formatVoucherOperationTime(value: string) {
  if (!value) return '-'
  const time = new Date(value)
  return Number.isNaN(time.getTime()) ? '-' : time.toLocaleString('zh-CN', {
    timeZone: 'Asia/Shanghai', hourCycle: 'h23',
  })
}

function periodFromDate(dateText: string) {
  const [year, month] = dateText.split('-').map((part) => Number(part))
  return { year, month }
}

function formatAuxiliaries(items: Array<{ dimName: string; valueName: string }>) {
  return items.map((item) => `${item.dimName}:${item.valueName}`).join('；')
}
</script>

<style scoped>
.voucher-operation-history {
  margin-top: 16px;
}

.voucher-combination-summary {
  margin: 0;
  padding-inline-start: 1rem;
}

.aux-entry-fields {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 220px;
}

.aux-select {
  width: 100%;
}

.aux-rule-source {
  display: block;
  width: 100%;
  color: var(--el-text-color-secondary);
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.keyword-input {
  width: 220px;
}

.year-input {
  width: 120px;
}

.filter-select,
.status-select {
  width: 112px;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(120px, 1fr));
  gap: 12px;
}

.summary-item {
  min-height: 76px;
  padding: 14px 16px;
  background: #ffffff;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
}

.summary-item span {
  display: block;
  color: #6b7280;
  font-size: 13px;
}

.summary-item strong {
  display: block;
  margin-top: 8px;
  font-size: 24px;
  line-height: 1;
}

.entry-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-top: 16px;
  padding-top: 12px;
  border-top: 1px solid #e5e7eb;
}

.entry-totals {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 16px;
  margin-top: 10px;
}

.entry-exact-totals {
  margin-top: 4px;
}

.money-input {
  width: 120px;
}

.voucher-head-row {
  display: grid;
  grid-template-columns: minmax(260px, 340px) 190px;
  gap: 20px;
  align-items: start;
}

.voucher-date-hint {
  flex-basis: 100%;
  color: var(--el-text-color-secondary);
  line-height: 1.4;
}

.voucher-source-row {
  display: grid;
  grid-template-columns: minmax(240px, 320px) minmax(300px, 1fr);
  gap: 20px;
}

.voucher-type-select {
  width: 120px;
}

.attachment-count-input {
  width: 120px;
}

.print-form {
  margin-bottom: 12px;
}

.print-preview {
  display: grid;
  gap: 14px;
  max-height: 62vh;
  overflow: auto;
}

.print-preview-page {
  min-width: 0;
  margin: 0;
  border: 1px solid #e5e7eb;
}

.print-preview-page img {
  display: block;
  max-width: 100%;
  height: auto;
  margin-inline: auto;
}

.print-preview-page figcaption {
  padding: 6px;
  text-align: center;
}

@media (max-width: 900px) {
  .summary-grid {
    grid-template-columns: repeat(2, minmax(120px, 1fr));
  }
}
</style>
