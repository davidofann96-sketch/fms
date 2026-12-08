<template>
  <section class="external-workspace">
    <header class="workspace-header">
      <div>
        <span class="eyebrow">规则配置目录</span>
        <h2>映射规则</h2>
        <p>以不可变版本把外部业务单据转换为本企业凭证分录；多个分录配置最终生成一张凭证。</p>
      </div>
      <div class="row-actions">
        <el-button @click="load">刷新</el-button>
        <el-button @click="openTypeCatalog">单据类型目录</el-button>
        <el-button v-if="canEditRule" type="primary" @click="openCreate">新建规则草稿</el-button>
      </div>
    </header>

    <el-alert title="规则版本不可变" description="已发布版本只能查看或创建新版本；试算凭证只读取当前配置，不保存草稿、不生成凭证。" type="info" :closable="false" show-icon />

    <el-table v-loading="loading" :data="rows" border empty-text="暂无映射规则">
      <el-table-column label="单据类型" min-width="180"><template #default="{ row }">{{ documentTypeLabel(row.documentType) }}</template></el-table-column>
      <el-table-column prop="sourceCode" label="来源系统" min-width="140" />
      <el-table-column label="规则编号" width="125"><template #default="{ row }">规则 {{ row.stableRuleId }}</template></el-table-column>
      <el-table-column label="规则版本" width="110"><template #default="{ row }">V{{ row.version }}</template></el-table-column>
      <el-table-column label="生效区间" min-width="190"><template #default="{ row }">{{ effectiveRange(row) }}</template></el-table-column>
      <el-table-column label="更新时间" min-width="170"><template #default="{ row }">{{ formatDateTime(row.updateTime || row.publishTime || row.createTime) }}</template></el-table-column>
      <el-table-column prop="priority" label="优先级" width="90" />
      <el-table-column label="状态" width="100"><template #default="{ row }"><el-tag :type="statusTag(row.status)">{{ statusLabel(row.status) }}</el-tag></template></el-table-column>
      <el-table-column label="分录配置" min-width="190"><template #default="{ row }">{{ row.entries?.length || 0 }} 条 · {{ balanceHint(row) }}</template></el-table-column>
      <el-table-column label="操作" min-width="430" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" link type="primary" @click="openView(row)">查看</el-button>
            <el-button v-if="canEditRule" size="small" link type="primary" @click="simulate(row)">试算凭证</el-button>
            <el-button v-if="canEditRule && row.status === 'DRAFT'" size="small" link @click="openEdit(row)">编辑</el-button>
            <el-button v-if="canEditRule && row.status === 'DRAFT'" size="small" link type="danger" @click="deleteDraft(row)">删除草稿</el-button>
            <el-button v-if="canPublishRule && row.status === 'DRAFT'" size="small" type="primary" @click="publish(row)">发布</el-button>
            <el-button v-if="canEditRule && row.status !== 'DRAFT' && row.status !== 'RETIRED'" size="small" link @click="copyDraft(row)">创建新版本</el-button>
            <el-button v-if="canPublishRule && row.status === 'PUBLISHED'" size="small" link type="warning" @click="retire(row)">停用</el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="editorVisible" :title="editingVersionId ? '编辑规则草稿' : '新建规则草稿'" width="980px" :close-on-click-modal="false">
      <el-form :model="form" label-width="110px">
        <el-alert v-if="editingVersionId" title="仅允许编辑草稿；已发布版本请使用“创建新版本”。" type="warning" :closable="false" show-icon />
        <div class="form-grid">
          <el-form-item label="规则编号"><el-input :model-value="form.stableRuleId ? `规则 ${form.stableRuleId}` : '保存后生成'" disabled /></el-form-item>
          <el-form-item label="来源系统" required><el-input v-model.trim="form.sourceCode" placeholder="例如 order-system" /></el-form-item>
          <el-form-item label="单据类型" required>
            <el-select v-model="form.documentType" class="form-control" filterable placeholder="从类型目录选择">
              <el-option v-for="option in publishedDocumentTypeOptions" :key="`${option.code}-${option.schemaVersion}`" :label="`${option.name}（${option.code}）·${accountingImpactName(option.accountingImpact)}`" :value="option.code" />
            </el-select>
          </el-form-item>
          <el-form-item label="开始日期" required><el-date-picker v-model="form.effectiveFrom" type="date" value-format="YYYY-MM-DD" class="form-control" /></el-form-item>
          <el-form-item label="结束日期"><el-date-picker v-model="form.effectiveTo" type="date" value-format="YYYY-MM-DD" class="form-control" placeholder="不填表示持续有效" /></el-form-item>
          <el-form-item label="优先级" required><el-input-number v-model="form.priority" :min="0" :max="9999" /></el-form-item>
        </div>

        <el-alert v-if="fieldErrors.length" type="warning" :closable="false" show-icon title="请补充以下内容"><ul class="error-list"><li v-for="error in fieldErrors" :key="error">{{ error }}</li></ul></el-alert>
        <el-divider content-position="left">匹配条件（全部满足才生效）</el-divider>
         <div v-for="(condition, index) in form.conditions" :key="index" class="condition-row">
           <el-select v-model="condition.field" filterable clearable placeholder="选择匹配字段" class="form-control">
             <el-option v-for="field in conditionFieldOptions" :key="field.value" :label="field.label" :value="field.value" />
           </el-select>
           <el-select v-model="condition.operator" placeholder="条件"><el-option label="等于" value="EQUALS" /><el-option label="属于" value="IN" /><el-option label="存在" value="EXISTS" /><el-option label="不存在" value="NOT_EXISTS" /><el-option label="数值区间" value="RANGE" /></el-select>
          <el-input v-model.trim="condition.valuesText" placeholder="多个值用逗号分隔" />
          <el-button link type="danger" @click="form.conditions.splice(index, 1)">删除</el-button>
        </div>
        <el-button plain size="small" @click="addCondition">新增条件</el-button>

        <el-divider content-position="left">分录聚合与金额</el-divider>
        <div v-for="(entry, index) in form.entries" :key="index" class="entry-card">
          <div class="entry-header"><strong>分录 {{ index + 1 }}</strong><el-button v-if="form.entries.length > 1" link type="danger" @click="form.entries.splice(index, 1)">删除</el-button></div>
          <div class="entry-grid">
            <el-form-item label="科目" required><el-select v-model="entry.subjectCode" filterable :loading="subjectLoading" placeholder="选择启用末级科目" class="form-control"><template v-for="subject in subjectOptions" :key="subject.subjectCode"><el-option v-if="subject.leaf && subject.enabled" :label="`${subject.subjectCode} ${subject.subjectName}`" :value="subject.subjectCode" /></template></el-select></el-form-item>
            <el-form-item label="方向" required><el-select v-model="entry.direction" class="form-control"><el-option label="借方" value="DEBIT" /><el-option label="贷方" value="CREDIT" /></el-select></el-form-item>
            <el-form-item label="聚合方式" required><el-select v-model="entry.aggregation" class="form-control"><el-option label="整单汇总" value="DOCUMENT" /><el-option label="逐行生成" value="EACH_LINE" /><el-option label="按物料分组" value="GROUP_BY_ITEM" /></el-select><small class="form-help">多个分录最终生成一张凭证。</small></el-form-item>
             <el-form-item v-if="entry.aggregation === 'GROUP_BY_ITEM'" label="分组字段"><el-select v-model="entry.groupBy" filterable clearable placeholder="选择明细分组字段" class="form-control"><el-option v-for="field in groupByFieldOptions" :key="field.value" :label="field.label" :value="field.value" /></el-select></el-form-item>
            <el-form-item label="金额来源" required><el-select v-model="entry.amountSource" class="form-control"><el-option label="单据总额" value="TOTAL" /><el-option label="单据净额" value="NET" /><el-option label="税额" value="TAX" /><el-option label="明细金额" value="LINE_AMOUNT" /><el-option label="数量×单价" value="QUANTITY_X_PRICE" /><el-option label="固定金额" value="FIXED" /></el-select></el-form-item>
            <el-form-item v-if="entry.amountSource === 'FIXED'" label="固定金额" required><el-input-number v-model="entry.fixedAmount" :min="0" :precision="2" /></el-form-item>
            <el-form-item label="摘要模板"><el-input v-model.trim="entry.summaryTemplate" placeholder="可选，如采购入库" /></el-form-item>
          </div>
        </div>
        <el-button plain @click="addEntry">新增分录</el-button>
      </el-form>
      <template #footer><el-button @click="editorVisible = false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存规则草稿</el-button></template>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="规则详情" width="820px">
      <div v-if="selectedRule" class="detail-stack">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="规则编号">规则 {{ selectedRule.stableRuleId }}</el-descriptions-item><el-descriptions-item label="规则版本">V{{ selectedRule.version }}</el-descriptions-item>
          <el-descriptions-item label="来源系统">{{ selectedRule.sourceCode }}</el-descriptions-item><el-descriptions-item label="单据类型">{{ documentTypeLabel(selectedRule.documentType) }}</el-descriptions-item>
          <el-descriptions-item label="生效区间">{{ effectiveRange(selectedRule) }}</el-descriptions-item><el-descriptions-item label="状态">{{ statusLabel(selectedRule.status) }}</el-descriptions-item>
          <el-descriptions-item label="创建人">{{ personLabel(selectedRule.createdBy) }}</el-descriptions-item><el-descriptions-item label="修改人">{{ personLabel(selectedRule.modifiedBy) }}</el-descriptions-item>
          <el-descriptions-item label="发布人">{{ personLabel(selectedRule.publishedBy) }}</el-descriptions-item><el-descriptions-item label="创建时间">{{ formatDateTime(selectedRule.createTime) }}</el-descriptions-item>
          <el-descriptions-item label="发布时间">{{ formatDateTime(selectedRule.publishTime) }}</el-descriptions-item><el-descriptions-item label="更新时间">{{ formatDateTime(selectedRule.updateTime || selectedRule.publishTime || selectedRule.createTime) }}</el-descriptions-item>
          <el-descriptions-item label="复制来源" :span="2">{{ copySourceLabel(selectedRule) }}</el-descriptions-item>
        </el-descriptions>
         <section class="detail-card"><h3>匹配条件</h3><el-table :data="selectedRule.conditions || []" size="small" border empty-text="无额外条件"><el-table-column label="字段"><template #default="{ row }">{{ ruleFieldLabel(row.field) }}</template></el-table-column><el-table-column label="条件" width="110"><template #default="{ row }">{{ operatorName(row.operator) }}</template></el-table-column><el-table-column prop="values" label="匹配值" /></el-table></section>
         <section class="detail-card"><h3>分录与金额</h3><el-table :data="selectedRule.entries || []" size="small" border><el-table-column prop="sequence" label="序号" width="70" /><el-table-column prop="subjectCode" label="科目" /><el-table-column label="方向" width="90"><template #default="{ row }">{{ directionName(row.direction) }}</template></el-table-column><el-table-column label="聚合方式" width="110"><template #default="{ row }">{{ aggregationName(row.aggregation) }}</template></el-table-column><el-table-column label="分组字段" width="180"><template #default="{ row }">{{ ruleFieldLabel(row.groupBy) }}</template></el-table-column><el-table-column label="金额来源"><template #default="{ row }">{{ amountSourceName(row.amountSource) }}</template></el-table-column></el-table><p class="form-help">以上多个分录由同一条外部单据生成一张凭证。</p></section>
        <section class="detail-card"><h3>变更历史</h3><el-table :data="selectedRule.history || []" size="small" border empty-text="暂无变更历史"><el-table-column prop="version" label="版本" width="75"><template #default="{ row }">V{{ row.version }}</template></el-table-column><el-table-column prop="action" label="操作" min-width="180" /><el-table-column label="状态变化" min-width="145"><template #default="{ row }">{{ historyTransition(row) }}</template></el-table-column><el-table-column label="操作人" min-width="130"><template #default="{ row }">{{ row.actor || personLabel(row.actorId) }}</template></el-table-column><el-table-column label="操作时间" min-width="170"><template #default="{ row }">{{ formatDateTime(row.occurredAt) }}</template></el-table-column><el-table-column label="复制来源" min-width="145"><template #default="{ row }">{{ row.sourceVersionId ? `版本 ID ${row.sourceVersionId}` : '-' }}</template></el-table-column></el-table><p class="form-help">历史按现有审计记录和规则版本链整理，只读保留；复制、发布、停用和草稿变更不会覆盖旧版本。</p></section>
      </div>
      <template #footer><el-button type="primary" @click="detailVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="simulationVisible" title="试算凭证" width="980px">
      <el-alert title="试算不会保存规则或生成凭证" description="仅按当前规则和输入金额计算借贷分录；多个分录生成一张凭证。" type="info" :closable="false" show-icon />
      <el-form :inline="true" class="simulation-form"><el-form-item label="模拟业务日期"><el-date-picker v-model="simulation.businessDate" type="date" value-format="YYYY-MM-DD" /></el-form-item><el-form-item label="单据总额"><el-input-number v-model="simulation.amount" :min="0.01" :precision="2" /></el-form-item><el-form-item label="税额"><el-input-number v-model="simulation.taxAmount" :min="0" :precision="2" /></el-form-item></el-form>
      <div class="simulation-detail-header"><strong>试算明细</strong><el-button v-if="canEditRule" plain size="small" @click="addSimulationDetail">新增试算明细</el-button></div>
      <el-table :data="simulation.details" size="small" border empty-text="整单汇总规则可不填写明细">
        <el-table-column label="行号" width="110"><template #default="{ row }"><el-input v-model.trim="row.lineNo" placeholder="如 1" /></template></el-table-column>
        <el-table-column label="物料编码" min-width="145"><template #default="{ row }"><el-input v-model.trim="row.itemCode" placeholder="分组时必填" /></template></el-table-column>
        <el-table-column label="物料名称" min-width="145"><template #default="{ row }"><el-input v-model.trim="row.itemName" /></template></el-table-column>
        <el-table-column label="数量" width="125"><template #default="{ row }"><el-input-number v-model="row.quantity" :min="0" :precision="2" controls-position="right" /></template></el-table-column>
        <el-table-column label="单价" width="125"><template #default="{ row }"><el-input-number v-model="row.unitPrice" :min="0" :precision="2" controls-position="right" /></template></el-table-column>
        <el-table-column label="明细金额" width="125"><template #default="{ row }"><el-input-number v-model="row.amount" :min="0" :precision="2" controls-position="right" /></template></el-table-column>
        <el-table-column label="操作" width="75"><template #default="{ $index }"><el-button v-if="canEditRule" link type="danger" @click="simulation.details.splice($index, 1)">删除</el-button></template></el-table-column>
      </el-table>
      <el-alert v-if="simulationResult" :type="simulationResult.balanced ? 'success' : 'error'" :closable="false" :title="simulationResult.balanced ? '借贷平衡' : '借贷不平衡，请修正规则后再发布'" />
      <el-table v-if="simulationResult" :data="simulationResult.entries" size="small" border class="simulation-table"><el-table-column prop="sequence" label="序号" width="70" /><el-table-column prop="subjectCode" label="科目" /><el-table-column label="方向" width="80"><template #default="{ row }">{{ directionName(row.direction) }}</template></el-table-column><el-table-column label="合并依据"><template #default="{ row }">{{ aggregationKeyName(row.aggregationKey) }}</template></el-table-column><el-table-column label="金额" width="120"><template #default="{ row }">{{ money(row.amount) }}</template></el-table-column></el-table>
      <div v-if="simulationResult" class="totals"><span>借方：{{ money(simulationResult.debit) }}</span><span>贷方：{{ money(simulationResult.credit) }}</span></div>
      <template #footer><el-button @click="simulationVisible = false">关闭</el-button><el-button v-if="canEditRule" type="primary" :loading="simulating" @click="runSimulation">重新试算</el-button></template>
    </el-dialog>

    <el-dialog v-model="typeCatalogVisible" title="单据类型目录" width="1120px" @open="loadDocumentTypes">
      <div class="catalog-toolbar">
        <span>系统标准类型复制后形成企业草稿，可独立维护且不影响系统模板；企业自定义类型先保存为草稿，发布后才能接收该类型单据。</span>
        <el-button v-if="canEditRule" type="primary" @click="openTypeCreate">新增自定义类型</el-button>
      </div>
      <el-table v-loading="typeLoading" :data="documentTypeOptions" border empty-text="暂无单据类型">
        <el-table-column prop="code" label="类型编码" min-width="170" />
        <el-table-column prop="name" label="类型名称" min-width="160" />
        <el-table-column prop="schemaVersion" label="字段模型版本" width="120" />
        <el-table-column label="会计影响" width="130"><template #default="{ row }">{{ accountingImpactName(row.accountingImpact) }}</template></el-table-column>
        <el-table-column label="来源" width="100"><template #default="{ row }">{{ row.sourceKind === 'SYSTEM' ? '系统标准' : '企业自定义' }}</template></el-table-column>
        <el-table-column label="状态" width="100"><template #default="{ row }"><el-tag :type="typeStatusTag(row.status)">{{ typeStatusName(row.status) }}</el-tag></template></el-table-column>
        <el-table-column label="引用" width="80"><template #default="{ row }">{{ row.referenceCount || 0 }}</template></el-table-column>
        <el-table-column label="字段数" width="80"><template #default="{ row }">{{ row.fields?.length || 0 }}</template></el-table-column>
        <el-table-column label="操作" min-width="410" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button size="small" link type="primary" @click="openTypeDetail(row)">查看详情</el-button>
              <el-button size="small" link @click="openTypeReferences(row)">引用记录</el-button>
              <el-button v-if="canEditRule && row.sourceKind === 'SYSTEM' && row.schemaVersion === 1" size="small" link type="primary" :loading="typeCopyingKey === documentTypeKey(row)" :disabled="Boolean(typeCopyingKey)" @click="copySystemType(row)">复制为企业草稿</el-button>
              <el-button v-if="canEditRule && row.sourceKind === 'ENTERPRISE' && row.status === 'DRAFT'" size="small" link @click="openTypeEdit(row)">编辑草稿</el-button>
              <el-button v-if="canPublishRule && row.sourceKind === 'ENTERPRISE' && row.status === 'DRAFT'" size="small" type="primary" @click="publishType(row)">发布</el-button>
              <el-button v-if="canEditRule && row.sourceKind === 'ENTERPRISE' && row.status === 'DRAFT'" size="small" link type="danger" @click="deleteTypeDraft(row)">删除草稿</el-button>
              <el-button v-if="canEditRule && row.sourceKind === 'ENTERPRISE' && row.status !== 'DRAFT'" size="small" link @click="copyType(row)">创建新字段版本</el-button>
              <el-button v-if="canPublishRule && row.sourceKind === 'ENTERPRISE' && row.status === 'PUBLISHED'" size="small" link type="warning" @click="retireType(row)">停用类型</el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
      <template #footer><el-button type="primary" @click="typeCatalogVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="typeDetailVisible" title="单据类型详情" width="820px">
      <div v-if="selectedType" class="detail-stack">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="类型名称">{{ selectedType.name }}</el-descriptions-item>
          <el-descriptions-item label="类型编码">{{ selectedType.code }}</el-descriptions-item>
          <el-descriptions-item label="字段模型版本">V{{ selectedType.schemaVersion }}</el-descriptions-item>
          <el-descriptions-item label="会计影响">{{ accountingImpactName(selectedType.accountingImpact) }}</el-descriptions-item>
          <el-descriptions-item label="来源">{{ selectedType.sourceKind === 'SYSTEM' ? '系统标准' : '企业自定义' }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ typeStatusName(selectedType.status) }}</el-descriptions-item>
        </el-descriptions>
        <section class="detail-card"><h3>字段定义</h3><el-table :data="selectedType.fields || []" size="small" border><el-table-column prop="name" label="字段名" /><el-table-column label="类型"><template #default="{ row }">{{ fieldTypeName(row.type) }}</template></el-table-column><el-table-column label="必填"><template #default="{ row }">{{ row.required ? '是' : '否' }}</template></el-table-column><el-table-column label="长度/精度"><template #default="{ row }">{{ fieldConstraint(row) }}</template></el-table-column></el-table></section>
        <p class="form-help">已引用版本保留历史快照；后续字段变化请创建新字段版本，不能覆盖已发布版本。</p>
      </div>
      <template #footer><el-button @click="typeDetailVisible = false">关闭</el-button><el-button v-if="selectedType" @click="openTypeReferences(selectedType)">查看引用记录</el-button></template>
    </el-dialog>

    <el-dialog v-model="typeReferencesVisible" title="单据类型引用记录" width="760px">
      <el-alert title="引用记录只读" description="规则和外部单据版本引用后，类型历史不能硬删除；停用或发布新字段版本不会改写历史数据。" type="info" :closable="false" show-icon />
      <el-table v-loading="typeReferencesLoading" :data="typeReferences" border empty-text="暂无引用记录" class="references-table"><el-table-column label="引用来源" width="150"><template #default="{ row }">{{ referenceTypeName(row.referenceType) }}</template></el-table-column><el-table-column prop="referenceId" label="引用编号" width="180" /><el-table-column prop="description" label="说明" /></el-table>
      <template #footer><el-button type="primary" @click="typeReferencesVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="typeEditorVisible" :title="editingTypeKey ? '编辑企业单据类型草稿' : '新增自定义单据类型'" width="900px" :close-on-click-modal="false">
      <el-alert title="企业新增类型编码必须以 CUSTOM_ 开头；已发布版本不可直接覆盖。" description="系统标准类型复制后保留标准编码，可独立维护；订单、报价等仅业务参考类型不会自动生成凭证，选择“凭证来源”需由具备发布权限的财务主管发布。" type="info" :closable="false" show-icon />
      <el-alert v-if="typeFieldErrors.length" type="warning" :closable="false" show-icon title="请补充以下类型信息"><ul class="error-list"><li v-for="error in typeFieldErrors" :key="error">{{ error }}</li></ul></el-alert>
      <el-form :model="typeForm" label-width="120px" class="type-form">
        <el-form-item label="类型编码" required><el-input v-model.trim="typeForm.code" placeholder="例如 CUSTOM_SERVICE" :disabled="Boolean(editingTypeKey)" /></el-form-item>
        <el-form-item label="类型名称" required><el-input v-model.trim="typeForm.name" placeholder="企业可识别名称" /></el-form-item>
        <el-form-item label="会计影响" required><el-select v-model="typeForm.accountingImpact" class="form-control"><el-option label="仅业务参考（不生成凭证）" value="REFERENCE_ONLY" /><el-option label="凭证来源（可按规则制证）" value="VOUCHER_SOURCE" /></el-select></el-form-item>
        <el-form-item label="字段模型版本" required><el-input-number v-model="typeForm.schemaVersion" :min="1" :disabled="Boolean(editingTypeKey)" /></el-form-item>
      </el-form>
      <el-divider content-position="left">字段定义</el-divider>
      <div v-for="(field, index) in typeForm.fields" :key="index" class="field-row">
        <el-input v-model.trim="field.name" placeholder="字段名称" />
        <el-select v-model="field.type" placeholder="字段类型"><el-option v-for="option in fieldTypeOptions" :key="option.value" :label="option.label" :value="option.value" /></el-select>
        <el-checkbox v-model="field.required">必填</el-checkbox>
        <el-input-number v-if="field.type === 'STRING'" v-model="field.maxLength" :min="1" placeholder="长度" />
        <el-input-number v-if="field.type === 'DECIMAL'" v-model="field.precision" :min="1" placeholder="精度" />
        <el-input-number v-if="field.type === 'DECIMAL'" v-model="field.scale" :min="0" placeholder="小数位" />
        <el-button v-if="canEditRule" link type="danger" @click="typeForm.fields.splice(index, 1)">删除</el-button>
      </div>
      <el-button v-if="canEditRule" plain size="small" @click="addTypeField">新增字段</el-button>
      <template #footer><el-button @click="typeEditorVisible = false">取消</el-button><el-button v-if="canEditRule" type="primary" :loading="typeSaving" @click="saveDocumentType">保存类型草稿</el-button></template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  copyExternalDocumentType, copyExternalRuleVersion, createExternalDocumentType, createExternalRuleVersion, deleteExternalDocumentTypeDraft, deleteExternalRuleDraft, ExternalDocumentTypeCreatePayload,
  ExternalDocumentTypeRecord, ExternalRuleConditionRecord, ExternalRuleSimulationRecord, ExternalRuleVersionDraftPayload, ExternalRuleVersionRecord,
  getApiErrorMessage, getExternalDocumentType, getExternalRuleVersion, listAccountingSubjects, listExternalDocumentTypeReferences, listExternalDocumentTypes, listExternalRuleVersions, publishExternalDocumentType, publishExternalRuleVersion,
  retireExternalDocumentType, retireExternalRuleVersion, simulateExternalRuleVersion, updateExternalDocumentType, updateExternalRuleVersion, type AccountingSubject
} from '../api/p1'
import { hasStoredPermission } from '../utils/stored-permission'

type ConditionDraft = ExternalRuleConditionRecord & { valuesText: string }
type EntryDraft = { sequence: number; subjectCode: string; direction: 'DEBIT' | 'CREDIT'; amountSource: string; fixedAmount: number | null; summaryTemplate: string; aggregation: 'DOCUMENT' | 'EACH_LINE' | 'GROUP_BY_ITEM'; groupBy: string | null }
type TypeFieldDraft = ExternalDocumentTypeCreatePayload['fields'][number]
type SimulationDetailDraft = { lineNo: string; itemCode: string; itemName: string; quantity: number | null; unitPrice: number | null; amount: number | null }
type RuleFieldOption = { value: string; label: string; area: '单据头' | '明细' | '当前类型' }

const COMMON_RULE_FIELDS: RuleFieldOption[] = [
  { value: 'request_id', label: '请求标识（request_id）', area: '单据头' },
  { value: 'source_no', label: '外部单据编号（source_no）', area: '单据头' },
  { value: 'source_version', label: '外部版本（source_version）', area: '单据头' },
  { value: 'action', label: '动作（action）', area: '单据头' },
  { value: 'doc_type', label: '单据类型（doc_type）', area: '单据头' },
  { value: 'schema_version', label: '字段模型版本（schema_version）', area: '单据头' },
  { value: 'biz_date', label: '业务日期（biz_date）', area: '单据头' },
  { value: 'currency', label: '币种（currency）', area: '单据头' },
  { value: 'amount', label: '单据总额（amount）', area: '单据头' },
  { value: 'tax_amount', label: '税额（tax_amount）', area: '单据头' },
  { value: 'summary', label: '摘要（summary）', area: '单据头' },
  { value: 'line_no', label: '明细行号（line_no）', area: '明细' },
  { value: 'item_code', label: '业务编码（item_code）', area: '明细' },
  { value: 'item_name', label: '业务名称（item_name）', area: '明细' },
  { value: 'quantity', label: '数量（quantity）', area: '明细' },
  { value: 'unit_price', label: '单价（unit_price）', area: '明细' },
  { value: 'amount', label: '明细金额（amount）', area: '明细' }
]

const rows = ref<ExternalRuleVersionRecord[]>([])
const documentTypeOptions = ref<ExternalDocumentTypeRecord[]>([])
const subjects = ref<AccountingSubject[]>([])
const loading = ref(false); const saving = ref(false); const subjectLoading = ref(false); const simulating = ref(false); const typeLoading = ref(false); const typeSaving = ref(false)
const editorVisible = ref(false); const detailVisible = ref(false); const simulationVisible = ref(false); const typeCatalogVisible = ref(false); const typeEditorVisible = ref(false); const typeDetailVisible = ref(false); const typeReferencesVisible = ref(false)
const editingVersionId = ref<number | null>(null); const selectedRule = ref<ExternalRuleVersionRecord | null>(null); const simulationVersionId = ref<number | null>(null); const simulationResult = ref<ExternalRuleSimulationRecord | null>(null); const fieldErrors = ref<string[]>([])
const typeFieldErrors = ref<string[]>([])
const editingTypeKey = ref<string | null>(null); const typeCopyingKey = ref<string | null>(null); const selectedType = ref<ExternalDocumentTypeRecord | null>(null); const typeReferences = ref<NonNullable<ExternalDocumentTypeRecord['references']>>([]); const typeReferencesLoading = ref(false)
const canEditRule = computed(() => hasStoredPermission('external:rule:edit'))
const canPublishRule = computed(() => hasStoredPermission('external:rule:publish'))
const form = reactive({ stableRuleId: null as number | null, sourceCode: '', documentType: '', effectiveFrom: new Date().toISOString().slice(0, 10), effectiveTo: '', priority: 100, conditions: [] as ConditionDraft[], entries: [] as EntryDraft[] })
const simulation = reactive<{ businessDate: string; amount: number; taxAmount: number; details: SimulationDetailDraft[] }>({ businessDate: new Date().toISOString().slice(0, 10), amount: 100, taxAmount: 0, details: [] })
const typeForm = reactive<{ code: string; name: string; schemaVersion: number; accountingImpact: 'VOUCHER_SOURCE' | 'REFERENCE_ONLY'; fields: TypeFieldDraft[] }>({ code: 'CUSTOM_', name: '', schemaVersion: 1, accountingImpact: 'REFERENCE_ONLY', fields: [] })
const fieldTypeOptions = [{ value: 'STRING', label: '文本' }, { value: 'INTEGER', label: '整数' }, { value: 'DECIMAL', label: '小数' }, { value: 'DATE', label: '日期' }, { value: 'BOOLEAN', label: '是/否' }]
const subjectOptions = subjects
const publishedDocumentTypeOptions = computed(() => documentTypeOptions.value.filter((item) => item.status === 'PUBLISHED'))
const documentTypeFieldOptions = (documentType?: string | null): RuleFieldOption[] => {
  const documentTypeRecord = documentTypeOptions.value.find((item) => item.code === documentType)
  return (documentTypeRecord?.fields || [])
    .map((field) => field.name?.trim())
    .filter((value): value is string => Boolean(value))
    .map((value) => ({ value, label: `自定义字段（${value}）`, area: '当前类型' as const }))
}
const mergeRuleFieldOptions = (base: RuleFieldOption[], extra: RuleFieldOption[]) => {
  const seen = new Set<string>()
  return [...base, ...extra].filter((field) => {
    if (seen.has(field.value)) return false
    seen.add(field.value)
    return true
  })
}
const selectedDocumentType = computed(() => documentTypeOptions.value.find((item) => item.code === form.documentType))
const allRuleFieldOptions = computed(() => mergeRuleFieldOptions(COMMON_RULE_FIELDS, documentTypeFieldOptions(form.documentType)))
const conditionFieldOptions = computed(() => allRuleFieldOptions.value)
const groupByFieldOptions = computed(() => mergeRuleFieldOptions(COMMON_RULE_FIELDS.filter((field) => field.area === '明细'), documentTypeFieldOptions(form.documentType)))
const ruleFieldLabel = (value?: string | null) => {
  if (!value) return '-'
  const options = mergeRuleFieldOptions(COMMON_RULE_FIELDS, documentTypeFieldOptions(selectedRule.value?.documentType))
  return options.find((field) => field.value === value)?.label || `历史字段（${value}）`
}
function clearUnavailableRuleFields() {
  const conditionValues = new Set(conditionFieldOptions.value.map((field) => field.value))
  const groupByValues = new Set(groupByFieldOptions.value.map((field) => field.value))
  form.conditions.forEach((condition) => {
    if (condition.field && !conditionValues.has(condition.field)) {
      condition.field = ''
      condition.values = []
      condition.valuesText = ''
    }
  })
  form.entries.forEach((entry) => {
    if (entry.groupBy && !groupByValues.has(entry.groupBy)) entry.groupBy = null
  })
}
watch(
  [
    () => form.documentType,
    () => selectedDocumentType.value?.schemaVersion,
    () => (selectedDocumentType.value?.fields || []).map((field) => field.name).join('|')
  ],
  clearUnavailableRuleFields,
  { flush: 'sync' }
)
const statusLabel = (status: string) => ({ DRAFT: '草稿', PUBLISHED: '已发布', RETIRED: '已停用' }[status] || '未知状态')
const statusTag = (status: string) => status === 'PUBLISHED' ? 'success' : status === 'DRAFT' ? 'warning' : 'info'
const documentTypeLabel = (code: string) => documentTypeOptions.value.find((item) => item.code === code)?.name || (code ? `自定义类型（${code}）` : '-')
const effectiveRange = (row: ExternalRuleVersionRecord) => `${row.effectiveFrom} ～ ${row.effectiveTo || '长期'}`
const balanceHint = (row: ExternalRuleVersionRecord) => row.entries?.some((entry) => entry.direction === 'DEBIT') && row.entries?.some((entry) => entry.direction === 'CREDIT') ? '借贷项齐全' : '请检查借贷'
const directionName = (value: string) => value === 'DEBIT' ? '借方' : value === 'CREDIT' ? '贷方' : '未知方向'
const aggregationName = (value?: string) => ({ DOCUMENT: '整单汇总', EACH_LINE: '逐行生成', GROUP_BY_ITEM: '按物料分组' }[value || ''] || '未知聚合方式')
const aggregationKeyName = (value?: string) => ({ DOCUMENT: '整单汇总' }[value || ''] || value || '-')
const amountSourceName = (value: string) => ({ TOTAL: '单据总额', NET: '单据净额', TAX: '税额', LINE_AMOUNT: '明细金额', QUANTITY_X_PRICE: '数量×单价', FIXED: '固定金额' }[value] || '其他金额来源')
const operatorName = (value: string) => ({ EQUALS: '等于', IN: '属于', EXISTS: '存在', NOT_EXISTS: '不存在', RANGE: '数值区间' }[value] || '条件')
const money = (value: number) => new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' }).format(value || 0)
const formatDateTime = (value?: string | null) => value ? value.replace('T', ' ').slice(0, 19) : '未记录'
const personLabel = (value?: number | null) => value && value > 0 ? `用户 ${value}` : '未记录'
const copySourceLabel = (row: ExternalRuleVersionRecord) => {
  if (!row.copyFromVersionId) return '直接创建'
  const source = row.history?.find((item) => item.versionId === row.copyFromVersionId)
  return `规则 ${row.stableRuleId}${source ? ` V${source.version}` : ''}（版本 ID ${row.copyFromVersionId}）`
}
const historyTransition = (row: { fromStatus?: string | null; toStatus?: string | null }) => {
  const from = row.fromStatus ? statusLabel(row.fromStatus) : '无'
  const to = row.toStatus ? statusLabel(row.toStatus) : '无'
  return `${from} → ${to}`
}
const accountingImpactName = (value?: string) => value === 'VOUCHER_SOURCE' ? '凭证来源' : value === 'REFERENCE_ONLY' ? '仅业务参考' : '未设置'
const typeStatusName = (value: string) => ({ DRAFT: '草稿', PUBLISHED: '已发布', RETIRED: '已停用' }[value] || value)
const typeStatusTag = (value: string) => value === 'PUBLISHED' ? 'success' : value === 'DRAFT' ? 'warning' : 'info'
const fieldTypeName = (value: string) => ({ STRING: '文本', INTEGER: '整数', DECIMAL: '小数', DATE: '日期', BOOLEAN: '是/否' }[value] || value)
const fieldConstraint = (field: TypeFieldDraft) => field.type === 'STRING' ? `长度 ${field.maxLength || '-'} 位` : field.type === 'DECIMAL' ? `${field.precision || '-'} 位，${field.scale || 0} 位小数` : '-'
const referenceTypeName = (value: string) => ({ MAPPING_RULE: '映射规则', EXTERNAL_DOCUMENT: '外部单据' }[value] || value)
const documentTypeKey = (row: Pick<ExternalDocumentTypeRecord, 'code' | 'schemaVersion'>) => `${row.code}:${row.schemaVersion}`

async function loadDocumentTypes() { typeLoading.value = true; try { documentTypeOptions.value = await listExternalDocumentTypes() } catch (error) { ElMessage.error(getApiErrorMessage(error, '单据类型目录加载失败')) } finally { typeLoading.value = false } }
async function load() { loading.value = true; try { const [types, rules] = await Promise.all([listExternalDocumentTypes(), listExternalRuleVersions()]); documentTypeOptions.value = types; rows.value = rules } catch (error) { ElMessage.error(getApiErrorMessage(error, '映射规则加载失败')) } finally { loading.value = false } }
function blankEntry(sequence = 1): EntryDraft { return { sequence, subjectCode: '', direction: 'DEBIT', amountSource: 'TOTAL', fixedAmount: null, summaryTemplate: '', aggregation: 'DOCUMENT', groupBy: null } }
function openCreate() { editingVersionId.value = null; Object.assign(form, { stableRuleId: null, sourceCode: '', documentType: '', effectiveFrom: new Date().toISOString().slice(0, 10), effectiveTo: '', priority: 100, conditions: [], entries: [blankEntry()] }); fieldErrors.value = []; editorVisible.value = true; void loadSubjectOptions() }
function openEdit(row: ExternalRuleVersionRecord) { if (row.status !== 'DRAFT') return; editingVersionId.value = row.versionId; Object.assign(form, { stableRuleId: row.stableRuleId, sourceCode: row.sourceCode, documentType: row.documentType, effectiveFrom: row.effectiveFrom, effectiveTo: row.effectiveTo || '', priority: row.priority, conditions: row.conditions.map((condition) => ({ ...condition, valuesText: condition.values.join(',') })), entries: row.entries.map((entry) => ({ ...entry, aggregation: (entry.aggregation || 'DOCUMENT') as EntryDraft['aggregation'], groupBy: entry.groupBy || null })) }); fieldErrors.value = []; editorVisible.value = true; void loadSubjectOptions() }
async function openView(row: ExternalRuleVersionRecord) { try { selectedRule.value = await getExternalRuleVersion(row.versionId) } catch { selectedRule.value = row } detailVisible.value = true }
function addCondition() { form.conditions.push({ field: '', operator: 'EQUALS', values: [], valuesText: '' }) }
function addEntry() { form.entries.push(blankEntry(form.entries.length + 1)) }
function addSimulationDetail() { simulation.details.push({ lineNo: String(simulation.details.length + 1), itemCode: '', itemName: '', quantity: 1, unitPrice: 0, amount: 0 }) }
async function loadSubjectOptions() { subjectLoading.value = true; try { const tenantCode = window.localStorage.getItem('fms_tenant') || ''; const year = Number(form.effectiveFrom.slice(0, 4)) || new Date().getFullYear(); subjects.value = (await listAccountingSubjects(tenantCode, year)).subjects } catch (error) { subjects.value = []; ElMessage.error(getApiErrorMessage(error, '科目列表加载失败')) } finally { subjectLoading.value = false } }
function validateForm() { const errors: string[] = []; if (!form.sourceCode) errors.push('来源系统：不能为空'); if (!form.documentType) errors.push('单据类型：必须从目录选择'); if (!form.effectiveFrom) errors.push('生效开始日期：不能为空'); if (form.effectiveTo && form.effectiveTo < form.effectiveFrom) errors.push('生效结束日期：不能早于开始日期'); form.conditions.forEach((condition, index) => { const values = condition.valuesText.split(',').map((item) => item.trim()).filter(Boolean); if (!condition.field) errors.push(`匹配条件 ${index + 1} 字段：不能为空`); if (!condition.operator) errors.push(`匹配条件 ${index + 1} 条件：不能为空`); if (!['EXISTS', 'NOT_EXISTS'].includes(condition.operator) && !values.length) errors.push(`匹配条件 ${index + 1} 匹配值：至少填写一个值`); if (condition.operator === 'RANGE' && (values.length !== 2 || values.some((value) => !Number.isFinite(Number(value))))) errors.push(`匹配条件 ${index + 1} 数值区间：必须填写两个有效数字`); if (condition.operator === 'RANGE' && values.length === 2 && values.every((value) => Number.isFinite(Number(value))) && Number(values[0]) > Number(values[1])) errors.push(`匹配条件 ${index + 1} 数值区间：起始值不能大于结束值`) }); if (!form.entries.length) errors.push('分录配置：至少需要一条分录'); form.entries.forEach((entry, index) => { const prefix = `分录 ${index + 1}`; if (!entry.subjectCode) errors.push(`${prefix} 科目：请选择启用末级科目`); if (!entry.direction) errors.push(`${prefix} 方向：请选择借或贷`); if (!entry.amountSource) errors.push(`${prefix} 金额来源：不能为空`); if (entry.amountSource === 'FIXED' && (entry.fixedAmount === null || entry.fixedAmount === undefined)) errors.push(`${prefix} 固定金额：不能为空`); if (entry.aggregation === 'GROUP_BY_ITEM' && !entry.groupBy) errors.push(`${prefix} 分组字段：按物料分组时必填`) }); fieldErrors.value = errors; return errors.length === 0 }
function rulePayload(): ExternalRuleVersionDraftPayload { return { stableRuleId: form.stableRuleId, sourceCode: form.sourceCode, documentType: form.documentType, effectiveFrom: form.effectiveFrom, effectiveTo: form.effectiveTo || null, priority: form.priority, conditions: form.conditions.map(({ field, operator, valuesText }) => ({ field, operator, values: valuesText.split(',').map((item) => item.trim()).filter(Boolean) })), entries: form.entries.map((entry, index) => ({ ...entry, sequence: index + 1, fixedAmount: entry.amountSource === 'FIXED' ? entry.fixedAmount : null })) } }
async function save() { if (!validateForm()) return; saving.value = true; try { if (editingVersionId.value) await updateExternalRuleVersion(editingVersionId.value, rulePayload()); else await createExternalRuleVersion(rulePayload()); editorVisible.value = false; ElMessage.success('规则草稿已保存'); await load() } catch (error) { ElMessage.error(getApiErrorMessage(error, '规则草稿保存失败')) } finally { saving.value = false } }
async function publish(row: ExternalRuleVersionRecord) { try { await ElMessageBox.confirm('发布后该版本不可修改或删除，后续变更请创建新版本。是否继续？', '确认发布规则', { type: 'warning', confirmButtonText: '发布', cancelButtonText: '取消' }); await publishExternalRuleVersion(row.versionId); ElMessage.success('规则已发布'); await load() } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '规则发布失败')) } }
async function copyDraft(row: ExternalRuleVersionRecord) { try { await copyExternalRuleVersion(row.versionId); ElMessage.success('已创建新规则版本草稿'); await load() } catch (error) { ElMessage.error(getApiErrorMessage(error, '创建新版本失败')) } }
async function deleteDraft(row: ExternalRuleVersionRecord) { try { await ElMessageBox.confirm('删除后该草稿不可恢复，已发布版本不会受到影响。是否继续？', '删除规则草稿', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }); await deleteExternalRuleDraft(row.versionId); ElMessage.success('规则草稿已删除'); await load() } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '删除规则草稿失败')) } }
async function retire(row: ExternalRuleVersionRecord) { try { await ElMessageBox.confirm('停用后该规则不再匹配新的外部单据，历史凭证快照不受影响。是否继续？', '停用规则版本', { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' }); await retireExternalRuleVersion(row.versionId); ElMessage.success('规则已停用'); await load() } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '停用规则失败')) } }
function simulate(row: ExternalRuleVersionRecord) { simulationVersionId.value = row.versionId; simulation.businessDate = new Date().toISOString().slice(0, 10); simulation.amount = 100; simulation.taxAmount = 0; simulation.details = []; simulationResult.value = null; simulationVisible.value = true; void runSimulation() }
async function runSimulation() { if (!simulationVersionId.value) return; const invalidLine = simulation.details.findIndex((detail) => !detail.lineNo); if (invalidLine >= 0) { ElMessage.warning(`试算明细 ${invalidLine + 1} 行号：不能为空`); return } simulating.value = true; try { simulationResult.value = await simulateExternalRuleVersion(simulationVersionId.value, { amount: simulation.amount, taxAmount: simulation.taxAmount, details: simulation.details.map((detail) => ({ line_no: detail.lineNo, item_code: detail.itemCode || null, item_name: detail.itemName || null, quantity: detail.quantity, unit_price: detail.unitPrice, amount: detail.amount })), businessDate: simulation.businessDate }) } catch (error) { simulationResult.value = null; ElMessage.error(getApiErrorMessage(error, '凭证试算失败')) } finally { simulating.value = false } }
function blankTypeField(): TypeFieldDraft { return { name: '', type: 'STRING', required: false, maxLength: null, precision: null, scale: null } }
function addTypeField() { typeForm.fields.push(blankTypeField()) }
function openTypeCatalog() { typeCatalogVisible.value = true; void loadDocumentTypes() }
function resetTypeForm() { Object.assign(typeForm, { code: 'CUSTOM_', name: '', schemaVersion: 1, accountingImpact: 'REFERENCE_ONLY', fields: [] }); editingTypeKey.value = null; typeFieldErrors.value = [] }
function openTypeCreate() { resetTypeForm(); typeEditorVisible.value = true }
function openTypeEdit(row: ExternalDocumentTypeRecord) { if (row.sourceKind !== 'ENTERPRISE' || row.status !== 'DRAFT') return; editingTypeKey.value = `${row.code}:${row.schemaVersion}`; typeFieldErrors.value = []; Object.assign(typeForm, { code: row.code, name: row.name, schemaVersion: row.schemaVersion, accountingImpact: row.accountingImpact, fields: row.fields.map((field) => ({ ...field })) }); typeEditorVisible.value = true }
async function openTypeDetail(row: ExternalDocumentTypeRecord) { try { selectedType.value = await getExternalDocumentType(row.code, row.schemaVersion) } catch { selectedType.value = row } typeDetailVisible.value = true }
async function openTypeReferences(row: ExternalDocumentTypeRecord) { typeReferencesVisible.value = true; typeReferencesLoading.value = true; try { typeReferences.value = await listExternalDocumentTypeReferences(row.code, row.schemaVersion) } catch (error) { typeReferences.value = row.references || []; ElMessage.error(getApiErrorMessage(error, '引用记录加载失败')) } finally { typeReferencesLoading.value = false } }
function typePayload(): ExternalDocumentTypeCreatePayload { return { code: typeForm.code.trim(), name: typeForm.name.trim(), schemaVersion: typeForm.schemaVersion, accountingImpact: typeForm.accountingImpact, fields: typeForm.fields.map((field) => ({ ...field, name: field.name.trim() })) } }
async function saveDocumentType() { const code = typeForm.code.trim(); const name = typeForm.name.trim(); const errors: string[] = []; if (!editingTypeKey.value && !/^CUSTOM_[A-Z0-9_]{1,55}$/.test(code)) errors.push('类型编码：必须以 CUSTOM_ 开头且只包含大写字母、数字或下划线'); if (!name) errors.push('类型名称：不能为空'); if (!typeForm.fields.length) errors.push('字段定义：至少需要一个字段'); typeForm.fields.forEach((field, index) => { if (!field.name.trim()) errors.push(`字段 ${index + 1} 名称：不能为空`); if (!field.type) errors.push(`字段 ${index + 1} 类型：不能为空`); if (field.type === 'STRING' && (!field.maxLength || field.maxLength <= 0)) errors.push(`字段 ${index + 1} 文本长度：必须大于 0`); if (field.type === 'DECIMAL' && (!field.precision || field.precision <= 0)) errors.push(`字段 ${index + 1} 总位数：必须大于 0`); if (field.type === 'DECIMAL' && (field.scale === null || field.scale === undefined || field.scale < 0)) errors.push(`字段 ${index + 1} 小数位：不能小于 0`); if (field.type === 'DECIMAL' && field.precision && field.scale !== null && field.scale !== undefined && field.scale > field.precision) errors.push(`字段 ${index + 1} 小数位：不能大于总位数`) }); typeFieldErrors.value = errors; if (errors.length) return; typeSaving.value = true; try { if (editingTypeKey.value) await updateExternalDocumentType(code, typeForm.schemaVersion, typePayload()); else await createExternalDocumentType(typePayload()); ElMessage.success(editingTypeKey.value ? '企业单据类型草稿已保存' : '自定义单据类型草稿已保存'); typeEditorVisible.value = false; await loadDocumentTypes() } catch (error) { ElMessage.error(getApiErrorMessage(error, '单据类型草稿保存失败')) } finally { typeSaving.value = false } }
async function publishType(row: ExternalDocumentTypeRecord) { try { await ElMessageBox.confirm('发布后字段模型不可直接修改；后续变化请创建新字段版本。是否继续？', '发布单据类型', { type: 'warning', confirmButtonText: '发布', cancelButtonText: '取消' }); await publishExternalDocumentType(row.code, row.schemaVersion); ElMessage.success('单据类型已发布'); await loadDocumentTypes() } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '单据类型发布失败')) } }
async function copySystemType(row: ExternalDocumentTypeRecord) {
  if (row.sourceKind !== 'SYSTEM' || row.schemaVersion !== 1 || typeCopyingKey.value) return
  typeCopyingKey.value = documentTypeKey(row)
  try {
    await ElMessageBox.confirm(
      '复制后可独立维护，形成独立的企业草稿，不会影响系统标准模板。是否继续？',
      '复制为企业草稿',
      { type: 'warning', confirmButtonText: '复制', cancelButtonText: '取消' }
    )
    const copied = await copyExternalDocumentType(row.code, row.schemaVersion)
    await loadDocumentTypes()
    if (copied.sourceKind !== 'ENTERPRISE' || copied.status !== 'DRAFT') throw new Error('复制结果不是企业草稿')
    openTypeEdit(copied)
    ElMessage.success('已复制为企业单据类型草稿，现可独立维护')
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '复制系统标准单据类型失败'))
  } finally {
    typeCopyingKey.value = null
  }
}
async function copyType(row: ExternalDocumentTypeRecord) { try { await copyExternalDocumentType(row.code, row.schemaVersion); ElMessage.success('已创建新的字段模型草稿'); await loadDocumentTypes() } catch (error) { ElMessage.error(getApiErrorMessage(error, '创建字段版本失败')) } }
async function retireType(row: ExternalDocumentTypeRecord) { try { await ElMessageBox.confirm('停用后新的外部单据不能使用此类型，历史版本仍可查看。是否继续？', '停用单据类型', { type: 'warning', confirmButtonText: '停用', cancelButtonText: '取消' }); await retireExternalDocumentType(row.code, row.schemaVersion); ElMessage.success('单据类型已停用'); await loadDocumentTypes() } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '单据类型停用失败')) } }
async function deleteTypeDraft(row: ExternalDocumentTypeRecord) { try { await ElMessageBox.confirm('删除后该类型草稿不可恢复；已引用版本不能删除。是否继续？', '删除单据类型草稿', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }); await deleteExternalDocumentTypeDraft(row.code, row.schemaVersion); ElMessage.success('单据类型草稿已删除'); await loadDocumentTypes() } catch (error) { if (error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '单据类型草稿删除失败')) } }
onMounted(load)
</script>

<style scoped>
.external-workspace{display:grid;gap:16px}.workspace-header{display:flex;align-items:flex-start;justify-content:space-between;padding:4px 2px}.workspace-header h2{margin:3px 0 0;color:#17233c;font-size:25px}.workspace-header p{margin:7px 0 0;color:#667085}.eyebrow{font-size:11px;letter-spacing:.16em;color:#3f6f70;font-weight:700}.row-actions{display:flex;gap:6px;align-items:center;flex-wrap:wrap}.form-grid{display:grid;grid-template-columns:1fr 1fr;gap:4px 18px}.form-control{width:100%}.condition-row{display:grid;grid-template-columns:1.2fr 1fr 1.4fr auto;gap:8px;margin:0 0 10px}.entry-card{padding:14px 16px;margin:12px 0;border:1px solid #e1e8ec;border-radius:10px;background:#fbfcfd}.entry-header{display:flex;justify-content:space-between;align-items:center;margin-bottom:10px;color:#344054}.entry-grid{display:grid;grid-template-columns:1fr 1fr;gap:2px 18px}.entry-grid :deep(.el-form-item){margin-bottom:12px}.error-list{margin:0;padding-left:18px;line-height:1.8}.form-help{display:block;margin:6px 0 0;color:#667085;line-height:1.5}.simulation-form{padding:14px 0 10px}.simulation-detail-header{display:flex;justify-content:space-between;align-items:center;margin:2px 0 10px}.simulation-table{margin-top:14px}.totals{display:flex;justify-content:flex-end;gap:26px;margin-top:14px;font-weight:600;color:#344054}.detail-stack{display:grid;gap:14px}.detail-card{border:1px solid #e5e9ef;border-radius:10px;padding:16px;background:#fff}.detail-card h3{margin:0 0 12px;color:#263652;font-size:15px}.catalog-toolbar{display:flex;align-items:center;justify-content:space-between;gap:16px;margin-bottom:12px;color:#667085;font-size:13px}.type-form{margin-top:18px}.field-row{display:grid;grid-template-columns:1.3fr 1fr auto auto;gap:8px;margin:0 0 10px;align-items:center}
</style>
