<template>
  <section v-loading="loading" class="label-designer" aria-label="资产标签模板">
    <div class="label-actions">
      <el-select :model-value="selectedId" aria-label="标签模板" placeholder="选择标签模板" :disabled="locked"
        @change="selectTemplate">
        <el-option v-for="row in templates" :key="row.templateId" :value="row.templateId"
          :label="row.name + (row.builtIn ? '（内置）' : '')" />
      </el-select>
      <el-button :disabled="locked" @click="selectTemplate('')">新建模板</el-button>
      <el-button :disabled="locked" @click="refresh">刷新</el-button>
    </div>
    <el-alert v-if="message" :title="message" :type="pending ? 'warning' : 'error'" :closable="false" show-icon />
    <el-button v-if="pending" class="label-lookup" :loading="working" @click="queryPending">查询原请求结果</el-button>
    <div v-if="master" class="label-actions" aria-label="模板版本和状态">
      <span>{{ master.enabled ? '已启用' : master.templateVersionId ? '已停用' : '未启用' }}</span>
      <span v-if="master.versionNo">当前版本 {{ master.versionNo }}</span>
      <el-select v-model="historyId" aria-label="查看发布版本" placeholder="查看发布版本" clearable :disabled="locked"
        @change="changeVersion">
        <el-option v-for="item in master.versions" :key="item.templateVersionId" :value="item.templateVersionId"
          :label="`版本 ${item.versionNo} · ${item.name}`" />
      </el-select>
      <el-button v-if="history && (!master.enabled || master.templateVersionId !== history.templateVersionId)"
        :disabled="locked || dirty" @click="command('ACTIVATE')">启用此版本</el-button>
      <el-button v-if="master.enabled" :disabled="locked || dirty" @click="command('DISABLE')">停用</el-button>
    </div>
    <el-form label-position="top" aria-label="标签版式" @submit.prevent>
      <div class="label-actions">
        <el-form-item label="模板名称">
          <el-input v-if="editable" v-model="draft.name" :disabled="locked" maxlength="80" />
          <span v-else>{{ history?.name || master?.name }}</span>
        </el-form-item>
        <el-form-item label="宽（毫米）">
          <el-input-number v-if="editable" v-model="draft.layout.widthMm" :disabled="locked" :controls="false" :precision="3" />
          <span v-else>{{ displayed.widthMm }}</span>
        </el-form-item>
        <el-form-item label="高（毫米）">
          <el-input-number v-if="editable" v-model="draft.layout.heightMm" :disabled="locked" :controls="false" :precision="3" />
          <span v-else>{{ displayed.heightMm }}</span>
        </el-form-item>
      </div>
      <div class="label-body" :class="{ 'is-readonly': !editable }">
        <div v-if="editable" class="label-palette" role="group" aria-label="可添加字段">
          <button v-for="field in fields" :key="field" type="button" :draggable="!locked && !used(field)"
            :disabled="locked || used(field)" @dragstart="startDrag(field, true, $event)" @dragend="dragged = null"
            @click="addField(field)">{{ names[field] }}</button>
        </div>
        <div>
          <div class="label-canvas" :style="{ aspectRatio: paperRatio, maxWidth: `${68 * paperRatio}vh` }" aria-label="标签画布"
            @dragover.prevent @drop.prevent="dropField">
            <button v-for="area in displayed.fields" :key="area.field" type="button" class="label-field"
              :class="{ 'is-selected': selectedField === area.field && !simulate }" :style="areaStyle(area)"
              :aria-label="names[area.field]" :aria-pressed="selectedField === area.field"
              :draggable="editable && !locked && !simulate" @click="selectedField = area.field"
              @dragstart="startDrag(area.field, false, $event)" @dragend="dragged = null">
              <span v-if="simulate && area.field === 'BARCODE'" class="sample-barcode" aria-label="条码示意"></span>
              <span v-else :class="{ 'wrap-sample': simulate && area.wrap }">{{ simulate ? samples[area.field] : names[area.field] }}</span>
            </button>
          </div>
          <p v-if="simulate" class="label-caption">模拟数据 · 机器码仅作位置示意</p>
        </div>
        <div v-if="editable && activeArea" class="label-properties" role="group" :aria-label="`编辑${names[activeArea.field]}`">
          <el-form-item v-for="[key, label] in measurements" :key="key" :label="label">
            <el-input-number v-model="activeArea[key]" :disabled="locked" :controls="false" :precision="3" />
          </el-form-item>
          <template v-if="!machineCode(activeArea.field)">
            <el-form-item label="字号（pt）"><el-input-number v-model="activeArea.fontPt" :disabled="locked" :controls="false" :precision="3" /></el-form-item>
            <el-checkbox v-model="activeArea.wrap" :disabled="locked">允许换行</el-checkbox>
          </template>
          <el-button :disabled="locked" @click="removeField">移除字段</el-button>
        </div>
      </div>
      <p v-if="editable && layoutProblem" class="label-caption">{{ layoutProblem }}</p>
      <div class="label-actions label-footer">
        <el-button :disabled="!scope || Boolean(layoutProblem)" @click="simulate = !simulate">{{ simulate ? '返回版式' : '预览样例' }}</el-button>
        <el-button v-if="editable" type="primary" :disabled="locked || !draft.name.trim() || Boolean(layoutProblem) || (!!master && !dirty)"
          @click="command(master ? 'DRAFT' : 'CREATE')">保存草稿</el-button>
        <el-button v-if="editable && master" :disabled="locked || dirty || Boolean(layoutProblem) || !publicationReady"
          @click="command('PUBLISH')">发布版本</el-button>
        <el-button v-if="editable && master && !master.versions.length && !master.templateVersionId" type="danger" plain
          :disabled="locked || dirty" @click="confirmDelete">删除从未使用的草稿</el-button>
      </div>
      <p v-if="editable && master && !publicationReady" class="label-caption">发布需要四项文字和至少一种机器码。</p>
    </el-form>
  </section>
</template>

<script lang="ts">
import { shallowReactive } from 'vue'
import type { AssetLabelTemplateAction } from '../api/asset-label-designer'

type Pending = { id: string; action: AssetLabelTemplateAction; templateId: string | null; tenant: string; key: string }
const pendingBySession = shallowReactive(new Map<string, Pending>())
</script>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { isAxiosError } from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { CSSProperties } from 'vue'
import type {
  AssetLabelArea, AssetLabelCommand, AssetLabelDesignerApi, AssetLabelDraft, AssetLabelField, AssetLabelTemplate
} from '../api/asset-label-designer'
import { getApiErrorMessage } from '../api/p1'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

const props = defineProps<{ tenantCode: string; api: AssetLabelDesignerApi }>()
const emit = defineEmits<{ changed: [] }>()
const names: Record<AssetLabelField, string> = {
  ASSET_NAME: '资产名称', ASSET_CODE: '资产编码', DEPARTMENT: '使用部门', PURCHASE_DATE: '购置日期', BARCODE: 'Code128 条码', QR: '二维码'
}
const samples: Record<AssetLabelField, string> = {
  ASSET_NAME: '办公设备样例', ASSET_CODE: 'SAMPLE-001', DEPARTMENT: '行政部门', PURCHASE_DATE: '2026-01-15', BARCODE: '', QR: '二维码示意'
}
const fields = Object.keys(names) as AssetLabelField[]
const measurements = [['xMm', '横坐标（毫米）'], ['yMm', '纵坐标（毫米）'],
  ['widthMm', '字段宽（毫米）'], ['heightMm', '字段高（毫米）']] as const
const blankDraft = (): AssetLabelDraft => ({ name: '', layout: { widthMm: 60, heightMm: 40, fields: [] } })
const copyDraft = ({ name, layout }: AssetLabelDraft): AssetLabelDraft => ({
  name, layout: { widthMm: layout.widthMm, heightMm: layout.heightMm, fields: layout.fields.map(field => ({ ...field })) }
})
const templates = shallowRef<AssetLabelTemplate[]>([])
const selectedId = ref('')
const historyId = ref('')
const draft = ref(blankDraft())
const selectedField = ref<AssetLabelField | null>(null)
const simulate = ref(false)
const loading = ref(false)
const working = ref(false)
const message = ref('')
const dragged = ref<{ field: AssetLabelField; added: boolean; offsetX: number; offsetY: number } | null>(null)
const scope = shallowRef<ReturnType<typeof capture>>(null)
let readController: AbortController | null = null
const master = computed(() => templates.value.find(row => row.templateId === selectedId.value))
const history = computed(() => master.value?.versions.find(row => row.templateVersionId === historyId.value))
const editable = computed(() => !history.value && !master.value?.builtIn)
const displayed = computed(() => history.value?.layout ?? draft.value.layout)
const activeArea = computed(() => draft.value.layout.fields.find(row => row.field === selectedField.value))
const pending = computed(() => scope.value ? pendingBySession.get(scope.value.key) : undefined)
const locked = computed(() => !scope.value || loading.value || working.value || !!pending.value)
const dirty = computed(() => JSON.stringify(draft.value) !== JSON.stringify(master.value?.draft ?? blankDraft()))
const paperRatio = computed(() => Number.isFinite(displayed.value.widthMm / displayed.value.heightMm)
  && displayed.value.widthMm > 0 && displayed.value.heightMm > 0 ? displayed.value.widthMm / displayed.value.heightMm : 1.5)
const machineCode = (field: AssetLabelField) => field === 'BARCODE' || field === 'QR'
const used = (field: AssetLabelField) => draft.value.layout.fields.some(area => area.field === field)
const publicationReady = computed(() => fields.filter(field => !machineCode(field)).every(used) && fields.some(field => machineCode(field) && used(field)))
const digitId = (value: unknown): value is string => typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value)
const commandActions: readonly AssetLabelTemplateAction[] = ['CREATE', 'DRAFT', 'PUBLISH', 'ACTIVATE', 'DISABLE', 'DELETE_DRAFT']
const storageKey = (key: string) => `fms_asset_label_pending:${key}`

function capture() {
  const storage = window.localStorage
  const login = storage.getItem('fms_login_instance')
  const tenant = props.tenantCode
  if (!tenant || !login || !storage.getItem('fms_token') || storage.getItem(CROSS_SESSION_STORAGE_KEY) !== null
    || storage.getItem('fms_force_change_password') === 'true' || tenantQueryContext.changing
    || !hasStoredPermission('asset:view') || !hasStoredPermission('asset:manage')) return null
  return { tenant, key: JSON.stringify([tenant, login]), generation: tenantQueryContext.generation,
    binding: JSON.stringify([storage.getItem('fms_auth_source'), storage.getItem('fms_permissions')]) }
}

type Scope = NonNullable<ReturnType<typeof capture>>
function current(expected: Scope) {
  const now = capture()
  return scope.value === expected && now?.key === expected.key && now.generation === expected.generation && now.binding === expected.binding
}

function remember(request: Pending) {
  pendingBySession.set(request.key, request)
  try {
    window.sessionStorage.setItem(storageKey(request.key), JSON.stringify(request))
  } catch {
    // 受限存储下仍保留当前页面会话内的原请求编号。
  }
}

function recover(expected: Scope) {
  if (pendingBySession.has(expected.key)) return
  try {
    const value = JSON.parse(window.sessionStorage.getItem(storageKey(expected.key)) || 'null') as Pending | null
    if (value && value.key === expected.key && value.tenant === expected.tenant && commandActions.includes(value.action)
      && typeof value.id === 'string' && /^[A-Za-z0-9_-]{1,96}$/.test(value.id)
      && (value.action === 'CREATE' ? value.templateId === null : digitId(value.templateId))) {
      pendingBySession.set(expected.key, value)
    }
  } catch {
    // 无法读回编号时不推断已提交状态。
  }
}

function forget(request: Pending) {
  if (pendingBySession.get(request.key) !== request) return
  pendingBySession.delete(request.key)
  try {
    window.sessionStorage.removeItem(storageKey(request.key))
  } catch {
    // 暂存不可删除时，重开页面仍可按原编号查询。
  }
}

watch(() => [props.tenantCode, tenantQueryContext.generation, tenantQueryContext.changing], () => {
  readController?.abort()
  templates.value = []
  scope.value = capture()
  message.value = ''
  loading.value = false
  working.value = false
  edit('')
  if (scope.value) {
    recover(scope.value)
    void load(scope.value)
  }
}, { immediate: true, flush: 'sync' })

onBeforeUnmount(() => {
  readController?.abort()
  scope.value = null
})

function edit(id: string, versionId = '') {
  selectedId.value = id
  const row = master.value
  historyId.value = versionId || (row?.builtIn ? row.templateVersionId ?? '' : '')
  draft.value = row?.draft ? copyDraft(row.draft) : blankDraft()
  simulate.value = false
  selectedField.value = null
}

async function load(expected: Scope, preferredId?: string, versionId = '') {
  readController?.abort()
  const controller = new AbortController()
  readController = controller
  loading.value = true
  try {
    const rows = await props.api.list(expected.tenant, controller.signal)
    if (controller !== readController || !current(expected)) return
    templates.value = rows
    edit(preferredId === '' ? '' : rows.find(row => row.templateId === preferredId)?.templateId ?? rows[0]?.templateId ?? '', versionId)
    message.value = pending.value ? '原请求结果尚未确认，请先查询原结果。' : ''
  } catch (error) {
    if (controller === readController && current(expected)) message.value = getApiErrorMessage(error, '标签模板读取失败，请刷新。')
  } finally {
    if (controller === readController && current(expected)) loading.value = false
  }
}

async function discardEdits() {
  if (!dirty.value) return true
  try {
    await ElMessageBox.confirm('确定放弃未保存的模板修改？', '放弃修改', { type: 'warning' })
    return true
  } catch {
    return false
  }
}

async function selectTemplate(id: string) {
  const expected = scope.value
  if (!expected || locked.value || id === selectedId.value) return
  if (await discardEdits() && current(expected) && !locked.value) edit(id)
}

async function refresh() {
  const expected = scope.value
  if (expected && !locked.value && await discardEdits() && current(expected) && !locked.value) {
    await load(expected, selectedId.value, historyId.value)
  }
}

function changeVersion() {
  // 切换历史只改变预览来源；回到草稿时继续呈现本次未保存编辑。
  simulate.value = false
  selectedField.value = null
}

const layoutProblem = computed(() => {
  const layout = displayed.value
  if (!measure(layout.widthMm, true) || !measure(layout.heightMm, true)) return '标签尺寸须为正数，最多三位小数。'
  for (const [index, area] of layout.fields.entries()) {
    const name = names[area.field]
    if (!measure(area.xMm) || !measure(area.yMm) || !measure(area.widthMm, true) || !measure(area.heightMm, true)
      || (!machineCode(area.field) && !measure(area.fontPt, true))) return `${name}的位置、尺寸或字号无效。`
    if (!inside(area, layout.widthMm, layout.heightMm)) return `${name}超出标签边界。`
    if (layout.fields.slice(0, index).some(other => overlaps(other, area))) return `${name}与其他字段重叠。`
  }
  return ''
})

function measure(value?: number, positive = false) {
  return typeof value === 'number' && Number.isFinite(value) && value >= (positive ? 0.001 : 0)
}

const roundMm = (value: number) => Math.round(value * 1000) / 1000
function inside(area: AssetLabelArea, width: number, height: number) {
  return area.xMm >= 0 && area.yMm >= 0 && roundMm(area.xMm + area.widthMm) <= width && roundMm(area.yMm + area.heightMm) <= height
}

function overlaps(a: AssetLabelArea, b: AssetLabelArea) {
  return a.xMm < roundMm(b.xMm + b.widthMm) && b.xMm < roundMm(a.xMm + a.widthMm)
    && a.yMm < roundMm(b.yMm + b.heightMm) && b.yMm < roundMm(a.yMm + a.heightMm)
}

function newArea(field: AssetLabelField): AssetLabelArea {
  const { widthMm, heightMm } = draft.value.layout
  const width = roundMm(Math.min(field === 'QR' ? 14 : 35, widthMm))
  const height = roundMm(Math.min(field === 'QR' ? width : field === 'BARCODE' ? 10 : 6, heightMm))
  const area: AssetLabelArea = { field, xMm: 0, yMm: 0, widthMm: field === 'QR' ? height : width, heightMm: height }
  return machineCode(field) ? area : { ...area, fontPt: 9, wrap: true }
}

function addField(field: AssetLabelField, position?: { xMm: number; yMm: number }) {
  if (locked.value || !editable.value || used(field)) return
  const { fields: areas, widthMm, heightMm } = draft.value.layout
  if (!measure(widthMm, true) || !measure(heightMm, true)) return
  const area = newArea(field)
  if (position) Object.assign(area, position)
  else {
    const xs = [1, ...areas.map(item => roundMm(item.xMm + item.widthMm + 1)), 0]
    const ys = [1, ...areas.map(item => roundMm(item.yMm + item.heightMm + 1)), 0]
    const free = ys.flatMap(yMm => xs.map(xMm => ({ ...area, xMm, yMm })))
      .find(item => inside(item, widthMm, heightMm) && !areas.some(other => overlaps(other, item)))
    if (!free) {
      ElMessage.warning('当前布局没有可放置的空白区域，请调整字段位置或标签尺寸。')
      return
    }
    Object.assign(area, free)
  }
  areas.push(area)
  selectedField.value = field
}

function startDrag(field: AssetLabelField, added: boolean, event: DragEvent) {
  if (locked.value || !editable.value || simulate.value || added && used(field)) {
    event.preventDefault()
    return
  }
  const rect = (event.currentTarget as HTMLElement).getBoundingClientRect()
  dragged.value = { field, added, offsetX: added ? 0 : event.clientX - rect.left, offsetY: added ? 0 : event.clientY - rect.top }
  event.dataTransfer?.setData('text/plain', names[field])
}

function dropField(event: DragEvent) {
  const request = dragged.value
  dragged.value = null
  if (!request || locked.value || !editable.value || simulate.value) return
  const bounds = (event.currentTarget as HTMLElement).getBoundingClientRect()
  const { widthMm, heightMm } = draft.value.layout
  if (!bounds.width || !bounds.height || !measure(widthMm, true) || !measure(heightMm, true)) return
  const xMm = roundMm((event.clientX - bounds.left - request.offsetX) / bounds.width * widthMm)
  const yMm = roundMm((event.clientY - bounds.top - request.offsetY) / bounds.height * heightMm)
  if (request.added) addField(request.field, { xMm, yMm })
  else {
    const area = draft.value.layout.fields.find(item => item.field === request.field)
    if (area) Object.assign(area, { xMm, yMm })
    selectedField.value = request.field
  }
}

function removeField() {
  if (locked.value || !editable.value) return
  draft.value.layout.fields = draft.value.layout.fields.filter(item => item.field !== selectedField.value)
  selectedField.value = null
}

function areaStyle(area: AssetLabelArea): CSSProperties {
  const { widthMm, heightMm } = displayed.value
  if (!measure(widthMm, true) || !measure(heightMm, true)) return {}
  return { left: `${100 * area.xMm / widthMm}%`, top: `${100 * area.yMm / heightMm}%`,
    width: `${100 * area.widthMm / widthMm}%`, height: `${100 * area.heightMm / heightMm}%`,
    ...(simulate.value && area.fontPt ? { fontSize: `${100 * area.fontPt * 25.4 / (72 * widthMm)}cqw` } : {}) }
}

async function confirmDelete() {
  const expected = scope.value
  const id = master.value?.templateId
  try {
    await ElMessageBox.confirm('确认删除这个从未使用的草稿？', '删除标签草稿', { type: 'warning' })
    if (expected && current(expected) && id === master.value?.templateId) await command('DELETE_DRAFT')
  } catch {
    // 关闭确认对话框不提交删除。
  }
}

async function command(action: AssetLabelTemplateAction) {
  const expected = scope.value
  const row = master.value
  if (!expected || locked.value || !current(expected) || (action !== 'CREATE' && (!row || !digitId(row.revision)))) return
  const id = Array.from(window.crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join('')
  const request = { id, action, templateId: row?.templateId ?? null, tenant: expected.tenant, key: expected.key }
  const payload: AssetLabelCommand = { tenantCode: expected.tenant, operationId: id }
  if (row) payload.expectedRevision = row.revision
  if (action === 'CREATE' || action === 'DRAFT') Object.assign(payload, copyDraft(draft.value))
  if (action === 'ACTIVATE') {
    if (!history.value) return
    payload.templateVersionId = history.value.templateVersionId
  }
  if (action === 'DELETE_DRAFT') payload.confirm = true
  remember(request)
  await finishCommand(request, false, payload)
}

function queryPending() {
  if (pending.value) void finishCommand(pending.value, true)
}

async function finishCommand(request: Pending, lookup: boolean, payload?: AssetLabelCommand) {
  const expected = scope.value
  if (!expected || !current(expected) || request.key !== expected.key || working.value) return
  working.value = true
  message.value = ''
  try {
    const outcome = lookup ? await props.api.result(request.tenant, request.action, request.id)
      : await props.api.mutate(request.action, request.templateId, payload!)
    const result = outcome?.result
    if (outcome?.operationId !== request.id || outcome.status !== 'COMMITTED' || !digitId(result?.templateId)
      || request.templateId !== null && result.templateId !== request.templateId) {
      if (current(expected)) message.value = '原请求结果尚未确认，请查询原结果。'
      return
    }
    forget(request)
    if (current(expected)) {
      emit('changed')
      ElMessage.success(lookup ? '已查到原请求结果' : '操作已完成')
      await load(expected, request.action === 'DELETE_DRAFT' ? undefined : result.templateId,
        request.action === 'PUBLISH' || request.action === 'ACTIVATE' ? result.templateVersionId ?? '' : '')
    }
  } catch (error) {
    const status = isAxiosError(error) ? error.response?.status : undefined
    const refused = !lookup && (status === 400 || status === 403 || status === 404 || status === 409 || status === 422)
    if (refused) forget(request)
    if (current(expected)) message.value = refused ? getApiErrorMessage(error, '操作未提交，请刷新后重试。')
      : '原请求结果尚未确认，请先查询原结果。'
  } finally {
    if (current(expected)) working.value = false
  }
}
</script>

<style scoped>
.label-designer { display: grid; gap: 12px; }
.label-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.label-actions .el-select { width: min(240px, 100%); }
.label-actions :deep(.el-button + .el-button) { margin-left: 0; }
.label-body { display: grid; gap: 12px; grid-template-columns: minmax(104px, auto) minmax(180px, 1fr) minmax(104px, auto); }
.label-body.is-readonly { grid-template-columns: minmax(0, 1fr); }
.label-body > div { min-width: 0; }
.label-palette, .label-properties { display: flex; flex-direction: column; gap: 4px; }
.label-palette button { padding: 6px; text-align: left; background: var(--el-fill-color-light); color: var(--el-text-color-primary); border: 1px solid var(--el-border-color); border-radius: 4px; cursor: grab; }
.label-palette button:disabled { color: var(--el-text-color-disabled); cursor: default; }
.label-canvas { position: relative; container-type: inline-size; outline: 1px solid var(--el-border-color); background: var(--el-bg-color); overflow: hidden; }
.label-field { position: absolute; display: grid; place-items: center; overflow: hidden; padding: 0; font: inherit; line-height: 1.05; border: 1px dashed var(--el-border-color); background: var(--el-fill-color-light); color: var(--el-text-color-primary); }
.label-field.is-selected { outline: 2px solid var(--el-color-primary); outline-offset: -2px; }
.label-field span { min-width: 0; max-width: 100%; }
.label-field span:not(.wrap-sample) { white-space: nowrap; }
.wrap-sample { overflow-wrap: anywhere; }
.sample-barcode { width: 95%; height: 90%; background: repeating-linear-gradient(90deg, #111 0 1px, #fff 1px 2px, #111 2px 4px, #fff 4px 6px, #111 6px 7px, #fff 7px 10px); }
.label-properties :deep(.el-form-item) { margin-bottom: 4px; }
.label-properties :deep(.el-input-number) { width: 104px; }
.label-caption { margin: 6px 0; color: var(--el-text-color-secondary); }
.label-footer { margin-top: 12px; }
.label-lookup { justify-self: start; }
@media (max-width: 720px) {
  .label-body { grid-template-columns: minmax(0, 1fr); }
  .label-palette, .label-properties { flex-direction: row; flex-wrap: wrap; align-items: flex-start; }
}
</style>
