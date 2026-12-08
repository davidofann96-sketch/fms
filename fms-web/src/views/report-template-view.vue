<template>
  <section class="page-stack report-template-page">
    <div class="page-header">
      <div>
        <h2>报表模板</h2>
        <p>维护资产负债表、利润表和现金流量表模板，企业可基于系统模板生成副本后维护。</p>
      </div>
      <div class="header-actions">
        <el-button v-if="canPublishInitialTemplate()" type="primary" @click="openInitialPublication()">首次发布系统报表</el-button>
        <el-button v-if="hasPermission('report:template_create')" @click="openSystemPresets">系统预置模板</el-button>
        <el-button v-if="hasPermission('report:template_import')" type="primary" @click="openImportDialog">导入模板</el-button>
        <el-button v-if="hasPermission('report:rule_view')" @click="generationRuleVisible = true">自动生成规则</el-button>
        <el-button @click="loadData">刷新</el-button>
      </div>
    </div>

    <el-alert v-if="apiError" class="page-alert" type="error" show-icon :closable="false" :title="apiError" />

    <el-form class="filter-bar" :inline="true" :model="filters">
      <el-form-item label="报表类型">
        <el-select v-model="filters.reportType" clearable placeholder="全部" class="filter-select">
          <el-option label="资产负债表" value="资产负债表" />
          <el-option label="利润表" value="利润表" />
          <el-option label="现金流量表" value="现金流量表" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.status" clearable placeholder="全部" class="filter-select">
          <el-option label="启用" value="启用" />
          <el-option label="停用" value="停用" />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-actions">
        <el-button @click="resetFilters">重置</el-button>
        <el-button type="primary" @click="loadData">查询</el-button>
      </el-form-item>
    </el-form>

    <section class="section-block">
        <div class="section-heading"><h3>企业报表模板</h3><span>共 {{ rows.length }} 个模板；需要新增时请从“系统预置模板”进入</span></div>
        <el-table v-loading="loading" :data="sortedRows" border row-key="templateCode" empty-text="暂无报表模板" class="template-list-table">
          <el-table-column prop="accountingStandard" label="会计准则" min-width="160" />
          <el-table-column prop="reportType" label="报表类型" width="130" />
          <el-table-column prop="templateCode" label="模板编号" min-width="170" />
          <el-table-column prop="subjectVersionCode" label="对应科目版本" min-width="190" />
          <el-table-column prop="templateName" label="模板名称" min-width="190" />
          <el-table-column label="启用状态" width="100">
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="currentVersion" label="当前版本" width="100">
            <template #default="{ row }">{{ row.currentVersion || '-' }}</template>
          </el-table-column>
          <el-table-column label="更新时间" width="170">
            <template #default="{ row }">{{ row.updatedAt ? formatVersionTime(row.updatedAt) : '-' }}</template>
          </el-table-column>
          <el-table-column prop="lineCount" label="行数" width="80" align="right" />
          <el-table-column label="操作" width="520" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button v-if="hasPermission('report:template_view')" size="small" @click="openDetail(row)">详情</el-button>
                <el-button v-if="shouldShowDuplicate(row)" size="small" @click="duplicateTemplate(row)">复制</el-button>
                <el-button v-if="shouldShowPublish(row)" size="small" type="success" @click="publishTemplate(row)">发布</el-button>
                <el-button v-if="shouldShowEdit(row)" size="small" @click="openEditor(row)">编辑</el-button>
                <el-button v-if="hasPermission('report:template_view')" size="small" @click="openPreview(row)">预览</el-button>
                <el-dropdown v-if="hasPermission('report:template_export')" trigger="click" @command="handleExportTemplateCommand(row, $event)">
                  <el-button size="small">导出</el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item command="excel">导出 Excel</el-dropdown-item>
                      <el-dropdown-item command="pdf">导出 PDF</el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
                <el-button v-if="hasPermission('report:template_print')" size="small" @click="printTemplate(row)">打印</el-button>
                <el-button v-if="!row.systemPreset && canToggleTemplate(row)" size="small" @click="toggleStatus(row)">
                  {{ row.enabled ? '停用' : '启用' }}
                </el-button>
                <el-button v-if="!row.enabled && hasPermission('report:template_delete')" size="small" type="danger" @click="removeTemplate(row)">删除</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
    </section>

    <el-dialog v-model="initialPublicationVisible" title="首次发布系统报表" width="min(600px, 94vw)"
      :show-close="!initialPublicationBusy" :close-on-click-modal="!initialPublicationBusy"
      :close-on-press-escape="!initialPublicationBusy">
      <el-form v-loading="initialDefinitionsLoading" label-position="top">
        <el-form-item label="报表模板">
          <el-select v-model="selectedInitialCode" :disabled="initialDefinitionsLoading || initialPublicationBusy"
            placeholder="请选择会计准则和报表模板" aria-label="首次发布报表模板" @change="initialPublicationError = ''">
            <el-option v-for="option in initialDefinitions" :key="option.templateCode"
              :label="initialOptionLabel(option)" :value="option.templateCode" />
          </el-select>
        </el-form-item>
      </el-form>
      <el-alert v-if="initialPublicationError" type="error" :closable="false" :title="initialPublicationError" />
      <el-alert v-else-if="selectedInitialResult" :type="selectedInitialResult.confirmed ? 'success' : 'warning'"
        :closable="false" :title="selectedInitialResult.title" :description="selectedInitialResult.detail" />
      <template #footer>
        <el-button :disabled="initialPublicationBusy" @click="initialPublicationVisible = false">关闭</el-button>
        <el-button v-if="selectedInitialResult && !selectedInitialResult.confirmed" :loading="initialPublicationBusy"
          @click="reviewInitialPublication">核对发布结果</el-button>
        <el-button v-else-if="!selectedInitialResult" type="primary" :disabled="!selectedInitialDefinition"
          :loading="initialPublicationBusy" @click="publishInitialTemplate">发布</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="systemPresetVisible" title="系统预置模板" width="980px">
      <el-alert type="info" :closable="false" show-icon title="系统预置模板只作为新建来源；进入编辑后，成功保存才会生成企业模板，取消不会留下数据。" />
      <el-table :data="systemPresets" border empty-text="暂无可用系统预置模板">
        <el-table-column prop="accountingStandard" label="会计准则" min-width="170" />
        <el-table-column prop="reportType" label="报表类型" width="130" />
        <el-table-column prop="templateCode" label="模板编号" min-width="150" />
        <el-table-column prop="subjectVersionCode" label="对应科目版本" min-width="190" />
        <el-table-column prop="templateName" label="模板名称" min-width="150" />
        <el-table-column prop="currentVersion" label="发布版本" width="100" />
        <el-table-column label="操作" width="100"><template #default="{ row }"><el-button type="primary" size="small" :disabled="!row.currentVersion" @click="startFromPreset(row)">新建</el-button></template></el-table-column>
      </el-table>
      <template #footer><el-button type="primary" @click="systemPresetVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="generationRuleVisible" title="报表生成规则管理" width="920px">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="规则绑定企业已启用模板；启用后会在对应期间结账时自动生成正式报表。手动生成仍需报表管理权限，并受勾稽校验阻断。"
      />
      <div class="dialog-toolbar"><el-button v-if="hasPermission('report:rule_edit')" type="primary" @click="openCreateRule">新增规则</el-button></div>
      <el-table :data="generationRules" border class="generation-rule-dialog-table" empty-text="暂无可管理的报表生成规则">
        <el-table-column prop="ruleName" label="规则名称" min-width="190" />
        <el-table-column prop="reportType" label="报表类型" min-width="130" />
        <el-table-column prop="templateName" label="使用模板" min-width="220" />
        <el-table-column prop="periodLabel" label="期间类型" width="100" />
        <el-table-column prop="generationMode" label="生成方式" width="170" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag></template>
        </el-table-column>
        <el-table-column label="操作" width="190">
          <template #default="{ row }">
            <el-button v-if="hasPermission('report:rule_edit')" size="small" @click="openEditRule(row)">编辑</el-button>
            <el-button v-if="hasPermission('report:rule_status')" size="small" :type="row.enabled ? 'warning' : 'primary'" @click="toggleGenerationRule(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
          </template>
        </el-table-column>
      </el-table>
      <template #footer><el-button type="primary" @click="generationRuleVisible = false">完成</el-button></template>
    </el-dialog>

    <el-dialog v-model="ruleEditorVisible" :title="ruleEditorMode === 'create' ? '新增报表生成规则' : '编辑报表生成规则'" width="620px">
      <el-form label-width="120px">
        <el-form-item label="规则名称" required><el-input v-model.trim="ruleForm.ruleName" /></el-form-item>
        <el-form-item label="使用模板" required>
          <el-select v-model="ruleForm.templateCode" class="form-control" :disabled="ruleEditorMode === 'edit'">
            <el-option v-for="template in enabledEnterpriseTemplates" :key="template.templateCode" :label="`${template.templateName}（${template.reportType}）`" :value="template.templateCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="自动生成类型" required>
          <el-checkbox-group v-model="ruleForm.periodTypes" class="period-type-options">
            <el-checkbox label="MONTH">月报</el-checkbox><el-checkbox label="QUARTER">季报</el-checkbox>
            <el-checkbox label="HALF_YEAR">中报</el-checkbox><el-checkbox label="YEAR">年报</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="取数口径"><el-input model-value="正式口径（仅已记账凭证）" disabled /></el-form-item>
        <el-form-item label="生成方式" required>
          <el-select v-model="ruleForm.generationMode" class="form-control">
            <el-option label="结账自动生成并支持手动生成" value="结账自动生成并支持手动生成" />
            <el-option label="仅手动生成" value="仅手动生成" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用状态"><el-switch v-model="ruleForm.enabled" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="ruleEditorVisible = false">取消</el-button><el-button type="primary" @click="submitRule">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="报表模板详情" width="1040px">
      <el-descriptions v-if="detailRow" :column="2" border>
        <el-descriptions-item label="模板编号">{{ detailRow.templateCode }}</el-descriptions-item>
        <el-descriptions-item label="模板名称">{{ detailRow.templateName }}</el-descriptions-item>
        <el-descriptions-item label="会计准则">{{ detailRow.accountingStandard }}</el-descriptions-item>
        <el-descriptions-item label="对应科目版本">{{ detailRow.subjectVersionCode }}</el-descriptions-item>
        <el-descriptions-item label="报表类型">{{ detailRow.reportType }}</el-descriptions-item>
        <el-descriptions-item label="来源">{{ detailRow.source }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ detailRow.enabled ? '启用' : '停用' }}</el-descriptions-item>
        <el-descriptions-item label="列设置" :span="2">{{ detailColumnSetting.visibleColumns.join('、') || '使用默认列设置' }}</el-descriptions-item>
        <el-descriptions-item label="行数">{{ detailRow.lineCount }}</el-descriptions-item>
      </el-descriptions>
      <h3 class="dialog-section-title">模板内容与取数关系</h3>
      <el-table v-if="detailRow" class="dialog-table" :data="detailRow.lines" border>
        <el-table-column prop="lineNo" label="行次" width="80" />
        <el-table-column prop="itemName" label="项目名称" min-width="180" />
        <el-table-column prop="itemType" label="项目类型" width="120" />
        <el-table-column label="取数科目及口径" min-width="320">
          <template #default="{ row }">{{ formatLineMappingDetails(row) }}</template>
        </el-table-column>
        <el-table-column label="计算关系" min-width="190">
          <template #default="{ row }">{{ formatUserFormula(row.formula, detailRow?.lines || []) }}</template>
        </el-table-column>
        <el-table-column label="显示设置" width="150"><template #default="{ row }">{{ row.visible === false ? '不显示' : '显示' }}{{ row.bold ? '、加粗' : '' }}{{ row.indentLevel ? `、缩进${row.indentLevel}级` : '' }}</template></el-table-column>
        <el-table-column prop="remark" label="备注" min-width="150" />
      </el-table>
      <section class="detail-validation-notes"><strong>勾稽关系与校验项</strong><p v-for="note in validationNotes(detailRow?.reportType)" :key="note">{{ note }}</p></section>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editorVisible" title="编辑报表模板" width="1180px" class="report-template-editor-dialog"
      :show-close="!savingDraft" :close-on-click-modal="!savingDraft" :close-on-press-escape="!savingDraft">
      <el-alert v-if="presetVersionStale" type="warning" :closable="false" show-icon
        title="系统预置模板已发布新版本。请取消本次编辑，然后重新选择当前版本。" />
      <el-form v-if="editingTemplate" label-width="90px">
        <div class="row-actions editor-toolbar">
          <el-button v-if="editingTemplate.reportType === '利润表' && !selectedPreset" @click="openColumnSettings">列设置</el-button>
        </div>
        <el-form-item label="模板名称" required>
          <el-input v-model="editingTemplate.templateName" placeholder="请输入模板名称" />
        </el-form-item>
        <section class="template-editor-paper">
          <h3>{{ editingTemplate.reportType }}</h3>
          <div class="report-preview-meta"><span>企业名称：{{ tenantName }}</span><span>模板配置表样</span><span>单位：元</span></div>
          <div class="formal-preview-scroll">
            <table class="formal-preview-table template-editor-table">
              <colgroup><col v-for="(width, index) in editorLayout.columnWidths" :key="index" :style="{ width: `${width}%` }" /><col v-if="!isBalanceEditor" style="width:72px" /></colgroup>
              <thead><tr><th v-for="(header, index) in editorLayout.headers" :key="`${header}-${index}`">{{ header }}</th><th v-if="!isBalanceEditor">行操作</th></tr></thead>
              <tbody>
                <tr v-for="(layoutRow, rowIndex) in editorLayout.rows" :key="rowIndex">
                  <td v-for="(cell, cellIndex) in layoutRow" :key="cellIndex" :class="{ 'is-money': cell.money }">
                    <div v-if="cell.itemKey && isEditorItemColumn(cellIndex)" class="editor-item-content">
                      <span :class="{ 'is-bold': cell.bold }" :style="{ paddingLeft: `${(cell.indentLevel || 0) * 18}px` }">{{ cell.text }}</span>
                      <small class="editor-rule-summary"><strong>取数/计算：</strong>{{ editorLineRuleSummary(cell.itemKey) }}</small>
                      <el-button link size="small" @click="configureEditorLine(cell.itemKey)">设置</el-button>
                      <span v-if="isBalanceEditor" class="side-row-tools">
                        <el-button circle size="small" :aria-label="`在${cellIndex === 0 ? '左' : '右'}侧此行后新增`" @click="insertEditorLineAfter(cell.itemKey)">+</el-button>
                        <el-button circle size="small" type="danger" :aria-label="`删除${cellIndex === 0 ? '左' : '右'}侧此行`" @click="removeEditorLine(cell.itemKey)">−</el-button>
                      </span>
                    </div>
                    <span v-else :class="{ 'is-bold': cell.bold }" :style="{ paddingLeft: `${(cell.indentLevel || 0) * 18}px` }">{{ cell.text }}</span>
                  </td>
                  <td v-if="!isBalanceEditor" class="editor-row-tools">
                    <template v-if="editorRowItemKey(layoutRow)">
                      <el-button circle size="small" aria-label="在此行后新增" @click="insertEditorLineAfter(editorRowItemKey(layoutRow))">+</el-button>
                      <el-button circle size="small" type="danger" aria-label="删除此行" @click="removeEditorLine(editorRowItemKey(layoutRow))">−</el-button>
                    </template>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <section class="editor-validation-notes"><strong>勾稽关系与保存校验</strong><p v-for="note in previewValidationNotes" :key="note">{{ note }}</p></section>
        </section>
        <div v-show="false" class="template-editor-grid">
          <section class="editor-pane project-pane">
            <div class="pane-heading">
              <strong>报表项目</strong>
              <div class="row-actions">
                <el-button size="small" @click="addLine">新增顶级</el-button>
                <el-button size="small" :disabled="!currentLine" @click="addChildLine">新增下级</el-button>
              </div>
            </div>
            <el-tree
              class="report-project-tree"
              :data="projectTree"
              node-key="id"
              default-expand-all
              :expand-on-click-node="false"
              @node-click="selectTreeLine"
            >
              <template #default="{ data }">
                <div
                  class="project-tree-node"
                  :class="{ 'is-selected': currentLine?.itemKey === data.line.itemKey }"
                  draggable="true"
                  @dragstart="startTreeDrag(data.line)"
                  @dragover.prevent
                  @drop.prevent="dropTreeDrag(data.line)"
                  @contextmenu.prevent="openTreeContext(data.line)"
                >
                  <span>{{ data.line.itemName || '未命名项目' }}</span>
                  <small>{{ data.line.itemType }}</small>
                  <div class="row-actions">
                    <el-button size="small" link @click.stop="openSubjectDrawer(data.line)">科目</el-button>
                    <el-button size="small" link @click.stop="moveLine(data.line, -1)">上移</el-button>
                    <el-button size="small" link @click.stop="moveLine(data.line, 1)">下移</el-button>
                    <el-button size="small" link type="danger" @click.stop="removeTreeLine(data.line)">删除</el-button>
                  </div>
                </div>
              </template>
            </el-tree>
            <div v-if="treeContextLine" class="tree-context-actions">
              <span>{{ treeContextLine.itemName || '未命名项目' }}</span>
              <el-button size="small" @click="addChildLine">新增下级</el-button>
              <el-button size="small" @click="moveLine(treeContextLine, -1)">上移</el-button>
              <el-button size="small" @click="moveLine(treeContextLine, 1)">下移</el-button>
              <el-button size="small" type="danger" @click="removeTreeLine(treeContextLine)">删除项目</el-button>
              <el-button size="small" link @click="treeContextLine = null">关闭</el-button>
            </div>
          </section>

          <section class="editor-pane mapping-pane">
            <div class="pane-heading">
              <strong>取数科目配置</strong>
              <el-button
                size="small"
                type="primary"
                :disabled="!currentLine"
                @click="currentLine && openSubjectDrawer(currentLine)"
              >
                配置
              </el-button>
            </div>
            <el-alert
              class="mapping-help"
              type="info"
              show-icon
              :closable="false"
              title="科目按加项或抵减计入本报表项目；取数口径可选余额、明细借贷方余额或借贷方发生额。"
            />
            <el-empty v-if="!currentLine" description="请选择报表项目" />
            <el-empty v-else-if="!currentLine.sourceSubjectMappings.length" description="未配置取数科目" />
            <div v-else class="mapping-preview-list">
              <div
                v-for="mapping in currentLine.sourceSubjectMappings"
                :key="`${currentLine.itemKey}-${mapping.subjectCode}`"
                class="mapping-preview-row"
              >
                <strong>{{ formatSubjectOption(mapping.subjectCode) }}</strong>
                <span>{{ formatMappingDirection(mapping.direction) }}</span>
                <span>{{ normalizeBalanceBasis(mapping.balanceBasis) }}</span>
                <span>{{ mapping.display === false ? '不展示' : '展示' }}</span>
              </div>
            </div>
          </section>

          <section class="editor-pane property-pane">
            <div class="pane-heading">
              <strong>属性面板</strong>
            </div>
            <el-empty v-if="!currentLine" description="请选择报表项目" />
            <template v-else>
              <el-form-item label="项目名称" required>
                <el-input v-model="currentLine.itemName" placeholder="请输入项目名称" />
              </el-form-item>
              <el-form-item label="项目类型">
                <el-select v-model="currentLine.itemType" class="form-control">
                  <el-option label="文本行" value="文本行" />
                  <el-option label="数据行" value="数据行" />
                  <el-option label="公式行" value="公式行" />
                  <el-option label="合计行" value="合计行" />
                  <el-option label="小计行" value="小计行" />
                </el-select>
              </el-form-item>
              <el-form-item label="计算关系">
                <el-input :model-value="formatUserFormula(currentLine.formula, editingTemplate?.lines || [])" disabled />
              </el-form-item>
              <el-form-item label="显示格式">
                <el-select v-model="currentLine.displayFormat" class="form-control">
                  <el-option label="金额" value="#,##0.00" />
                  <el-option label="整数" value="#,##0" />
                  <el-option label="百分比" value="0.00%" />
                </el-select>
              </el-form-item>
              <el-form-item label="缩进级次">
                <el-input-number v-model="currentLine.indentLevel" :min="0" :max="5" controls-position="right" />
              </el-form-item>
              <el-form-item label="显示设置">
                <el-checkbox v-model="currentLine.bold">加粗</el-checkbox>
                <el-checkbox v-model="currentLine.visible">显示</el-checkbox>
              </el-form-item>
              <el-form-item label="备注">
                <el-input v-model="currentLine.remark" type="textarea" :rows="2" placeholder="请输入备注" />
              </el-form-item>
            </template>
          </section>
        </div>
      </el-form>
      <template #footer>
        <el-button :disabled="savingDraft" @click="cancelEditor">取消</el-button>
        <el-button type="primary" :loading="savingDraft" :disabled="presetVersionStale" @click="saveDraft">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="columnSettingsVisible" title="利润表列设置" width="520px">
      <el-alert type="info" :closable="false" show-icon title="“项目”“行次”“本年累计金额”为必显列。期间列只选择展示当前期间，或展示年初至当前的全部期间；上年同期仅展示累计金额。" />
      <el-form label-width="120px" class="profit-column-form">
        <el-form-item label="期间展示">
          <el-radio-group v-model="profitPeriodMode">
            <el-radio value="期间模式：仅当前期间">仅当前期间</el-radio>
            <el-radio value="期间模式：年初至今">年初至当前全部期间</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="比较列">
          <el-checkbox v-model="showPriorYearYtd">展示上年同期累计金额</el-checkbox>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="columnSettingsVisible = false">取消</el-button>
        <el-button type="primary" @click="saveColumnSettings">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="importVisible" title="导入报表模板" width="860px">
      <el-alert
        class="page-alert"
        type="info"
        show-icon
        :closable="false"
        title="支持上传 Excel（.xlsx）或粘贴 CSV 内容。导入后生成企业草稿模板，仍需检查取数科目、公式和显示设置。"
      />
      <el-form label-width="100px" :model="importForm">
        <el-form-item label="模板名称" required>
          <el-input v-model="importForm.templateName" placeholder="请输入模板名称" />
        </el-form-item>
        <el-form-item label="会计准则" required>
          <el-select v-model="importForm.accountingStandard" class="form-control">
            <el-option label="小企业会计准则" value="小企业会计准则" />
            <el-option label="一般企业会计准则" value="一般企业会计准则" />
          </el-select>
        </el-form-item>
        <el-form-item label="报表类型" required>
          <el-select v-model="importForm.reportType" class="form-control">
            <el-option label="资产负债表" value="资产负债表" />
            <el-option label="利润表" value="利润表" />
            <el-option label="现金流量表" value="现金流量表" />
          </el-select>
        </el-form-item>
        <el-form-item label="导入内容" required>
          <el-input
            v-model="importForm.content"
            type="textarea"
            :rows="9"
            placeholder="请按模板导入说明填写项目名称、项目类型、取数科目、加减方向、余额口径、显示设置和按行次计算关系"
          />
        </el-form-item>
        <el-form-item label="Excel 文件">
          <input type="file" accept=".xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" @change="handleImportFileChange" />
          <span v-if="importFile" class="form-tip">已选择：{{ importFile.name }}</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="importVisible = false">取消</el-button>
        <el-button type="primary" @click="submitImportTemplate">导入</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="subjectDrawerVisible"
      title="报表项目配置"
      width="900px"
      :show-close="false"
      :close-on-click-modal="false"
      :close-on-press-escape="false"
    >
      <template v-if="drawerLine">
        <el-alert
          class="page-alert"
          type="info"
          show-icon
          :closable="false"
          title="仅支持选择末级科目。科目映射不设置借贷方向，通过取数方向和余额口径控制计入规则。"
        />
        <div class="drawer-project">
          <span>报表项目</span>
          <strong>{{ drawerLine.itemName || '未命名项目' }}</strong>
        </div>
        <el-form label-width="90px" class="line-config-form">
          <el-form-item label="项目名称" required><el-input v-model="drawerLine.itemName" /></el-form-item>
          <el-form-item label="项目类型"><el-select v-model="drawerLine.itemType" class="form-control"><el-option label="文本行" value="文本行" /><el-option label="数据行" value="数据行" /><el-option label="公式行" value="公式行" /><el-option label="合计行" value="合计行" /><el-option label="小计行" value="小计行" /></el-select></el-form-item>
          <el-form-item label="计算关系（按行次）"><el-input v-model="userFormulaDraft" placeholder="例如：第12行+第18行-第21行" /></el-form-item>
          <el-form-item label="显示设置"><el-checkbox v-model="drawerLine.bold">加粗</el-checkbox><el-checkbox v-model="drawerLine.visible">显示</el-checkbox></el-form-item>
          <el-form-item label="缩进"><el-input-number v-model="drawerLine.indentLevel" :min="0" :max="5" /></el-form-item>
          <el-form-item label="备注"><el-input v-model="drawerLine.remark" type="textarea" :rows="2" /></el-form-item>
        </el-form>
        <section class="subject-picker-section">
          <div class="pane-heading">
            <strong>选择取数科目</strong>
            <span>已选科目置顶，仅支持选择末级科目</span>
          </div>
          <div class="subject-picker-row">
            <el-select
              v-model="selectedSubjectCode"
              filterable
              clearable
              placeholder="搜索末级科目编码或名称"
              class="subject-picker"
            >
              <el-option
                v-for="subject in drawerSubjectOptions"
                :key="subject.subjectCode"
                :label="`${subject.subjectCode} ${subject.subjectName}`"
                :value="subject.subjectCode"
              />
            </el-select>
            <el-button type="primary" @click="addSelectedSubjectMapping">添加</el-button>
          </div>
        </section>
        <div class="pane-heading">
          <strong>已选取数科目</strong>
        </div>
        <div class="subject-mapping-header">
          <span>取数科目</span>
          <span>取数方向</span>
          <span>余额口径</span>
          <span>是否展示/作为报表展示项</span>
          <span>备注</span>
          <span>操作</span>
        </div>
        <div
          v-for="(mapping, index) in subjectDraftMappings"
          :key="`${drawerLine.itemKey}-${index}`"
          class="subject-mapping-row"
        >
          <span class="selected-subject">{{ formatSubjectOption(mapping.subjectCode) }}</span>
          <el-select v-model="mapping.direction" class="direction-select">
            <el-option label="加项" value="加项" />
            <el-option label="抵减" value="抵减" />
          </el-select>
          <el-select v-model="mapping.balanceBasis" class="basis-select">
            <el-option label="余额" value="余额" />
            <el-option label="明细借方余额" value="明细借方余额" />
            <el-option label="明细贷方余额" value="明细贷方余额" />
            <el-option label="借方发生额" value="借方发生额" />
            <el-option label="贷方发生额" value="贷方发生额" />
          </el-select>
          <el-checkbox v-model="mapping.display">展示</el-checkbox>
          <el-input v-model="mapping.remark" placeholder="备注" class="mapping-remark" />
          <el-button size="small" type="danger" @click="removeSubjectMapping(index)">删除</el-button>
        </div>
        <el-empty v-if="subjectDraftMappings.length === 0" description="未配置取数科目" />
      </template>
      <template #footer>
        <el-button @click="cancelSubjectDrawer">取消</el-button>
        <el-button type="primary" @click="confirmSubjectDrawer">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="previewVisible" title="报表模板预览" width="1080px">
      <div v-if="previewVersions.length > 1" class="preview-version-bar">
        <span>预览版本</span>
        <el-select v-model="previewVersion" class="filter-select" @change="loadPreviewVersion">
          <el-option v-for="version in previewVersions" :key="version.versionCode" :label="`${version.versionCode}（${formatVersionTime(version.publishedAt)}，${version.reason || '配置版本'}）`" :value="version.versionCode" />
        </el-select>
      </div>
      <section v-if="previewRows.length" class="report-preview-paper">
        <h3>{{ previewMeta.reportType || '财务报表' }}</h3>
        <div class="report-preview-meta">
          <span>企业名称：{{ tenantName }}</span>
          <span>报表期间：{{ previewContext.year }} 年 {{ previewContext.month }} 月</span>
          <span>单位：元</span>
        </div>
        <div class="formal-preview-scroll">
          <table class="formal-preview-table">
            <colgroup><col v-for="(width, index) in previewLayout.columnWidths" :key="index" :style="{ width: `${width}%` }" /></colgroup>
            <thead>
              <tr><th v-for="(header, index) in previewLayout.headers" :key="`${header}-${index}`">{{ header }}</th></tr>
            </thead>
            <tbody>
              <tr v-for="(layoutRow, rowIndex) in previewLayout.rows" :key="rowIndex">
                <td v-for="(cell, cellIndex) in layoutRow" :key="cellIndex" :class="{ 'is-money': cell.money }">
                  <span :class="{ 'is-bold': cell.bold }" :style="{ paddingLeft: `${(cell.indentLevel || 0) * 18}px` }">{{ cell.text }}</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="report-signatures"><span>制表人：</span><span>审核人：</span><span class="signature-reserved">企业负责人：</span></div>
      </section>
      <el-empty v-else description="暂无预览数据" />
      <template #footer>
        <el-button @click="previewVisible = false">关闭</el-button>
        <el-button type="primary" @click="printPreview">打印</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { isAxiosError } from 'axios'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  listAccountingSubjects,
  createReportTemplateFromPreset,
  copyReportTemplate,
  deleteReportTemplate,
  duplicateReportTemplate,
  disableReportTemplate,
  enableReportTemplate,
  getApiErrorMessage,
  getReportTemplate,
  getReportTemplateColumnSettings,
  importReportTemplate,
  importReportTemplateFile,
  isReportTemplateSourceVersionConflict,
  listReportTemplateVersions,
  listSystemReportInitialDefinitions,
  listReportGenerationRules,
  listReportTemplates,
  publishReportTemplate,
  previewReportTemplate,
  recordReportTemplateOutput,
  saveReportTemplateDraft,
  saveReportTemplateColumnSettings,
  saveReportGenerationRule,
  updateReportGenerationRuleStatus,
  type AccountingSubject,
  type ReportGenerationRule,
  type SystemReportInitialDefinitionOption,
  type ReportTemplateDetail,
  type ReportTemplateColumnSetting,
  type ReportTemplateLine,
  type ReportTemplatePreviewRow,
  type ReportTemplateRecord,
  type ReportTemplateVersion
} from '../api/p1'
import { downloadFile } from '../utils/download'
import { canCopyReportTemplate, canCreateReportTemplate, canEditReportTemplate, canPublishReportTemplate } from '../utils/report-template-actions'
import {
  createReportTemplateLine,
  defaultSubjectMapping,
  displayTypeForItemType,
  normalizeBalanceBasis,
  normalizeMappingDirection,
  normalizeReportTemplateLine,
  removeReportTemplateLine,
  toReportTemplateSaveLines,
  type EditableReportTemplateLine,
  type ReportTemplateSubjectMapping
} from '../utils/report-template-editor'
import { buildReportTemplateExcelHtml } from '../utils/report-template-export'
import { buildReportTemplateLayout, type ReportTemplateLayoutCell } from '../utils/report-template-layout'
import { printReportTemplatePreview } from '../utils/report-template-print'
import { tenantQueryContext } from '../utils/tenant-query-context'
import {
  PROFIT_PERIOD_MODE_CURRENT,
  PROFIT_PERIOD_MODE_YTD,
  PROFIT_PRIOR_YTD_VISIBLE,
  resolveProfitReportColumns,
  selectPublishedSystemPresets
} from '../utils/financial-report-view-model'
import { addChildLine as addReportTemplateChildLine, buildReportTemplateTree, moveLineBefore, moveLineWithinLevel, removeLineSubtree } from '../utils/report-template-tree'

type EditableLine = EditableReportTemplateLine
type EditableTemplate = Omit<ReportTemplateDetail, 'lines'> & { lines: EditableLine[] }
type SubjectMappingDraft = ReportTemplateSubjectMapping
type TemplateScope = { tenant: string; generation: number; loginInstance: string | null }

const tenantCode = computed(() => window.localStorage.getItem('fms_tenant') || 'demo')
const tenantName = computed(() => {
  try {
    const tenants = JSON.parse(window.localStorage.getItem('fms_auth_tenants') || '[]') as Array<{ tenantCode: string; tenantName: string }>
    return tenants.find((tenant) => tenant.tenantCode === tenantCode.value)?.tenantName || tenantCode.value
  } catch (error) {
    return tenantCode.value
  }
})
const loading = ref(false)
const apiError = ref('')
const rows = ref<ReportTemplateRecord[]>([])
const generationRules = ref<ReportGenerationRule[]>([])
const initialPublicationVisible = ref(false)
const initialDefinitions = ref<SystemReportInitialDefinitionOption[]>([])
const initialDefinitionsLoading = ref(false)
const initialPublicationBusy = ref(false)
const initialPublicationError = ref('')
const selectedInitialCode = ref('')
const initialPublicationResults = ref(new Map<string, { confirmed: boolean; title: string; detail: string }>())
const selectedInitialDefinition = computed(() => initialDefinitions.value.find(option => option.templateCode === selectedInitialCode.value))
const selectedInitialResult = computed(() => initialPublicationResults.value.get(selectedInitialCode.value))
const systemPresets = ref<ReportTemplateRecord[]>([])
const systemPresetVisible = ref(false)
const selectedPreset = ref<(TemplateScope & { templateCode: string; version: string }) | null>(null)
const presetVersionStale = ref(false)
const savingDraft = ref(false)
let presetSequence = 0
const detailVisible = ref(false)
const editorVisible = ref(false)
const previewVisible = ref(false)
const importVisible = ref(false)
const generationRuleVisible = ref(false)
const ruleEditorVisible = ref(false)
const ruleEditorMode = ref<'create' | 'edit'>('create')
const detailRow = ref<ReportTemplateDetail | null>(null)
const detailColumnSetting = ref<ReportTemplateColumnSetting>({ templateCode: '', visibleColumns: [] })
const editingTemplate = ref<EditableTemplate | null>(null)
const previewContext = ref({ year: new Date().getFullYear(), month: 1 })
const previewMeta = ref({ templateName: '', reportType: '' })
const previewRows = ref<ReportTemplatePreviewRow[]>([])
const previewTemplateCode = ref('')
const previewVersions = ref<ReportTemplateVersion[]>([])
const previewVersion = ref('')
const selectedLineIndex = ref(0)

watch(() => tenantQueryContext.generation, () => {
  initialPublicationVisible.value = false
  initialDefinitions.value = []
  initialDefinitionsLoading.value = false
  initialPublicationBusy.value = false
  initialPublicationError.value = ''
  selectedInitialCode.value = ''
  initialPublicationResults.value.clear()
  ++presetSequence
  systemPresets.value = []
  systemPresetVisible.value = false
  if (selectedPreset.value) cancelEditor()
}, { flush: 'sync' })
const subjectOptions = ref<AccountingSubject[]>([])
const subjectDrawerVisible = ref(false)
const subjectDraftMappings = ref<SubjectMappingDraft[]>([])
const selectedSubjectCode = ref('')
const drawerLineIndex = ref(-1)
const drawerLineSnapshot = ref<EditableLine | null>(null)
const userFormulaDraft = ref('')
const columnSettingsVisible = ref(false)
const columnSettingsDraft = ref<string[]>([])
const profitPeriodMode = ref(PROFIT_PERIOD_MODE_CURRENT)
const showPriorYearYtd = ref(false)
const draggedTreeLine = ref<EditableLine | null>(null)
const treeContextLine = ref<EditableLine | null>(null)
const previewLayout = computed(() => buildReportTemplateLayout(previewMeta.value.reportType, previewRows.value))
const editorLayout = computed(() => buildReportTemplateLayout(
  editingTemplate.value?.reportType || '',
  (editingTemplate.value?.lines || []).map((line) => ({ ...line, amount: '' })),
  editingTemplate.value?.reportType === '利润表'
    ? resolveProfitReportColumns(columnSettingsDraft.value, new Date().getFullYear(), Math.max(1, new Date().getMonth() + 1))
    : columnSettingsDraft.value,
  { year: new Date().getFullYear(), month: Math.max(1, new Date().getMonth() + 1) }
))
const isBalanceEditor = computed(() => editingTemplate.value?.reportType === '资产负债表')
function validationNotes(reportType?: string) {
  if (reportType === '资产负债表') return [
    '流动资产合计 = 各流动资产项目合计。',
    '非流动资产合计 = 各非流动资产项目合计。',
    '流动负债合计 = 各流动负债项目合计。',
    '非流动负债合计 = 各非流动负债项目合计。',
    '资产总计 = 流动资产合计 + 非流动资产合计。',
    '负债合计 = 流动负债合计 + 非流动负债合计。',
    '所有者权益合计 = 各所有者权益项目合计。',
    '资产总计 = 负债和所有者权益总计。',
    '本期期初余额应与上期期末余额一致。',
    '取数科目必须存在于对应科目版本且处于启用状态；同一科目重复取数必须明确说明。',
    '公式不得引用不存在的行次或形成循环引用；资产总计和负债及所有者权益总计必须位于各自最后一行。'
  ]
  if (reportType === '利润表') return [
    '营业利润 = 营业收入 - 营业成本及期间费用 + 各项收益 - 各项损失。',
    '利润总额 = 营业利润 + 营业外收入 - 营业外支出。',
    '净利润 = 利润总额 - 所得税费用。',
    '综合收益总额 = 净利润 + 其他综合收益的税后净额。',
    '基本每股收益和稀释每股收益按适用准则及已配置分母计算。',
    '本年累计金额为1月至所选期间累计；比较期间必须来自企业已有会计期间。',
    '净利润与资产负债表未分配利润变动及利润分配保持一致。',
    '取数科目必须存在且启用；公式不得引用不存在的行次或形成循环引用。'
  ]
  return [
    '经营活动现金流入小计 = 经营活动各流入项目合计。',
    '经营活动现金流出小计 = 经营活动各流出项目合计。',
    '经营活动现金流量净额 = 流入小计 - 流出小计。',
    '投资活动现金流量净额 = 投资活动流入小计 - 流出小计。',
    '筹资活动现金流量净额 = 筹资活动流入小计 - 流出小计。',
    '现金及现金等价物净增加额 = 经营、投资、筹资净额 + 汇率变动影响。',
    '期末现金及现金等价物余额 = 期初余额 + 净增加额。',
    '现金净变动与资产负债表货币资金变动保持一致。',
    '数据行由已关联凭证自动汇总；未关联项目允许人工补录并必须保留审计。',
    '取数项目、人工补录和公式行不得重复计入；公式不得引用不存在的行次或形成循环引用。'
  ]
}
const previewValidationNotes = computed(() => validationNotes(previewMeta.value.reportType || editingTemplate.value?.reportType))

const importForm = reactive({
  templateName: '',
  accountingStandard: '小企业会计准则',
  reportType: '资产负债表',
  content: ''
})
const importFile = ref<File | null>(null)
const ruleForm = reactive({
  ruleName: '',
  templateCode: '',
  periodTypes: ['MONTH', 'QUARTER', 'HALF_YEAR', 'YEAR'],
  generationMode: '结账自动生成并支持手动生成',
  enabled: true
})

const filters = reactive({
  reportType: '',
  status: ''
})

const enabledEnterpriseTemplates = computed(() => rows.value.filter((row) => !row.systemPreset && row.enabled))
const sortedRows = computed(() => sortTemplateRows(rows.value))
const permissions = computed(() => {
  try {
    return JSON.parse(window.localStorage.getItem('fms_permissions') || '[]') as string[]
  } catch (error) {
    return []
  }
})
const isSystemTenant = computed(() => tenantCode.value === 'system')
function hasPermission(code: string) {
  return permissions.value.includes(code) && (
    !isSystemTenant.value ||
    !['report:template_view', 'report:template_version_view', 'report:template_copy', 'report:template_edit', 'report:template_publish'].includes(code) ||
    permissions.value.includes('report:template_system_manage')
  )
}

function canPublishInitialTemplate() {
  return isSystemTenant.value && hasPermission('report:template_system_manage')
    && hasPermission('report:template_publish')
}

function canToggleTemplate(row: ReportTemplateRecord) {
  return row.enabled ? hasPermission('report:template_disable') : hasPermission('report:template_enable')
}

function shouldShowPublish(row: ReportTemplateRecord) {
  return canPublishReportTemplate(row, {
    tenantCode: tenantCode.value,
    permissions: permissions.value
  })
}

function shouldShowCreate(row: ReportTemplateRecord) {
  return canCreateReportTemplate(row, {
    tenantCode: tenantCode.value,
    permissions: permissions.value
  })
}

function shouldShowDuplicate(row: ReportTemplateRecord) {
  if (isSystemTenant.value) return shouldShowCreate(row)
  return canCopyReportTemplate(row, {
    tenantCode: tenantCode.value,
    permissions: permissions.value
  })
}

function shouldShowEdit(row: ReportTemplateRecord) {
  return canEditReportTemplate(row, {
    tenantCode: tenantCode.value,
    permissions: permissions.value
  })
}
const currentLine = computed(() => editingTemplate.value?.lines[selectedLineIndex.value] ?? null)
const projectTree = computed(() => buildReportTemplateTree(editingTemplate.value?.lines || []))
const drawerLine = computed(() => editingTemplate.value?.lines[drawerLineIndex.value] ?? null)
const leafSubjects = computed(() => subjectOptions.value.filter((subject) => subject.leaf && subject.enabled))
const drawerSubjectOptions = computed(() => {
  const selectedCodes = new Set(subjectDraftMappings.value.map((mapping) => mapping.subjectCode).filter(Boolean))
  return [...leafSubjects.value].sort((left, right) => {
    const leftSelected = selectedCodes.has(left.subjectCode)
    const rightSelected = selectedCodes.has(right.subjectCode)
    if (leftSelected !== rightSelected) return leftSelected ? -1 : 1
    return left.subjectCode.localeCompare(right.subjectCode, 'zh-Hans-CN')
  })
})

function sortTemplateRows(templateRows: ReportTemplateRecord[]) {
  const reportTypeOrder = ['资产负债表', '利润表', '现金流量表']
  return [...templateRows].sort((left, right) => {
    const typeCompare = reportTypeOrder.indexOf(left.reportType) - reportTypeOrder.indexOf(right.reportType)
    if (typeCompare !== 0) return typeCompare
    if (left.systemPreset !== right.systemPreset) return left.systemPreset ? -1 : 1
    return left.templateCode.localeCompare(right.templateCode, 'zh-Hans-CN')
  })
}

function resetFilters() {
  filters.reportType = ''
  filters.status = ''
  loadData()
}

async function openSystemPresets() {
  const sequence = ++presetSequence
  const scope = captureTemplateScope()
  try {
    const presets = await listReportTemplates({ tenantCode: scope.tenant, source: '系统模板' })
    if (sequence !== presetSequence || !currentTemplateScope(scope)) return
    systemPresets.value = selectPublishedSystemPresets(presets)
    systemPresetVisible.value = true
  } catch {
    if (sequence === presetSequence && currentTemplateScope(scope)) ElMessage.error('系统预置模板加载失败')
  }
}

async function startFromPreset(row: ReportTemplateRecord) {
  const version = row.currentVersion
  if (!version || tenantQueryContext.changing) return
  const sequence = ++presetSequence
  const scope = captureTemplateScope()
  const current = () => sequence === presetSequence && systemPresetVisible.value
    && currentTemplateScope(scope)
  try {
    const [detail, columns] = await Promise.all([
      getReportTemplate(row.templateCode, scope.tenant),
      getReportTemplateColumnSettings(row.templateCode, scope.tenant)
    ])
    if (!current()) return
    if (detail.templateCode !== row.templateCode || columns.templateCode !== row.templateCode || !detail.systemPreset
        || detail.currentVersion !== version || detail.publishStatus !== '已发布' || !detail.enabled) {
      ElMessage.warning('系统预置模板版本已变化，请重新选择。')
      await openSystemPresets()
      return
    }
    await loadSubjectOptions()
    if (!current()) return
    selectedPreset.value = { ...scope, templateCode: row.templateCode, version }
    presetVersionStale.value = false
    editingTemplate.value = {
      ...detail,
      templateName: `${detail.templateName}（企业模板）`,
      lines: detail.lines.map(toEditableLine)
    }
    selectedLineIndex.value = 0
    columnSettingsDraft.value = [...columns.visibleColumns]
    systemPresetVisible.value = false
    editorVisible.value = true
  } catch (error) {
    if (current()) ElMessage.error(getApiErrorMessage(error, '系统预置模板暂时无法打开'))
  }
}

function captureTemplateScope(): TemplateScope {
  return { tenant: tenantCode.value, generation: tenantQueryContext.generation,
    loginInstance: window.localStorage.getItem('fms_login_instance') }
}

function currentTemplateScope(scope: TemplateScope) {
  return scope.tenant === window.localStorage.getItem('fms_tenant')
    && scope.loginInstance === window.localStorage.getItem('fms_login_instance')
    && scope.generation === tenantQueryContext.generation && !tenantQueryContext.changing
}

function openImportDialog() {
  importForm.templateName = ''
  importForm.accountingStandard = '小企业会计准则'
  importForm.reportType = '资产负债表'
  importForm.content = ''
  importFile.value = null
  importVisible.value = true
}

function handleImportFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0] || null
  if (file && !file.name.toLowerCase().endsWith('.xlsx')) {
    ElMessage.warning('仅支持 .xlsx 格式的 Excel 模板文件。')
    input.value = ''
    importFile.value = null
    return
  }
  importFile.value = file
}

async function submitImportTemplate() {
  if (!importForm.templateName.trim()) {
    ElMessage.warning('请输入模板名称。')
    return
  }
  if (!importForm.content.trim() && !importFile.value) {
    ElMessage.warning('请上传 Excel 文件或粘贴模板导入内容。')
    return
  }
  try {
    const payload = {
      templateName: importForm.templateName.trim(),
      accountingStandard: importForm.accountingStandard,
      reportType: importForm.reportType
    }
    const imported = importFile.value
      ? await importReportTemplateFile(tenantCode.value, { ...payload, file: importFile.value })
      : await importReportTemplate(tenantCode.value, { ...payload, content: importForm.content })
    ElMessage.success(`已导入企业草稿模板：${imported.templateName}`)
    importVisible.value = false
    await loadData()
  } catch (error) {
    ElMessage.error('导入报表模板失败，请检查字段、公式和取数科目。')
  }
}

async function openDetail(row: ReportTemplateRecord) {
  const [detail, columns] = await Promise.all([
    getReportTemplate(row.templateCode, tenantCode.value),
    getReportTemplateColumnSettings(row.templateCode, tenantCode.value)
  ])
  detailRow.value = detail
  detailColumnSetting.value = columns
  await loadSubjectOptions()
  detailVisible.value = true
}

async function openEditor(row: ReportTemplateRecord) {
  selectedPreset.value = null
  presetVersionStale.value = false
  const [detail, columns] = await Promise.all([
    getReportTemplate(row.templateCode, tenantCode.value),
    getReportTemplateColumnSettings(row.templateCode, tenantCode.value)
  ])
  await loadSubjectOptions()
  editingTemplate.value = {
    ...detail,
    lines: detail.lines.map(toEditableLine)
  }
  selectedLineIndex.value = 0
  columnSettingsDraft.value = [...columns.visibleColumns]
  editorVisible.value = true
}

async function openColumnSettings() {
  if (!editingTemplate.value || editingTemplate.value.reportType !== '利润表') return
  profitPeriodMode.value = columnSettingsDraft.value.includes(PROFIT_PERIOD_MODE_YTD)
    ? PROFIT_PERIOD_MODE_YTD
    : PROFIT_PERIOD_MODE_CURRENT
  showPriorYearYtd.value = columnSettingsDraft.value.includes(PROFIT_PRIOR_YTD_VISIBLE)
  columnSettingsVisible.value = true
}

function cancelEditor() {
  selectedPreset.value = null
  presetVersionStale.value = false
  editorVisible.value = false
}

async function saveColumnSettings() {
  if (!editingTemplate.value) return
  try {
    columnSettingsDraft.value = [
      '项目', '行次', profitPeriodMode.value, '本年累计金额',
      ...(showPriorYearYtd.value ? [PROFIT_PRIOR_YTD_VISIBLE] : [])
    ]
    const saved = await saveReportTemplateColumnSettings(
      editingTemplate.value.templateCode,
      tenantCode.value,
      columnSettingsDraft.value
    )
    columnSettingsDraft.value = [...saved.visibleColumns]
    columnSettingsVisible.value = false
    ElMessage.success('利润表列设置已保存')
  } catch {
    ElMessage.error('保存利润表列设置失败，请检查必显列。')
  }
}

async function openPreview(row: ReportTemplateRecord) {
  previewTemplateCode.value = row.templateCode
  previewVersion.value = ''
  previewVersions.value = hasPermission('report:template_version_view')
    ? await listReportTemplateVersions(row.templateCode, tenantCode.value)
    : []
  await loadPreviewVersion()
  previewVisible.value = true
}

async function loadPreviewVersion() {
  if (!previewTemplateCode.value) return
  const preview = await previewReportTemplate(previewTemplateCode.value, tenantCode.value, previewVersion.value || undefined)
  previewContext.value = { year: preview.year, month: preview.month }
  previewMeta.value = { templateName: preview.templateName, reportType: preview.reportType }
  previewRows.value = preview.rows
}

function formatVersionTime(value: string) {
  return value ? value.replace('T', ' ').slice(0, 16) : ''
}

async function exportTemplate(row: ReportTemplateRecord, format: 'excel' | 'pdf') {
  try {
    const preview = await previewReportTemplate(row.templateCode, tenantCode.value)
    await recordReportTemplateOutput(row.templateCode, tenantCode.value, 'export')
    if (format === 'pdf') {
      printReportTemplatePreview({
        templateName: preview.templateName,
        reportType: preview.reportType,
        year: preview.year,
        month: preview.month,
        rows: preview.rows
      })
      ElMessage.info('已打开打印窗口，请选择另存为 PDF。')
      return
    }
    const filename = `${sanitizeFilename(row.templateCode)}-报表模板.xls`
    await downloadFile({
      fileName: filename,
      contentType: 'application/vnd.ms-excel;charset=utf-8',
      content: `\uFEFF${buildReportTemplateExcelHtml({
        templateName: preview.templateName,
        reportType: preview.reportType,
        year: preview.year,
        month: preview.month,
        rows: preview.rows
      })}`
    })
    ElMessage.success(`已生成导出文件：${filename}`)
  } catch (error) {
    ElMessage.error('报表模板导出失败，请稍后重试。')
  }
}

function handleExportTemplateCommand(row: ReportTemplateRecord, command: string | number | object) {
  return exportTemplate(row, command === 'pdf' ? 'pdf' : 'excel')
}

async function printTemplate(row: ReportTemplateRecord) {
  try {
    const preview = await previewReportTemplate(row.templateCode, tenantCode.value)
    await recordReportTemplateOutput(row.templateCode, tenantCode.value, 'print')
    previewContext.value = { year: preview.year, month: preview.month }
    previewMeta.value = { templateName: preview.templateName, reportType: preview.reportType }
    previewRows.value = preview.rows
    printReportTemplatePreview({
      templateName: preview.templateName,
      reportType: preview.reportType,
      year: preview.year,
      month: preview.month,
      rows: preview.rows
    })
    previewVisible.value = true
    ElMessage.info('已打开报表模板预览，请在打印窗口确认。')
  } catch (error) {
    ElMessage.error('报表模板打印失败，请稍后重试。')
  }
}

async function loadData() {
  loading.value = true
  apiError.value = ''
  try {
    rows.value = await listReportTemplates({
      tenantCode: tenantCode.value,
      reportType: filters.reportType || undefined,
      source: isSystemTenant.value ? '系统模板' : '企业模板',
      status: filters.status || undefined
    })
    generationRules.value = !isSystemTenant.value && hasPermission('report:rule_view')
      ? await listReportGenerationRules(tenantCode.value)
      : []
  } catch (error) {
    generationRules.value = []
    apiError.value = '报表模板加载失败，请检查后端服务和报表模板权限。'
    ElMessage.error(apiError.value)
  } finally {
    loading.value = false
  }
}

async function toggleGenerationRule(row: ReportGenerationRule) {
  try {
    await updateReportGenerationRuleStatus(tenantCode.value, row.templateCode, !row.enabled)
    ElMessage.success(row.enabled ? '报表生成规则已停用' : '报表生成规则已启用')
    await loadData()
  } catch (error) {
    ElMessage.error('报表生成规则状态更新失败')
  }
}

function openCreateRule() {
  if (enabledEnterpriseTemplates.value.length === 0) {
    ElMessage.warning('请先基于系统模板新建并启用企业模板。')
    return
  }
  const template = enabledEnterpriseTemplates.value[0]
  ruleEditorMode.value = 'create'
  ruleForm.ruleName = `${template.templateName}自动生成规则`
  ruleForm.templateCode = template.templateCode
  ruleForm.periodTypes = ['MONTH', 'QUARTER', 'HALF_YEAR', 'YEAR']
  ruleForm.generationMode = '结账自动生成并支持手动生成'
  ruleForm.enabled = true
  ruleEditorVisible.value = true
}

function openEditRule(row: ReportGenerationRule) {
  ruleEditorMode.value = 'edit'
  ruleForm.ruleName = row.ruleName
  ruleForm.templateCode = row.templateCode
  ruleForm.periodTypes = [...row.periodTypes]
  ruleForm.generationMode = row.generationMode
  ruleForm.enabled = row.enabled
  ruleEditorVisible.value = true
}

async function submitRule() {
  if (!ruleForm.ruleName.trim() || !ruleForm.templateCode || ruleForm.periodTypes.length === 0) {
    ElMessage.warning('请完整填写规则名称、模板和期间类型。')
    return
  }
  try {
    await saveReportGenerationRule(tenantCode.value, ruleForm.templateCode, {
      ruleName: ruleForm.ruleName.trim(),
      trialBasis: '正式口径（仅已记账凭证）',
      generationMode: ruleForm.generationMode,
      enabled: ruleForm.enabled,
      periodTypes: ruleForm.periodTypes
    })
    ElMessage.success('报表生成规则已保存')
    ruleEditorVisible.value = false
    await loadData()
  } catch (error) {
    ElMessage.error('报表生成规则保存失败，请检查模板和规则字段。')
  }
}

async function duplicateTemplate(row: ReportTemplateRecord) {
  try {
    if (isSystemTenant.value) {
      await copyReportTemplate(row.templateCode, tenantCode.value)
      ElMessage.success('已复制为未发布的系统草稿')
    } else {
      await duplicateReportTemplate(row.templateCode, tenantCode.value)
      ElMessage.success('已复制企业报表模板，新副本默认为停用')
    }
    await loadData()
  } catch (error) {
    ElMessage.error(isSystemTenant.value ? '复制系统草稿失败' : '复制企业报表模板失败')
  }
}

async function removeTemplate(row: ReportTemplateRecord) {
  try {
    await ElMessageBox.confirm(
      `删除后无法恢复，确认删除企业模板“${row.templateName}”吗？`,
      '删除企业模板',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' }
    )
    await deleteReportTemplate(row.templateCode, tenantCode.value)
    ElMessage.success('企业模板已删除')
    await loadData()
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    ElMessage.error('模板仍被生成规则或正式报表引用，不能删除')
  }
}

async function openInitialPublication() {
  const scope = captureTemplateScope()
  if (!currentTemplateScope(scope) || !canPublishInitialTemplate()
    || initialDefinitionsLoading.value || initialPublicationBusy.value) return
  initialPublicationVisible.value = true
  initialDefinitionsLoading.value = true
  initialPublicationError.value = ''
  selectedInitialCode.value = ''
  initialDefinitions.value = []
  try {
    const options = await listSystemReportInitialDefinitions()
    if (!currentTemplateScope(scope) || !canPublishInitialTemplate()) return
    const expectedCount = 6
    if (options.length !== expectedCount || new Set(options.map(option => option.templateCode)).size !== expectedCount
      || options.some(option => !option.templateCode || !option.templateName
        || !['enterprise', 'small'].includes(option.accountingStandard)
        || !/^[a-f0-9]{64}$/i.test(option.initialDefinitionSha256))) {
      throw new Error('系统报表定义不完整')
    }
    initialDefinitions.value = options
  } catch (error) {
    if (currentTemplateScope(scope)) {
      initialPublicationError.value = getApiErrorMessage(error, '系统报表定义未能完整读取，请关闭后重试。')
    }
  } finally {
    if (currentTemplateScope(scope)) initialDefinitionsLoading.value = false
  }
}

function initialOptionLabel(option: SystemReportInitialDefinitionOption) {
  const labels = { enterprise: '企业会计准则', small: '小企业会计准则' }
  const standard = labels[option.accountingStandard]
  return `${standard} · ${option.templateName}（${option.templateCode}）`
}

async function readInitialPublication(scope: TemplateScope, definition: SystemReportInitialDefinitionOption, confirmed: boolean) {
  const canReadHistory = hasPermission('report:template_version_view')
  const versions = canReadHistory
    ? await listReportTemplateVersions(definition.templateCode, scope.tenant).catch(() => null)
    : null
  if (!currentTemplateScope(scope)) return
  const firstVersion = versions?.find(version => version.versionCode === 'v1')
  const digest = firstVersion?.configurationSha256
  const versionEvidence = firstVersion
    ? `已读回 v1${digest && /^[a-f0-9]{64}$/i.test(digest) ? `，配置摘要 ${digest}` : ''}。`
    : canReadHistory ? '暂未读回 v1。' : '当前账号无版本历史查看权限。'
  initialPublicationResults.value.set(definition.templateCode, {
    confirmed,
    title: confirmed ? `${definition.templateCode} v1 已发布` : '发布结果尚未确认',
    detail: confirmed ? versionEvidence
      : `${versionEvidence}请先核对原发布审计。提交的定义摘要 ${definition.initialDefinitionSha256}。`
  })
}

async function reviewInitialPublication() {
  const scope = captureTemplateScope()
  const definition = selectedInitialDefinition.value
  if (!definition || initialPublicationBusy.value || !currentTemplateScope(scope) || !canPublishInitialTemplate()) return
  initialPublicationBusy.value = true
  try {
    await readInitialPublication(scope, definition, false)
    if (currentTemplateScope(scope) && hasPermission('report:template_view')) await loadData()
  } finally {
    if (currentTemplateScope(scope)) initialPublicationBusy.value = false
  }
}

async function publishInitialTemplate() {
  const scope = captureTemplateScope()
  const definition = selectedInitialDefinition.value
  if (!definition || selectedInitialResult.value || initialPublicationBusy.value
    || !currentTemplateScope(scope) || !canPublishInitialTemplate()) return
  initialPublicationBusy.value = true
  initialPublicationError.value = ''
  try {
    const confirmed = await ElMessageBox.confirm(`确认首次发布“${initialOptionLabel(definition)}”？`,
      '首次发布系统报表', { type: 'warning', confirmButtonText: '发布', cancelButtonText: '取消' })
      .then(() => true, () => false)
    if (!confirmed || !currentTemplateScope(scope) || !canPublishInitialTemplate()
      || selectedInitialDefinition.value !== definition) return
    const detail = await publishReportTemplate(definition.templateCode, scope.tenant, definition.initialDefinitionSha256)
    if (!currentTemplateScope(scope)) return
    if (detail.templateCode !== definition.templateCode || !detail.systemPreset
      || detail.publishStatus !== '已发布' || !detail.subjectVersionCode || !detail.lineCount) {
      throw new Error('发布回读范围不一致')
    }
    await readInitialPublication(scope, definition, true)
    if (currentTemplateScope(scope) && hasPermission('report:template_view')) await loadData()
  } catch (error) {
    if (!currentTemplateScope(scope)) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (status && status !== 408 && status < 500) {
      initialPublicationError.value = getApiErrorMessage(error, '系统报表首次发布失败。')
    } else {
      await readInitialPublication(scope, definition, false)
      if (currentTemplateScope(scope) && hasPermission('report:template_view')) await loadData()
    }
  } finally {
    if (currentTemplateScope(scope)) initialPublicationBusy.value = false
  }
}

async function publishTemplate(row: ReportTemplateRecord) {
  try {
    await publishReportTemplate(row.templateCode, tenantCode.value)
    ElMessage.success('报表模板已发布')
    await loadData()
  } catch (error) {
    ElMessage.error('报表模板发布失败，请检查权限和模板配置')
  }
}

async function toggleStatus(row: ReportTemplateRecord) {
  try {
    if (row.enabled) {
      await disableReportTemplate(row.templateCode, tenantCode.value)
      ElMessage.success('企业模板已停用')
    } else {
      await enableReportTemplate(row.templateCode, tenantCode.value)
      ElMessage.success('企业模板已启用')
    }
    await loadData()
  } catch (error) {
    ElMessage.error('企业模板状态更新失败')
  }
}

function addLine() {
  if (!editingTemplate.value) return
  editingTemplate.value.lines.push(createReportTemplateLine(editingTemplate.value.lines.length + 1))
  selectedLineIndex.value = editingTemplate.value.lines.length - 1
}

function isEditorItemColumn(cellIndex: number) {
  if (editingTemplate.value?.reportType === '资产负债表') return cellIndex === 0 || cellIndex === 4
  if (editingTemplate.value?.reportType === '现金流量表') return cellIndex === 1
  return cellIndex === 0
}

function editorRowItemKey(row: ReportTemplateLayoutCell[]) {
  return row.find((cell, index) => isEditorItemColumn(index) && cell.itemKey)?.itemKey || ''
}

function configureEditorLine(itemKey: string) {
  const line = editingTemplate.value?.lines.find((item) => item.itemKey === itemKey)
  if (line) openSubjectDrawer(line)
}

function insertEditorLineAfter(itemKey: string) {
  if (!editingTemplate.value) return
  const index = editingTemplate.value.lines.findIndex((line) => line.itemKey === itemKey)
  if (index < 0) return
  const inserted = createReportTemplateLine(index + 2)
  inserted.indentLevel = editingTemplate.value.lines[index].indentLevel
  editingTemplate.value.lines.splice(index + 1, 0, inserted)
  selectedLineIndex.value = index + 1
  openSubjectDrawer(inserted)
}

function removeEditorLine(itemKey: string) {
  if (!editingTemplate.value) return
  const index = editingTemplate.value.lines.findIndex((line) => line.itemKey === itemKey)
  if (index >= 0) removeLine(index)
}

function addChildLine() {
  if (!editingTemplate.value || !currentLine.value) return
  const parentIndex = editingTemplate.value.lines.indexOf(currentLine.value)
  editingTemplate.value.lines = addReportTemplateChildLine(editingTemplate.value.lines, parentIndex)
  selectedLineIndex.value = parentIndex + 1
}

function removeLine(index: number) {
  if (!editingTemplate.value) return
  editingTemplate.value.lines = removeReportTemplateLine(editingTemplate.value.lines, index)
  selectedLineIndex.value = Math.min(selectedLineIndex.value, Math.max(0, editingTemplate.value.lines.length - 1))
}

function removeTreeLine(line: EditableLine) {
  if (!editingTemplate.value) return
  const index = editingTemplate.value.lines.indexOf(line)
  if (index < 0) return
  editingTemplate.value.lines = removeLineSubtree(editingTemplate.value.lines, index)
  selectedLineIndex.value = Math.min(selectedLineIndex.value, Math.max(0, editingTemplate.value.lines.length - 1))
}

function moveLine(line: EditableLine, direction: -1 | 1) {
  if (!editingTemplate.value) return
  const index = editingTemplate.value.lines.indexOf(line)
  if (index < 0) return
  editingTemplate.value.lines = moveLineWithinLevel(editingTemplate.value.lines, index, direction)
  selectedLineIndex.value = editingTemplate.value.lines.findIndex((item) => item.itemKey === line.itemKey)
}

function startTreeDrag(line: EditableLine) {
  draggedTreeLine.value = line
}

function dropTreeDrag(target: EditableLine) {
  if (!editingTemplate.value || !draggedTreeLine.value || draggedTreeLine.value === target) return
  const sourceIndex = editingTemplate.value.lines.indexOf(draggedTreeLine.value)
  const targetIndex = editingTemplate.value.lines.indexOf(target)
  if (sourceIndex < 0 || targetIndex < 0) return
  const moved = moveLineBefore(editingTemplate.value.lines, sourceIndex, targetIndex)
  if (moved === editingTemplate.value.lines) {
    ElMessage.warning('仅允许在同一父项目下拖拽调整顺序。')
    return
  }
  editingTemplate.value.lines = moved
  selectedLineIndex.value = editingTemplate.value.lines.findIndex((item) => item.itemKey === draggedTreeLine.value?.itemKey)
  draggedTreeLine.value = null
}

function openTreeContext(line: EditableLine) {
  selectLine(line)
  treeContextLine.value = line
}

function selectLine(row: EditableLine | undefined) {
  if (!editingTemplate.value || !row) return
  const index = editingTemplate.value.lines.indexOf(row)
  selectedLineIndex.value = index >= 0 ? index : 0
}

function selectTreeLine(node: { line: EditableLine }) {
  selectLine(node.line)
}

function addSelectedSubjectMapping() {
  if (!selectedSubjectCode.value) {
    ElMessage.warning('请选择末级科目后再添加。')
    return
  }
  if (subjectDraftMappings.value.some((mapping) => mapping.subjectCode === selectedSubjectCode.value)) {
    ElMessage.warning('该取数科目已在已选列表中。')
    return
  }
  subjectDraftMappings.value.push(defaultSubjectMapping(selectedSubjectCode.value))
  selectedSubjectCode.value = ''
}

function removeSubjectMapping(index: number) {
  subjectDraftMappings.value.splice(index, 1)
}

function openSubjectDrawer(row: EditableLine) {
  if (!editingTemplate.value) return
  const index = editingTemplate.value.lines.indexOf(row)
  if (index < 0) return
  drawerLineIndex.value = index
  drawerLineSnapshot.value = cloneEditableLine(row)
  userFormulaDraft.value = formatUserFormula(row.formula, editingTemplate.value.lines, '')
  selectedLineIndex.value = index
  subjectDraftMappings.value = row.sourceSubjectMappings.map((mapping) => ({
    subjectCode: mapping.subjectCode,
    direction: normalizeMappingDirection(mapping.direction),
    balanceBasis: normalizeBalanceBasis(mapping.balanceBasis),
    display: mapping.display !== false,
    remark: mapping.remark || ''
  }))
  selectedSubjectCode.value = ''
  subjectDrawerVisible.value = true
}

function cancelSubjectDrawer() {
  if (drawerLine.value && drawerLineSnapshot.value) Object.assign(drawerLine.value, cloneEditableLine(drawerLineSnapshot.value))
  subjectDrawerVisible.value = false
  drawerLineIndex.value = -1
  subjectDraftMappings.value = []
  selectedSubjectCode.value = ''
  drawerLineSnapshot.value = null
  userFormulaDraft.value = ''
}

function cloneEditableLine(line: EditableLine) {
  return JSON.parse(JSON.stringify(line)) as EditableLine
}

function confirmSubjectDrawer() {
  if (drawerLine.value) {
    const parsedFormula = parseUserFormula(userFormulaDraft.value, editingTemplate.value?.lines || [])
    if (parsedFormula === null) {
      ElMessage.warning('计算关系只能使用现有行次进行加减，例如：第12行+第18行-第21行。')
      return
    }
    drawerLine.value.formula = parsedFormula
    drawerLine.value.sourceSubjectMappings = subjectDraftMappings.value
      .filter((mapping) => mapping.subjectCode)
      .map((mapping) => ({
        subjectCode: mapping.subjectCode,
        direction: normalizeMappingDirection(mapping.direction),
        balanceBasis: normalizeBalanceBasis(mapping.balanceBasis),
        display: mapping.display !== false,
        remark: mapping.remark || ''
      }))
  }
  drawerLineSnapshot.value = null
  cancelSubjectDrawer()
}

async function saveDraft() {
  const editor = editingTemplate.value
  const preset = selectedPreset.value
  if (!editor || !editorVisible.value || savingDraft.value || presetVersionStale.value) return
  const scope = preset ?? captureTemplateScope()
  const current = () => editor === editingTemplate.value && editorVisible.value && currentTemplateScope(scope)
  if (!current()) return
  savingDraft.value = true
  try {
    const payload = { templateName: editor.templateName, lines: toReportTemplateSaveLines(editor.lines) }
    if (preset) {
      await createReportTemplateFromPreset(preset.templateCode, scope.tenant, payload, preset.version)
    } else {
      await saveReportTemplateDraft(editor.templateCode, scope.tenant, payload)
    }
    if (!current()) return
    ElMessage.success(preset ? '企业模板已创建并保存为 v1' : '模板已保存')
    cancelEditor()
    await loadData()
  } catch (error) {
    if (!current()) return
    if (preset && isReportTemplateSourceVersionConflict(error)) {
      presetVersionStale.value = true
      return
    }
    ElMessage.error(getApiErrorMessage(error, '保存模板失败，请检查模板名称、取数科目、公式和项目行。'))
  } finally {
    savingDraft.value = false
  }
}

function printPreview() {
  if (!previewRows.value.length) {
    ElMessage.warning('暂无模板预览数据，不能打印。')
    return
  }
  printReportTemplatePreview({
    templateName: previewMeta.value.templateName,
    reportType: previewMeta.value.reportType,
    tenantName: tenantName.value,
    year: previewContext.value.year,
    month: previewContext.value.month,
    rows: previewRows.value
  })
}

function formatSubjectMappings(row: ReportTemplatePreviewRow) {
  const mappings = row.sourceSubjectMappings || []
  if (mappings.length) {
    return mappings
      .map((mapping) => `${mapping.subjectCode}（${formatMappingDirection(mapping.direction)}）`)
      .join('、')
  }
  return row.sourceSubjects?.length ? row.sourceSubjects.join('、') : '-'
}

function formatLineSubjectMappings(row: ReportTemplateLine) {
  const mappings = row.sourceSubjectMappings || []
  if (mappings.length) {
    return mappings.map((mapping) => mapping.subjectCode).join('、')
  }
  return row.sourceSubjects?.length ? row.sourceSubjects.join('、') : '-'
}

function formatLineDirections(row: ReportTemplateLine) {
  const mappings = row.sourceSubjectMappings || []
  if (mappings.length) {
    return mappings.map((mapping) => `${mapping.subjectCode}（${formatMappingDirection(mapping.direction)}）`).join('、')
  }
  return row.sourceSubjects?.length ? '加项' : '-'
}

function formatLineBalanceBasis(row: ReportTemplateLine) {
  const mappings = row.sourceSubjectMappings || []
  if (!mappings.length) return '-'
  return mappings.map((mapping) => `${mapping.subjectCode}（${normalizeBalanceBasis(mapping.balanceBasis)}）`).join('、')
}

function formatLineDisplay(row: ReportTemplateLine) {
  const mappings = row.sourceSubjectMappings || []
  if (!mappings.length) return '-'
  return mappings.map((mapping) => `${mapping.subjectCode}（${mapping.display === false ? '否' : '是'}）`).join('、')
}

function formatLineMappingRemarks(row: ReportTemplateLine) {
  const remarks = (row.sourceSubjectMappings || [])
    .map((mapping) => mapping.remark?.trim())
    .filter(Boolean)
  return remarks.length ? remarks.join('、') : '-'
}

function formatLineMappingDetails(row: ReportTemplateLine) {
  const mappings = row.sourceSubjectMappings || []
  if (!mappings.length) return row.sourceSubjects?.length ? row.sourceSubjects.join('、') : row.remark?.trim() || '-'
  return mappings.map((mapping) => {
    const remark = mapping.remark?.trim() ? `，${mapping.remark.trim()}` : ''
    return `${formatSubjectOption(mapping.subjectCode)}（${formatMappingDirection(mapping.direction)}，${normalizeBalanceBasis(mapping.balanceBasis)}${remark}）`
  }).join('；')
}

function editorLineRuleSummary(itemKey: string) {
  const line = editingTemplate.value?.lines.find(item => item.itemKey === itemKey)
  if (!line) return '未找到项目配置'
  const formula = formatUserFormula(line.formula, editingTemplate.value?.lines || [], '')
  if (formula) return `公式：${formula}`
  const mapping = formatLineMappingDetails(line)
  if (mapping !== '-') return `取数：${mapping}`
  return ['标题行', '文本行', '空白行'].includes(line.itemType || '') ? '无需取数' : '未设置取数科目或公式'
}

function formatUserFormula(
  formula: string | undefined,
  lines: Array<Pick<ReportTemplateLine, 'lineNo' | 'itemKey'>>,
  emptyValue = '-'
) {
  if (!formula?.trim()) return emptyValue
  const lineByKey = new Map(lines.map((line) => [line.itemKey, line.lineNo]))
  return formula.replace(/[A-Za-z_][A-Za-z0-9_]*/g, (key) => {
    const lineNo = lineByKey.get(key)
    return lineNo ? `第${lineNo}行` : '未知行'
  })
}

function parseUserFormula(
  formula: string,
  lines: Array<Pick<ReportTemplateLine, 'lineNo' | 'itemKey'>>
) {
  const normalized = formula.replace(/\s+/g, '')
  if (!normalized) return ''
  if (!/^第\d+行(?:[+-]第\d+行)*$/.test(normalized)) return null
  const keyByLine = new Map(lines.map((line) => [line.lineNo, line.itemKey]))
  let invalid = false
  const internal = normalized.replace(/第(\d+)行/g, (_, value) => {
    const key = keyByLine.get(Number(value))
    if (!key) invalid = true
    return key || ''
  })
  return invalid ? null : internal
}

function formatMappingDirection(direction?: string) {
  if (direction === '负数' || direction === '抵减' || direction === 'subtract') {
    return '抵减'
  }
  return '加项'
}

function formatSubjectOption(subjectCode: string) {
  const subject = leafSubjects.value.find((item) => item.subjectCode === subjectCode)
  return subject ? `${subject.subjectCode} ${subject.subjectName}` : subjectCode || '-'
}

function sanitizeFilename(value: string) {
  return value.replace(/[\\/:*?"<>|]/g, '_')
}

async function loadSubjectOptions() {
  const scope = captureTemplateScope()
  const year = Number(new Intl.DateTimeFormat('en-US', { year: 'numeric', timeZone: 'Asia/Shanghai' }).format(new Date()))
  try {
    const tree = await listAccountingSubjects(scope.tenant, year)
    if (currentTemplateScope(scope)) subjectOptions.value = tree.subjects
  } catch (error) {
    if (!currentTemplateScope(scope)) return
    subjectOptions.value = []
    ElMessage.warning('会计科目加载失败，取数科目选择可能不可用。')
  }
}

function toEditableLine(line: ReportTemplateLine): EditableLine {
  return normalizeReportTemplateLine(line)
}

onMounted(loadData)
</script>

<style scoped>
.report-template-page,
.report-template-page .section-block {
  min-width: 0;
}

.template-list-table {
  width: 100%;
}

.template-editor-grid {
  display: grid;
  grid-template-columns: minmax(360px, 1.2fr) minmax(280px, 0.9fr) minmax(320px, 0.9fr);
  gap: 16px;
  align-items: start;
}

.editor-pane {
  min-width: 0;
}

.report-project-tree {
  max-height: 560px;
  overflow: auto;
  padding-right: 6px;
}

:deep(.report-project-tree .el-tree-node__content) {
  height: auto;
  min-height: 52px;
  padding: 3px 0;
  align-items: stretch;
}

.project-tree-node {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  grid-template-areas:
    "name type"
    "actions actions";
  gap: 4px 8px;
  width: 100%;
  min-width: 0;
  padding: 5px 8px;
  border-radius: 4px;
}

.project-tree-node.is-selected {
  background: var(--el-color-primary-light-9, #ecf5ff);
}

.project-tree-node > span {
  grid-area: name;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.project-tree-node > small {
  grid-area: type;
  color: #909399;
  white-space: nowrap;
}

.project-tree-node > .row-actions {
  grid-area: actions;
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-start;
  gap: 2px 8px;
}

.project-tree-node > .row-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.pane-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.mapping-help {
  margin-bottom: 10px;
}

.mapping-preview-list {
  display: grid;
  gap: 8px;
}

.mapping-preview-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 56px 108px 56px;
  gap: 8px;
  align-items: center;
  padding: 8px 10px;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  background: #fff;
  color: #606266;
  font-size: 13px;
}

.mapping-preview-row strong {
  min-width: 0;
  overflow: hidden;
  color: #303133;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.drawer-project {
  display: grid;
  gap: 6px;
  padding: 12px;
  margin-bottom: 12px;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  background: #f8fafc;
}

.drawer-project span {
  color: #606266;
  font-size: 13px;
}

.subject-picker-section {
  padding: 12px;
  margin-bottom: 14px;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  background: #fff;
}

.subject-picker-section .pane-heading span {
  color: #606266;
  font-size: 13px;
}

.subject-picker-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 72px;
  gap: 8px;
  align-items: center;
}

.subject-mapping-header,
.subject-mapping-row {
  display: grid;
  grid-template-columns: minmax(170px, 1fr) 88px 126px 116px minmax(110px, 0.8fr) 64px;
  gap: 8px;
  align-items: center;
}

.subject-mapping-header {
  margin-bottom: 6px;
  color: #606266;
  font-size: 13px;
}

.subject-mapping-row {
  margin-bottom: 8px;
}

.selected-subject {
  min-width: 0;
  overflow: hidden;
  color: #303133;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.subject-picker,
.subject-select,
.direction-select,
.basis-select,
.mapping-remark,
.form-control {
  width: 100%;
}

.formal-preview-scroll {
  overflow-x: auto;
}

.report-preview-paper h3 {
  margin: 0 0 10px;
  text-align: center;
  font-size: 20px;
}

.template-editor-paper {
  padding: 16px;
  border: 1px solid #dcdfe6;
  background: #fff;
}

.template-editor-paper > h3 {
  margin: 0 0 10px;
  text-align: center;
  font-size: 20px;
}

.template-editor-table {
  min-width: 880px;
}

.template-editor-table td {
  position: relative;
}

.template-editor-table td .el-button {
  float: right;
}

.editor-item-content {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 4px 8px;
  align-items: start;
}

.editor-rule-summary {
  grid-column: 1 / -1;
  color: #606266;
  line-height: 1.45;
  overflow-wrap: anywhere;
}

.editor-row-tools {
  white-space: nowrap;
}

.line-config-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 16px;
}

.report-preview-meta,
.report-signatures {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  margin: 8px 0;
}

.side-row-tools {
  display: inline-flex;
  gap: 6px;
  margin-left: auto;
}

.preview-version-note,
.editor-validation-notes,
.detail-validation-notes {
  color: #606266;
  font-size: 13px;
}

.editor-validation-notes,
.detail-validation-notes {
  margin-top: 12px;
}

.editor-validation-notes p,
.detail-validation-notes p {
  margin: 5px 0 0;
}

.report-signatures {
  margin-top: 16px;
  color: #303133;
}

.signature-reserved {
  flex: 0 0 220px;
  min-width: 220px;
  text-align: left;
  white-space: nowrap;
}

.formal-preview-table {
  width: 100%;
  min-width: 760px;
  border-collapse: collapse;
  table-layout: fixed;
}

.formal-preview-table th,
.formal-preview-table td {
  height: 38px;
  padding: 7px 10px;
  border: 1px solid #dcdfe6;
  color: #303133;
  text-align: left;
  vertical-align: middle;
}

.formal-preview-table th {
  background: #f5f7fa;
  font-weight: 600;
}

.formal-preview-table td.is-money {
  text-align: right;
}

.formal-preview-table .is-bold {
  font-weight: 700;
}

@media (max-width: 1180px) {
  .template-editor-grid {
    grid-template-columns: 1fr;
  }
}
</style>
