export type AssetLabelField = 'ASSET_NAME' | 'ASSET_CODE' | 'DEPARTMENT' | 'PURCHASE_DATE' | 'BARCODE' | 'QR'

export interface AssetLabelArea {
  field: AssetLabelField
  xMm: number
  yMm: number
  widthMm: number
  heightMm: number
  fontPt?: number
  wrap?: boolean
}

export interface AssetLabelLayout {
  widthMm: number
  heightMm: number
  fields: AssetLabelArea[]
}

export interface AssetLabelDraft {
  name: string
  layout: AssetLabelLayout
}

export interface AssetLabelVersion extends AssetLabelDraft {
  templateId: string
  templateVersionId: string
  versionNo: string
}

export interface AssetLabelTemplate {
  templateId: string
  templateCode: string
  name: string
  builtIn: boolean
  enabled: boolean
  revision: string
  templateVersionId: string | null
  versionNo: string | null
  draft: AssetLabelDraft | null
  versions: AssetLabelVersion[]
}

export type AssetLabelTemplateAction = 'CREATE' | 'DRAFT' | 'PUBLISH' | 'ACTIVATE' | 'DISABLE' | 'DELETE_DRAFT'

export interface AssetLabelCommand {
  tenantCode: string
  operationId: string
  expectedRevision?: string
  name?: string
  layout?: AssetLabelLayout
  templateVersionId?: string
  confirm?: true
}

export interface AssetLabelOutcome {
  operationId: string
  status: 'COMMITTED' | 'UNKNOWN'
  result: {
    templateId: string
    templateVersionId: string | null
    revision: string | null
  } | null
}

export interface AssetLabelDesignerApi {
  list(tenantCode: string, signal?: AbortSignal): Promise<AssetLabelTemplate[]>
  mutate(action: AssetLabelTemplateAction, templateId: string | null, payload: AssetLabelCommand): Promise<AssetLabelOutcome>
  result(tenantCode: string, action: AssetLabelTemplateAction, operationId: string): Promise<AssetLabelOutcome>
}
