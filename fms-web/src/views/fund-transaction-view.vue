<template>
  <section class="page-stack fund-transaction-page">
    <div class="page-header">
      <div>
        <h2>资金流水</h2>
        <p>先匹配唯一会计来源，再决定关联已有凭证或生成草稿；银行流水、回单等仅作为对账证据，不重复制证。</p>
      </div>
      <div class="header-actions">
        <el-dropdown v-if="canImport" trigger="click" @command="handleImportCommand">
          <el-button>导入</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="import">导入流水</el-dropdown-item>
              <el-dropdown-item command="xlsx">Excel 模板</el-dropdown-item>
              <el-dropdown-item command="csv">CSV 模板</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button v-if="canViewRule" @click="openRules">制证规则</el-button>
        <el-dropdown v-if="canExport" trigger="click" @command="exportTransactions">
          <el-button>导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="xlsx">导出 Excel</el-dropdown-item>
              <el-dropdown-item command="csv">导出 CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button v-if="canManage" type="primary" @click="openCreate">新增流水</el-button>
      </div>
    </div>

    <el-form class="filter-bar" inline>
      <el-form-item label="年度">
        <el-select v-model="filters.year" class="filter-select">
          <el-option v-for="year in yearOptions" :key="year" :label="`${year}年`" :value="year" />
        </el-select>
      </el-form-item>
      <el-form-item label="起始期间">
        <el-select v-model="filters.startMonth" clearable placeholder="1月" class="filter-select">
          <el-option v-for="period in periods" :key="period.id" :label="`${period.month}月`" :value="period.month" />
        </el-select>
      </el-form-item>
      <el-form-item label="结束期间">
        <el-select v-model="filters.endMonth" clearable placeholder="12月" class="filter-select">
          <el-option v-for="period in periods" :key="period.id" :label="`${period.month}月`" :value="period.month" />
        </el-select>
      </el-form-item>
      <el-form-item label="资金账户">
        <el-select v-model="filters.accountCode" clearable placeholder="全部" class="form-control">
          <el-option v-for="account in enabledAccounts" :key="account.accountCode" :label="account.accountName" :value="account.accountCode" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词">
        <el-input v-model.trim="filters.keyword" clearable placeholder="摘要、对方或流水号" />
      </el-form-item>
      <el-button @click="showAdvancedFilters = !showAdvancedFilters">{{ showAdvancedFilters ? '收起筛选' : '更多筛选' }}</el-button>
      <el-button @click="resetFilters">重置</el-button>
      <el-button type="primary" @click="loadTransactions">查询</el-button>
      <template v-if="showAdvancedFilters">
      <el-form-item label="收支方向">
        <el-select v-model="filters.direction" clearable placeholder="全部" class="filter-select">
          <el-option label="收入" value="收入" />
          <el-option label="支出" value="支出" />
        </el-select>
      </el-form-item>
      <el-form-item label="结算方式">
        <el-select v-model="filters.settlementMethodCode" clearable placeholder="全部" class="filter-select">
          <el-option v-for="method in enabledMethods" :key="method.methodCode" :label="method.methodName" :value="method.methodCode" />
        </el-select>
      </el-form-item>
      <el-form-item label="最小金额">
        <el-input v-model.trim="filters.minAmount" inputmode="decimal" placeholder="不限" />
      </el-form-item>
      <el-form-item label="最大金额">
        <el-input v-model.trim="filters.maxAmount" inputmode="decimal" placeholder="不限" />
      </el-form-item>
      <el-form-item label="来源">
        <el-select v-model="filters.source" clearable placeholder="全部" class="filter-select">
          <el-option v-for="source in sourceOptions" :key="source" :label="source" :value="source" />
        </el-select>
      </el-form-item>
      <el-form-item label="凭证状态">
        <el-select v-model="filters.voucherStatus" clearable placeholder="全部" class="filter-select">
          <el-option v-for="status in voucherStatusOptions" :key="status" :label="status" :value="status" />
        </el-select>
      </el-form-item>
      <el-form-item label="对账状态">
        <el-select v-model="filters.reconciliationStatus" clearable placeholder="全部" class="filter-select">
          <el-option v-for="status in reconciliationStatusOptions" :key="status" :label="status" :value="status" />
        </el-select>
      </el-form-item>
      </template>
    </el-form>

    <el-tabs v-model="activeActionGroup" class="action-group-tabs" @tab-change="selectedRows = []">
      <el-tab-pane label="全部" name="全部" />
      <el-tab-pane v-for="group in actionGroups" :key="group" :name="group" :label="`${group}（${actionGroupCount(group)}）`" />
    </el-tabs>

    <div v-if="selectedRows.length" class="context-batch-bar">
      <span>已选择 {{ selectedRows.length }} 笔</span>
      <el-button v-if="canLinkVoucher && canBatchConfirmLink" @click="batchConfirmLinks">批量确认关联</el-button>
      <el-button v-if="canGenerateVoucher && canBatchGenerate" type="primary" @click="openBatchVoucherPreview">批量生成草稿</el-button>
      <el-button v-if="canManage && canBatchIgnore" @click="batchIgnore">批量忽略</el-button>
    </div>

    <el-table v-loading="loading" :data="displayedTransactions" border empty-text="暂无资金流水" @selection-change="handleSelectionChange">
      <el-table-column v-if="canGenerateVoucher || canLinkVoucher" type="selection" width="48" :selectable="isVoucherSelectable" />
      <el-table-column label="流水信息" min-width="230">
        <template #default="{ row }"><strong>{{ row.transactionNo }}</strong><br />{{ row.transactionDate }} · {{ row.summary }}<br /><span class="muted-text">{{ row.counterparty || '-' }}</span></template>
      </el-table-column>
      <el-table-column label="账户与方向" min-width="190">
        <template #default="{ row }">{{ accountText(row) }}<br />{{ row.businessType }} · {{ row.settlementMethodName }}</template>
      </el-table-column>
      <el-table-column label="金额" width="130" align="right"><template #default="{ row }">{{ money(row.incomeAmount || row.expenseAmount) }}</template></el-table-column>
      <el-table-column label="推荐处理" min-width="210">
        <template #default="{ row }"><el-tag :type="actionTagType(recommendationFor(row).actionGroup)">{{ recommendationFor(row).recommendedAction }}</el-tag><br /><span class="muted-text">{{ recommendationFor(row).blockerReason || recommendationFor(row).matchBasis || '-' }}</span></template>
      </el-table-column>
      <el-table-column label="会计来源" min-width="150"><template #default="{ row }">{{ recommendationFor(row).accountingSource }}<br /><span class="muted-text">{{ recommendationFor(row).evidenceSummary }}</span></template></el-table-column>
      <el-table-column label="凭证/对账" min-width="145">
        <template #default="{ row }">
          {{ recommendationFor(row).voucherStatus }} · {{ recommendationFor(row).reconciliationStatus }}<br />
          <el-button v-if="row.voucherGenerated" link type="primary" @click="openLinkedVoucher(row)">{{ row.voucherNo }}</el-button><span v-else>未生成</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" @click="showDetail(row)">详情</el-button>
            <el-button v-if="canManage && !row.voucherGenerated" size="small" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="canEditLinked && row.voucherGenerated" size="small" @click="openEdit(row)">编辑并同步</el-button>
            <el-button v-if="canGenerateVoucher && ['可自动处理', '待生成草稿', '资料不全/异常'].includes(recommendationFor(row).actionGroup) && !row.voucherGenerated" size="small" type="primary" @click="openVoucherPreview(row)">生成草稿</el-button>
            <el-button v-if="canLinkVoucher && recommendationFor(row).actionGroup === '待确认关联'" size="small" @click="openVoucherCandidates(row)">确认关联</el-button>
            <el-button v-if="canManage && !row.voucherGenerated" size="small" type="danger" @click="removeTransaction(row)">删除</el-button>
            <el-button v-if="row.voucherGenerated" size="small" @click="openLinkedVoucher(row)">关联凭证</el-button>
            <el-button v-if="canLinkVoucher && row.status === '已关联已有凭证'" size="small" type="danger" plain @click="unlinkExistingVoucher(row)">解除关联</el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="dialogVisible" :title="editingNo ? '编辑流水' : '新增流水'" width="780px">
      <el-form :model="form" label-width="110px">
        <div class="form-grid two-columns">
          <el-form-item label="日期" required>
            <el-date-picker v-model="form.transactionDate" type="date" value-format="YYYY-MM-DD" placeholder="请选择交易日期" />
          </el-form-item>
          <el-form-item label="业务类型" required>
            <el-radio-group v-model="form.businessType" @change="resetBusinessFields">
              <el-radio-button value="收款">收款</el-radio-button>
              <el-radio-button value="付款">付款</el-radio-button>
              <el-radio-button value="内部转账">内部转账</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <template v-if="form.businessType !== '内部转账'">
            <el-form-item label="资金账户" required>
              <el-select v-model="form.accountCode" filterable placeholder="请选择启用账户">
                <el-option v-for="account in enabledAccounts" :key="account.accountCode" :label="account.accountName" :value="account.accountCode" />
              </el-select>
            </el-form-item>
            <el-form-item label="结算方式" required>
              <el-select v-model="form.settlementMethodCode" placeholder="请选择结算方式">
                <el-option v-for="method in enabledMethods" :key="method.methodCode" :label="method.methodName" :value="method.methodCode" />
              </el-select>
            </el-form-item>
          </template>
          <template v-else>
            <el-form-item label="转出账户" required>
              <el-select v-model="form.fromAccountCode" filterable placeholder="请选择转出账户">
                <el-option v-for="account in enabledAccounts" :key="account.accountCode" :label="account.accountName" :value="account.accountCode" />
              </el-select>
            </el-form-item>
            <el-form-item label="转入账户" required>
              <el-select v-model="form.toAccountCode" filterable placeholder="请选择转入账户">
                <el-option v-for="account in enabledAccounts" :key="account.accountCode" :label="account.accountName" :value="account.accountCode" />
              </el-select>
            </el-form-item>
          </template>
          <el-form-item label="金额" required>
            <el-input v-model.trim="amountText" inputmode="decimal" placeholder="请输入金额" />
          </el-form-item>
          <el-form-item label="结算号"><el-input v-model.trim="form.settlementNo" placeholder="支票号或汇票号等" /></el-form-item>
          <el-form-item label="摘要" required><el-input v-model.trim="form.summary" placeholder="请输入摘要" /></el-form-item>
          <el-form-item v-if="form.businessType !== '内部转账'" label="对方"><el-input v-model.trim="form.counterparty" placeholder="交易对方名称" /></el-form-item>
          <el-form-item label="备注" class="full-row"><el-input v-model.trim="form.remark" type="textarea" :rows="2" /></el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="importDialogVisible" title="导入资金流水" width="760px">
      <el-alert
        title="支持上传 CSV 文件，也可以直接粘贴 CSV 内容。空行会自动跳过；导入成功后会刷新列表。"
        type="info"
        show-icon
        :closable="false"
      />
      <div class="import-actions">
        <input ref="fileInput" type="file" accept=".csv,text/csv" @change="readImportFile" />
      </div>
      <el-input
        v-model="importCsvText"
        type="textarea"
        :rows="8"
        placeholder="字段示例：业务类型,日期,资金账户,转出账户,转入账户,结算方式,金额,结算号,摘要,对方,备注&#10;收款,2026-06-12,BANK001,,,银行转账,500.00,JS001,收到客户货款,客户A,"
      />
      <template #footer>
        <el-button @click="importDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="importing" @click="runImport">导入</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="voucherDialogVisible" title="生成凭证预览" width="820px">
      <el-form label-width="110px">
        <el-form-item v-if="postingRow && postingRow.businessType !== '内部转账'" label="对方科目" required>
          <el-select-v2
            v-model="postingForm.counterpartSubjectCode"
            :options="subjectSelectOptions"
            filterable
            placeholder="请选择启用末级科目"
            class="form-control"
            @change="loadVoucherPreview"
          />
        </el-form-item>
      </el-form>
      <el-descriptions v-if="voucherPreview" border :column="2">
        <el-descriptions-item label="流水编号">{{ voucherPreview.transactionNo }}</el-descriptions-item>
        <el-descriptions-item label="业务类型">{{ voucherPreview.businessType }}</el-descriptions-item>
        <el-descriptions-item label="凭证日期">{{ voucherPreview.voucherDate }}</el-descriptions-item>
        <el-descriptions-item label="模板">{{ voucherPreview.templateName }}</el-descriptions-item>
      </el-descriptions>
      <el-table v-if="voucherPreview" class="preview-table" :data="voucherPreview.entries" border>
        <el-table-column prop="subjectCode" label="科目编码" width="120" />
        <el-table-column prop="subjectName" label="科目名称" min-width="160" />
        <el-table-column prop="summary" label="摘要" min-width="180" />
        <el-table-column label="借方金额" width="120"><template #default="{ row }">{{ money(row.debitAmount) }}</template></el-table-column>
        <el-table-column label="贷方金额" width="120"><template #default="{ row }">{{ money(row.creditAmount) }}</template></el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="voucherDialogVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!voucherPreview" :loading="postingSaving" @click="confirmVoucher">确认生成</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="batchVoucherDialogVisible" title="批量生成草稿" width="980px">
      <el-alert type="info" :closable="false" show-icon title="每笔资金流水独立生成一张草稿凭证。请先补齐各笔收付款的对方科目并集中预览，全部校验通过后再确认生成。" />
      <el-table :data="batchRows" border class="batch-voucher-table">
        <el-table-column prop="transactionNo" label="流水编号" width="150" />
        <el-table-column prop="businessType" label="业务类型" width="90" />
        <el-table-column prop="summary" label="摘要" min-width="150" />
        <el-table-column label="金额" width="110" align="right"><template #default="{ row }">{{ money(row.amount) }}</template></el-table-column>
        <el-table-column label="对方科目" min-width="230">
          <template #default="{ row }">
            <span v-if="row.businessType === '内部转账'">由转入、转出账户自动确定</span>
            <el-select v-else v-model="batchSubjectCodes[row.transactionNo]" filterable placeholder="请选择启用末级科目" @change="clearBatchPreview(row.transactionNo)">
              <el-option v-for="subject in leafSubjects" :key="subject.subjectCode" :label="`${subject.subjectCode} ${subject.subjectName}`" :value="subject.subjectCode" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="预览结果" min-width="180">
          <template #default="{ row }">
            <el-tag v-if="batchPreviews[row.transactionNo]" type="success">{{ batchPreviews[row.transactionNo].entries.length }} 条分录，校验通过</el-tag>
            <el-tag v-else-if="batchErrors[row.transactionNo]" type="danger">{{ batchErrors[row.transactionNo] }}</el-tag>
            <span v-else>待预览</span>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="batchVoucherDialogVisible = false">取消</el-button>
        <el-button :loading="batchPreviewing" @click="loadBatchVoucherPreviews">集中预览</el-button>
        <el-button type="primary" :disabled="!batchReady" :loading="batchPosting" @click="confirmBatchVouchers">确认批量生成草稿</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="linkedVoucherDialogVisible" title="资金流水与关联凭证" width="720px">
      <el-descriptions v-if="linkedVoucherRow && linkedVoucherStatus" :column="2" border>
        <el-descriptions-item label="流水编号">{{ linkedVoucherRow.transactionNo }}</el-descriptions-item>
        <el-descriptions-item label="业务类型">{{ linkedVoucherRow.businessType }}</el-descriptions-item>
        <el-descriptions-item label="关联凭证">{{ linkedVoucherStatus.voucherNo }}</el-descriptions-item>
        <el-descriptions-item label="凭证状态">{{ linkedVoucherStatus.voucherStatus }}</el-descriptions-item>
        <el-descriptions-item label="联动状态">{{ linkedVoucherStatus.postingStatus === 'DIFFERENT' ? '存在差异，待确认同步' : '流水与凭证一致' }}</el-descriptions-item>
      </el-descriptions>
      <el-alert v-if="linkedVoucherStatus?.voucherStatus === '已记账'" type="warning" :closable="false" show-icon title="已记账凭证不得由资金模块直接改写；请先进入凭证管理执行反记账、退回或红字冲销。" />
      <el-alert v-else type="info" :closable="false" show-icon title="关联草稿未被手工修改时更新原凭证；存在差异时必须确认覆盖，已复核凭证需同时具备退回权限。" />
      <template #footer>
        <el-button @click="linkedVoucherDialogVisible = false">关闭</el-button>
        <el-button @click="goLinkedVoucher">去凭证处理</el-button>
        <el-button v-if="canSynchronizeVoucher && linkedVoucherStatus && ['草稿', '已审核'].includes(linkedVoucherStatus.voucherStatus)" type="primary" :loading="linkedVoucherSyncing" @click="syncLinkedVoucher">确认同步原凭证</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="candidateDialogVisible" title="关联已有凭证" width="820px">
      <el-alert type="warning" :closable="false" show-icon title="系统只提供金额和日期候选，不会自动绑定。请核对业务实质后由有权限用户确认。" />
      <el-table v-loading="candidateLoading" :data="voucherCandidates" border empty-text="没有符合金额和日期条件的未关联凭证" class="candidate-table">
        <el-table-column prop="voucherNo" label="凭证编号" width="160" />
        <el-table-column prop="voucherDate" label="日期" width="110" />
        <el-table-column prop="summary" label="摘要" min-width="180" />
        <el-table-column label="金额" width="110" align="right"><template #default="{ row }">{{ money(row.amount) }}</template></el-table-column>
        <el-table-column label="匹配依据" min-width="180"><template #default="{ row }">{{ row.matchReasons.join('、') }}</template></el-table-column>
        <el-table-column label="操作" width="90"><template #default="{ row }"><el-button type="primary" size="small" @click="confirmCandidateLink(row)">确认关联</el-button></template></el-table-column>
      </el-table>
      <template #footer><el-button @click="candidateDialogVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="ruleDialogVisible" title="资金制证规则" width="980px">
      <el-alert type="info" :closable="false" show-icon title="唯一启用规则可在次月 1 日自动生成上月草稿；相同优先级多规则命中会进入异常，不会猜测科目。" />
      <el-table :data="voucherRules" border class="rule-table" empty-text="暂无制证规则">
        <el-table-column prop="ruleName" label="规则名称" min-width="150" />
        <el-table-column prop="version" label="版本" width="70" />
        <el-table-column prop="direction" label="方向" width="80" />
        <el-table-column prop="summaryKeyword" label="摘要关键词" min-width="130" />
        <el-table-column prop="counterpartSubjectCode" label="对方科目" width="120" />
        <el-table-column prop="priority" label="优先级" width="80" />
        <el-table-column label="状态" width="120"><template #default="{ row }">{{ row.enabled ? (row.automatic ? '启用·自动' : '启用·手工') : '停用' }}</template></el-table-column>
        <el-table-column v-if="canManageRule" label="操作" width="110"><template #default="{ row }"><el-button size="small" @click="copyRuleVersion(row)">基于此版本修改</el-button></template></el-table-column>
      </el-table>
      <el-form v-if="canManageRule" :model="ruleForm" label-width="100px" class="rule-form">
        <div class="form-grid three-columns">
          <el-form-item label="规则名称" required><el-input v-model.trim="ruleForm.ruleName" /></el-form-item>
          <el-form-item label="收支方向" required><el-select v-model="ruleForm.direction"><el-option label="收入" value="收入" /><el-option label="支出" value="支出" /><el-option label="内部转账" value="内部转账" /></el-select></el-form-item>
          <el-form-item label="资金账户"><el-select v-model="ruleForm.accountCode" clearable><el-option v-for="account in enabledAccounts" :key="account.accountCode" :label="account.accountName" :value="account.accountCode" /></el-select></el-form-item>
          <el-form-item label="结算方式"><el-select v-model="ruleForm.settlementMethodCode" clearable><el-option v-for="method in enabledMethods" :key="method.methodCode" :label="method.methodName" :value="method.methodCode" /></el-select></el-form-item>
          <el-form-item label="摘要关键词"><el-input v-model.trim="ruleForm.summaryKeyword" /></el-form-item>
          <el-form-item label="对方关键词"><el-input v-model.trim="ruleForm.counterpartyKeyword" /></el-form-item>
          <el-form-item label="最小金额"><el-input-number v-model="ruleForm.minAmount" :min="0" :precision="2" /></el-form-item>
          <el-form-item label="最大金额"><el-input-number v-model="ruleForm.maxAmount" :min="0" :precision="2" /></el-form-item>
          <el-form-item label="对方科目" required><el-select v-model="ruleForm.counterpartSubjectCode" filterable><el-option v-for="subject in leafSubjects" :key="subject.subjectCode" :label="`${subject.subjectCode} ${subject.subjectName}`" :value="subject.subjectCode" /></el-select></el-form-item>
          <el-form-item label="生效起始" required><el-input v-model.trim="ruleForm.effectiveStart" placeholder="2026-01" /></el-form-item>
          <el-form-item label="生效结束" required><el-input v-model.trim="ruleForm.effectiveEnd" placeholder="2026-12" /></el-form-item>
          <el-form-item label="优先级"><el-input-number v-model="ruleForm.priority" :min="1" /></el-form-item>
          <el-form-item label="启用"><el-switch v-model="ruleForm.enabled" /></el-form-item>
          <el-form-item label="次月自动"><el-switch v-model="ruleForm.automatic" /></el-form-item>
        </div>
      </el-form>
      <el-alert type="info" :closable="false" show-icon title="自动执行结果、失败原因和操作主体统一进入审计日志；本页面只维护规则版本和启用状态。" />
      <template #footer><el-button @click="ruleDialogVisible = false">关闭</el-button><el-button v-if="canManageRule" type="primary" :loading="ruleSaving" @click="submitRule">保存为新版本</el-button></template>
    </el-dialog>

  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  confirmFundTransactionVoucher,
  createFundTransaction,
  deleteFundTransaction,
  exportFundTransactions,
  getApiErrorMessage,
  getFundTransactionVoucherStatus,
  linkFundTransactionVoucher,
  unlinkFundTransactionVoucher,
  listAccountingPeriods,
  listAccountingSubjects,
  listFundAccounts,
  listFundTransactions,
  listFundTransactionVoucherCandidates,
  listFundVoucherRecommendations,
  ignoreFundTransactionVoucher,
  listFundVoucherRules,
  listSettlementMethods,
  importFundTransactions,
  previewFundTransactionVoucher,
  saveFundVoucherRule,
  synchronizeFundTransactionVoucher,
  type AccountingSubject,
  updateFundTransaction,
  updateLinkedFundTransaction,
  type AccountingPeriod,
  type FundAccountRecord,
  type FundTransactionPayload,
  type FundTransactionRecord,
  type FundVoucherPostingStatus,
  type FundVoucherCandidate,
  type FundVoucherRule,
  type FundVoucherRulePayload,
  type FundVoucherRecommendation,
  type FundVoucherPreview,
  type SettlementMethodRecord
} from '../api/p1'
import { downloadFile } from '../utils/download'
import { hasStoredPermission } from '../utils/stored-permission'

const tenantCode = () => window.localStorage.getItem('fms_tenant') || ''
const canManage = hasStoredPermission('fund_flow:manage')
const canGenerateVoucher = hasStoredPermission('fund_flow:voucher') && hasStoredPermission('voucher:create')
const canSynchronizeVoucher = hasStoredPermission('fund_flow:voucher') && hasStoredPermission('voucher:edit')
const canLinkVoucher = hasStoredPermission('fund_flow:voucher_link') && hasStoredPermission('voucher:view')
const canViewRule = hasStoredPermission('fund_voucher_rule:view')
const canManageRule = hasStoredPermission('fund_voucher_rule:manage')
const canEditLinked = canManage && canSynchronizeVoucher && hasStoredPermission('voucher:review')
const canImport = hasStoredPermission('fund:import')
const canExport = hasStoredPermission('fund:export')
const currentYear = new Date().getFullYear()
const yearOptions = Array.from({ length: 4 }, (_, index) => currentYear - index)
const periods = ref<AccountingPeriod[]>([])
const accounts = ref<FundAccountRecord[]>([])
const methods = ref<SettlementMethodRecord[]>([])
const transactions = ref<FundTransactionRecord[]>([])
const loading = ref(false)
const saving = ref(false)
const importing = ref(false)
const postingSaving = ref(false)
const batchPreviewing = ref(false)
const batchPosting = ref(false)
const dialogVisible = ref(false)
const importDialogVisible = ref(false)
const voucherDialogVisible = ref(false)
const batchVoucherDialogVisible = ref(false)
const linkedVoucherDialogVisible = ref(false)
const linkedVoucherSyncing = ref(false)
const candidateDialogVisible = ref(false)
const candidateLoading = ref(false)
const candidateRow = ref<FundTransactionRecord | null>(null)
const voucherCandidates = ref<FundVoucherCandidate[]>([])
const ruleDialogVisible = ref(false)
const ruleSaving = ref(false)
const voucherRules = ref<FundVoucherRule[]>([])
const voucherRecommendations = ref<FundVoucherRecommendation[]>([])
const activeActionGroup = ref('全部')
const showAdvancedFilters = ref(false)
const editingNo = ref('')
const editingLinked = ref(false)
const amountText = ref('')
const importCsvText = ref('')
const fileInput = ref<HTMLInputElement>()
const subjects = ref<AccountingSubject[]>([])
const postingRow = ref<FundTransactionRecord | null>(null)
const voucherPreview = ref<FundVoucherPreview | null>(null)
const selectedRows = ref<FundTransactionRecord[]>([])
const linkedVoucherRow = ref<FundTransactionRecord | null>(null)
const linkedVoucherStatus = ref<FundVoucherPostingStatus | null>(null)
const batchRows = ref<FundTransactionRecord[]>([])
const batchSubjectCodes = reactive<Record<string, string>>({})
const batchPreviews = reactive<Record<string, FundVoucherPreview>>({})
const batchErrors = reactive<Record<string, string>>({})
const postingForm = reactive({ tenantCode: '', counterpartSubjectCode: '' })
const ruleForm = reactive<FundVoucherRulePayload>({
  tenantCode: '', ruleName: '', accountCode: '', direction: '收入', settlementMethodCode: '',
  counterpartyKeyword: '', summaryKeyword: '', minAmount: 0, maxAmount: undefined,
  effectiveStart: `${currentYear}-01`, effectiveEnd: `${currentYear}-12`, priority: 10,
  counterpartSubjectCode: '', enabled: true, automatic: false
})
const filters = reactive({
  year: currentYear,
  startMonth: '' as number | '', endMonth: '' as number | '',
  minAmount: '', maxAmount: '',
  accountCode: '', direction: '', settlementMethodCode: '', keyword: '',
  source: '', voucherStatus: '', reconciliationStatus: ''
})
const form = reactive<FundTransactionPayload>({
  tenantCode: '', year: currentYear, month: new Date().getMonth() + 1, transactionDate: new Date().toISOString().slice(0, 10),
  businessType: '收款', accountCode: '', fromAccountCode: '', toAccountCode: '', settlementMethodCode: '', amount: 0,
  settlementNo: '', summary: '', counterparty: '', supplierValueCode: '', remark: ''
})

const enabledAccounts = computed(() => accounts.value.filter(item => item.enabled))
const enabledMethods = computed(() => methods.value.filter(item => item.enabled))
const leafSubjects = computed(() => subjects.value.filter(item => item.enabled && item.leaf))
const subjectSelectOptions = computed(() => leafSubjects.value.map(subject => ({
  label: `${subject.subjectCode} ${subject.subjectName}`,
  value: subject.subjectCode
})))
const batchReady = computed(() => batchRows.value.length > 0 && batchRows.value.every(row => Boolean(batchPreviews[row.transactionNo])))
const actionGroups = ['可自动处理', '待确认关联', '待生成草稿', '资料不全/异常', '已处理'] as const
const sourceOptions = computed(() => [...new Set(voucherRecommendations.value.map(item => item.accountingSource).filter(Boolean))])
const voucherStatusOptions = computed(() => [...new Set(voucherRecommendations.value.map(item => item.voucherStatus).filter(Boolean))])
const reconciliationStatusOptions = computed(() => [...new Set(voucherRecommendations.value.map(item => item.reconciliationStatus).filter(Boolean))])
const recommendationMap = computed(() => new Map(voucherRecommendations.value.map(item => [item.transactionNo, item])))
const displayedTransactions = computed(() => transactions.value.filter(row => {
  const recommendation = recommendationFor(row)
  return (activeActionGroup.value === '全部' || recommendation.actionGroup === activeActionGroup.value)
    && (!filters.source || recommendation.accountingSource === filters.source)
    && (!filters.voucherStatus || recommendation.voucherStatus === filters.voucherStatus)
    && (!filters.reconciliationStatus || recommendation.reconciliationStatus === filters.reconciliationStatus)
}))
const selectedRecommendations = computed(() => selectedRows.value.map(recommendationFor))
const canBatchConfirmLink = computed(() => selectedRows.value.length > 0 && selectedRecommendations.value.every(item => item.actionGroup === '待确认关联'))
const canBatchGenerate = computed(() => selectedRows.value.length > 0 && selectedRecommendations.value.every(item => ['可自动处理', '待生成草稿'].includes(item.actionGroup)))
const canBatchIgnore = computed(() => selectedRows.value.length > 0 && selectedRecommendations.value.every(item => item.actionGroup !== '已处理'))

function fallbackRecommendation(row: FundTransactionRecord): FundVoucherRecommendation {
  return {
    transactionNo: row.transactionNo,
    actionGroup: row.voucherGenerated ? '已处理' : '资料不全/异常',
    recommendedAction: row.voucherGenerated ? '查看凭证' : '等待系统分析',
    accountingSource: row.voucherGenerated ? '资金流水' : '待确定',
    matchBasis: '', blockerReason: row.voucherGenerated ? '' : '推荐动作尚未加载',
    voucherStatus: row.voucherGenerated ? row.status : '未制证', reconciliationStatus: '待对账',
    evidenceSummary: '推荐动作尚未加载', candidateCount: 0
  }
}
function recommendationFor(row: FundTransactionRecord) { return recommendationMap.value.get(row.transactionNo) || fallbackRecommendation(row) }
function isVoucherSelectable(row: FundTransactionRecord) { return recommendationFor(row).actionGroup !== '已处理' }
function handleSelectionChange(rows: FundTransactionRecord[]) { selectedRows.value = rows.filter(isVoucherSelectable) }
function actionGroupCount(group: string) { return transactions.value.filter(row => recommendationFor(row).actionGroup === group).length }
function actionTagType(group: string): 'success' | 'warning' | 'danger' | 'info' | 'primary' {
  if (group === '可自动处理') return 'success'
  if (group === '待确认关联' || group === '待生成草稿') return 'warning'
  if (group === '资料不全/异常') return 'danger'
  return 'info'
}
function clearBatchState() {
  Object.keys(batchSubjectCodes).forEach(key => delete batchSubjectCodes[key])
  Object.keys(batchPreviews).forEach(key => delete batchPreviews[key])
  Object.keys(batchErrors).forEach(key => delete batchErrors[key])
}
function clearBatchPreview(transactionNo: string) {
  delete batchPreviews[transactionNo]
  delete batchErrors[transactionNo]
}
async function openBatchVoucherPreview() {
  if (!selectedRows.value.length) {
    ElMessage.warning('请先选择需要生成凭证的资金流水')
    return
  }
  if (!leafSubjects.value.length) await loadSubjects()
  if (!leafSubjects.value.length) { ElMessage.error('当前年度没有可用的启用末级科目，请先检查科目版本'); return }
  clearBatchState()
  batchRows.value = [...selectedRows.value]
  batchVoucherDialogVisible.value = true
}

async function openLinkedVoucher(row: FundTransactionRecord) {
  linkedVoucherRow.value = row
  linkedVoucherDialogVisible.value = true
  try {
    linkedVoucherStatus.value = await getFundTransactionVoucherStatus(row.transactionNo, tenantCode())
  } catch (error) {
    linkedVoucherStatus.value = null
    ElMessage.error(getApiErrorMessage(error, '关联凭证加载失败'))
  }
}

async function openVoucherCandidates(row: FundTransactionRecord) {
  candidateRow.value = row
  candidateDialogVisible.value = true
  candidateLoading.value = true
  try { voucherCandidates.value = await listFundTransactionVoucherCandidates(row.transactionNo, tenantCode()) }
  catch (error) { voucherCandidates.value = []; ElMessage.error(getApiErrorMessage(error, '凭证候选加载失败')) }
  finally { candidateLoading.value = false }
}

async function confirmCandidateLink(candidate: FundVoucherCandidate) {
  if (!candidateRow.value) return
  const basis = candidate.matchReasons.join('、')
  await ElMessageBox.confirm(`确认将流水 ${candidateRow.value.transactionNo} 关联到凭证 ${candidate.voucherNo}？关联后不会生成新凭证。`, '确认关联', { type: 'warning' })
  try {
    await linkFundTransactionVoucher(candidateRow.value.transactionNo, tenantCode(), candidate.voucherId, basis)
    ElMessage.success('已关联已有凭证，没有重复生成凭证')
    candidateDialogVisible.value = false
    await loadTransactions()
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '关联已有凭证失败')) }
}

async function batchConfirmLinks() {
  if (!canBatchConfirmLink.value) { ElMessage.warning('请选择“待确认关联”中的流水'); return }
  const resolved: Array<{ row: FundTransactionRecord; candidate: FundVoucherCandidate }> = []
  const failures: string[] = []
  for (const row of selectedRows.value) {
    const candidates = await listFundTransactionVoucherCandidates(row.transactionNo, tenantCode())
    if (candidates.length !== 1) failures.push(`${row.transactionNo}：候选凭证 ${candidates.length} 个，需单笔选择`)
    else resolved.push({ row, candidate: candidates[0] })
  }
  if (failures.length) { ElMessage.error(failures.join('；')); return }
  await ElMessageBox.confirm(`确认将 ${resolved.length} 笔流水分别关联到唯一候选凭证？本操作不会新建凭证。`, '批量确认关联', { type: 'warning' })
  for (const item of resolved) {
    await linkFundTransactionVoucher(item.row.transactionNo, tenantCode(), item.candidate.voucherId, item.candidate.matchReasons.join('、'))
  }
  ElMessage.success(`已确认关联 ${resolved.length} 笔，没有重复生成凭证`)
  await loadTransactions()
}

async function batchIgnore() {
  if (!canBatchIgnore.value) { ElMessage.warning('请选择尚未处理的资金流水'); return }
  const { value } = await ElMessageBox.prompt(`确认忽略选中的 ${selectedRows.value.length} 笔流水？忽略后不会生成凭证，可在“已处理”中追溯。`, '批量忽略', {
    type: 'warning', inputPlaceholder: '请输入忽略原因', inputValidator: text => Boolean(text?.trim()) || '忽略原因不能为空'
  })
  for (const row of selectedRows.value) await ignoreFundTransactionVoucher(row.transactionNo, tenantCode(), value.trim())
  ElMessage.success(`已忽略 ${selectedRows.value.length} 笔流水`)
  await loadTransactions()
}

async function unlinkExistingVoucher(row: FundTransactionRecord) {
  try {
    const { value } = await ElMessageBox.prompt(
      `解除流水 ${row.transactionNo} 与凭证 ${row.voucherNo} 的关联？原凭证不会被删除或修改。`,
      '解除已有凭证关联',
      { inputPlaceholder: '请输入解除原因', inputValidator: text => Boolean(text?.trim()) || '解除原因不能为空', type: 'warning' }
    )
    await unlinkFundTransactionVoucher(row.transactionNo, tenantCode(), value.trim())
    ElMessage.success('已解除关联，原凭证保持不变')
    await loadTransactions()
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    ElMessage.error(getApiErrorMessage(error, '解除关联失败'))
  }
}

async function openRules() {
  ruleDialogVisible.value = true
  try {
    if (!leafSubjects.value.length) await loadSubjects()
    voucherRules.value = await listFundVoucherRules(tenantCode())
  }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '制证规则加载失败')) }
  Object.assign(ruleForm, { tenantCode: tenantCode(), ruleName: '', accountCode: '', direction: '收入',
    settlementMethodCode: '', counterpartyKeyword: '', summaryKeyword: '', minAmount: 0, maxAmount: undefined,
    effectiveStart: `${filters.year}-01`, effectiveEnd: `${filters.year}-12`, priority: 10,
    counterpartSubjectCode: '', enabled: true, automatic: false })
}

function copyRuleVersion(rule: FundVoucherRule) {
  Object.assign(ruleForm, {
    tenantCode: tenantCode(), ruleName: rule.ruleName, accountCode: rule.accountCode,
    direction: rule.direction, settlementMethodCode: rule.settlementMethodCode,
    counterpartyKeyword: rule.counterpartyKeyword, summaryKeyword: rule.summaryKeyword,
    minAmount: rule.minAmount, maxAmount: rule.maxAmount, effectiveStart: rule.effectiveStart,
    effectiveEnd: rule.effectiveEnd, priority: rule.priority,
    counterpartSubjectCode: rule.counterpartSubjectCode, enabled: rule.enabled, automatic: rule.automatic
  })
}

async function submitRule() {
  if (!ruleForm.ruleName || !ruleForm.counterpartSubjectCode || !/^\d{4}-(0[1-9]|1[0-2])$/.test(ruleForm.effectiveStart) || !/^\d{4}-(0[1-9]|1[0-2])$/.test(ruleForm.effectiveEnd)) {
    ElMessage.warning('请填写规则名称、对方科目和正确的生效期间'); return
  }
  ruleSaving.value = true
  try {
    await saveFundVoucherRule({ ...ruleForm, tenantCode: tenantCode() })
    ElMessage.success('制证规则已保存为新版本')
    voucherRules.value = await listFundVoucherRules(tenantCode())
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '制证规则保存失败')) }
  finally { ruleSaving.value = false }
}

function goLinkedVoucher() {
  if (!linkedVoucherStatus.value?.voucherId) return
  const [year, month] = linkedVoucherStatus.value.voucherDate.split('-')
  window.location.href = `/vouchers?year=${year}&month=${Number(month)}&voucherId=${linkedVoucherStatus.value.voucherId}`
}

async function syncLinkedVoucher() {
  if (!linkedVoucherRow.value || !linkedVoucherStatus.value) return
  try {
    await ElMessageBox.confirm('将按当前资金流水重新计算分录并更新原关联凭证，不会新建第二张凭证。存在手工修改时将以本次确认覆盖，是否继续？', '同步确认', { type: 'warning' })
    linkedVoucherSyncing.value = true
    linkedVoucherStatus.value = await synchronizeFundTransactionVoucher(linkedVoucherRow.value.transactionNo, tenantCode(), '', true)
    ElMessage.success('原关联凭证已同步更新')
    await loadTransactions()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '关联凭证同步失败'))
  } finally {
    linkedVoucherSyncing.value = false
  }
}

async function loadBatchVoucherPreviews() {
  batchPreviewing.value = true
  Object.keys(batchPreviews).forEach(key => delete batchPreviews[key])
  Object.keys(batchErrors).forEach(key => delete batchErrors[key])
  for (const row of batchRows.value) {
    const counterpartSubjectCode = row.businessType === '内部转账' ? '' : (batchSubjectCodes[row.transactionNo] || '')
    if (row.businessType !== '内部转账' && !counterpartSubjectCode) {
      batchErrors[row.transactionNo] = '请选择对方科目'
      continue
    }
    try {
      batchPreviews[row.transactionNo] = await previewFundTransactionVoucher(row.transactionNo, { tenantCode: tenantCode(), counterpartSubjectCode })
    } catch (error) {
      batchErrors[row.transactionNo] = getApiErrorMessage(error, '预览失败')
    }
  }
  batchPreviewing.value = false
}

async function confirmBatchVouchers() {
  if (!batchReady.value) return
  batchPosting.value = true
  let successCount = 0
  const failures: string[] = []
  for (const row of batchRows.value) {
    try {
      await confirmFundTransactionVoucher(row.transactionNo, {
        tenantCode: tenantCode(),
        counterpartSubjectCode: row.businessType === '内部转账' ? '' : batchSubjectCodes[row.transactionNo]
      })
      successCount += 1
    } catch (error) {
      failures.push(`${row.transactionNo}：${getApiErrorMessage(error, '生成失败')}`)
    }
  }
  batchPosting.value = false
  batchVoucherDialogVisible.value = false
  await loadTransactions()
  if (failures.length) ElMessage.error(`已生成 ${successCount} 张；失败 ${failures.length} 张：${failures.join('；')}`)
  else ElMessage.success(`已生成 ${successCount} 张草稿凭证`)
}

watch(() => filters.year, async () => {
  await loadPeriods()
  filters.startMonth = periods.value[0]?.month || ''
  filters.endMonth = periods.value.at(-1)?.month || ''
  await loadAccounts()
  await loadSubjects()
  await loadTransactions()
})

function money(value: number) { return Number(value || 0).toFixed(2) }
function accountText(row: FundTransactionRecord) {
  if (row.businessType === '内部转账') return `${row.fromAccountName} → ${row.toAccountName}`
  return row.accountName
}
function resetFilters() {
  Object.assign(filters, {
    startMonth: periods.value[0]?.month || '', endMonth: periods.value.at(-1)?.month || '',
    minAmount: '', maxAmount: '', accountCode: '', direction: '', settlementMethodCode: '', keyword: '',
    source: '', voucherStatus: '', reconciliationStatus: ''
  })
}
function resetBusinessFields() {
  Object.assign(form, { accountCode: '', fromAccountCode: '', toAccountCode: '', settlementMethodCode: '', counterparty: '', supplierValueCode: '' })
}
async function loadPeriods() {
  try {
    const result = await listAccountingPeriods({ tenantCode: tenantCode(), year: filters.year })
    periods.value = result.periods.filter(item => item.status !== '停用')
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '会计期间加载失败'))
  }
}
async function loadAccounts() {
  try { accounts.value = await listFundAccounts(tenantCode(), filters.year) }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '资金账户加载失败')) }
}
async function loadSubjects() {
  try {
    const result = await listAccountingSubjects(tenantCode(), filters.year)
    subjects.value = result.subjects
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '会计科目加载失败'))
  }
}
async function loadMethods() {
  try { methods.value = await listSettlementMethods(tenantCode()) }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '结算方式加载失败')) }
}
async function loadTransactions() {
  if (filters.startMonth && filters.endMonth && filters.startMonth > filters.endMonth) {
    ElMessage.warning('起始期间不能晚于结束期间')
    return
  }
  const minAmount = filters.minAmount === '' ? undefined : Number(filters.minAmount)
  const maxAmount = filters.maxAmount === '' ? undefined : Number(filters.maxAmount)
  if ((minAmount !== undefined && !Number.isFinite(minAmount)) || (maxAmount !== undefined && !Number.isFinite(maxAmount))) {
    ElMessage.warning('金额筛选请输入有效数字')
    return
  }
  if (minAmount !== undefined && maxAmount !== undefined && minAmount > maxAmount) {
    ElMessage.warning('最小金额不能大于最大金额')
    return
  }
  loading.value = true
  try {
    const query = {
      tenantCode: tenantCode(), year: filters.year, startMonth: filters.startMonth, endMonth: filters.endMonth,
      minAmount, maxAmount, accountCode: filters.accountCode,
      direction: filters.direction, settlementMethodCode: filters.settlementMethodCode, keyword: filters.keyword
    }
    ;[transactions.value, voucherRecommendations.value] = await Promise.all([
      listFundTransactions(query), listFundVoucherRecommendations(tenantCode())
    ])
    selectedRows.value = []
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '资金流水加载失败'))
  } finally {
    loading.value = false
  }
}
function openCreate() {
  const month = typeof filters.startMonth === 'number' ? filters.startMonth : (periods.value[0]?.month || new Date().getMonth() + 1)
  Object.assign(form, {
    tenantCode: tenantCode(), year: filters.year, month, transactionDate: `${filters.year}-${String(month).padStart(2, '0')}-01`,
    businessType: '收款', accountCode: '', fromAccountCode: '', toAccountCode: '', settlementMethodCode: '',
    amount: 0, settlementNo: '', summary: '', counterparty: '', supplierValueCode: '', remark: ''
  })
  amountText.value = ''
  editingNo.value = ''
  editingLinked.value = false
  dialogVisible.value = true
}
function openEdit(row: FundTransactionRecord) {
  Object.assign(form, {
    tenantCode: row.tenantCode, year: row.year, month: row.month, transactionDate: row.transactionDate,
    businessType: row.businessType, accountCode: row.accountCode, fromAccountCode: row.fromAccountCode, toAccountCode: row.toAccountCode,
    settlementMethodCode: row.settlementMethodCode, amount: row.amount, settlementNo: row.settlementNo, summary: row.summary,
    counterparty: row.counterparty, supplierValueCode: row.supplierValueCode, remark: row.remark
  })
  amountText.value = String(row.amount)
  editingNo.value = row.transactionNo
  editingLinked.value = row.voucherGenerated
  dialogVisible.value = true
}
function showDetail(row: FundTransactionRecord) {
  const recommendation = recommendationFor(row)
  ElMessageBox.alert(
    `流水编号：${row.transactionNo}<br/>业务类型：${row.businessType}<br/>日期：${row.transactionDate}<br/>账户：${accountText(row)}<br/>摘要：${row.summary}<br/>金额：${money(row.amount)}<hr/>建议动作：${recommendation.recommendedAction}<br/>唯一会计来源：${recommendation.accountingSource}<br/>匹配依据：${recommendation.matchBasis || '-'}<br/>阻断原因：${recommendation.blockerReason || '-'}<br/>凭证状态：${recommendation.voucherStatus}<br/>关联凭证：${row.voucherGenerated ? row.voucherNo : '未生成或未关联'}<br/>对账状态：${recommendation.reconciliationStatus}<br/>多个对账证据：${recommendation.evidenceSummary || '暂无独立对账证据'}<br/>说明：银行流水、结算号和回单等只作为对账证据，不会形成第二个会计来源。`,
    '资金流水详情',
    { dangerouslyUseHTMLString: true, confirmButtonText: '关闭' }
  )
}
async function submit() {
  const amount = Number(amountText.value)
  if (!form.transactionDate || !form.summary || !amount || amount <= 0) {
    ElMessage.warning('请填写日期、摘要和大于 0 的金额')
    return
  }
  const selectedDate = new Date(form.transactionDate)
  form.year = selectedDate.getFullYear()
  form.month = selectedDate.getMonth() + 1
  form.amount = amount
  saving.value = true
  try {
    if (editingNo.value) {
      if (editingLinked.value) {
        await ElMessageBox.confirm('保存后将按当前流水更新原关联凭证；已复核凭证会先退回草稿，已记账凭证必须先去凭证管理处理。是否继续？', '编辑并同步', { type: 'warning' })
        await updateLinkedFundTransaction(editingNo.value, form)
        await synchronizeFundTransactionVoucher(editingNo.value, tenantCode(), '', true)
        ElMessage.success('资金流水和原关联凭证已同步更新')
      } else {
        await updateFundTransaction(editingNo.value, form)
        ElMessage.success('资金流水已更新')
      }
    } else {
      await createFundTransaction(form)
      ElMessage.success('资金流水已保存')
    }
    dialogVisible.value = false
    await loadTransactions()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '资金流水保存失败'))
  } finally {
    saving.value = false
  }
}
async function removeTransaction(row: FundTransactionRecord) {
  try {
    await ElMessageBox.confirm(`确认删除资金流水 ${row.transactionNo}？`, '删除确认', { type: 'warning' })
    await deleteFundTransaction(row.transactionNo, tenantCode())
    ElMessage.success('资金流水已删除')
    await loadTransactions()
  } catch (error) {
    if ((error as string) !== 'cancel') {
      ElMessage.error(getApiErrorMessage(error, '资金流水删除失败'))
    }
  }
}
async function openVoucherPreview(row: FundTransactionRecord) {
  if (!leafSubjects.value.length) await loadSubjects()
  if (row.businessType !== '内部转账' && !leafSubjects.value.length) {
    ElMessage.error('当前年度没有可用的启用末级科目，请先检查科目版本')
    return
  }
  postingRow.value = row
  voucherPreview.value = null
  Object.assign(postingForm, { tenantCode: tenantCode(), counterpartSubjectCode: '' })
  voucherDialogVisible.value = true
  if (row.businessType === '内部转账') {
    await loadVoucherPreview()
  }
}
async function loadVoucherPreview() {
  if (!postingRow.value) return
  try {
    voucherPreview.value = await previewFundTransactionVoucher(postingRow.value.transactionNo, postingForm)
  } catch (error) {
    voucherPreview.value = null
    ElMessage.error(getApiErrorMessage(error, '凭证预览失败'))
  }
}
async function confirmVoucher() {
  if (!postingRow.value || !voucherPreview.value) return
  postingSaving.value = true
  try {
    const status = await confirmFundTransactionVoucher(postingRow.value.transactionNo, postingForm)
    ElMessage.success(`已生成草稿凭证：${status.voucherNo}`)
    voucherDialogVisible.value = false
    await loadTransactions()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '生成凭证失败'))
  } finally {
    postingSaving.value = false
  }
}
function openImport() {
  importCsvText.value = ''
  importDialogVisible.value = true
}
function handleImportCommand(command: 'import' | 'csv' | 'xlsx') {
  if (command === 'import') openImport()
  else downloadTemplate(command)
}
async function readImportFile(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0]
  if (!file) return
  importCsvText.value = await file.text()
}
async function runImport() {
  const rows = parseCsv(importCsvText.value)
  if (rows.length <= 1) {
    ElMessage.warning('请选择文件或粘贴要导入的资金流水内容')
    return
  }
  importing.value = true
  try {
    const importRows: FundTransactionPayload[] = []
    for (const row of rows.slice(1)) {
      if (row.every(cell => !cell.trim())) continue
      const [businessType, transactionDate, accountCode, fromAccountCode, toAccountCode, settlementMethodText, amount, settlementNo, summary, counterparty, remark] = row
      const date = new Date(transactionDate)
      if (Number.isNaN(date.getTime())) throw new Error(`导入失败：日期格式不正确（${transactionDate}）`)
      importRows.push({
        tenantCode: tenantCode(),
        year: date.getFullYear(),
        month: date.getMonth() + 1,
        transactionDate,
        businessType: businessType as FundTransactionPayload['businessType'],
        accountCode: accountCode || '',
        fromAccountCode: fromAccountCode || '',
        toAccountCode: toAccountCode || '',
        settlementMethodCode: methodCode(settlementMethodText),
        amount: Number(amount),
        settlementNo: settlementNo || '',
        summary: summary || '',
        counterparty: counterparty || '',
        supplierValueCode: '',
        remark: remark || ''
      })
    }
    const result = await importFundTransactions(tenantCode(), importRows)
    if (result.failureCount) {
      const details = result.errors.map(item => `第 ${item.rowNumber} 行：${item.message}`).join('\n')
      await ElMessageBox.alert(`成功 ${result.successCount} 条，失败 ${result.failureCount} 条。\n${details}`, '导入结果', { type: 'warning' })
    } else {
      ElMessage.success(`已导入 ${result.successCount} 条资金流水`)
      importDialogVisible.value = false
    }
    if (fileInput.value) fileInput.value.value = ''
    await loadTransactions()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '资金流水导入失败'))
  } finally {
    importing.value = false
  }
}
function methodCode(text: string) {
  const value = (text || '').trim()
  return methods.value.find(item => item.methodCode === value || item.methodName === value)?.methodCode || value
}
function parseCsv(text: string) {
  return text.replace(/^\uFEFF/, '').split(/\r?\n/).filter(line => line.trim()).map(parseCsvLine)
}
function parseCsvLine(line: string) {
  const result: string[] = []
  let current = ''
  let quoted = false
  for (let index = 0; index < line.length; index += 1) {
    const char = line[index]
    if (char === '"' && line[index + 1] === '"') {
      current += '"'
      index += 1
    } else if (char === '"') {
      quoted = !quoted
    } else if (char === ',' && !quoted) {
      result.push(current.trim())
      current = ''
    } else {
      current += char
    }
  }
  result.push(current.trim())
  return result
}
async function downloadTemplate(format: 'csv' | 'xlsx') {
  const content = [
    '业务类型,日期,资金账户,转出账户,转入账户,结算方式,金额,结算号,摘要,对方,备注',
    '收款,2026-06-12,BANK001,,,银行转账,500.00,JS001,收到客户货款,客户A,',
    '付款,2026-06-12,BANK001,,,银行转账,300.00,JS002,支付供应商款,供应商A,',
    '内部转账,2026-06-12,,BANK001,BANK002,,200.00,,内部调拨,,'
  ].join('\n')
  const fileName = await downloadFile({
    fileName: `资金流水导入模板-${filters.year}.${format === 'xlsx' ? 'xls' : 'csv'}`,
    contentType: format === 'xlsx' ? 'application/vnd.ms-excel;charset=utf-8' : 'text/csv;charset=utf-8',
    content: `\uFEFF${content}`
  })
  ElMessage.success(`模板文件已生成：${fileName}`)
}
async function exportTransactions(format: 'csv' | 'xlsx') {
  const exportRows = await exportFundTransactions({
    ...filters,
    minAmount: filters.minAmount === '' ? '' : Number(filters.minAmount),
    maxAmount: filters.maxAmount === '' ? '' : Number(filters.maxAmount),
    tenantCode: tenantCode()
  })
  const header = '流水编号,日期,业务类型,账户,结算方式,摘要,结算号,收入,支出,对方,凭证状态,凭证号'
  const rows = exportRows.map(row => [
    row.transactionNo,
    row.transactionDate,
    row.businessType,
    accountText(row),
    row.settlementMethodName,
    row.summary,
    row.settlementNo,
    money(row.incomeAmount),
    money(row.expenseAmount),
    row.counterparty,
    row.status,
    row.voucherNo
  ].map(csvCell).join(','))
  const fileName = await downloadFile({
    fileName: `资金流水-${filters.year}-${filters.startMonth || 1}至${filters.endMonth || 12}月.${format === 'xlsx' ? 'xls' : 'csv'}`,
    contentType: format === 'xlsx' ? 'application/vnd.ms-excel;charset=utf-8' : 'text/csv;charset=utf-8',
    content: `\uFEFF${[header, ...rows].join('\n')}`
  })
  ElMessage.success(`导出文件已生成：${fileName}`)
}
function csvCell(value: string | number) {
  const text = String(value ?? '')
  return /[",\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text
}

onMounted(async () => {
  await Promise.all([loadPeriods(), loadAccounts(), loadMethods(), loadSubjects()])
  await loadTransactions()
})
</script>

<style scoped>
.fund-transaction-page { width: 100%; min-width: 0; overflow: hidden; }
.form-grid.two-columns { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 0 16px; }
.form-grid .full-row { grid-column: 1 / -1; }
.preview-table { margin-top: 16px; }
.context-batch-bar { display: flex; align-items: center; gap: 10px; padding: 10px 14px; margin-bottom: 12px; border: 1px solid var(--el-color-primary-light-7); border-radius: 6px; background: var(--el-color-primary-light-9); }
.context-batch-bar span { margin-right: auto; color: var(--el-text-color-regular); }
:deep(.el-input-number) { width: 100%; }
</style>
