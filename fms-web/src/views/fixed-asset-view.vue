<template>
  <section class="page-stack fixed-asset-page">
    <div class="page-header">
      <div>
        <h2>资产卡片</h2>
        <p>维护固定资产基础信息、金额、使用部门、辅助核算和附件。</p>
      </div>
      <div class="header-actions action-wrap">
        <el-button @click="dimensionVisible = true">维度配置</el-button>
        <el-dropdown trigger="click" @command="downloadTemplate">
          <el-button>模板下载</el-button>
          <template #dropdown><el-dropdown-menu><el-dropdown-item command="xlsx">Excel</el-dropdown-item><el-dropdown-item command="csv">CSV</el-dropdown-item></el-dropdown-menu></template>
        </el-dropdown>
        <el-button @click="openImport">导入</el-button>
        <el-dropdown v-if="hasStoredPermission('asset:export')" :disabled="exportingAssets" trigger="click" @command="runExport">
          <el-button :loading="exportingAssets">导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="selected-xlsx" :disabled="!selectedRows.length">选中卡片（Excel）</el-dropdown-item>
              <el-dropdown-item command="selected-csv" :disabled="!selectedRows.length">选中卡片（CSV）</el-dropdown-item>
              <el-dropdown-item command="filtered-xlsx" divided>筛选结果（Excel）</el-dropdown-item>
              <el-dropdown-item command="filtered-csv">筛选结果（CSV）</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-tooltip v-if="canViewAssetLabels" :content="selectedRows.length ? '预览已勾选资产的标签' : '请先勾选资产'">
          <span><el-button :disabled="!selectedRows.length" @click="openLabelDialog()">标签预览</el-button></span>
        </el-tooltip>
        <el-button v-if="canViewAssetLabels" @click="openLabelDialog(undefined, 'SAMPLE')">校准样张</el-button>
        <el-button v-if="canManageAssetLabelCalibration" @click="openAssetLabelDesigner">标签模板</el-button>
        <el-button v-if="canBatchImportWorkload" @click="openBatchWorkload">批量导入工作量</el-button>
        <el-button type="primary" @click="openCreate">新增卡片</el-button>
      </div>
    </div>

    <div class="summary-grid four-columns">
      <div class="summary-item"><span>资产数量</span><strong>{{ rows.length }}</strong></div>
      <div class="summary-item"><span>资产原值</span><strong>{{ money(totalOriginal) }}</strong></div>
      <div class="summary-item"><span>累计折旧</span><strong>{{ money(totalDepreciation) }}</strong></div>
      <div class="summary-item"><span>资产净值</span><strong>{{ money(totalNet) }}</strong></div>
    </div>

    <el-form class="filter-bar asset-filter" inline>
      <el-form-item label="关键词"><el-input v-model.trim="filters.keyword" clearable placeholder="资产编码或名称" /></el-form-item>
      <el-form-item label="资产分类">
        <el-select v-model="filters.categoryCode" clearable filterable placeholder="全部" class="filter-select wide-select">
          <el-option v-for="item in enabledCategories" :key="item.categoryCode" :label="`${item.categoryCode} ${item.categoryName}`" :value="item.categoryCode" />
        </el-select>
      </el-form-item>
      <el-form-item label="使用部门">
        <el-select v-model="filters.departmentCode" clearable filterable placeholder="全部" class="filter-select wide-select">
          <el-option v-for="item in dimensionValues.DEPARTMENT || []" :key="item.valueCode" :label="`${item.valueCode} ${item.valueName}`" :value="item.valueCode" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.status" clearable placeholder="全部" class="filter-select">
          <el-option v-for="item in statuses" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="购置日期">
        <el-date-picker v-model="filters.purchaseDates" type="daterange" value-format="YYYY-MM-DD" range-separator="至" start-placeholder="开始日期" end-placeholder="结束日期" />
      </el-form-item>
      <el-form-item>
        <el-checkbox v-model="filters.fullyDepreciatedOnly">仅看已提足折旧</el-checkbox>
      </el-form-item>
      <el-button @click="resetFilters">重置</el-button>
      <el-button type="primary" @click="load">查询</el-button>
    </el-form>

    <el-table v-loading="loading" :data="filteredRows" :row-key="assetCardRowKey" border empty-text="暂无资产卡片" @selection-change="handleSelectionChange">
      <el-table-column type="selection" width="48" fixed="left" />
      <el-table-column prop="assetCode" label="资产编码" min-width="135" fixed="left" />
      <el-table-column prop="assetName" label="资产名称" min-width="150" show-overflow-tooltip />
      <el-table-column label="资产分类" min-width="150" show-overflow-tooltip><template #default="{ row }">{{ categoryName(row.categoryCode) }}</template></el-table-column>
      <el-table-column prop="specification" label="规格型号" min-width="110" show-overflow-tooltip />
      <el-table-column label="使用部门" min-width="135" show-overflow-tooltip><template #default="{ row }">{{ dimensionName('DEPARTMENT', row.dimensions.DEPARTMENT) }}</template></el-table-column>
      <el-table-column label="原值" min-width="120" align="right"><template #default="{ row }">{{ money(row.capitalizationValue) }}</template></el-table-column>
      <el-table-column label="累计折旧" min-width="120" align="right"><template #default="{ row }">{{ money(row.accumulatedDepreciation) }}</template></el-table-column>
      <el-table-column label="净值" min-width="120" align="right"><template #default="{ row }">{{ money(netValue(row)) }}</template></el-table-column>
      <el-table-column label="卡片状态" width="100"><template #default="{ row }"><el-tag :type="statusType(row.status)">{{ statusName(row.status) }}</el-tag></template></el-table-column>
      <el-table-column label="入账状态" width="105"><template #default="{ row }"><el-tag :type="row.postingStatus === 'POSTED' ? 'success' : 'info'">{{ postingName(row.postingStatus) }}</el-tag></template></el-table-column>
      <el-table-column prop="location" label="存放地点" min-width="120" show-overflow-tooltip />
      <el-table-column label="已提足折旧" width="105"><template #default="{ row }">{{ row.fullyDepreciated ? '是' : '否' }}</template></el-table-column>
      <el-table-column label="操作" width="470" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" @click="openDetail(row)">详情</el-button>
            <el-button v-if="hasStoredPermission('asset:manage')" size="small" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="row.postingStatus === 'PENDING'" size="small" type="primary" @click="openPosting(row)">入账</el-button>
            <el-button v-else size="small" @click="openPosting(row)">关联凭证</el-button>
            <el-button v-if="row.depreciationMethod === '工作量法'" size="small" @click="openWorkload(row)">录入工作量</el-button>
            <el-tooltip v-if="row.status === 'DISPOSED'" content="已处置资产不能再次处置" :enterable="false"><span><el-button size="small" disabled>处置</el-button></span></el-tooltip>
            <el-button v-else size="small" @click="openDisposal(row)">处置</el-button>
            <el-button v-if="canViewAssetLabels" size="small" @click="openLabelDialog(row)">标签预览</el-button>
            <el-tooltip :content="row.accumulatedDepreciation > 0 ? '已有折旧记录，不能删除' : '删除资产卡片'" :enterable="false">
              <span><el-button size="small" type="danger" :disabled="row.accumulatedDepreciation > 0" @click="remove(row)">删除</el-button></span>
            </el-tooltip>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="editorVisible" :title="editingId ? '编辑资产卡片' : '新增资产卡片'" width="min(1040px, 94vw)" destroy-on-close>
      <el-form :model="form" label-width="112px">
        <div class="form-section-title">基本信息</div>
        <div class="form-grid three-columns">
          <el-form-item label="资产编码"><el-input v-model.trim="form.assetCode" :disabled="Boolean(editingId)" placeholder="留空由系统自动生成" /></el-form-item>
          <el-form-item label="资产名称" required><el-input v-model.trim="form.assetName" /></el-form-item>
          <el-form-item label="资产分类" required>
            <el-select v-model="form.categoryCode" filterable placeholder="搜索分类编码或名称" @change="applyCategoryDefaults">
              <el-option v-for="item in enabledCategories" :key="item.categoryCode" :label="`${item.categoryCode} ${item.categoryName}`" :value="item.categoryCode" />
            </el-select>
          </el-form-item>
          <el-form-item label="规格型号"><el-input v-model.trim="form.specification" /></el-form-item>
          <el-form-item label="制造商"><el-input v-model.trim="form.manufacturer" /></el-form-item>
          <el-form-item label="出厂编号"><el-input v-model.trim="form.factoryNumber" /></el-form-item>
          <el-form-item label="购置日期" required><el-date-picker v-model="form.purchaseDate" value-format="YYYY-MM-DD" :disabled-date="futureDate" /></el-form-item>
          <el-form-item label="启用日期" required><el-date-picker v-model="form.capitalizationDate" value-format="YYYY-MM-DD" :disabled-date="beforePurchase" /></el-form-item>
          <el-form-item label="卡片状态" required><el-select v-model="form.status"><el-option v-for="item in statuses" :key="item.value" :label="item.label" :value="item.value" /></el-select></el-form-item>
        </div>

        <div class="form-section-title">金额与折旧</div>
        <div class="form-grid three-columns">
          <el-form-item label="原值" required><el-input v-model="form.originalValue" inputmode="decimal" @focus="selectAmount" /></el-form-item>
          <el-form-item label="运费"><el-input v-model="form.freightAmount" inputmode="decimal" @focus="selectAmount" /></el-form-item>
          <el-form-item label="安装费"><el-input v-model="form.installationAmount" inputmode="decimal" @focus="selectAmount" /></el-form-item>
          <el-form-item v-for="[field, label] in cardCostSplitFields" :key="field" :label="label" :label-width="field === 'otherCapitalizableAmount' ? '132px' : undefined">
            <el-input v-model="form[field]" inputmode="decimal" :placeholder="editingCard?.[field] == null && editingId ? '无历史分项依据' : ''" @focus="selectAmount" />
          </el-form-item>
          <el-form-item label="购置税合计"><el-input :model-value="cardTaxAmount ?? ''" placeholder="待确认税额分项" readonly /></el-form-item>
          <el-form-item :label="hasEditedCost ? '预计资本化价值' : '已确认资本化价值'"><el-input :model-value="capitalizationPreview" readonly /></el-form-item>
          <el-form-item label="折旧方法" required><el-select v-model="form.depreciationMethod"><el-option v-for="method in methods" :key="method" :label="method" :value="method" /></el-select></el-form-item>
          <el-form-item label="使用年限" required><el-input v-model="form.defaultUsefulYears" inputmode="numeric" /></el-form-item>
          <el-form-item label="残值率"><el-input v-model="form.residualRate" inputmode="decimal" @focus="selectAmount"><template #append>%</template></el-input></el-form-item>
          <el-form-item v-if="form.depreciationMethod === '工作量法'" label="总工作量" required><el-input v-model="form.totalWorkload" inputmode="decimal" @focus="selectAmount" /></el-form-item>
          <el-form-item label="参与自动折旧"><el-switch v-model="form.autoDepreciationEnabled" /></el-form-item>
        </div>

        <div class="form-section-title">使用信息与辅助核算</div>
        <div class="form-grid three-columns">
          <el-form-item label="使用部门" required>
            <el-select v-model="form.dimensions.DEPARTMENT" filterable placeholder="搜索部门编码或名称">
              <el-option v-for="item in dimensionValues.DEPARTMENT || []" :key="item.valueCode" :label="`${item.valueCode} ${item.valueName}`" :value="item.valueCode" />
            </el-select>
          </el-form-item>
          <el-form-item label="使用人"><el-select v-model="form.custodianUserId" clearable filterable placeholder="可选"><el-option v-for="user in enabledUsers" :key="user.userId" :label="`${user.realName}（${user.username}）`" :value="user.userId" /></el-select></el-form-item>
          <el-form-item label="存放地点"><el-input v-model.trim="form.location" /></el-form-item>
          <el-form-item v-for="code in extraDimensionCodes" :key="code" :label="dimensionLabel(code)">
            <el-select v-model="form.dimensions[code]" clearable filterable placeholder="请选择维度值">
              <el-option v-for="item in dimensionValues[code] || []" :key="item.valueCode"
                :label="`${item.valueCode} ${item.valueName}`" :value="item.valueCode"
              >{{ auxiliaryValueOptionLabel(item) }}</el-option>
            </el-select>
          </el-form-item>
          <el-form-item label="备注" class="span-two"><el-input v-model="form.remark" type="textarea" :rows="2" /></el-form-item>
        </div>

        <div class="form-section-title">附件</div>
        <div class="attachment-panel">
          <template v-if="hasStoredPermission('asset:manage')">
            <input ref="fileInput" class="hidden-input" type="file" multiple @change="selectAttachments" />
            <el-button @click="fileInput?.click()">选择附件</el-button>
            <span class="muted-text">单个附件不超过 10MB，保存卡片时一并上传。</span>
            <div v-for="file in pendingFiles" :key="file.name" class="attachment-row"><span>{{ file.name }}</span><el-button link type="danger" @click="removePending(file)">移除</el-button></div>
          </template>
          <template v-if="attachmentScope?.editor">
            <p v-if="attachmentLoading" class="muted-text">正在加载附件…</p>
            <p v-else-if="attachmentError" class="muted-text" role="status">{{ attachmentError }}</p>
            <div v-for="item in attachments" :key="item.attachmentIdText ?? String(item.attachmentId)" class="attachment-row">
              <span>{{ item.fileName }}（{{ fileSize(item.fileSize) }}）</span>
              <span>
                <el-button link type="primary" :loading="downloadingAttachment === item"
                  :disabled="downloadingAttachment !== null || unlinkingAttachment !== null" @click="downloadAttachment(item)">下载</el-button>
                <el-button v-if="hasStoredPermission('asset:manage')" link type="danger" :loading="unlinkingAttachment === item"
                  :disabled="downloadingAttachment !== null || unlinkingAttachment !== null" @click="removeAttachment(item)">解除关联</el-button>
              </span>
            </div>
          </template>
        </div>
      </el-form>
      <template #footer><el-button @click="editorVisible = false">取消</el-button><el-button type="primary" :loading="saving" @click="submit">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="资产卡片详情" width="min(860px, 92vw)">
      <el-descriptions v-if="detail" :column="2" border>
        <el-descriptions-item label="资产编码">{{ detail.assetCode }}</el-descriptions-item><el-descriptions-item label="资产名称">{{ detail.assetName }}</el-descriptions-item>
        <el-descriptions-item label="资产分类">{{ categoryName(detail.categoryCode) }}</el-descriptions-item><el-descriptions-item label="规格型号">{{ detail.specification || '-' }}</el-descriptions-item>
        <el-descriptions-item label="购置日期">{{ detail.purchaseDate }}</el-descriptions-item><el-descriptions-item label="启用日期">{{ detail.capitalizationDate }}</el-descriptions-item>
        <el-descriptions-item label="购置税合计">{{ cardDetailAmount(detail.taxAmount) }}</el-descriptions-item>
        <el-descriptions-item v-for="[field, label] in cardCostSplitFields" :key="field" :label="label">{{ cardDetailAmount(detail[field]) }}</el-descriptions-item>
        <el-descriptions-item label="已确认资本化价值">{{ cardDetailAmount(detail.capitalizationValue) }}</el-descriptions-item>
        <el-descriptions-item label="已确认残值">{{ cardDetailAmount(detail.residualValue) }}</el-descriptions-item>
        <el-descriptions-item label="净值">{{ money(netValue(detail)) }}</el-descriptions-item>
        <el-descriptions-item label="使用部门">{{ dimensionName('DEPARTMENT', detail.dimensions.DEPARTMENT) }}</el-descriptions-item><el-descriptions-item label="使用人">{{ userName(detail.custodianUserId) }}</el-descriptions-item>
        <el-descriptions-item label="存放地点">{{ detail.location || '-' }}</el-descriptions-item><el-descriptions-item label="入账状态">{{ postingName(detail.postingStatus) }}</el-descriptions-item>
        <el-descriptions-item label="参与自动折旧">{{ detail.autoDepreciationEnabled ? '是' : '否' }}</el-descriptions-item>
        <el-descriptions-item label="备注" :span="2">{{ detail.remark || '-' }}</el-descriptions-item>
      </el-descriptions>
      <template v-if="attachmentScope && !attachmentScope.editor">
        <div class="form-section-title">附件</div>
        <div class="attachment-panel">
          <p v-if="attachmentLoading" class="muted-text">正在加载附件…</p>
          <p v-else-if="attachmentError" class="muted-text" role="status">{{ attachmentError }}</p>
          <p v-else-if="!attachments.length" class="muted-text">暂无附件</p>
          <div v-for="item in attachments" :key="item.attachmentIdText ?? String(item.attachmentId)" class="attachment-row">
            <span>{{ item.fileName }}（{{ fileSize(item.fileSize) }}）</span>
            <el-button link type="primary" :loading="downloadingAttachment === item"
              :disabled="downloadingAttachment !== null || unlinkingAttachment !== null" @click="downloadAttachment(item)">下载</el-button>
          </div>
        </div>
      </template>
      <template #footer><el-button v-if="detail && hasStoredPermission('asset:manage')" @click="openEdit(detail)">编辑</el-button><el-button type="primary" @click="detailVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="postingVisible" :title="postingStatus?.linkedVoucherId ? '关联凭证' : '资产入账'" width="min(900px, 94vw)" destroy-on-close>
      <div v-loading="postingLoading" class="posting-panel">
        <el-descriptions v-if="postingAsset" :column="2" border>
          <el-descriptions-item label="资产">{{ postingAsset.assetCode }} {{ postingAsset.assetName }}</el-descriptions-item>
          <el-descriptions-item label="入账价值">{{ money(postingAsset.capitalizationValue) }}</el-descriptions-item>
          <el-descriptions-item label="入账状态">{{ postingName(postingStatus?.postingStatus || postingAsset.postingStatus) }}</el-descriptions-item>
          <el-descriptions-item label="凭证状态">{{ postingStatus?.voucherStatus || '尚未生成' }}</el-descriptions-item>
          <el-descriptions-item v-if="postingStatus?.linkedVoucherId" label="凭证编号">{{ postingStatus.formalNo || postingStatus.internalNo }}</el-descriptions-item>
          <el-descriptions-item v-if="postingStatus?.linkedVoucherId" label="生成依据">{{ postingStatus.templateName }}</el-descriptions-item>
        </el-descriptions>
        <el-alert v-if="postingStatus?.differenceStatus === 'DIFFERENT'" class="posting-alert" title="资产信息或关联草稿已发生变更，同步前请确认将以当前资产信息更新该草稿。" type="warning" :closable="false" />
        <template v-if="!postingStatus?.linkedVoucherId">
          <div class="posting-toolbar">
            <el-select v-model="counterpartSubjectCode" clearable filterable placeholder="搜索并选择对方末级科目" @change="refreshPostingPreview">
              <el-option v-for="subject in counterpartSubjects" :key="subject.subjectCode" :label="`${subject.subjectCode} ${subject.subjectName}`" :value="subject.subjectCode" />
            </el-select>
            <el-button v-if="canConfigureVoucherTemplate" @click="goVoucherTemplates">配置凭证模板</el-button>
          </div>
          <el-alert v-if="!postingPreview" class="posting-alert" title="选择对方末级科目后预览凭证；已配置完整默认模板时系统会自动带出。" type="info" :closable="false" />
          <template v-else>
            <el-descriptions :column="3" border>
              <el-descriptions-item label="模板">{{ postingPreview.templateName }}</el-descriptions-item>
              <el-descriptions-item label="凭证日期">{{ postingPreview.voucherDate }}</el-descriptions-item>
              <el-descriptions-item label="凭证字">{{ postingPreview.voucherType }}</el-descriptions-item>
              <el-descriptions-item label="摘要" :span="3">{{ postingPreview.summary }}</el-descriptions-item>
            </el-descriptions>
            <el-table class="posting-entries" :data="postingPreview.entries" border>
              <el-table-column label="科目" min-width="220"><template #default="{ row }">{{ row.subjectCode }} {{ row.subjectName }}</template></el-table-column>
              <el-table-column prop="summary" label="摘要" min-width="180" />
              <el-table-column label="借方金额" width="130" align="right"><template #default="{ row }">{{ money(row.debitAmount) }}</template></el-table-column>
              <el-table-column label="贷方金额" width="130" align="right"><template #default="{ row }">{{ money(row.creditAmount) }}</template></el-table-column>
            </el-table>
          </template>
        </template>
      </div>
      <template #footer>
        <el-button @click="postingVisible = false">关闭</el-button>
        <el-button v-if="postingStatus?.linkedVoucherId" @click="goLinkedVoucher">查看凭证</el-button>
        <el-button v-if="postingStatus?.postingStatus === 'DRAFT_CREATED' && postingStatus.differenceStatus === 'DIFFERENT'" type="primary" :loading="postingLoading" @click="syncPosting">同步更新</el-button>
        <el-button v-if="postingStatus?.postingStatus === 'REVIEWED'" type="primary" :loading="postingLoading" @click="syncPosting">退回并同步</el-button>
        <el-button v-if="postingStatus?.postingStatus === 'POSTED'" type="primary" @click="goLinkedVoucher">去凭证处理</el-button>
        <el-button v-if="!postingStatus?.linkedVoucherId" type="primary" :disabled="!postingPreview" :loading="postingLoading" @click="confirmPosting">确认生成草稿</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="disposalVisible" title="资产处置" width="min(760px, 92vw)" destroy-on-close>
      <el-form v-if="disposalAsset" :model="disposalForm" label-width="112px">
        <el-descriptions :column="2" border class="disposal-summary">
          <el-descriptions-item label="资产">{{ disposalAsset.assetCode }} {{ disposalAsset.assetName }}</el-descriptions-item>
          <el-descriptions-item label="处置前状态">{{ statusName(disposalAsset.status) }}</el-descriptions-item>
          <el-descriptions-item label="原值">{{ money(disposalAsset.capitalizationValue) }}</el-descriptions-item>
          <el-descriptions-item label="累计折旧">{{ money(disposalAsset.accumulatedDepreciation) }}</el-descriptions-item>
          <el-descriptions-item label="净值">{{ money(netValue(disposalAsset)) }}</el-descriptions-item>
          <el-descriptions-item label="预计处置损益">{{ money(disposalGainOrLoss) }}</el-descriptions-item>
        </el-descriptions>
        <div class="form-grid two-columns disposal-form">
          <el-form-item label="处置方式" required>
            <el-select v-model="disposalForm.disposalMethod" placeholder="请选择处置方式">
              <el-option v-for="method in disposalMethods" :key="method" :label="method" :value="method" />
            </el-select>
          </el-form-item>
          <el-form-item label="处置日期" required><el-date-picker v-model="disposalForm.disposalDate" value-format="YYYY-MM-DD" /></el-form-item>
          <el-form-item label="处置收入"><el-input v-model="disposalForm.incomeAmount" inputmode="decimal" @focus="selectAmount" /></el-form-item>
          <el-form-item label="处置费用"><el-input v-model="disposalForm.expenseAmount" inputmode="decimal" @focus="selectAmount" /></el-form-item>
          <el-form-item label="处置原因" class="span-two" required><el-input v-model.trim="disposalForm.reason" type="textarea" :rows="3" /></el-form-item>
        </div>
        <el-alert title="确认处置后，资产状态变为已处置，并生成一张处置草稿凭证。" type="info" :closable="false" />
      </el-form>
      <template #footer>
        <el-button @click="disposalVisible = false">取消</el-button>
        <el-button type="primary" :loading="disposalLoading" @click="confirmDisposal">确认处置</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="dimensionVisible" title="资产卡片维度配置" width="620px">
      <el-alert title="使用部门为必选维度，可按企业需要增加其他已启用辅助核算维度。" type="info" :closable="false" />
      <el-checkbox-group v-model="dimensionSelection" class="dimension-options">
        <el-checkbox v-for="item in enabledDimensionTypes" :key="item.dimCode" :value="item.dimCode" :disabled="item.dimCode === 'DEPARTMENT'">{{ item.displayName }}</el-checkbox>
      </el-checkbox-group>
      <template #footer><el-button @click="dimensionVisible = false">取消</el-button><el-button type="primary" @click="saveDimensionConfig">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="importVisible" title="导入资产卡片" width="760px">
      <el-alert title="支持 Excel/CSV 文件，也可以直接粘贴 CSV 内容。系统会逐行校验并返回错误原因。" type="info" :closable="false" />
      <el-alert v-if="activeImport?.batchId && !activeImport.source && !importFinished"
        :title="activeImport.kind === 'file' ? '继续原批次时，请重新选择原文件。' : '继续原批次时，请重新粘贴原内容。'"
        type="info" :closable="false" />
      <div class="import-tools">
        <input ref="importInput" class="hidden-input" type="file" accept=".xlsx,.csv" @change="selectImportFile" />
        <el-button :disabled="!!activeImport?.source || activeImport?.kind === 'paste' || importing || importFinished" @click="importInput?.click()">选择文件</el-button>
        <span>{{ importFile?.name || '未选择文件' }}</span>
        <el-button v-if="importFile && !activeImport?.source" :disabled="importing || importFinished" @click="importFile = null">移除文件</el-button>
      </div>
      <el-input v-model="pastedContent" :disabled="!!activeImport?.source || activeImport?.kind === 'file' || !!importFile || importing || importFinished"
        type="textarea" :rows="6" placeholder="请粘贴包含模板表头的 CSV 内容" />
      <template v-if="assetImportPreview">
        <p>批次 {{ assetImportPreview.batchId }} · 通过 {{ assetImportPreview.validCount }} 行 · 未通过 {{ assetImportPreview.invalidCount }} 行</p>
        <el-table :data="assetImportPreview.rows" max-height="260" size="small">
          <el-table-column prop="rowNumber" label="原行号" width="80" />
          <el-table-column prop="assetName" label="资产名称" min-width="130" show-overflow-tooltip />
          <el-table-column label="预览结果" min-width="220">
            <template #default="{ row }">{{ row.error || '通过' }}</template>
          </el-table-column>
        </el-table>
      </template>
      <template v-if="assetImportReceipt">
        <p>已导入 {{ assetImportReceipt.result.successCount }} 行 · 失败 {{ assetImportReceipt.result.failureCount }} 行 · 待处理 {{ assetImportReceipt.remainingCount }} 行</p>
        <el-table v-if="assetImportReceipt.result.errors.length" :data="assetImportReceipt.result.errors" max-height="180" size="small">
          <el-table-column prop="rowNumber" label="原行号" width="80" />
          <el-table-column prop="message" label="失败原因" min-width="220" />
        </el-table>
      </template>
      <template #footer>
        <el-button @click="importVisible = false">关闭</el-button>
        <el-button v-if="activeImport && (!importSubmitted || importFinished)" :disabled="importing" @click="clearAssetImport">重新选择</el-button>
        <el-button v-if="activeImport?.batchId" :disabled="importing" @click="runImport('receipt')">查原批次</el-button>
        <el-button v-if="!activeImport?.batchId" type="primary" :loading="importing" @click="runImport('preview')">预览</el-button>
        <el-button v-else-if="assetImportPreview && !importFinished" type="primary" :loading="importing" :disabled="!assetImportPreview.validCount" @click="runImport('confirm')">{{ importSubmitted ? '继续原批次' : '确认导入' }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="workloadVisible" :title="workloadAsset ? `录入工作量 · ${workloadAsset.assetName}` : '录入工作量'" width="520px" destroy-on-close>
      <el-form label-width="92px">
        <el-form-item label="会计期间" required>
          <el-date-picker v-model="workloadPeriod" type="month" value-format="YYYY-MM" placeholder="选择月份" />
        </el-form-item>
        <el-form-item label="本期工作量" required><el-input v-model="workloadAmount" inputmode="decimal" @focus="selectAmount" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="workloadVisible = false">取消</el-button><el-button type="primary" :loading="workloadSaving" @click="saveSingleWorkload">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="batchWorkloadVisible" title="批量导入工作量" width="720px" destroy-on-close>
      <el-alert :title="`仅处理已勾选的 ${selectedRows.length} 项工作量法资产；每行格式：资产编码,会计期间,工作量`" type="info" :closable="false" />
      <el-input v-model="batchWorkloadContent" class="workload-import-content" type="textarea" :rows="10" placeholder="例如：FA-2026-0002,2026-06,1250" />
      <template #footer><el-button @click="batchWorkloadVisible = false">取消</el-button><el-button type="primary" :loading="workloadSaving" @click="saveBatchWorkload">导入</el-button></template>
    </el-dialog>

    <el-dialog v-model="labelVisible" title="资产标签" width="min(980px, 94vw)" destroy-on-close>
      <div class="label-toolbar">
        <el-select v-model="labelTemplateId" :loading="labelTemplatesLoading" aria-label="标签模板"
          placeholder="选择已启用的标签模板" class="label-template-select">
          <el-option v-for="template in labelTemplates" :key="template.templateId" :value="template.templateId"
            :label="`${template.name} · 第 ${template.versionNo} 版`" />
        </el-select>
        <el-radio-group v-model="labelLayout" aria-label="纸张版式">
          <el-radio-button value="SINGLE" :disabled="labelMode === 'ASSET' && labelAssetIds.length > 1">单张标签</el-radio-button>
          <el-radio-button value="A4">A4 排版</el-radio-button>
        </el-radio-group>
      </div>
      <el-form label-width="110px" class="two-columns">
        <el-form-item label="打印设备"><el-input v-model.trim="labelDevice.device" /></el-form-item>
        <el-form-item label="驱动版本"><el-input v-model.trim="labelDevice.driver" /></el-form-item>
        <el-form-item label="打印配置标识">
          <el-input v-model.trim="labelDevice.configurationId" placeholder="非敏感配置标识" />
        </el-form-item>
      </el-form>
      <el-alert v-if="!labelTemplatesLoading && !labelTemplates.length" type="info" :closable="false"
        title="暂无已启用的标签模板。" />
      <el-tabs v-model="labelMode">
        <el-tab-pane name="ASSET" label="标签预览" :disabled="!labelAssetIds.length">
          <div class="label-toolbar">
            <span>已选择 {{ labelAssetIds.length }} 项。{{ labelDeviceIncomplete ? '请填齐设备组合或清空三项。' : '填写设备组合可检查实测校准。' }}</span>
            <el-button :loading="labelLoading" :disabled="!canPreviewLabels || labelOperationBusy"
              @click="refreshLabelPreview">预览标签</el-button>
          </div>
          <el-alert v-if="labelFile?.mode === 'ASSET' && !labelFile.file.previewId" type="info" :closable="false"
            title="当前组合没有可用于正式输出的实测校准。" />
          <div v-loading="labelLoading" class="label-preview-shell">
            <iframe v-if="labelOutputFile" ref="labelOutputFrame" class="label-preview" title="资产标签正式输出"
              sandbox="allow-same-origin allow-modals" referrerpolicy="no-referrer" :srcdoc="labelOutputFile.file.content"
              @load="markLabelOutputReady" />
            <iframe v-else-if="labelFile?.mode === 'ASSET'" class="label-preview" title="资产标签预览" sandbox=""
              referrerpolicy="no-referrer" :srcdoc="labelFile.file.content" />
            <el-empty v-else description="暂无标签预览" />
          </div>
        </el-tab-pane>
        <el-tab-pane name="SAMPLE" label="校准样张">
          <div class="label-toolbar">
            <el-button :loading="labelCalibrationLoading" :disabled="!labelConfiguration || !labelTemplate"
              @click="loadLabelCalibration">读取已保存校准</el-button>
            <span v-if="labelCalibrationRevision === null">当前组合没有已保存校准。</span>
            <span v-else-if="labelCalibrationRevision">当前校准修订 {{ labelCalibrationRevision }}</span>
          </div>
          <el-form label-width="110px" class="two-columns">
            <el-form-item label="横向比例 (%)"><el-input v-model.trim="labelCalibration.scaleX" inputmode="decimal" /></el-form-item>
            <el-form-item label="纵向比例 (%)"><el-input v-model.trim="labelCalibration.scaleY" inputmode="decimal" /></el-form-item>
            <el-form-item label="横向偏移 (mm)"><el-input v-model.trim="labelCalibration.offsetXmm" inputmode="decimal" /></el-form-item>
            <el-form-item label="纵向偏移 (mm)"><el-input v-model.trim="labelCalibration.offsetYmm" inputmode="decimal" /></el-form-item>
          </el-form>
          <div class="label-toolbar">
            <span>选择实际大小打印，按样张标注量测横向与纵向标距。</span>
            <el-button :loading="labelLoading" :disabled="!labelCanSample || labelOperationBusy" @click="refreshLabelPreview">生成校准样张</el-button>
          </div>
          <div v-loading="labelLoading" class="label-preview-shell">
            <iframe v-if="labelFile?.mode === 'SAMPLE'" ref="labelSampleFrame" class="label-preview" title="校准样张预览"
              sandbox="allow-same-origin allow-modals" referrerpolicy="no-referrer" :srcdoc="labelFile.file.content"
              @load="markLabelSampleReady" />
            <el-empty v-else description="暂无校准样张" />
          </div>
          <el-form v-if="canManageAssetLabelCalibration && labelCanSample" label-width="125px" class="two-columns">
            <el-form-item label="实测横距 (mm)" required><el-input v-model.trim="labelMeasurements.measuredWidthMm" inputmode="decimal" /></el-form-item>
            <el-form-item label="实测纵距 (mm)" required><el-input v-model.trim="labelMeasurements.measuredHeightMm" inputmode="decimal" /></el-form-item>
            <el-form-item label="实测横偏移 (mm)" required><el-input v-model.trim="labelMeasurements.measuredOffsetXmm" inputmode="decimal" /></el-form-item>
            <el-form-item label="实测纵偏移 (mm)" required><el-input v-model.trim="labelMeasurements.measuredOffsetYmm" inputmode="decimal" /></el-form-item>
          </el-form>
        </el-tab-pane>
      </el-tabs>
      <template #footer>
        <el-button @click="labelVisible = false">关闭</el-button>
        <el-button v-if="labelPending[labelActiveAction]" :loading="labelOperationBusy"
          @click="recoverLabelOperation(labelActiveAction)">查询原操作</el-button>
        <template v-if="labelMode === 'SAMPLE'">
          <el-button :disabled="!labelSampleReady" @click="printLabelSample">打印校准样张</el-button>
          <el-button v-if="canManageAssetLabelCalibration && labelCanSample" type="primary" :loading="labelOperationBusy"
            :disabled="!canSaveLabelCalibration" @click="saveLabelCalibration">保存实测校准</el-button>
        </template>
        <template v-else>
          <el-button v-if="!labelOutputFile" type="primary" :loading="labelOperationBusy" :disabled="!canPrepareLabelOutput"
            @click="prepareLabelOutput">生成打印文件</el-button>
          <template v-else>
            <el-button @click="downloadLabelOutput">下载本次文件</el-button>
            <el-button type="primary" :disabled="!labelOutputReady" @click="printLabelOutput">打印标签</el-button>
          </template>
        </template>
      </template>
    </el-dialog>
    <el-dialog v-model="labelDesignerVisible" title="资产标签模板" width="min(1080px, 94vw)" destroy-on-close>
      <AssetLabelTemplateDesigner v-if="labelDesignerVisible && labelDesignerScope && canManageAssetLabelCalibration"
        :tenant-code="labelDesignerScope.tenant" :api="assetLabelDesignerApi" @changed="reloadLabelTemplates()" />
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { isAxiosError } from 'axios'
import {
  assetLabelDesignerApi, confirmFixedAssetPosting, createFixedAsset, deleteFixedAsset, deleteFixedAssetAttachment, disposeFixedAsset, downloadFixedAssetAttachment, downloadFixedAssetTemplate, exportFixedAssets,
  fixedAssetIdentifier, getFixedAssetDeletePrecheck, getFixedAssetLabelTarget,
  confirmFixedAssetImport, getFixedAssetDimensionConfig, getFixedAssetImportResult, getFixedAssetLabelCalibrationSample,
  getApiErrorMessage, getFixedAssetLabelCalibration, getFixedAssetLabelOperation, listAssetCategories, listAuxiliaryTypes, listFixedAssetLabelTemplates,
  getFixedAssetPostingStatus, listAccountingSubjects, listAuxiliaryValues, listFixedAssetAttachments, listFixedAssets, listUsers,
  previewFixedAssetImport, previewFixedAssetLabels, previewFixedAssetPosting, saveAssetWorkload, synchronizeFixedAssetPosting,
  saveFixedAssetLabelCalibration, submitFixedAssetLabelOutput, updateFixedAsset, updateFixedAssetDimensionConfig, uploadFixedAssetAttachment,
  type AccountingSubject, type AssetCategoryRecord, type AuxiliaryType, type AuxiliaryValue, type FixedAssetAttachment,
  type FixedAssetImportSource, type FixedAssetImportPreview, type FixedAssetImportReceipt,
  type FixedAssetExportInput, type FixedAssetLabelOptions, type FixedAssetLabelCalibration, type FixedAssetLabelConfiguration,
  type FixedAssetLabelFile, type FixedAssetLabelMeasurements, type FixedAssetLabelOperation, type FixedAssetLabelTemplate,
  type AssetDisposalPayload, type FixedAssetFileResult, type FixedAssetPayload, type FixedAssetPostingPreview, type FixedAssetPostingStatus, type FixedAssetRecord, type UserRecord
} from '../api/p1'
import AssetLabelTemplateDesigner from '../components/AssetLabelTemplateDesigner.vue'
import { auxiliaryValueOptionLabel } from '../utils/auxiliary-value-option-label'
import { allocationUnits } from '../utils/auxiliary-supplement-file'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { downloadFile } from '../utils/download'
import { validateAssetLabelSelection } from '../utils/fixed-asset-label'
import { noticeAssetTarget } from '../utils/notice-target-filter'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

const route = useRoute()
const canConfigureVoucherTemplate = hasStoredPermission('voucher_template:view') && hasStoredPermission('voucher_template:manage')
const noticeTarget = noticeAssetTarget(route.query)
const tenantCode = () => window.localStorage.getItem('fms_tenant') || ''
const methods = ['平均年限法', '工作量法', '双倍余额递减法', '年数总和法']
const statuses = [{ label: '在用', value: 'IN_USE' }, { label: '闲置', value: 'IDLE' }, { label: '维修', value: 'MAINTENANCE' }] as const
const rows = ref<FixedAssetRecord[]>([])
const categories = ref<AssetCategoryRecord[]>([])
const users = ref<UserRecord[]>([])
const dimensionTypes = ref<AuxiliaryType[]>([])
const dimensionCodes = ref<string[]>(['DEPARTMENT'])
const dimensionSelection = ref<string[]>(['DEPARTMENT'])
const dimensionValues = reactive<Record<string, AuxiliaryValue[]>>({})
const loading = ref(false), saving = ref(false), importing = ref(false)
const exportingAssets = ref(false)
const editorVisible = ref(false), detailVisible = ref(false), dimensionVisible = ref(false), importVisible = ref(false), labelVisible = ref(false), postingVisible = ref(false)
const workloadVisible = ref(false), batchWorkloadVisible = ref(false), workloadSaving = ref(false)
const workloadAsset = ref<FixedAssetRecord | null>(null), workloadPeriod = ref(new Date().toISOString().slice(0, 7)), workloadAmount = ref('')
const batchWorkloadContent = ref('')
const editingId = ref<string | null>(null), detail = ref<FixedAssetRecord | null>(null)
const editingCard = ref<FixedAssetRecord | null>(null)
const selectedRows = ref<FixedAssetRecord[]>([]), labelAssetIds = ref<string[]>([])
type AssetViewScope = { tenant: string; generation: number; binding: string; login: string }
type LabelMode = 'ASSET' | 'SAMPLE'
type LabelAction = 'OUTPUT' | 'CALIBRATE'
type LabelDocument = { mode: LabelMode; file: FixedAssetLabelFile; scope: AssetViewScope }
const labelMode = ref<LabelMode>('ASSET')
const labelLayout = ref<FixedAssetLabelOptions['layout']>('SINGLE')
const labelDialogScope = shallowRef<AssetViewScope | null>(null)
const labelDesignerVisible = ref(false)
const labelDesignerScope = shallowRef<AssetViewScope | null>(null)
const labelTemplates = shallowRef<FixedAssetLabelTemplate[]>([])
const labelTemplateId = ref('')
const labelTemplate = computed(() => labelTemplates.value.find(template => template.templateId === labelTemplateId.value))
const labelTemplatesLoading = ref(false)
const labelDevice = reactive({ device: '', driver: '', configurationId: '' })
const labelConfiguration = computed<FixedAssetLabelConfiguration | undefined>(() => {
  const { device, driver, configurationId } = labelDevice
  return device && driver && configurationId ? { device, driver, configurationId, paper: labelLayout.value } : undefined
})
const labelDeviceIncomplete = computed(() => Object.values(labelDevice).some(Boolean) && !labelConfiguration.value)
const labelCalibrationDefaults = { scaleX: '100', scaleY: '100', offsetXmm: '0', offsetYmm: '0' }
const labelCalibration = reactive<FixedAssetLabelCalibration>({ ...labelCalibrationDefaults })
const labelCalibrationRevision = ref<string | null>()
const labelCalibrationLoading = ref(false)
const labelMeasurementDefaults = { measuredWidthMm: '', measuredHeightMm: '', measuredOffsetXmm: '', measuredOffsetYmm: '' }
const labelMeasurements = reactive<FixedAssetLabelMeasurements>({ ...labelMeasurementDefaults })
const labelDocument = shallowRef<LabelDocument | null>(null)
const labelLoading = ref(false), labelSampleReady = ref(false), labelSamplePrinted = ref(false)
const labelSampleFrame = ref<HTMLIFrameElement | null>(null)
const labelOfficialDocument = shallowRef<{ preview: LabelDocument; file: FixedAssetFileResult } | null>(null)
const labelOutputFrame = ref<HTMLIFrameElement | null>(null)
const labelOutputReady = ref(false)
const labelPending = reactive<Record<LabelAction, string | null>>({ OUTPUT: null, CALIBRATE: null })
const labelActiveAction = computed<LabelAction>(() => labelMode.value === 'ASSET' ? 'OUTPUT' : 'CALIBRATE')
const labelOperationBusy = ref(false)
const canViewAssetLabels = computed(() => captureAssetViewScope() !== null)
const canManageAssetLabelCalibration = computed(() => canViewAssetLabels.value && hasStoredPermission('asset:manage'))
const canPreviewLabels = computed(() => !!labelTemplate.value && labelAssetIds.value.length > 0
  && !labelDeviceIncomplete.value
  && (labelLayout.value === 'A4' || labelAssetIds.value.length === 1))
const labelCanSample = computed(() => !!labelTemplate.value)
const labelFile = computed(() => {
  const document = labelDocument.value
  return document && currentAssetViewScope(document.scope) ? document : null
})
const labelOutputFile = computed(() => {
  const output = labelOfficialDocument.value
  return output && labelFile.value === output.preview ? output : null
})
const canPrepareLabelOutput = computed(() => labelFile.value?.mode === 'ASSET' && !!labelFile.value.file.previewId
  && !labelPending.OUTPUT && !labelOperationBusy.value)
const canSaveLabelCalibration = computed(() => canManageAssetLabelCalibration.value && labelCanSample.value
  && !!labelConfiguration.value && labelCalibrationRevision.value !== undefined && labelSamplePrinted.value
  && !labelPending.CALIBRATE && !labelOperationBusy.value && Object.values(labelMeasurements).every(Boolean))
let labelRequest: AbortController | undefined
let labelTemplatesRequest: AbortController | undefined
let labelCalibrationRequest: AbortController | undefined
let labelOperationRequest: AbortController | undefined
let labelDownloadRequest: AbortController | undefined
let labelFromSelection = false
let scanRequest: AbortController | undefined
let scannedDetail = false
// 任一所见条件变化都让旧文档失效，避免把原资产或旧校准参数用于当前输出。
watch([labelVisible, labelMode, labelTemplate, labelLayout, labelAssetIds, labelDevice, labelCalibration, () => tenantQueryContext.generation],
  cancelLabelPreview, { flush: 'sync', deep: true })
watch([labelVisible, labelTemplate, labelConfiguration], resetLabelCalibrationRead, { flush: 'sync' })
watch(labelVisible, visible => { if (!visible) closeLabelSession() }, { flush: 'sync' })
watch(labelDesignerVisible, visible => { if (!visible) labelDesignerScope.value = null }, { flush: 'sync' })
onMounted(() => {
  window.addEventListener('pagehide', dismissLabelDialog)
  window.addEventListener('storage', dismissStaleLabelDialog)
})
onBeforeUnmount(() => {
  closeLabelSession()
  window.removeEventListener('pagehide', dismissLabelDialog)
  window.removeEventListener('storage', dismissStaleLabelDialog)
})
const attachments = ref<FixedAssetAttachment[]>([]), pendingFiles = ref<File[]>([])
const attachmentLoading = ref(false), attachmentError = ref('')
const downloadingAttachment = shallowRef<FixedAssetAttachment | null>(null)
const unlinkingAttachment = shallowRef<FixedAssetAttachment | null>(null)
let attachmentListRequest: AbortController | undefined
let attachmentDownloadRequest: AbortController | undefined
const attachmentScope = computed(() => {
  const generation = tenantQueryContext.generation
  const editor = editorVisible.value
  const card = editor ? editingCard.value : detailVisible.value ? detail.value : null
  const tenant = tenantCode()
  const binding = assetViewAuthBinding()
  if (!card || !binding || !hasStoredPermission('asset:view') || card.tenantCode !== tenant
    || tenantQueryContext.changing) return null
  return { editor, asset: card.assetIdText ?? card.assetId, tenant, generation, binding }
})
type AssetAttachmentScope = NonNullable<typeof attachmentScope.value>
const fileInput = ref<HTMLInputElement>(), importInput = ref<HTMLInputElement>(), importFile = ref<File | null>(null), pastedContent = ref('')
type AssetImportKind = 'file' | 'paste'
type SavedAssetImport = { requestKey: string; batchId: string; kind: AssetImportKind; submitted: boolean }
type ActiveAssetImport = {
  tenant: string; generation: number; login: string; requestKey: string; batchId: string | null
  kind: AssetImportKind; source: FixedAssetImportSource | null
}
const activeImport = shallowRef<ActiveAssetImport | null>(null)
const assetImportPreview = ref<FixedAssetImportPreview | null>(null)
const assetImportReceipt = ref<FixedAssetImportReceipt | null>(null)
const importSubmitted = ref(false)
const importFinished = computed(() => assetImportReceipt.value !== null && assetImportReceipt.value.status !== 'PROCESSING')
watch(() => tenantQueryContext.generation, () => {
  importVisible.value = false
  resetAssetImportView()
  editorVisible.value = false
  editingCard.value = null
  editingId.value = null
  pendingFiles.value = []
  detailVisible.value = false
  detail.value = null
  postingVisible.value = false
  postingAsset.value = null
  disposalVisible.value = false
  disposalAsset.value = null
  workloadVisible.value = false
  workloadAsset.value = null
  batchWorkloadVisible.value = false
  labelVisible.value = false
  labelDesignerVisible.value = false
  labelAssetIds.value = []
  selectedRows.value = []
})
const postingAsset = ref<FixedAssetRecord | null>(null), postingPreview = ref<FixedAssetPostingPreview | null>(null), postingStatus = ref<FixedAssetPostingStatus | null>(null)
const postingLoading = ref(false), counterpartSubjectCode = ref(''), counterpartSubjects = ref<AccountingSubject[]>([])
const disposalVisible = ref(false), disposalLoading = ref(false), disposalAsset = ref<FixedAssetRecord | null>(null)
const disposalMethods = ['报废', '出售', '捐赠', '盘亏'] as const
const disposalForm = reactive({
  disposalMethod: '报废' as AssetDisposalPayload['disposalMethod'],
  disposalDate: new Date().toISOString().slice(0, 10),
  reason: '',
  incomeAmount: '0.00',
  expenseAmount: '0.00'
})
const filters = reactive({ keyword: '', categoryCode: '', departmentCode: '', status: noticeTarget.status, fullyDepreciatedOnly: noticeTarget.fullyDepreciated, purchaseDates: [] as string[] })
const form = reactive(emptyForm())

function emptyForm() {
  const today = new Date().toISOString().slice(0, 10)
  return { assetCode: '', assetName: '', categoryCode: '', specification: '', manufacturer: '', factoryNumber: '', purchaseDate: today,
    capitalizationDate: today, originalValue: '0.00', freightAmount: '0.00', installationAmount: '0.00',
    capitalizableTaxAmount: '0.00', deductibleTaxAmount: '0.00', otherCapitalizableAmount: '0.00', depreciationMethod: '平均年限法',
    defaultUsefulYears: '10', residualRate: '5.00', totalWorkload: '', autoDepreciationEnabled: true, custodianUserId: null as number | null, location: '', status: 'IN_USE' as 'IN_USE' | 'IDLE' | 'MAINTENANCE',
    dimensions: { DEPARTMENT: '' } as Record<string, string>, remark: '' }
}
const enabledCategories = computed(() => categories.value.filter(item => item.enabled))
const enabledUsers = computed(() => users.value.filter(item => item.enabled))
const enabledDimensionTypes = computed(() => dimensionTypes.value.filter(item => item.enabled))
const extraDimensionCodes = computed(() => dimensionCodes.value.filter(code => code !== 'DEPARTMENT'))
const canBatchImportWorkload = computed(() => selectedRows.value.length > 0 && selectedRows.value.every(item => item.depreciationMethod === '工作量法'))
const taxSplitFields = [['capitalizableTaxAmount', '可资本化税费'], ['deductibleTaxAmount', '可抵扣税额']] as const
const cardCostSplitFields = [...taxSplitFields, ['otherCapitalizableAmount', '其他可资本化成本']] as const
const cardCostFields = [['originalValue', '原值'], ['freightAmount', '运费'], ['installationAmount', '安装费'], ...cardCostSplitFields] as const
type CardCostField = typeof cardCostFields[number][0]
const hasEditedCost = computed(() => !editingCard.value || cardCostFields.some(([key]) => cardCostChanged(key)))
const cardTaxAmount = computed(() => {
  if (editingCard.value && !taxSplitFields.some(([key]) => cardCostChanged(key))) {
    return normalizedCardAmount(String(editingCard.value.taxAmount))
  }
  const capitalizable = allocationUnits(enteredCardCost('capitalizableTaxAmount') ?? '')
  const deductible = allocationUnits(enteredCardCost('deductibleTaxAmount') ?? '')
  if (capitalizable === null || deductible === null) return null
  const total = capitalizable + deductible
  const fraction = String(total % 1_000_000n).padStart(6, '0')
  return normalizedCardAmount(`${total / 1_000_000n}.${fraction}`)
})
const capitalizationPreview = computed(() => {
  const saved = editingCard.value
  if (saved && !hasEditedCost.value) return cardDetailAmount(saved.capitalizationValue)
  if (missingRequiredTaxSplit()) return '待确认税额分项'
  if (allocationUnits(cardTaxAmount.value ?? '') === null) return '购置税合计超出范围'
  let total = 0n
  for (const [key] of cardCostFields) {
    if (key === 'deductibleTaxAmount') continue
    const value = enteredCardCost(key)
    if (value === null && !form[key].trim() && key !== 'originalValue' && savedCardCost(key) === null) continue
    const units = allocationUnits(value ?? '')
    if (units === null || (key === 'originalValue' && units === 0n)) return '待核'
    total += units
  }
  return total <= 999_999_999_999_999_999n ? formatCardCost(total) : '超出可保存的金额范围'
})
const totalOriginal = computed(() => rows.value.reduce((sum, item) => sum + Number(item.capitalizationValue || 0), 0))
const totalDepreciation = computed(() => rows.value.reduce((sum, item) => sum + Number(item.accumulatedDepreciation || 0), 0))
const totalNet = computed(() => rows.value.reduce((sum, item) => sum + netValue(item), 0))
const disposalGainOrLoss = computed(() => {
  if (!disposalAsset.value) return 0
  return amount(disposalForm.incomeAmount) - amount(disposalForm.expenseAmount) - netValue(disposalAsset.value)
})
const filteredRows = computed(() => rows.value.filter(item => {
  if (filters.keyword && !item.assetCode.includes(filters.keyword) && !item.assetName.includes(filters.keyword)) return false
  if (filters.categoryCode && item.categoryCode !== filters.categoryCode) return false
  if (filters.departmentCode && item.dimensions?.DEPARTMENT !== filters.departmentCode) return false
  if (filters.status && item.status !== filters.status) return false
  if (filters.fullyDepreciatedOnly && !item.fullyDepreciated) return false
  if (filters.purchaseDates?.length === 2 && (item.purchaseDate < filters.purchaseDates[0] || item.purchaseDate > filters.purchaseDates[1])) return false
  return true
}))

async function load() { loading.value = true; try { rows.value = await listFixedAssets(tenantCode()) } catch (error) { ElMessage.error(getApiErrorMessage(error, '资产卡片加载失败')) } finally { loading.value = false } }
async function loadReferences() {
  try {
    const [categoryRows, userRows, types, codes] = await Promise.all([listAssetCategories(tenantCode()), listUsers(), listAuxiliaryTypes(tenantCode()), getFixedAssetDimensionConfig(tenantCode())])
    categories.value = categoryRows; users.value = userRows; dimensionTypes.value = types; dimensionCodes.value = codes; dimensionSelection.value = [...codes]
    await Promise.all(codes.map(loadDimensionValues))
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '资产卡片选项加载失败')) }
}
async function loadDimensionValues(code: string) { const result = await listAuxiliaryValues(tenantCode(), code); dimensionValues[code] = result.values.filter(item => item.enabled) }
function openCreate() { editingId.value = null; editingCard.value = null; Object.assign(form, emptyForm()); pendingFiles.value = []; editorVisible.value = true }
function openEdit(row: FixedAssetRecord) {
  if (!hasStoredPermission('asset:manage')) return
  try {
    const id = cardActionId(row)
    editingCard.value = row
    editingId.value = id
    Object.assign(form, { ...row, originalValue: String(row.originalValue), freightAmount: String(row.freightAmount), installationAmount: String(row.installationAmount),
      capitalizableTaxAmount: String(row.capitalizableTaxAmount ?? ''), deductibleTaxAmount: String(row.deductibleTaxAmount ?? ''),
      otherCapitalizableAmount: String(row.otherCapitalizableAmount ?? ''), defaultUsefulYears: String(row.defaultUsefulYears),
      residualRate: String(row.residualRate), totalWorkload: String(row.totalWorkload ?? ''), dimensions: { ...row.dimensions } })
    pendingFiles.value = []
    editorVisible.value = true
    detailVisible.value = false
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '无法打开资产卡片'))
  }
}
function openDetail(row: FixedAssetRecord) {
  scanRequest?.abort()
  scannedDetail = false
  detail.value = row
  detailVisible.value = true
}
function openDisposal(row: FixedAssetRecord) {
  disposalAsset.value = row
  Object.assign(disposalForm, {
    disposalMethod: '报废',
    disposalDate: new Date().toISOString().slice(0, 10),
    reason: '',
    incomeAmount: '0.00',
    expenseAmount: '0.00'
  })
  disposalVisible.value = true
}
async function confirmDisposal() {
  if (!disposalAsset.value) return
  if (!disposalForm.disposalMethod || !disposalForm.disposalDate || !disposalForm.reason.trim()) {
    ElMessage.warning('请完整填写处置方式、处置日期和处置原因')
    return
  }
  const incomeAmount = amount(disposalForm.incomeAmount)
  const expenseAmount = amount(disposalForm.expenseAmount)
  if (incomeAmount < 0 || expenseAmount < 0) {
    ElMessage.warning('处置收入和处置费用不能为负数')
    return
  }
  try {
    await ElMessageBox.confirm(`确认处置资产“${disposalAsset.value.assetName}”？系统将生成处置草稿凭证。`, '处置确认', { type: 'warning' })
    disposalLoading.value = true
    const result = await disposeFixedAsset(cardActionId(disposalAsset.value), {
      tenantCode: tenantCode(),
      disposalMethod: disposalForm.disposalMethod,
      disposalDate: disposalForm.disposalDate,
      reason: disposalForm.reason,
      incomeAmount,
      expenseAmount
    })
    ElMessage.success(`处置完成，已生成草稿凭证：${result.voucherInternalNo}`)
    disposalVisible.value = false
    await load()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '资产处置失败'))
  } finally {
    disposalLoading.value = false
  }
}
async function openPosting(row: FixedAssetRecord) {
  postingAsset.value = row; postingPreview.value = null; postingStatus.value = null; counterpartSubjectCode.value = ''; postingVisible.value = true; postingLoading.value = true
  try {
    const [status, subjectTree] = await Promise.all([
      getFixedAssetPostingStatus(cardActionId(row), tenantCode()),
      listAccountingSubjects(tenantCode(), Number(row.capitalizationDate.slice(0, 4)))
    ])
    postingStatus.value = status
    counterpartSubjects.value = subjectTree.subjects.filter(item => item.leaf && item.enabled)
    if (!status.linkedVoucherId) {
      try { postingPreview.value = await previewFixedAssetPosting(cardActionId(row), tenantCode(), '') }
      catch { postingPreview.value = null }
    }
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '资产入账信息加载失败')) }
  finally { postingLoading.value = false }
}
async function refreshPostingPreview() {
  if (!postingAsset.value || !counterpartSubjectCode.value) { postingPreview.value = null; return }
  postingLoading.value = true
  try { postingPreview.value = await previewFixedAssetPosting(cardActionId(postingAsset.value), tenantCode(), counterpartSubjectCode.value) }
  catch (error) { postingPreview.value = null; ElMessage.error(getApiErrorMessage(error, '凭证预览失败')) }
  finally { postingLoading.value = false }
}
async function confirmPosting() {
  if (!postingAsset.value || !postingPreview.value) return
  postingLoading.value = true
  try {
    postingStatus.value = await confirmFixedAssetPosting(cardActionId(postingAsset.value), tenantCode(), counterpartSubjectCode.value)
    ElMessage.success('已生成一张草稿凭证'); await load()
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '资产入账失败')) }
  finally { postingLoading.value = false }
}
async function syncPosting() {
  if (!postingAsset.value || !postingStatus.value) return
  const reviewed = postingStatus.value.postingStatus === 'REVIEWED'
  try {
    await ElMessageBox.confirm(reviewed ? '系统将先退回已复核凭证，再按当前资产信息更新原草稿。是否继续？' : '将以当前资产信息更新原草稿凭证，不会新建凭证。是否继续？', '同步确认', { type: 'warning' })
    postingLoading.value = true
    postingStatus.value = await synchronizeFixedAssetPosting(cardActionId(postingAsset.value), tenantCode(), counterpartSubjectCode.value, true)
    ElMessage.success('关联草稿已同步更新'); await load()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '关联凭证同步失败'))
  } finally { postingLoading.value = false }
}
function goLinkedVoucher() {
  if (!postingStatus.value?.linkedVoucherId) return
  const date = postingStatus.value.voucherDate || ''
  const [year, month] = date.split('-')
  window.location.href = `/vouchers?year=${year}&month=${Number(month)}&voucherId=${postingStatus.value.linkedVoucherId}`
}
function goVoucherTemplates() { window.location.href = '/voucher-templates?module=固定资产&type=资产入账' }
function handleSelectionChange(selection: FixedAssetRecord[]) {
  selectedRows.value = selection
  if (labelVisible.value && labelFromSelection) labelVisible.value = false
}
function openWorkload(row: FixedAssetRecord) {
  workloadAsset.value = row
  workloadPeriod.value = new Date().toISOString().slice(0, 7)
  workloadAmount.value = ''
  workloadVisible.value = true
}
function openBatchWorkload() {
  if (!canBatchImportWorkload.value) { ElMessage.warning('请仅勾选工作量法资产'); return }
  const period = new Date().toISOString().slice(0, 7)
  batchWorkloadContent.value = selectedRows.value.map(item => `${item.assetCode},${period},`).join('\n')
  batchWorkloadVisible.value = true
}
async function saveSingleWorkload() {
  if (!workloadAsset.value || !/^\d{4}-\d{2}$/.test(workloadPeriod.value) || workloadAmount.value.trim() === '') { ElMessage.warning('请完整填写会计期间和本期工作量'); return }
  const [year, month] = workloadPeriod.value.split('-').map(Number)
  const workload = Number(workloadAmount.value)
  if (!Number.isFinite(workload) || workload < 0 || month < 1 || month > 12) { ElMessage.warning('会计期间或工作量格式不正确'); return }
  workloadSaving.value = true
  try {
    await saveAssetWorkload({ tenantCode: tenantCode(), assetId: cardActionId(workloadAsset.value), year, month, workload, overwrite: true })
    workloadVisible.value = false
    ElMessage.success('本期工作量已保存')
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '工作量保存失败')) }
  finally { workloadSaving.value = false }
}
async function saveBatchWorkload() {
  if (!canBatchImportWorkload.value) { ElMessage.warning('请仅勾选工作量法资产'); return }
  const allowed = new Map(selectedRows.value.map(item => [item.assetCode, item]))
  const lines = batchWorkloadContent.value.split(/\r?\n/).map(line => line.trim()).filter(Boolean)
  if (!lines.length) { ElMessage.warning('请填写工作量数据'); return }
  try {
    const commands = lines.map((line, index) => {
      const [assetCode, period, workloadText] = line.split(',').map(value => value.trim())
      const asset = allowed.get(assetCode)
      if (!asset) throw new Error(`第 ${index + 1} 行资产未在当前勾选范围内`)
      const [year, month] = period.split('-').map(Number)
      const workload = Number(workloadText)
      if (!/^\d{4}-\d{2}$/.test(period) || !Number.isFinite(workload) || workload < 0 || month < 1 || month > 12) throw new Error(`第 ${index + 1} 行格式不正确`)
      return { tenantCode: tenantCode(), assetId: cardActionId(asset), year, month, workload, overwrite: true }
    })
    workloadSaving.value = true
    await Promise.all(commands.map(command => saveAssetWorkload(command)))
    batchWorkloadVisible.value = false
    ElMessage.success(`已导入 ${commands.length} 条工作量`)
  } catch (error) { ElMessage.error(getApiErrorMessage(error, error instanceof Error ? error.message : '工作量导入失败')) }
  finally { workloadSaving.value = false }
}
function openLabelDialog(row?: FixedAssetRecord, mode: LabelMode = 'ASSET') {
  const scope = captureAssetViewScope()
  if (!scope) return
  try {
    const assetIds = mode === 'ASSET' ? (row ? [row] : selectedRows.value).map(cardActionId) : []
    if (mode === 'ASSET') {
      const message = validateAssetLabelSelection(assetIds)
      if (message) { ElMessage.warning(message); return }
    }
    labelFromSelection = mode === 'ASSET' && !row
    labelDialogScope.value = scope
    labelAssetIds.value = assetIds
    labelTemplateId.value = ''
    labelLayout.value = assetIds.length > 1 ? 'A4' : 'SINGLE'
    labelMode.value = mode
    Object.assign(labelDevice, { device: '', driver: '', configurationId: '' })
    Object.assign(labelCalibration, labelCalibrationDefaults)
    labelVisible.value = true
    labelPending.OUTPUT = readPendingLabelOperation(scope, 'OUTPUT')
    labelPending.CALIBRATE = readPendingLabelOperation(scope, 'CALIBRATE')
    void reloadLabelTemplates(mode === 'ASSET')
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '无法读取所选资产'))
  }
}

function cancelLabelPreview() {
  labelRequest?.abort()
  labelRequest = undefined
  labelLoading.value = false
  labelDocument.value = null
  labelSampleReady.value = false
  labelSamplePrinted.value = false
  labelOfficialDocument.value = null
  labelOutputReady.value = false
  labelDownloadRequest?.abort()
  labelDownloadRequest = undefined
}

function resetLabelCalibrationRead() {
  labelCalibrationRequest?.abort()
  labelCalibrationRequest = undefined
  labelCalibrationLoading.value = false
  labelCalibrationRevision.value = undefined
  Object.assign(labelCalibration, labelCalibrationDefaults)
  Object.assign(labelMeasurements, labelMeasurementDefaults)
}

function openAssetLabelDesigner() {
  const scope = captureAssetViewScope()
  if (!scope || !hasStoredPermission('asset:manage')) return
  labelDesignerScope.value = scope
  labelDesignerVisible.value = true
}

function dismissLabelDialog() {
  labelVisible.value = false
  labelDesignerVisible.value = false
}

function dismissStaleLabelDialog() {
  if ((labelDialogScope.value && !currentAssetViewScope(labelDialogScope.value))
    || (labelDesignerScope.value && !currentAssetViewScope(labelDesignerScope.value))) dismissLabelDialog()
}

function closeLabelSession() {
  cancelLabelPreview()
  labelTemplatesRequest?.abort()
  labelTemplatesRequest = undefined
  labelTemplatesLoading.value = false
  labelTemplates.value = []
  resetLabelCalibrationRead()
  labelOperationRequest?.abort()
  labelOperationRequest = undefined
  labelOperationBusy.value = false
  labelDialogScope.value = null
  labelPending.OUTPUT = null
  labelPending.CALIBRATE = null
}

function currentLabelDialog(scope: AssetViewScope) {
  return labelVisible.value && labelDialogScope.value === scope && currentAssetViewScope(scope)
}

function labelNumericId(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value)
}

async function reloadLabelTemplates(showPreview = false) {
  const scope = labelDialogScope.value
  if (!scope || !currentLabelDialog(scope)) return
  labelTemplatesRequest?.abort()
  const request = new AbortController()
  labelTemplatesRequest = request
  labelTemplatesLoading.value = true
  const current = () => labelTemplatesRequest === request && currentLabelDialog(scope)
  try {
    const templates = await listFixedAssetLabelTemplates(scope.tenant, request.signal)
    if (!current()) return
    labelTemplates.value = templates.filter(template => template.enabled
      && labelNumericId(template.templateId) && labelNumericId(template.templateVersionId) && labelNumericId(template.versionNo))
    if (!labelTemplate.value) {
      const defaultTemplate = labelTemplates.value.find(template => template.builtIn && template.templateCode === 'BARCODE')
        ?? labelTemplates.value[0]
      labelTemplateId.value = defaultTemplate?.templateId ?? ''
    }
    if (showPreview && labelMode.value === 'ASSET') await refreshLabelPreview()
  } catch (error) {
    if (current()) ElMessage.error(getApiErrorMessage(error, '可用的标签模板加载失败'))
  } finally {
    if (labelTemplatesRequest === request) {
      labelTemplatesRequest = undefined
      labelTemplatesLoading.value = false
    }
  }
}

function validLabelHtml(file: FixedAssetFileResult | null | undefined): file is FixedAssetFileResult {
  return file?.contentType?.split(';')[0].trim() === 'text/html'
    && typeof file.content === 'string' && !!file.content.trim()
}

async function refreshLabelPreview() {
  const scope = labelDialogScope.value
  const mode = labelMode.value
  const template = labelTemplate.value
  if (!scope || !currentLabelDialog(scope) || !template || !template.templateVersionId
    || (mode === 'ASSET' && !canPreviewLabels.value) || (mode === 'SAMPLE' && !labelCanSample.value)) return
  const options = { tenantCode: scope.tenant, layout: labelLayout.value }
  cancelLabelPreview()
  if (mode === 'SAMPLE') Object.assign(labelMeasurements, labelMeasurementDefaults)
  const request = new AbortController()
  labelRequest = request
  labelLoading.value = true
  const current = () => labelRequest === request && currentLabelDialog(scope)
  try {
    const file: FixedAssetLabelFile = mode === 'ASSET'
      ? await previewFixedAssetLabels({ ...options, templateId: template.templateId, templateVersionId: template.templateVersionId,
        configuration: labelConfiguration.value, assetIds: [...labelAssetIds.value] }, request.signal)
      : await getFixedAssetLabelCalibrationSample({ ...options, templateId: template.templateId,
        templateVersionId: template.templateVersionId, ...labelCalibration }, request.signal)
    if (!current()) return
    if (!validLabelHtml(file) || (mode === 'ASSET' && (file.templateVersionId !== template.templateVersionId
      || (file.previewId && (!labelNumericId(file.previewId) || !labelNumericId(file.calibrationRevision)))))) {
      throw new Error('标签预览内容不可用')
    }
    labelDocument.value = { mode, file, scope }
  } catch (error) {
    if (current()) ElMessage.error(getApiErrorMessage(error, mode === 'ASSET' ? '资产标签预览失败' : '校准样张生成失败'))
  } finally {
    if (labelRequest === request) {
      labelLoading.value = false
      labelRequest = undefined
    }
  }
}

function markLabelSampleReady(event: Event) {
  const frame = labelSampleFrame.value
  if (frame && event.target === frame && labelFile.value?.mode === 'SAMPLE' && frame.srcdoc === labelFile.value.file.content
    && frame.contentDocument?.URL === 'about:srcdoc') labelSampleReady.value = true
}

function printLabelSample() {
  const document = labelFile.value
  const frame = labelSampleFrame.value
  // 只允许打印通过独立样张接口生成且仍处于当前授权范围的已加载文档。
  if (!labelVisible.value || labelMode.value !== 'SAMPLE' || !labelSampleReady.value || document?.mode !== 'SAMPLE'
    || !currentAssetViewScope(document.scope) || !frame?.contentWindow || frame.srcdoc !== document.file.content) return
  try {
    frame.contentWindow.focus()
    frame.contentWindow.print()
    labelSamplePrinted.value = true
  } catch {
    ElMessage.error('无法打开校准样张的打印对话框')
  }
}

async function loadLabelCalibration() {
  const scope = labelDialogScope.value
  const template = labelTemplate.value
  const configuration = labelConfiguration.value
  if (!scope || !currentLabelDialog(scope) || !template?.versionNo || !configuration || labelOperationBusy.value) return
  labelCalibrationRequest?.abort()
  const request = new AbortController()
  labelCalibrationRequest = request
  labelCalibrationLoading.value = true
  const current = () => labelCalibrationRequest === request && labelMode.value === 'SAMPLE' && currentLabelDialog(scope)
  try {
    const saved = await getFixedAssetLabelCalibration(template.templateId, template.versionNo,
      { tenantCode: scope.tenant, ...configuration }, request.signal)
    if (!current()) return
    if (saved === null) {
      labelCalibrationRevision.value = null
      Object.assign(labelCalibration, labelCalibrationDefaults)
      Object.assign(labelMeasurements, labelMeasurementDefaults)
      return
    }
    const { calibration, calibrationRevision } = saved
    if (!labelNumericId(calibrationRevision) || !calibration) throw new Error('校准修订无法确认')
    const { scaleX, scaleY, offsetXmm, offsetYmm, measuredWidthMm, measuredHeightMm, measuredOffsetXmm, measuredOffsetYmm } = calibration
    const adjustments = { scaleX, scaleY, offsetXmm, offsetYmm }
    const measured = { measuredWidthMm, measuredHeightMm, measuredOffsetXmm, measuredOffsetYmm }
    if (![...Object.values(adjustments), ...Object.values(measured)].every(labelDecimal)) throw new Error('保存的校准值无法确认')
    Object.assign(labelCalibration, adjustments)
    Object.assign(labelMeasurements, measured)
    labelCalibrationRevision.value = calibrationRevision
  } catch (error) {
    if (current()) ElMessage.error(getApiErrorMessage(error, '读取校准失败'))
  } finally {
    if (labelCalibrationRequest === request) {
      labelCalibrationRequest = undefined
      labelCalibrationLoading.value = false
    }
  }
}

function labelDecimal(value: unknown): value is string {
  return typeof value === 'string' && value.length <= 128 && /^[+-]?(?:\d+(?:\.\d*)?|\.\d+)$/.test(value)
}

function labelOperationStorageKey(scope: AssetViewScope, action: LabelAction) {
  return `fms:fixed-asset-label:${JSON.stringify([scope.tenant, scope.login, action])}`
}

function readPendingLabelOperation(scope: AssetViewScope, action: LabelAction) {
  try {
    const stored = window.sessionStorage.getItem(labelOperationStorageKey(scope, action))
    return stored && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(stored) ? stored : null
  } catch {
    return null
  }
}

function rememberLabelOperation(scope: AssetViewScope, action: LabelAction, operationId: string | null) {
  if (labelDialogScope.value === scope) labelPending[action] = operationId
  try {
    const key = labelOperationStorageKey(scope, action)
    if (operationId) window.sessionStorage.setItem(key, operationId)
    else window.sessionStorage.removeItem(key)
  } catch {
    // 当前弹窗仍保留原操作号，供同一会话在这里回查。
  }
}

function labelSubmissionRejected(error: unknown) {
  if (!isAxiosError(error) || !error.response) return false
  const { status, data } = error.response
  return [400, 403, 404, 409, 422].includes(status)
    && typeof data?.requestId === 'string' && !!data.requestId
    && typeof data?.message === 'string' && !!data.message
}

async function submitLabelOperation(scope: AssetViewScope, action: LabelAction,
  send: (operationId: string, signal: AbortSignal) => Promise<FixedAssetLabelOperation>,
  committed: (result: FixedAssetLabelOperation) => void) {
  if (labelOperationBusy.value || labelPending[action] || !currentLabelDialog(scope)) return
  const operationId = crypto.randomUUID()
  const request = new AbortController()
  labelOperationRequest = request
  labelOperationBusy.value = true
  rememberLabelOperation(scope, action, operationId)
  const current = () => labelOperationRequest === request && currentLabelDialog(scope)
  try {
    const result = await send(operationId, request.signal)
    if (!current()) return
    if (result?.operationId === operationId && result.status === 'COMMITTED') {
      rememberLabelOperation(scope, action, null)
      committed(result)
    } else {
      ElMessage.warning('操作结果未知，请查询原操作。')
    }
  } catch (error) {
    if (!current()) return
    if (labelSubmissionRejected(error)) {
      rememberLabelOperation(scope, action, null)
      cancelLabelPreview()
      if (action === 'CALIBRATE') labelCalibrationRevision.value = undefined
      ElMessage.error(getApiErrorMessage(error, '操作未完成，请核对当前版本、权限及设备组合'))
    } else {
      ElMessage.warning('操作结果未知，请查询原操作。')
    }
  } finally {
    if (labelOperationRequest === request) {
      labelOperationRequest = undefined
      labelOperationBusy.value = false
    }
  }
}

async function recoverLabelOperation(action: LabelAction) {
  const scope = labelDialogScope.value
  const operationId = labelPending[action]
  if (!scope || !currentLabelDialog(scope) || !operationId || labelOperationBusy.value) return
  const request = new AbortController()
  labelOperationRequest = request
  labelOperationBusy.value = true
  const current = () => labelOperationRequest === request && currentLabelDialog(scope)
  try {
    const result = await getFixedAssetLabelOperation(scope.tenant, action, operationId, request.signal)
    if (!current()) return
    if (result?.operationId !== operationId || result.status !== 'COMMITTED') {
      ElMessage.warning('原操作结果仍待确认。')
      return
    }
    rememberLabelOperation(scope, action, null)
    cancelLabelPreview()
    if (action === 'CALIBRATE') labelCalibrationRevision.value = undefined
    ElMessage.success(action === 'OUTPUT' ? '原输出已提交。文件随首次成功响应交付。' : '原校准已保存，请重新读取当前校准。')
  } catch (error) {
    if (current()) ElMessage.error(getApiErrorMessage(error, '无法查询原操作'))
  } finally {
    if (labelOperationRequest === request) {
      labelOperationRequest = undefined
      labelOperationBusy.value = false
    }
  }
}

async function saveLabelCalibration() {
  const scope = labelDialogScope.value
  const configuration = labelConfiguration.value
  const template = labelTemplate.value
  const sample = labelFile.value
  if (!scope || !canSaveLabelCalibration.value || !hasStoredPermission('asset:manage')
    || !configuration || !template?.versionNo || sample?.mode !== 'SAMPLE') return
  if (![...Object.values(labelCalibration), ...Object.values(labelMeasurements)].every(labelDecimal)
    || [labelCalibration.scaleX, labelCalibration.scaleY, labelMeasurements.measuredWidthMm, labelMeasurements.measuredHeightMm]
      .some(value => Number(value) <= 0)) {
    ElMessage.error('比例和实测标距须大于零，偏移可填正数、负数或零。')
    return
  }
  const versionNo = template.versionNo
  const requestData = { tenantCode: scope.tenant, ...configuration, ...labelCalibration,
    ...labelMeasurements, expectedCalibrationRevision: labelCalibrationRevision.value ?? undefined }
  await submitLabelOperation(scope, 'CALIBRATE',
    (operationId, signal) => saveFixedAssetLabelCalibration(template.templateId, versionNo, { ...requestData, operationId }, signal),
    result => {
      if (labelFile.value === sample) {
        const revision = result.result?.calibrationRevision
        labelCalibrationRevision.value = labelNumericId(revision) ? revision : undefined
        cancelLabelPreview()
      }
      ElMessage.success('实测校准已保存。')
    })
}

async function prepareLabelOutput() {
  const scope = labelDialogScope.value
  const preview = labelFile.value
  const previewId = preview?.file.previewId
  if (!scope || !canPrepareLabelOutput.value || preview?.mode !== 'ASSET' || !previewId) return
  // 提交只引用服务端冻结的原预览。导航或参数变化后，已提交的迟到文件也不展示。
  await submitLabelOperation(scope, 'OUTPUT',
    (operationId, signal) => submitFixedAssetLabelOutput({ tenantCode: scope.tenant, previewId, operationId }, signal),
    result => {
      if (labelFile.value !== preview) return
      if (!validLabelHtml(result.file)) {
        cancelLabelPreview()
        ElMessage.warning('原输出已提交，当前无法取得该次文件。')
        return
      }
      labelOfficialDocument.value = { preview, file: result.file }
    })
}

function markLabelOutputReady(event: Event) {
  const frame = labelOutputFrame.value
  if (frame && event.target === frame && frame.srcdoc === labelOutputFile.value?.file.content
    && frame.contentDocument?.URL === 'about:srcdoc') labelOutputReady.value = true
}

function printLabelOutput() {
  const output = labelOutputFile.value
  const frame = labelOutputFrame.value
  if (!output || !labelOutputReady.value || !currentLabelDialog(output.preview.scope)
    || !frame?.contentWindow || frame.srcdoc !== output.file.content) return
  try {
    frame.contentWindow.focus()
    frame.contentWindow.print()
  } catch {
    ElMessage.error('无法打开标签的打印对话框')
  }
}

async function downloadLabelOutput() {
  const output = labelOutputFile.value
  if (!output || labelDownloadRequest || !currentLabelDialog(output.preview.scope)) return
  const request = new AbortController()
  labelDownloadRequest = request
  try {
    await downloadFile({
      fileName: output.file.fileName,
      signal: request.signal,
      async loadBlob() {
        if (!currentLabelDialog(output.preview.scope) || labelOutputFile.value !== output) request.abort()
        request.signal.throwIfAborted()
        return new Blob([output.file.content], { type: output.file.contentType })
      }
    })
  } catch (error) {
    if (!request.signal.aborted && !(error instanceof DOMException && error.name === 'AbortError')) {
      ElMessage.error(getApiErrorMessage(error, '标签文件下载失败'))
    }
  } finally {
    if (labelDownloadRequest === request) labelDownloadRequest = undefined
  }
}
function payload(taxAmount: string): FixedAssetPayload {
  const splitAmounts: Pick<FixedAssetPayload, typeof cardCostSplitFields[number][0]> = {}
  for (const [key] of cardCostSplitFields) {
    const entered = enteredCardCost(key)
    if (entered !== null && (!editingCard.value || entered !== savedCardCost(key))) splitAmounts[key] = entered
  }
  return {
    tenantCode: tenantCode(), assetCode: form.assetCode, assetName: form.assetName, categoryCode: form.categoryCode,
    specification: form.specification, manufacturer: form.manufacturer, factoryNumber: form.factoryNumber,
    purchaseDate: form.purchaseDate, capitalizationDate: form.capitalizationDate,
    originalValue: cardDecimal(form.originalValue, '原值') ?? '0',
    taxAmount,
    ...splitAmounts,
    freightAmount: cardDecimal(form.freightAmount, '运费') ?? '0',
    installationAmount: cardDecimal(form.installationAmount, '安装费') ?? '0',
    depreciationMethod: form.depreciationMethod, defaultUsefulYears: Number(form.defaultUsefulYears || 0),
    residualRate: cardDecimal(form.residualRate, '残值率'),
    totalWorkload: form.depreciationMethod === '工作量法' ? cardDecimal(form.totalWorkload, '总工作量') : null,
    autoDepreciationEnabled: form.autoDepreciationEnabled, custodianUserId: form.custodianUserId,
    location: form.location, status: form.status,
    dimensions: cardDimensionsPayload(),
    remark: form.remark
  }
}

function cardDimensionsPayload(): FixedAssetPayload['dimensions'] {
  if (!editingCard.value) {
    return Object.fromEntries(Object.entries(form.dimensions).filter(([, value]) => Boolean(value)))
  }
  const saved = editingCard.value.dimensions ?? {}
  const selected = new Map(Object.entries(saved))
  let changed = false
  for (const code of dimensionCodes.value) {
    const value = form.dimensions[code]
    if ((value || '') === (saved[code] || '')) continue
    changed = true
    if (value) selected.set(code, value)
    else selected.delete(code)
  }
  return changed ? Object.fromEntries(selected) : undefined
}

async function submit() {
  if (!form.assetName || !form.categoryCode || !form.purchaseDate || !form.capitalizationDate || !form.dimensions.DEPARTMENT) { ElMessage.warning('请完整填写必填项'); return }
  if (!validateEnteredCardAmounts()) return
  const taxAmount = cardTaxAmount.value
  if (taxAmount === null) return
  const tenant = tenantCode()
  const generation = tenantQueryContext.generation
  const login = window.localStorage.getItem('fms_login_instance')
  const current = () => !!login && login === window.localStorage.getItem('fms_login_instance')
    && tenant === tenantCode() && generation === tenantQueryContext.generation && !tenantQueryContext.changing
    && hasStoredPermission('asset:manage')
  if (!current()) return
  const target = editingId.value
  const files = [...pendingFiles.value]
  saving.value = true
  try {
    const request = payload(taxAmount)
    const saved = target ? await updateFixedAsset(target, request) : await createFixedAsset(request)
    if (!current() || editingId.value !== target) return
    const savedId = cardActionId(saved)
    if (saved.tenantCode !== tenant || (target && savedId !== target)) {
      throw new Error('资产保存结果与原卡片不一致')
    }
    await Promise.all(files.map(file => uploadFixedAssetAttachment(savedId, tenant, file)))
    if (!current() || editingId.value !== target) return
    ElMessage.success(`资产卡片 ${saved.assetCode} 已保存`); editorVisible.value = false; await load()
  } catch (error) {
    if (current()) ElMessage.error(getApiErrorMessage(error, '资产卡片保存失败'))
  } finally { saving.value = false }
}

function normalizedCardAmount(value: string): string | null {
  const match = /^(\d*)(?:\.(\d*))?$/.exec(value.trim())
  if (!match || (!match[1] && !match[2])) return null
  const whole = match[1].replace(/^0+/, '') || '0'
  const fraction = (match[2] || '').replace(/0+$/, '')
  return fraction ? `${whole}.${fraction}` : whole
}

function enteredCardCost(key: CardCostField) {
  const text = form[key].trim()
  return normalizedCardAmount(text || (key === 'freightAmount' || key === 'installationAmount' ? '0' : ''))
}

function savedCardCost(key: CardCostField) {
  const value = editingCard.value?.[key]
  return value == null ? null : normalizedCardAmount(String(value))
}

function cardCostChanged(key: CardCostField) {
  const entered = enteredCardCost(key)
  return entered !== savedCardCost(key) || (entered === null && form[key].trim() !== '')
}

function missingRequiredTaxSplit() {
  const total = cardTaxAmount.value
  return total === null || (hasEditedCost.value && total !== '0' && taxSplitFields.some(([key]) => enteredCardCost(key) === null))
}

function formatCardCost(units: bigint) {
  const cents = (units + 5_000n) / 10_000n
  return `${(cents / 100n).toLocaleString('zh-CN')}.${String(cents % 100n).padStart(2, '0')}`
}

function cardDetailAmount(value: number | string | null | undefined) {
  if (value == null) return '未知'
  const units = allocationUnits(String(value))
  if (units === null) return '待核'
  const fraction = String(units % 1_000_000n).padStart(6, '0')
  return `${(units / 1_000_000n).toLocaleString('zh-CN')}.${fraction}`
}

function cardDecimal(value: string, label: string): string | null {
  if (!value.trim()) return null
  const normalized = normalizedCardAmount(value)
  if (normalized === null) throw new Error(`${label}须填写非负数值`)
  return normalized
}

function validateEnteredCardAmounts() {
  for (const [key, label] of cardCostFields) {
    const entered = enteredCardCost(key)
    const saved = savedCardCost(key)
    if (key !== 'originalValue' && !form[key].trim() && saved === null) continue
    if (entered === null || (key === 'originalValue' && entered === '0')) {
      ElMessage.warning(key === 'originalValue' ? '原值须填写大于 0 的金额' : `${label}须填写非负金额`)
      return false
    }
    if (entered === saved) continue
    const [whole, fraction = ''] = entered.split('.')
    if (fraction.length > 2 || whole.length > 12) {
      ElMessage.warning(fraction.length > 2 ? `${label}最多保留两位有效小数` : `${label}超出可保存的金额范围`)
      return false
    }
  }
  if (missingRequiredTaxSplit()) {
    ElMessage.warning('请填写可资本化税费和可抵扣税额')
    return false
  }
  if (allocationUnits(cardTaxAmount.value ?? '') === null) {
    ElMessage.warning('购置税合计超出可保存的金额范围')
    return false
  }
  return true
}

async function remove(row: FixedAssetRecord) {
  const tenant = tenantCode()
  const generation = tenantQueryContext.generation
  const login = window.localStorage.getItem('fms_login_instance')
  const current = () => Boolean(login) && login === window.localStorage.getItem('fms_login_instance')
    && !tenantQueryContext.changing && generation === tenantQueryContext.generation
    && tenant === tenantCode() && hasStoredPermission('asset:manage')
  if (!current()) return
  try {
    const assetId = cardActionId(row)
    const precheck = await getFixedAssetDeletePrecheck(assetId, tenant)
    if (!current()) return
    if (precheck.assetId !== assetId || !Array.isArray(precheck.blockers)) {
      ElMessage.error('删除预检结果待核，请刷新后重试')
      return
    }
    if (precheck.blockers.length) {
      const states: Record<string, string> = {
        DRAFT: '草稿', SUBMITTED: '已提交', COMPLETED: '已完成',
        CANCELLED: '已取消', CANCELED: '已取消', PENDING: '待处理', POSTED: '已记账', VOIDED: '已作废'
      }
      const details = precheck.blockers.map(item => {
        const count = item.count === null ? '' : `${item.count} 条，`
        const state = states[item.state] || (/^[\u3400-\u9fff，]+$/.test(item.state) ? item.state : '状态待核')
        return `${item.label}（${count}${state}，见${item.entry}）`
      })
      await ElMessageBox.alert(details.join('；'), '资产卡片暂不能删除')
      return
    }
    await ElMessageBox.confirm(`确认删除资产卡片“${row.assetName}”？`, '删除确认', { type: 'warning' })
    if (!current()) return
    await deleteFixedAsset(assetId, tenant)
    if (!current()) return
    ElMessage.success('资产卡片已删除')
    await load()
  } catch (error) {
    if (current() && error !== 'cancel' && error !== 'close') {
      ElMessage.error(getApiErrorMessage(error, '资产卡片删除失败'))
    }
  }
}
async function saveDimensionConfig() { try { dimensionCodes.value = await updateFixedAssetDimensionConfig(tenantCode(), dimensionSelection.value); dimensionSelection.value = [...dimensionCodes.value]; await Promise.all(dimensionCodes.value.map(loadDimensionValues)); dimensionVisible.value = false; ElMessage.success('资产卡片维度配置已保存') } catch (error) { ElMessage.error(getApiErrorMessage(error, '维度配置保存失败')) } }
async function downloadTemplate(format: 'csv' | 'xlsx') { try { const name = await downloadFile(await downloadFixedAssetTemplate(format)); ElMessage.success(`模板已保存：${name}`) } catch (error) { if ((error as Error).name !== 'AbortError') ElMessage.error(getApiErrorMessage(error, '模板下载失败')) } }
function assetCardRowKey(row: FixedAssetRecord) {
  return row.assetIdText ?? String(row.assetId)
}

function cardActionId(row: FixedAssetRecord) {
  if (row.tenantCode !== tenantCode() || tenantQueryContext.changing) {
    throw new Error('资产卡片所属企业已变化，请刷新列表')
  }
  return fixedAssetIdentifier(row.assetIdText ?? row.assetId)
}

async function runExport(command: 'selected-xlsx' | 'selected-csv' | 'filtered-xlsx' | 'filtered-csv') {
  if (exportingAssets.value || tenantQueryContext.changing || !hasStoredPermission('asset:export')) return
  const tenant = tenantCode()
  const generation = tenantQueryContext.generation
  const login = window.localStorage.getItem('fms_login_instance')
  const current = () => !!login && login === window.localStorage.getItem('fms_login_instance')
    && !tenantQueryContext.changing && generation === tenantQueryContext.generation && tenant === tenantCode()
    && hasStoredPermission('asset:export')
  if (!current()) return

  const format = command.endsWith('xlsx') ? 'xlsx' : 'csv'
  let request: FixedAssetExportInput
  let message: string
  if (command.startsWith('selected-')) {
    const rows = [...selectedRows.value]
    if (!rows.length) { ElMessage.warning('请先勾选资产卡片'); return }
    let assetIds: string[]
    try {
      assetIds = rows.map(cardActionId)
    } catch {
      ElMessage.error('所选资产标识无法准确读取，请改用筛选结果导出')
      return
    }
    request = { tenantCode: tenant, format, scope: 'SELECTED', assetIds }
    message = `导出已勾选的 ${rows.length} 张资产卡片？`
  } else {
    const [purchasedFrom, purchasedThrough] = filters.purchaseDates ?? []
    request = { tenantCode: tenant, format, scope: 'FILTERED', filters: {
      keyword: filters.keyword, categoryCode: filters.categoryCode, departmentCode: filters.departmentCode,
      status: filters.status, fullyDepreciatedOnly: filters.fullyDepreciatedOnly, purchasedFrom, purchasedThrough
    } }
    message = '导出符合当前筛选条件的全部资产卡片？无筛选条件时，范围为本企业全部卡片。'
  }
  exportingAssets.value = true
  try {
    await ElMessageBox.confirm(message, '确认资产导出范围', { confirmButtonText: '确认导出', cancelButtonText: '取消' })
    if (!current()) return
    const artifact = await exportFixedAssets(request)
    if (!current()) return
    if (typeof artifact.rowCount !== 'number' || !Number.isSafeInteger(artifact.rowCount) || artifact.rowCount < 0) {
      throw new Error('资产导出结果无法核实')
    }
    const name = await downloadFile(artifact)
    if (current()) ElMessage.success(`已保存 ${artifact.rowCount} 张资产卡片：${name}`)
  } catch (error) {
    if (current() && error !== 'cancel' && error !== 'close' && (error as Error).name !== 'AbortError') {
      ElMessage.error(getApiErrorMessage(error, '资产导出失败'))
    }
  } finally {
    exportingAssets.value = false
  }
}
function openImport() {
  if (!importIsCurrent(activeImport.value)) {
    resetAssetImportView()
    restoreAssetImport()
  }
  importVisible.value = true
  if (activeImport.value?.batchId && !assetImportPreview.value) void runImport('receipt')
}

function clearAssetImport() {
  const task = activeImport.value
  if (task && importIsCurrent(task)) {
    try {
      window.sessionStorage.removeItem(assetImportStorageKey(task.tenant, task.login))
    } catch { /* 恢复入口仍可在当前页面使用。 */ }
  }
  resetAssetImportView()
}

function resetAssetImportView() {
  activeImport.value = null
  importFile.value = null
  pastedContent.value = ''
  assetImportPreview.value = null
  assetImportReceipt.value = null
  importSubmitted.value = false
}

function assetImportStorageKey(tenant: string, login: string) {
  return `fms:fixed-asset-import:${JSON.stringify([tenant, login])}`
}

function restoreAssetImport() {
  const login = window.localStorage.getItem('fms_login_instance')
  if (!login || !hasStoredPermission('asset:import') || tenantQueryContext.changing) return
  const tenant = tenantCode()
  try {
    const raw = window.sessionStorage.getItem(assetImportStorageKey(tenant, login))
    if (!raw) return
    const saved = JSON.parse(raw) as Partial<SavedAssetImport> | null
    if (!saved || typeof saved.requestKey !== 'string' || !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(saved.requestKey)
      || typeof saved.batchId !== 'string' || !/^[1-9][0-9]{0,18}$/.test(saved.batchId)
      || (saved.kind !== 'file' && saved.kind !== 'paste') || typeof saved.submitted !== 'boolean') return
    activeImport.value = {
      tenant, login, generation: tenantQueryContext.generation, requestKey: saved.requestKey,
      batchId: saved.batchId, kind: saved.kind, source: null
    }
    importSubmitted.value = saved.submitted
  } catch { /* 浏览器存储不可用时沿当前页面恢复。 */ }
}

function rememberAssetImport(task: ActiveAssetImport, submitted: boolean) {
  if (!task.batchId || !importIsCurrent(task)) return
  const saved: SavedAssetImport = { requestKey: task.requestKey, batchId: task.batchId, kind: task.kind, submitted }
  try {
    window.sessionStorage.setItem(assetImportStorageKey(task.tenant, task.login), JSON.stringify(saved))
  } catch { /* 当前页面仍保留原批次。 */ }
}

function selectImportFile(event: Event) {
  const input = event.target as HTMLInputElement
  importFile.value = input.files?.[0] ?? null
  input.value = ''
}

function importIsCurrent(task: ActiveAssetImport | null) {
  return !!task && !tenantQueryContext.changing && task.tenant === tenantCode()
    && task.generation === tenantQueryContext.generation
    && task.login === window.localStorage.getItem('fms_login_instance') && hasStoredPermission('asset:import')
}

function selectedAssetImportSource(kind: AssetImportKind): FixedAssetImportSource | null {
  if (kind === 'file') return importFile.value ? { file: importFile.value } : null
  return pastedContent.value.trim() ? { content: pastedContent.value } : null
}

async function runImport(action: 'preview' | 'confirm' | 'receipt') {
  if (importing.value) return
  if (!activeImport.value && action === 'preview') {
    const kind = importFile.value ? 'file' : 'paste'
    const source = selectedAssetImportSource(kind)
    if (!source) { ElMessage.warning('请选择文件或粘贴导入内容'); return }
    const login = window.localStorage.getItem('fms_login_instance')
    if (!login) return
    activeImport.value = {
      tenant: tenantCode(), generation: tenantQueryContext.generation, login, requestKey: crypto.randomUUID(),
      batchId: null, kind, source
    }
  }
  const task = activeImport.value
  if (!task || !importIsCurrent(task)) return
  importing.value = true
  try {
    if (action === 'preview') {
      if (!task.source || task.batchId) return
      const result = await previewFixedAssetImport(task.tenant, task.requestKey, task.source)
      if (activeImport.value === task && importIsCurrent(task) && result.requestKey === task.requestKey) {
        assetImportPreview.value = result
        activeImport.value = { ...task, batchId: result.batchId }
        rememberAssetImport(activeImport.value, false)
      }
      return
    }
    if (!task.batchId) return
    let receipt: FixedAssetImportReceipt
    if (action === 'confirm') {
      const source = task.source ?? selectedAssetImportSource(task.kind)
      if (!source) {
        ElMessage.warning(task.kind === 'file' ? '请重新选择原文件' : '请重新粘贴原内容')
        return
      }
      importSubmitted.value = true
      rememberAssetImport(task, true)
      receipt = await confirmFixedAssetImport(task.tenant, task.requestKey, task.batchId, source)
    } else {
      receipt = await getFixedAssetImportResult(task.tenant, task.requestKey, task.batchId)
    }
    if (activeImport.value !== task || !importIsCurrent(task)) return
    if (receipt.batchId !== task.batchId || receipt.requestKey !== task.requestKey
      || receipt.preview.batchId !== task.batchId || receipt.preview.requestKey !== task.requestKey) {
      throw new Error('导入批次回执不匹配')
    }
    assetImportPreview.value = receipt.preview
    assetImportReceipt.value = receipt
    if (receipt.status !== 'PROCESSING' || receipt.remainingCount < receipt.preview.rows.length) {
      importSubmitted.value = true
      rememberAssetImport(task, true)
    }
    if (action === 'confirm' && receipt.result.successCount > 0) await load()
  } catch (error) {
    if (activeImport.value === task && importIsCurrent(task)) {
      ElMessage.error(getApiErrorMessage(error, action === 'preview' ? '资产导入预览失败' : '请查询原批次结果后继续'))
    }
  } finally {
    importing.value = false
  }
}
function selectAttachments(event: Event) { pendingFiles.value.push(...Array.from((event.target as HTMLInputElement).files || [])); (event.target as HTMLInputElement).value = '' }
function removePending(file: File) { pendingFiles.value = pendingFiles.value.filter(item => item !== file) }

function assetViewAuthBinding() {
  const storage = window.localStorage
  const login = storage.getItem('fms_login_instance')
  if (!login || !storage.getItem('fms_token')) return ''
  return JSON.stringify([login, storage.getItem('fms_auth_source'),
    storage.getItem(CROSS_SESSION_STORAGE_KEY), storage.getItem('fms_permissions')])
}

function captureAssetViewScope(): AssetViewScope | null {
  const generation = tenantQueryContext.generation
  const tenant = tenantCode()
  const binding = assetViewAuthBinding()
  const storage = window.localStorage
  const login = storage.getItem('fms_login_instance')
  if (!tenant || tenant === 'system' || !binding || !login || tenantQueryContext.changing || !hasStoredPermission('asset:view')
    || storage.getItem(CROSS_SESSION_STORAGE_KEY) !== null || storage.getItem('fms_force_change_password') === 'true') return null
  return { tenant, generation, binding, login }
}

function currentAssetViewScope(scope: AssetViewScope) {
  const current = captureAssetViewScope()
  return current !== null && current.tenant === scope.tenant && current.generation === scope.generation
    && current.binding === scope.binding
}

// 同一卡片重新打开也属于一轮独立请求，列表和下载只接受当前弹窗及授权范围内的响应。
function currentAttachmentScope(scope: AssetAttachmentScope) {
  return scope === attachmentScope.value && scope.tenant === tenantCode()
    && scope.generation === tenantQueryContext.generation && !tenantQueryContext.changing
    && scope.binding === assetViewAuthBinding() && hasStoredPermission('asset:view')
}

watch(attachmentScope, scope => {
  cancelAttachmentReads()
  attachments.value = []
  attachmentError.value = ''
  unlinkingAttachment.value = null
  if (scope) void loadAttachments(scope)
}, { flush: 'sync' })
onBeforeUnmount(cancelAttachmentReads)

function cancelAttachmentReads() {
  attachmentListRequest?.abort()
  attachmentListRequest = undefined
  attachmentLoading.value = false
  attachmentDownloadRequest?.abort()
  attachmentDownloadRequest = undefined
  downloadingAttachment.value = null
}

async function loadAttachments(scope: AssetAttachmentScope) {
  const request = new AbortController()
  attachmentListRequest = request
  attachmentLoading.value = true
  try {
    const assetId = fixedAssetIdentifier(scope.asset)
    const files = await listFixedAssetAttachments(assetId, scope.tenant, request.signal)
    if (request.signal.aborted || !currentAttachmentScope(scope)) return
    if (files.some(file => file.tenantCode !== scope.tenant || fixedAssetIdentifier(file.assetIdText ?? file.assetId) !== assetId)) {
      throw new Error('附件清单与当前卡片不一致')
    }
    attachments.value = files
  } catch (error) {
    if (!request.signal.aborted && currentAttachmentScope(scope)) {
      attachmentError.value = getApiErrorMessage(error, '资产附件加载失败')
    }
  } finally {
    if (attachmentListRequest === request) {
      attachmentListRequest = undefined
      attachmentLoading.value = false
    }
  }
}

async function downloadAttachment(item: FixedAssetAttachment) {
  const scope = attachmentScope.value
  if (!scope || !currentAttachmentScope(scope) || !attachments.value.includes(item)
    || attachmentDownloadRequest || unlinkingAttachment.value) return
  const request = new AbortController()
  attachmentDownloadRequest = request
  downloadingAttachment.value = item
  const checkCurrent = () => {
    if (!currentAttachmentScope(scope) || !attachments.value.includes(item)) request.abort()
    request.signal.throwIfAborted()
  }
  try {
    await downloadFile({
      fileName: item.fileName,
      signal: request.signal,
      async loadBlob() {
        checkCurrent()
        const blob = await downloadFixedAssetAttachment(scope.asset, scope.tenant, item, request.signal)
        checkCurrent()
        return blob
      }
    })
  } catch (error) {
    if (!request.signal.aborted && currentAttachmentScope(scope)
      && !(error instanceof DOMException && error.name === 'AbortError')) {
      ElMessage.error(getApiErrorMessage(error, '资产附件下载失败'))
    }
  } finally {
    if (attachmentDownloadRequest === request) {
      attachmentDownloadRequest = undefined
      downloadingAttachment.value = null
    }
  }
}

async function removeAttachment(item: FixedAssetAttachment) {
  const scope = attachmentScope.value
  if (!scope?.editor || !currentAttachmentScope(scope) || !hasStoredPermission('asset:manage')
    || !attachments.value.includes(item) || attachmentDownloadRequest || unlinkingAttachment.value) return
  unlinkingAttachment.value = item
  try {
    await deleteFixedAssetAttachment(scope.asset, item.attachmentIdText ?? item.attachmentId, scope.tenant)
    if (currentAttachmentScope(scope)) attachments.value = attachments.value.filter(row => row !== item)
  } catch (error) {
    if (currentAttachmentScope(scope)) ElMessage.error(getApiErrorMessage(error, '附件关联解除失败'))
  } finally {
    if (unlinkingAttachment.value === item) unlinkingAttachment.value = null
  }
}
function applyCategoryDefaults(code: string) { const item = categories.value.find(row => row.categoryCode === code); if (!item) return; form.depreciationMethod = item.defaultMethod; form.defaultUsefulYears = String(item.defaultUsefulYears); form.residualRate = String(item.residualRate) }
function resetFilters() { Object.assign(filters, { keyword: '', categoryCode: '', departmentCode: '', status: '', fullyDepreciatedOnly: false, purchaseDates: [] }) }
function amount(value: string | number) { const parsed = Number(value); return Number.isFinite(parsed) ? parsed : 0 }
function money(value: number | string) { return Number(value || 0).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 }) }
function netValue(row: FixedAssetRecord) { return Number(row.capitalizationValue || 0) - Number(row.accumulatedDepreciation || 0) }
function categoryName(code: string) { const item = categories.value.find(row => row.categoryCode === code); return item ? `${item.categoryCode} ${item.categoryName}` : code }
function dimensionLabel(code: string) { return dimensionTypes.value.find(item => item.dimCode === code)?.displayName || code }
function dimensionName(code: string, value?: string) { if (!value) return '-'; const item = (dimensionValues[code] || []).find(row => row.valueCode === value); return item ? item.valueName : value }
function userName(id: number | null) { if (!id) return '-'; return users.value.find(item => item.userId === id)?.realName || String(id) }
function statusName(value: string) { return statuses.find(item => item.value === value)?.label || (value === 'DISPOSED' ? '已处置' : value) }
function statusType(value: string) { return value === 'IN_USE' ? 'success' : value === 'MAINTENANCE' ? 'warning' : 'info' }
function postingName(value: string) { return ({ PENDING: '待入账', DRAFT_CREATED: '已生成草稿', REVIEWED: '凭证已复核', POSTED: '已入账' } as Record<string, string>)[value] || value }
function fileSize(value: number) { return value < 1024 * 1024 ? `${(value / 1024).toFixed(1)}KB` : `${(value / 1024 / 1024).toFixed(1)}MB` }
function futureDate(date: Date) { return date.getTime() > Date.now() }
function beforePurchase(date: Date) { return Boolean(form.purchaseDate) && date.getTime() < new Date(`${form.purchaseDate}T00:00:00`).getTime() }
function selectAmount(event: FocusEvent) { (event.target as HTMLInputElement)?.select() }

watch(() => [route.query.assetId, route.query.tenantCode, tenantQueryContext.generation] as const, async ([asset, tenant], _, onCleanup) => {
  if (scannedDetail) {
    scannedDetail = false
    detailVisible.value = false
    detail.value = null
  }
  if (asset === undefined) return
  const scope = captureAssetViewScope()
  if (!scope) return
  // 资产 ID 只在原企业内解释。旧码或其他企业的码不能按当前列表猜配。
  if (typeof asset !== 'string' || tenant !== scope.tenant) {
    ElMessage.warning('此资产标签无法在当前企业定位')
    return
  }
  const request = new AbortController()
  scanRequest = request
  onCleanup(() => request.abort())
  const current = () => scanRequest === request && !request.signal.aborted && currentAssetViewScope(scope)
    && route.query.assetId === asset && route.query.tenantCode === tenant
  try {
    const assetId = fixedAssetIdentifier(asset)
    const target = await getFixedAssetLabelTarget(assetId, scope.tenant, request.signal)
    if (!current()) return
    if (!target || target.tenantCode !== scope.tenant || fixedAssetIdentifier(target.assetIdText ?? target.assetId) !== assetId) {
      throw new Error('资产标签与实际卡片不匹配')
    }
    detail.value = target
    detailVisible.value = true
    scannedDetail = true
  } catch (error) {
    if (current()) ElMessage.error(getApiErrorMessage(error, '此资产标签无法在当前企业定位'))
  } finally {
    if (scanRequest === request) scanRequest = undefined
  }
}, { immediate: true })

onMounted(() => Promise.all([load(), loadReferences()]))
</script>

<style scoped>
.fixed-asset-page { width: 100%; min-width: 0; overflow: hidden; }
.summary-grid { display: grid; gap: 12px; }
.four-columns { grid-template-columns: repeat(4, minmax(0, 1fr)); }
.summary-item { display: flex; flex-direction: column; gap: 10px; padding: 16px 18px; border: 1px solid #dfe5ef; border-radius: 6px; background: #fff; }
.summary-item span { color: #606266; }
.summary-item strong { color: #303133; font-size: 22px; }
.asset-filter { align-items: flex-end; }
.wide-select { width: 220px; }
.three-columns { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 0 18px; }
.two-columns { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 18px; }
.span-two { grid-column: span 2; }
.form-section-title { margin: 6px 0 16px; padding-bottom: 8px; border-bottom: 1px solid #dcdfe6; font-size: 15px; font-weight: 600; color: #303133; }
.disposal-summary { margin-bottom: 16px; }
.disposal-form { margin-top: 16px; }
.attachment-panel { border: 1px solid #dcdfe6; padding: 12px; min-height: 72px; }
.attachment-row { display: flex; align-items: center; justify-content: space-between; min-height: 34px; border-bottom: 1px solid #ebeef5; }
.hidden-input { display: none; }
.muted-text { margin-left: 12px; color: #909399; font-size: 13px; }
.dimension-options { display: grid; grid-template-columns: repeat(3, 1fr); gap: 14px; margin-top: 18px; }
.import-tools { display: flex; align-items: center; gap: 12px; margin: 16px 0 12px; }
.label-toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; margin-bottom: 12px; }
.label-template-select { width: min(280px, 100%); }
.label-preview-shell { min-height: 260px; border: 1px solid #dcdfe6; background: #f2f4f7; }
.posting-panel { min-height: 180px; }
.posting-toolbar { display: grid; grid-template-columns: minmax(280px, 1fr) auto; gap: 12px; margin: 16px 0; }
.posting-alert { margin-top: 16px; }
.posting-entries { margin-top: 16px; }
.label-preview { display: block; width: 100%; height: 50vh; min-height: 260px; border: 0; background: #fff; }
@media (max-width: 1000px) { .four-columns { grid-template-columns: repeat(2, 1fr); } .three-columns { grid-template-columns: repeat(2, 1fr); } }
@media (max-width: 700px) { .three-columns, .two-columns { grid-template-columns: 1fr; } .span-two { grid-column: auto; } }
</style>
