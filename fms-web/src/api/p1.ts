import axios, { type AxiosRequestConfig } from 'axios'
import { activateCrossTenantSession, CROSS_SESSION_STORAGE_KEY, isCrossTenantSession, type CrossTenantSwitchResult } from '../utils/cross-tenant-session'
import { tenantQueryContext } from '../utils/tenant-query-context'
import { clearPendingThemeOperation } from '../utils/tenant-theme-operation'
import { clearPendingCrossAuthorizationRequests } from '../utils/cross-authorization-edit'
import type { AssetLabelDesignerApi, AssetLabelOutcome, AssetLabelTemplate } from './asset-label-designer'

export interface ApiEnvelope<T> {
  code: string
  message: string
  data: T
  requestId: string
}

export type TenantSourceFact<T> =
  | { state: 'KNOWN'; value: T; reason: null }
  | { state: 'UNKNOWN'; value: null; reason: 'MISSING' | 'INCOMPLETE' | 'UNRECOGNIZED' }

export type TenantModuleCode = 'generalLedger' | 'financialReport' | 'fixedAsset' | 'funds' | 'auxiliary'
  | 'printTemplate' | 'notification' | 'auditLog' | 'crossTenantAuth' | 'wecom' | 'externalIntegration'
export interface TenantBasicInformation {
  tenantId: string
  tenantCode: string
  tenantName: string
  shortName: string | null
  status: 'enabled' | 'disabled'
  createTime: string
  updateTime: string
}
export interface TenantConfigurationValues {
  accountingStandard: TenantSourceFact<'small' | 'enterprise'>
  carryForwardMethod: TenantSourceFact<'balance_sheet' | 'income_statement'>
  maxUserCount: TenantSourceFact<{ value: string }>
  modules: TenantSourceFact<{ modules: Record<TenantModuleCode, boolean> }>
  systemParameters: {
    allowSameAuditor: TenantSourceFact<0 | 1>
    maxVoucherLine: TenantSourceFact<string>
    defaultDeprMethod: TenantSourceFact<string>
    defaultResidualRate: TenantSourceFact<string>
  }
  moduleEnabledAt: TenantSourceFact<{ current: Partial<Record<TenantModuleCode, TenantSourceFact<string>>> }>
  configRevision: TenantSourceFact<string>
}
export type TenantConfiguration = TenantSourceFact<TenantConfigurationValues>
export interface TenantSelfSummary {
  basic: TenantBasicInformation
  configuration: TenantConfiguration
}

export type TenantInitializationComponent = 'ADMIN_USER' | 'PRESET_ROLES' | 'SETTLEMENT_METHODS'
  | 'ACCOUNTING_SUBJECTS' | 'SUBJECT_YEAR_VERSION' | 'AUXILIARY_TYPES' | 'ACCOUNTING_PERIODS'
  | 'VOUCHER_RULES' | 'VOUCHER_SUBJECT_MAPPINGS' | 'VOUCHER_AUXILIARY_MAPPINGS'
  | 'BUSINESS_VOUCHER_TEMPLATES' | 'CARRY_FORWARD_RULES' | 'ASSET_CATEGORIES'
  | 'REPORT_TEMPLATES' | 'REPORT_GENERATION_RULES' | 'PRINT_TEMPLATES'
type TenantInitializationItem = {
  state: 'SUCCEEDED' | 'FAILED' | 'NOT_STARTED' | 'UNKNOWN'
  objectCount: string | null
}
type TenantInitializationOutcome = TenantInitializationItem & {
  failure: 'INIT_FAILED' | 'SOURCE_CONFLICT' | 'PRECONDITION_FAILED' | null
  executedAt: string | null
}
export interface TenantInitializationResults {
  initialized: TenantSourceFact<boolean>
  components: Record<TenantInitializationComponent, TenantInitializationOutcome & {
    sourceVersions: { sourceType: string; sourceCode: string; versionCode: string }[] | null
    retryTarget: TenantInitializationRetryTarget | null
  }>
}
export interface TenantInitializationRetryTarget {
  componentCode: TenantInitializationComponent
  expectedResultSeq: string
}
export type TenantManualInitializationComponent = Exclude<TenantInitializationComponent,
  'ADMIN_USER' | 'PRESET_ROLES' | 'SETTLEMENT_METHODS' | 'SUBJECT_YEAR_VERSION'>
export interface TenantManualInitializationRequest {
  requestKey: string
  selectedComponents: TenantManualInitializationComponent[]
}
export interface TenantInitializationRetryRequest extends TenantInitializationRetryTarget {
  requestKey: string
}
interface TenantInitializationOperationResult<Action extends 'MANUAL' | 'RETRY'> {
  requestKey: string
  action: Action
  status: 'SUCCEEDED' | 'FAILED' | 'UNKNOWN'
  components: Partial<Record<TenantInitializationComponent, TenantInitializationOutcome>>
}
export type TenantManualInitializationResult = TenantInitializationOperationResult<'MANUAL'>
export type TenantInitializationRetryResult = TenantInitializationOperationResult<'RETRY'>
export type TenantMemberCount = { state: 'KNOWN'; value: string } | { state: 'UNKNOWN'; value: null }
export interface TenantListQuery {
  keyword?: string
  status?: 'enabled' | 'disabled'
  page?: number
  pageSize?: number
}
export interface TenantListItem {
  basic: TenantBasicInformation
  accountingStandard: TenantConfigurationValues['accountingStandard']
  carryForwardMethod: TenantConfigurationValues['carryForwardMethod']
  maxUserCount: TenantConfigurationValues['maxUserCount']
  currentUserCount: TenantMemberCount
  enabledModuleCount: TenantSourceFact<number>
  initialized: TenantSourceFact<boolean>
}
export interface TenantListPage {
  records: TenantListItem[]
  total: string
  page: number
  pageSize: number
}

export interface TenantPlatformDetail extends TenantSelfSummary {
  initialization: {
    initialized: TenantSourceFact<boolean>
    components: Record<TenantInitializationComponent, TenantInitializationItem>
  }
  users: {
    currentUserCount: TenantMemberCount
    initialAdministrator:
      | { state: 'KNOWN'; value: { username: string; realName: string | null }; reason: null }
      | { state: 'REMOVED'; value: null; reason: null }
      | { state: 'UNKNOWN'; value: null; reason: 'MISSING' | 'INCOMPLETE' | 'UNRECOGNIZED' }
  }
}

export type TenantInputFact<T> = { state: 'KNOWN'; value: T } | { state: 'UNKNOWN'; value: null }
export interface TenantEditInput {
  tenantCode?: string
  tenantName?: string
  shortName?: string | null
  maxUserCount?: TenantInputFact<string>
  configRevision?: TenantInputFact<string>
  managementRemark?: TenantInputFact<string | null>
}
export interface TenantConfigInput {
  configRevision?: TenantInputFact<string>
  modules?: TenantInputFact<Record<TenantModuleCode, boolean>>
  systemParameters?: {
    ALLOW_SAME_AUDITOR?: TenantInputFact<0 | 1>
    MAX_VOUCHER_LINE?: TenantInputFact<string>
    DEFAULT_DEPR_METHOD?: TenantInputFact<string>
    DEFAULT_RESIDUAL_RATE?: TenantInputFact<string>
  }
}
export interface CrossTargetTenant { targetTenantId: string; tenantCode: string; tenantName: string }
export interface CrossTargetTenantPage { records: CrossTargetTenant[]; total: string; page: number; pageSize: number }

export interface Tenant {
  tenantCode: string
  tenantName: string
  shortName: string
  accountingStandard: string
  carryForwardMethod: string
  status: 'enabled' | 'disabled'
  config: Record<string, unknown>
  initialization: {
    initialized: boolean
    roles: string[]
    tenantTableCount: number
    message: string
    items: Record<string, string>
  }
  createTime: string
  updateTime: string
}

export interface UserRecord {
  userId: number
  exportUserId?: string
  username: string
  realName: string
  phone: string
  email: string
  tenantCode: string
  roleCodes: string[]
  dataScope: string
  enabled: boolean
}

export interface UserEditRecord extends Omit<UserRecord, 'realName' | 'phone' | 'email' | 'roleCodes'> {
  realName: string | null
  phone: string | null
  email: string | null
  roleCodes: string[] | null
  memberRevision: string
}

export interface UserEditContext extends UserEditRecord {
  assignableRoles: Pick<RoleRecord, 'roleCode' | 'roleName'>[]
}

export interface UserQueryRecord {
  userId: string
  username: string
  realName: string
  phone?: string | null
  roleCodes: string[]
  enabled: boolean
  createTime: string
  memberRevision: string
}

export interface UserListPage {
  records: UserQueryRecord[]
  total: number
  page: number
  pageSize: number
  memberOccupancy?: number
}

export interface UserExportRequest {
  requestKey: string
  format: 'XLSX' | 'CSV'
  keyword?: string
  roleCode?: string
  enabled?: boolean
  selectedIds?: string[]
}

export interface UserExportReceipt {
  fileRef: string
  fileName: string
  expiresAt: string
}

export interface UserResetPasswordResult {
  recoveryRequestId: string
  userId: string
  state: 'PENDING' | 'COMPLETED'
}

export interface TenantCreateResult {
  tenant: Tenant
  initialAdminUsername: string
  initialAdminPassword: string
}

export interface UserCreateResult {
  user: UserRecord
  initialPassword: string
}

export type CrossAuthorizationPermission = 'QUERY' | 'VOUCHER_REVIEW' | 'AUDIT'

export interface CrossAuthorizationPermissionScope {
  code: CrossAuthorizationPermission
  name: string
  description: string
  available: boolean
}

export interface CrossAuthorization {
  id: string
  sourceTenantId: string
  targetTenantId: string
  sourceTenantCode: string
  targetTenantCode: string
  revision: string
  permissionSemanticsVersion: string
  permissions: CrossAuthorizationPermission[]
  validFrom: string
  validUntil: string
  description: string | null
  status: 'ACTIVE' | 'EXPIRED' | 'REVOKED'
  authorizationCode?: string
  sourceTenantName?: string
  targetTenantName?: string
  direction?: 'ISSUED' | 'RECEIVED' | string
  permissionScopes?: CrossAuthorizationPermissionScope[]
  statusReason?: string
  createTime?: string
  updateTime?: string
  history?: CrossAuthorizationHistory[]
  packageMetadata?: CrossAuthorizationPackageMetadata[]
}

interface CrossAuthorizationHistory {
  status: CrossAuthorization['status']
  occurredAt: string
  actorDisplay: string | null
  reason: string | null
}

export interface CrossAuthorizationAssignment {
  userId: string
  userDisplay: string | null
  assignedPermissions: CrossAuthorizationPermission[]
  assignmentRevision: string
  assignedPermissionSemanticsVersion: string
}

export interface CrossEligibleUser {
  userId: string
  userDisplay: string | null
  assignmentRevision: string | null
  assignmentState: 'ACTIVE' | 'REMOVED' | null
  assignedPermissionSemanticsVersion: string | null
  assignedPermissions: CrossAuthorizationPermission[] | null
}

export interface NoticeRecord {
  id: string
  type: string
  title: string
  content: string
  targetPath: string
  read: boolean
  createdAt: string
}

export interface NoticeUnreadSummary {
  unreadCount: string
  latest: Array<{
    noticeId: string
    type?: string
    title?: string | null
    occurredAt?: string | null
    isRead?: boolean
  }>
}

export interface NoticeDetail {
  noticeId: string
  type?: string
  title?: string | null
  content?: string | null
  occurredAt?: string | null
  isRead: boolean
  readAt: string | null
  target: { type: string; ref: string | null; expiresAt: string | null } | null
  delivery?: { inApp: string; wecom: string }
}

export interface NoticeChannelPreference {
  inAppEnabled: boolean
  wecomEnabled: boolean
  configured: boolean
  revision: number | null
}
export interface NoticePreference {
  tenantCode: string
  userId: number
  type: string
  inAppEnabled: boolean
  wecomEnabled: boolean
  updatedAt: string | null
}

export interface ExternalCredentialRecord {
  credentialId: number
  source: string
  systemName: string
  enabled: boolean
  allowQuery: boolean
  createdAt: string
  lastCallAt?: string | null
  recentSuccessCount?: number
  recentFailureCount?: number
  preparerName?: string
  description?: string
  clientId: string
  scopes: string[]
}

export interface ExternalCredentialCreatedRecord {
  credentialId: number
  source: string
  systemName: string
  clientId: string
  signingKey: string
  scopes: string[]
  allowQuery: boolean
}

export interface ExternalCredentialCreatePayload {
  source: string
  systemName: string
  allowQuery?: boolean
  preparerName?: string
  description?: string
  scopes?: string[]
}

export interface ExternalDocumentTypeRecord {
  code: string
  name: string
  schemaVersion: number
  sourceKind: 'SYSTEM' | 'ENTERPRISE'
  status: 'DRAFT' | 'PUBLISHED' | 'RETIRED'
  accountingImpact: 'VOUCHER_SOURCE' | 'REFERENCE_ONLY'
  fields: Array<{ name: string; type: string; required: boolean; maxLength?: number | null; precision?: number | null; scale?: number | null }>
  references?: Array<{ referenceType: string; referenceId: string; description: string }>
  referenceCount?: number
}

export interface ExternalDocumentTypeCreatePayload {
  code: string
  name: string
  schemaVersion: number
  accountingImpact?: 'VOUCHER_SOURCE' | 'REFERENCE_ONLY'
  fields: Array<{
    name: string
    type: string
    required: boolean
    maxLength?: number | null
    precision?: number | null
    scale?: number | null
  }>
}

export interface ExternalRuleConditionRecord {
  field: string
  operator: string
  values: string[]
}

export interface ExternalRuleHistoryRecord {
  versionId: number
  version: number
  action: string
  fromStatus?: string | null
  toStatus?: string | null
  actorId?: number
  actor?: string | null
  occurredAt?: string | null
  sourceVersionId?: number | null
}

export interface ExternalRuleVersionRecord {
  versionId: number
  stableRuleId: number
  version: number
  tenantCode: string
  sourceCode: string
  documentType: string
  effectiveFrom: string
  effectiveTo?: string | null
  priority: number
  status: 'DRAFT' | 'PUBLISHED' | 'RETIRED'
  conditions: ExternalRuleConditionRecord[]
  entries: ExternalMappingRuleEntryRecord[]
  createdBy?: number
  modifiedBy?: number
  publishedBy?: number
  createTime?: string | null
  publishTime?: string | null
  updateTime?: string | null
  history?: ExternalRuleHistoryRecord[]
  copyFromVersionId?: number | null
}

export interface ExternalRuleVersionDraftPayload {
  stableRuleId?: number | null
  sourceCode: string
  documentType: string
  effectiveFrom: string
  effectiveTo?: string | null
  priority: number
  conditions: ExternalRuleConditionRecord[]
  entries: ExternalMappingRuleEntryRecord[]
}

export type ExternalDocumentListParams = {
  source?: string
  sourceNo?: string
  requestOutcome?: string
  documentStatus?: string
  accountingStatus?: string
  documentType?: string
  businessDateFrom?: string
  businessDateTo?: string
  currentVersion?: number
  managementMode?: string
  voucherNo?: string
}

export interface ExternalCodeMappingReferenceRecord {
  referenceId?: string | number
  documentId?: number
  source?: string
  sourceNo?: string
  sourceVersion?: number
  voucherId?: number
  createdAt?: string
  description?: string
  [key: string]: unknown
}

export interface ExternalRuleSimulationRecord {
  entries: Array<{ sequence: number; subjectCode: string; direction: string; aggregationKey: string; amount: number }>
  debit: number
  credit: number
  balanced: boolean
}

export interface ExternalDocumentSummaryRecord {
  documentId: number
  source: string
  sourceName?: string
  sourceNo: string
  currentVersion: number
  requestOutcome: string
  documentStatus: string
  accountingStatus: string
  documentType: string
  businessDate: string
  amount: number
  taxAmount?: number
  ruleSummary?: string
  mappingSummary?: string
  managementMode: string
  changedAt: string
  errorCode?: string
  reason?: string
}

export interface ExternalDocumentFilterOptionsRecord {
  sources: ExternalCodeMappingSourceOption[]
  documentTypes: Array<{ code: string; name: string }>
}

export interface ExternalDocumentDetailRecord extends ExternalDocumentSummaryRecord {
  normalizedPayload: Record<string, unknown>
  ruleSnapshot: Record<string, unknown>
  subjectSnapshot: Record<string, unknown>
  mappingSnapshot: Record<string, unknown>
  attachments: Array<{ attachmentId: string; fileName: string; status: string }>
  voucherChain: Array<{ sourceVersion: number; voucherId: number; linkType: string; createdAt: string }>
  history: Array<{ requestId: string; action: string; outcome: string; occurredAt: string }>
}

export interface ExternalExceptionRecord {
  eventId: number
  requestId: string
  source: string
  sourceNo: string
  sourceVersion: number
  action: string
  errorCode: string
  reprocessable: boolean
  occurredAt: string
  documentId?: number | null
  managementMode?: string
}

export interface ExternalCallLogRecord {
  logId: number
  tenantCode: string
  source: string
  callType: string
  path: string
  requestInfo: string
  httpStatus: number
  failureReason: string
  createTime: string
}

export interface ExternalCallLogPageRecord {
  records: ExternalCallLogRecord[]
  total: number
  page: number
  pageSize: number
}

export interface ExternalUnknownCodePolicyRecord {
  policyId: number
  tenantCode: string
  dimensionType: string
  mode: 'BLOCK' | 'AUTO_CREATE'
  updatedAt: string
}

export interface ExternalMappingRuleEntryRecord {
  sequence: number
  subjectCode: string
  direction: 'DEBIT' | 'CREDIT'
  amountSource: string
  fixedAmount: number | null
  summaryTemplate: string
  subjectVersionCode?: string | null
  aggregation?: string
  groupBy?: string | null
}

export interface ExternalMappingRuleRecord {
  ruleId: number
  tenantCode: string
  documentType: string
  ruleName: string
  voucherType: string
  accountingYear: number
  priority: number
  enabled: boolean
  entries: ExternalMappingRuleEntryRecord[]
}

export interface ExternalCodeMappingRecord {
  mappingId: number
  tenantCode: string
  source: string
  dimensionType: string
  externalCode: string
  externalName: string
  targetValueId: string
  updatedAt: string
  matchMethod?: string
  createdAt?: string
  status?: string
  referenceCount?: number
  suggestionReason?: string
  confirmedBy?: string | null
  confirmedAt?: string | null
}

export interface ExternalCodeMappingSourceOption {
  source: string
  systemName: string
}

export interface AuditLogRecord {
  eventId: string
  eventRef?: string | null
  tenantCode: string
  action: string
  targetType: string
  targetCode: string
  beforeSnapshot: string
  afterSnapshot: string
  operator: string
  crossTenant: boolean
  sourceTenantCode: string | null
  createTime: string
  moduleCode?: string | null
  changeSummary?: string | null
  occurredAtIso?: string | null
}

export interface AuditLogQuery {
  from?: string
  to?: string
  operator?: string
  module?: string
  action?: string
  keyword?: string
}

export interface AuditLogPageQuery {
  page: number
  pageSize: number
  from?: string
  to?: string
  userId?: string
  module?: string
  action?: string
  ip?: string
  keyword?: string
}

export interface AuditLogPageRecord {
  eventRef: string
  occurredAt: string
  moduleCode: string | null
  moduleName: string | null
  actionCode: string
  actionName: string | null
  actorDisplay: string | null
  targetSummary: string | null
  crossTenant: boolean
  sourceTenantCode?: string | null
  ip?: string | null
}

export interface AuditLogPage {
  records: AuditLogPageRecord[]
  total: string
  page: number
  pageSize: number
  complete: boolean
  ipFilterAllowed?: boolean
}

export interface AuditLogDetail extends AuditLogPageRecord {
  tenantName?: string | null
  targetType?: string | null
  targetCode?: string | null
  actorKind?: string | null
  actorId?: string | null
  initiatorRef?: unknown
  executorRef?: unknown
  requestRef?: unknown
  resultRef?: unknown
  businessNo?: unknown
  archiveBatchId?: string | null
  eventSchemaVersion?: string | number | null
  fieldLabels?: Record<string, string>
  before?: Record<string, unknown> | null
  after?: Record<string, unknown> | null
}

export interface RoleRecord {
  roleId: number
  tenantCode: string
  roleCode: string
  roleName: string
  remark?: string | null
  memberCount?: number
  dataScope: 'ALL' | 'DEPARTMENT' | 'SELF'
  permissions: string[]
  preset: boolean
  enabled: boolean
  revision: string | null
}

export type FieldAccessLevel = 'HIDDEN' | 'MASKED' | 'READ' | 'EDIT'

export interface RoleFieldPermission {
  resourceCode: string
  resourceName: string
  fieldCode: string
  fieldName: string
  accessLevel: FieldAccessLevel | null
  revision: string | null
}

export interface RoleFieldSetting {
  resourceCode: string
  fieldCode: string
  accessLevel: FieldAccessLevel
}

export interface RoleAction {
  code: string
  owner: string
  domain: 'ENTERPRISE'
  configurable: boolean
  allScopeOnly: boolean
  supportedScopes: ('ALL' | 'SELF')[]
}

export interface WecomConfig {
  tenantCode: string
  corpId: string | null
  agentId: string | null
  redirectUri: string | null
  enabled: boolean
  autoSync: boolean
  firstScanMode: 'auto_create' | 'manual_review'
  verifyMode: 'enterprise_code' | 'mobile_code' | null
  jwtExpiresHours: number
  refreshExpiresDays: number
  idleTimeoutHours: number
  configured: boolean
  configRevision: string | null
  secretConfigured: boolean
  verificationSecretConfigured: boolean
  readiness: 'UNCONFIGURED' | 'READY' | 'SECRET_UNAVAILABLE' | 'UNKNOWN'
}

export interface WecomConfigRequest {
  corpId: string
  agentId: string
  appSecret: string | null
  redirectUri: string
  enabled: boolean
  autoSync: boolean
  firstScanMode: 'auto_create' | 'manual_review'
  verifyMode: 'enterprise_code' | 'mobile_code'
  enterpriseVerifyCode: string | null
  jwtExpiresHours: 1 | 8 | 24 | 48 | 168
  refreshExpiresDays: 0 | 7 | 30 | 90 | 180
  idleTimeoutHours: 0 | 1 | 2 | 4 | 8 | 12
  expectedConfigRevision: string
  secretAction: 'KEEP' | 'REPLACE'
  verificationSecretAction: 'KEEP' | 'REPLACE'
}

export interface WecomConfigTestResult {
  connected: boolean
  configRevision: string
}

export interface WecomEmployee {
  wxUserId: string
  realName: string | null
  phone: string
  email: string
  userId: number
  enabled: boolean
  departmentName: string
}

export interface WecomSyncResult {
  added: number
  updated: number
  disabled: number
  departmentsSynced: number
}

export interface LoginResult {
  accessToken: string | null
  refreshToken: string | null
  forceChangePassword: boolean
  user: { userId: number; username: string; realName: string | null; tenantCode: string | null }
  tenants: Array<{ tenantCode: string; tenantName: string; defaultTenant: boolean }>
  permissions: string[]
  loginState?: 'AUTHENTICATED' | 'NO_TENANT' | 'SELECT_TENANT' | 'PENDING_REVIEW'
  identityToken?: string | null
}

export type PasswordLoginMethod = 'USERNAME' | 'PHONE' | 'EMAIL'

export interface WecomAuthUrlResponse {
  authUrl: string
}

export interface CurrentUserResult {
  user: {
    userId: number
    username: string
    realName: string
    tenantCode: string
  }
  tenants: Array<{ tenantCode: string; tenantName: string; status: string; defaultTenant: boolean }>
  permissions: string[]
  passwordSession?: { serverTime: string; idleExpiresAt: string | null } | null
  wecomSession?: { serverTime: string; idleExpiresAt: string | null } | null
}

export interface AccountingSubject {
  subjectId?: string | null
  stableSubjectId?: string | null
  inheritedFromSubjectId?: string | null
  inheritedFromRevision?: string | null
  contentRevision?: string | null
  tenantCode: string
  year: number
  versionCode: string
  subjectCode: string
  parentCode: string
  subjectName: string
  category: string
  direction: string
  level: number
  enabled: boolean
  source: string
  leaf: boolean
  remark: string
  usedBy: string[]
  hasAuxiliaryRule?: boolean | null
  sourceTemplateCode?: string | null
  sourceTemplateVersion?: string | null
  generatedAtUtc?: string | null
  generatedByUserId?: string | null
}

export interface AccountingSubjectTree {
  tenantCode: string
  year: number
  versionCode: string
  subjects: AccountingSubject[]
  contentRevision?: string
  versionRelation?: {
    year: number
    versionCode: string
    status: string
    effectiveYears?: string | null
    originYear?: number | null
    originalCreatedAt?: string | null
    yearRelationCreatedAt?: string | null
  } | null
}

type LedgerAmount = string | null

export type LedgerType = 'trial-balance' | 'general' | 'detail' | 'journal'
export type LedgerJournalAccountKind = 'CASH' | 'BANK'
export type LedgerFilterSubject = Pick<AccountingSubject,
  'subjectId' | 'versionCode' | 'subjectCode' | 'subjectName' | 'category' | 'direction' | 'level' | 'enabled' | 'leaf'> & { parentCode: string | null; accountKind?: LedgerJournalAccountKind }
export type LedgerFilterPeriod = Pick<AccountingPeriod, 'id' | 'year' | 'month' | 'startDate' | 'endDate' | 'status' | 'current'>
export type LedgerFilterDimension = Pick<AuxiliaryType, 'dimCode' | 'displayName' | 'enabled'>
export type LedgerFilterValue = Pick<AuxiliaryValue, 'dimCode' | 'valueCode' | 'valueName' | 'enabled'> & { valueId: string }
export type LedgerFilterGroup = { groupId: string; parentGroupId: string | null; groupName: string }

export interface LedgerAuxiliaryFilter {
  dimensionTypeId?: string
  dimensionValueId?: string
  dimensionGroupId?: string
  dimensionCode?: string
  dimensionValueCode?: string
}

export interface LedgerGeneralFilter {
  subjectKeyword?: string
  showChildren?: boolean
  levelFrom?: number
  levelTo?: number
  subjectLevel?: 'ALL' | 'FIRST' | 'LEAF'
  showFullName?: boolean
  showDisabled?: boolean
  hideZero?: boolean
}

export interface LedgerPageRequest {
  querySnapshotRef?: string
  queryDigest?: string
  pageNo?: number
  pageSize?: number
  cursor?: string
}

export interface LedgerBalanceFilter {
  subjectLevel?: 'ALL' | 'FIRST' | 'LEAF'
  subjectCodeFrom?: string
  subjectCodeTo?: string
  balanceDirection?: 'DEBIT' | 'CREDIT'
}

export interface LedgerPeriodFilter {
  businessYear?: string
  periodId?: string
  startPeriodId?: string
  endPeriodId?: string
  startDate?: string
  endDate?: string
}

export interface LedgerQueryPage {
  businessYear?: string
  startDate?: string
  endDate?: string
  detailStartPeriod?: string
  basis: 'FORMAL' | 'TRIAL'
  isTrial: boolean
  querySnapshotRef: string
  queryDigest: string
  parentQuerySnapshotRef?: string
  expiresAt: string
  pageNo: number
  pageSize: number
  totalCount: string
  totalPages: number
  isLastPage: boolean
  nextCursor: string | null
  scopeCompleteness: 'COMPLETE' | 'PARTIAL' | 'UNKNOWN'
  missingRanges: Array<{ reason: string; message: string; startPeriod?: string; endPeriod?: string; purpose?: string }>
  rangeTotals: Record<string, LedgerAmount> | null
  pageTotals: Record<string, LedgerAmount> | null
  openingCarry: LedgerAmount
}

export interface LedgerBalanceRow {
  sourceRowKey?: string
  subjectCode: string
  subjectName: string
  category: string
  direction: string
  balanceDirection?: 'DEBIT' | 'CREDIT' | null
  yearToDateDebit?: LedgerAmount
  yearToDateCredit?: LedgerAmount
  openingDebit: LedgerAmount
  openingCredit: LedgerAmount
  periodDebit: LedgerAmount
  periodCredit: LedgerAmount
  closingDebit: LedgerAmount
  closingCredit: LedgerAmount
}

export interface LedgerSummary {
  openingDebitTotal: LedgerAmount
  openingCreditTotal: LedgerAmount
  periodDebitTotal: LedgerAmount
  periodCreditTotal: LedgerAmount
  closingDebitTotal: LedgerAmount
  closingCreditTotal: LedgerAmount
  balanced: boolean
}

export interface TrialBalanceResult extends LedgerQueryPage {
  tenantCode: string
  year: number
  month: number
  rows: LedgerBalanceRow[]
  summary: LedgerSummary
}

export interface GeneralLedgerRow {
  sourceRowKey?: string
  subjectCode: string
  subjectName: string
  year: number
  month: number
  openingDirection: string
  openingBalance: LedgerAmount
  periodDebit: LedgerAmount
  periodCredit: LedgerAmount
  yearDebit: LedgerAmount
  yearCredit: LedgerAmount
  closingDirection: string
  closingBalance: LedgerAmount
  periodId: string | null
}

export interface GeneralLedgerResult extends LedgerQueryPage {
  tenantCode: string
  year: number
  month: number
  subjectCode: string | null
  subjectName: string
  rows: GeneralLedgerRow[]
}

export interface LedgerEntryRow {
  sourceRowKey?: string
  voucherId: string
  entryId: string
  entrySequence: number
  periodId: string | null
  internalNo: string
  formalNo: string
  voucherStatus?: string
  voucherDate: string
  subjectCode: string
  subjectName: string
  summary: string
  debitAmount: LedgerAmount
  creditAmount: LedgerAmount
  balance: LedgerAmount
}

export interface DetailLedgerResult extends LedgerQueryPage {
  tenantCode: string
  year: number
  month: number
  subjectCode: string | null
  subjectName: string
  rows: LedgerEntryRow[]
}

export interface JournalLedgerResult extends LedgerQueryPage {
  tenantCode: string
  year: number
  month: number
  rows: LedgerEntryRow[]
}

export interface LedgerFileResult {
  fileName: string
  contentType: string
  content: string
}

export interface FinancialReportRow {
  itemKey: string
  itemName: string
  openingAmount: number
  periodAmount: number
  closingAmount: number
  lineNo?: number
  itemType?: string
  displayType?: string
  indentLevel?: number
  bold?: boolean
  visible?: boolean
  sourceSubjects?: string[]
  formula?: string
  linkedPeriodAmount?: number | null
  manualPeriodAmount?: number | null
  comparisonAmounts?: Record<string, number>
}

export interface FinancialReportValidation {
  balanced: boolean
  blockingItems: string[]
  reminders: string[]
}

export interface FinancialReportResult {
  snapshotId?: string | null
  tenantCode: string
  year: number
  month: number
  periodType?: string
  periodLabel?: string
  reportType: string
  status: string
  templateCode?: string | null
  templateName?: string | null
  templateVersion?: string | null
  periodStartMonth?: number
  periodEndMonth?: number
  generationMethod?: string | null
  dataBasis?: string | null
  preparedBy?: string | null
  reviewedBy?: string | null
  responsiblePerson?: string | null
  visibleColumns?: string[]
  rows: FinancialReportRow[]
  validation: FinancialReportValidation
}

export interface ReportTemplateRecord {
  templateCode: string
  templateName: string
  accountingStandard: string
  subjectVersionCode: string
  reportType: string
  source: string
  sourceTemplateCode?: string | null
  enabled: boolean
  systemPreset: boolean
  lineCount: number
  publishStatus: string
  currentVersion?: string | null
  updatedAt?: string | null
}

export interface ReportGenerationRule {
  ruleName: string
  templateCode: string
  templateName: string
  reportType: string
  periodType: string
  periodTypes: string[]
  periodLabel: string
  trialBasis: string
  generationMode: string
  enabled: boolean
}

export interface ReportGenerationRuleSavePayload {
  ruleName: string
  trialBasis: string
  generationMode: string
  enabled: boolean
  periodTypes: string[]
}

export interface ReportTemplateLine {
  lineNo: number
  itemKey: string
  itemCode?: string
  itemName: string
  itemType?: string
  displayType: string
  displayFormat?: string
  indentLevel?: number
  bold?: boolean
  visible?: boolean
  remark?: string
  sourceSubjects: string[]
  sourceSubjectMappings?: Array<{ subjectCode: string; direction: string; balanceBasis?: string; display?: boolean; remark?: string }>
  formula: string
}

export interface ReportTemplateDetail extends ReportTemplateRecord {
  lines: ReportTemplateLine[]
}

export interface ReportTemplateColumnSetting {
  templateCode: string
  visibleColumns: string[]
}

export interface ReportTemplateImportPayload {
  templateName: string
  accountingStandard: string
  reportType: string
  content: string
}

export interface ReportTemplatePreviewRow {
  lineNo: number
  itemKey: string
  itemCode?: string
  itemName: string
  itemType?: string
  displayType: string
  displayFormat?: string
  indentLevel?: number
  bold?: boolean
  visible?: boolean
  remark?: string
  sourceSubjects?: string[]
  sourceSubjectMappings?: Array<{ subjectCode: string; direction: string; balanceBasis?: string; display?: boolean; remark?: string }>
  formula?: string
  amount: string
}

export interface ReportTemplatePreview {
  templateCode: string
  templateName: string
  reportType: string
  year: number
  month: number
  rows: ReportTemplatePreviewRow[]
}

export interface ReportTemplateVersion {
  versionCode: string
  configurationSha256?: string | null
  publishedAt: string
  reason?: string | null
  operator?: string | null
  changeSummary?: string | null
}

export interface PrintTemplateRecord {
  tenantCode: string
  templateCode: string
  templateName: string
  voucherType: string
  source: string
  defaultTemplate: boolean
  enabled: boolean
  sourceTemplateCode?: string | null
  components: string[]
}

export interface PrintTemplateListRecord extends Omit<PrintTemplateRecord, 'templateName' | 'source'> {
  templateId: string | null
  revision: string
  currentVersionId: string | null
  currentVersionNo: string | null
  templateName: string | null
  source: string | null
  componentsJson: string | null
  layoutJson: string | null
}

export type PrintTemplateCreateCommand = { templateName: string; voucherType: string } & (
  { createMode: 'BLANK' }
  | { createMode: 'CLONE_TENANT' | 'COPY_SYSTEM'; sourceTemplateId: string; sourceVersionId: string }
)

export interface PrintTemplateVersion {
  templateId: string
  versionId: string
  versionNo: string
  schemaVersion: string
  createdAt: string
}

export interface PrintTemplateVersionDetail extends PrintTemplateVersion {
  componentsJson: string | null
  layoutJson: string | null
}

export interface PrintVoucherPreview {
  voucherId: string
  companyName: string
  voucherNo: string
  voucherDate: string
  voucherType: string
  summary: string
  attachmentCount: number | null
  entries: VoucherEntry[]
}

export interface PrintTemplatePreview {
  templateCode: string
  templateName: string
  voucherType: string
  templateVersionId: string
  templateVersionNo: string
  pageCount: number
  pages: Array<{
    pageNumber: number
    voucherId: string
    contentType: 'image/png'
    imageBase64: string
  }>
  components: string[]
  vouchers: PrintVoucherPreview[]
}

export interface CashFlowManualItemPayload {
  tenantCode: string
  year: number
  month: number
  itemKey: string
  periodAmount: number
  remark?: string
}

export interface AccountingSubjectExportResult {
  fileName: string
  contentType: string
  content: string
}

export interface AccountingSubjectImportResult {
  successCount: number
  failureCount: number
  errors: Array<{ rowNumber: number; message: string }>
  importedSubjects: AccountingSubject[]
  batchId: string
  status: 'PROCESSING' | 'COMPLETED' | 'COMPLETED_WITH_ERRORS' | 'FAILED'
  failureReason?: string | null
}

export interface AccountingSubjectReferenceItem {
  moduleName: string
  referenceType: string
  status: string
  impact: string
  handlingSuggestion: string
}

export interface AccountingSubjectReferenceResult {
  tenantCode: string
  year: number
  subjectCode: string
  subjectName: string
  hasReferences: boolean
  references: AccountingSubjectReferenceItem[]
  conclusion: string
}

export interface AccountingSubjectVersion {
  tenantCode: string
  year: number
  versionCode: string
  status: string
  lifecycleStatus?: 'DRAFT' | 'ACTIVE' | 'ARCHIVED' | null
  effectiveYears: string
  autoReuse: boolean
  subjectCount: number
  changeCount: number
  latestChangeAt: string
  boundaryNote: string
  copySourceRevision?: string
  contentRevision?: string
}

export interface AccountingSubjectPresetSupplementPreview {
  year: number
  versionCode: string
  lifecycleStatus: 'DRAFT' | 'ACTIVE'
  presetVersionCode: string
  sourceRevision: string
  targetRevision: string
  items: Array<{
    subjectCode: string
    outcome: 'ADD' | 'SKIP' | 'DISABLED_CHOICE' | 'CONFLICT'
    reason: string
  }>
  blockers: string[]
}

export interface AccountingSubjectPresetSupplementCommand {
  presetVersionCode: string
  expectedSourceRevision: string
  expectedTargetRevision: string
  changeReason: string
  disabledChoices: Array<{ subjectCode: string; action: 'KEEP_DISABLED' | 'ENABLE' }>
}

export interface AccountingSubjectPresetSupplementResult {
  year: number
  versionCode: string
  presetVersionCode: string
  sourceRevision: string
  targetRevision: string
  addedCodes: string[]
  skippedCodes: string[]
  keptDisabledCodes: string[]
  enabledCodes: string[]
}

export interface AccountingSubjectEnablePrecheck {
  year: number
  sourceVersionCode: string | null
  sourceRevision: string | null
  targetVersionCode: string
  targetRevision: string
  completeness: 'COMPLETE' | 'UNKNOWN'
  canEnable: boolean
  providers: { module: string; completeness: 'COMPLETE' | 'UNKNOWN' }[]
  blockers: { module: string; reason: string; message: string }[]
}

export interface AccountingSubjectChangeRecord {
  changeId: number
  tenantCode: string
  year: number
  versionCode: string
  subjectCode: string
  subjectName: string
  category: string
  level: number
  parentCode: string
  leaf: boolean
  status: string
  direction: string
  auxiliaryRule: string
  changeType: string
  changeSummary: string
  operator: string
  changeReason: string
  effectiveAt: string
}

export interface AuxiliaryType {
  tenantCode: string
  dimCode: string
  dimName: string
  displayName: string
  category: string
  preset: boolean
  enabled: boolean
  groupEnabled: boolean
  groupSupported: boolean
  valueCount: number
  used: boolean
  updatedAt: string
  expectedState: string
}

export interface PlatformAuxiliaryTypePreset {
  dimCode: string
  dimName: string
  enabledByDefault: boolean
  groupSupported: boolean
  groupEnabledByDefault: boolean
}

export interface PlatformAuxiliaryTypePresets {
  version: string
  items: PlatformAuxiliaryTypePreset[]
}

export interface AuxiliaryGroup {
  id: number
  groupId?: string
  tenantCode: string
  dimCode: string
  groupName: string
  parentGroupId: number | null
  sortOrder: number
  updatedAt: string
}

export interface AuxiliaryValue {
  id: string
  valueId?: string
  tenantCode: string
  dimCode: string
  valueCode: string
  valueName: string
  employeeRealName?: string | null
  parentGroupId: number | null
  parentGroupIdText?: string | null
  projectParentValueId?: string | null
  groupName: string | null
  enabled: boolean
  used: boolean
  remark: string
  updatedAt: string
}

export interface AuxiliaryValueList {
  tenantCode: string
  dimCode: string
  displayName: string
  groupEnabled: boolean
  groups: AuxiliaryGroup[]
  values: AuxiliaryValue[]
  page?: number
  pageSize?: number
  total?: number
}

export interface AuxiliaryValueExportResult {
  fileName: string
  contentType: string
  content: string
}

export interface AuxiliaryValueImportResult {
  operationId: string
  status: 'PROCESSING' | 'COMPLETED' | 'COMPLETED_WITH_ERRORS' | 'FAILED' | 'UNKNOWN'
  inputCount: number
  successCount: number
  failureCount: number
  unprocessedCount: number
  unknownCount: number
  errors: Array<{ rowNumber: number; message: string }>
  importedValues: AuxiliaryValue[]
}

export interface AuxiliaryRuleTemplate {
  templateId: string
  templateCode: string
  name: string
  subjectRef: { sourceYear: number; sourceVersionCode: string; scopeKind: 'SUBJECT' | 'CATEGORY'; scopeRef: string }
  dimensions: Array<{ dimCode: string; required: boolean; multiValue: boolean }>
  applicableBusinesses: string[]
  version: string
  versionNo: string
  revision: string
  enabled: boolean
  description: string
}

export type PlatformAuxiliaryRuleTemplateDraft = Omit<AuxiliaryRuleTemplate, 'templateId' | 'templateCode' | 'revision' | 'versionNo'>
export type PlatformAuxiliaryRuleTemplateVersion = AuxiliaryRuleTemplate & { currentVersionNo: string; versionRevision: string }

export interface AuxiliaryRuleTemplateSelection {
  tenantCode: string
  year: number
  versionCode: string
  items: Array<{ templateId: string; version: string; versionNo: string; expectedRevision: string; selected: boolean; targetName?: string }>
}

export interface AuxiliaryRuleTemplatePreviewItem {
  rowNumber: number
  templateId: string
  selected: boolean
  status: 'READY' | 'CONFLICT' | 'SKIPPED'
  targetName?: string
  ruleDefinition?: NonNullable<AuxiliaryRule['ruleDefinition']>
  message?: string
}

export interface AuxiliaryRuleTemplateApplyOutcome {
  operationId: string
  status: 'COMMITTED' | 'UNKNOWN'
  result?: {
    successCount: number
    items: Array<{ id: string; templateId: string; status: string }>
  }
}

export interface AuxiliaryRule {
  id: number
  readonly ruleId?: string
  expectedState?: string
  tenantCode: string
  versionCode: string
  ruleName: string
  subjectScope: string | null
  dimTypes: string[]
  required: string | null
  allowMulti: boolean | null
  applicableBusinesses: string[]
  status: string
  sourceType: string
  sourceTemplateCode: string
  updatedAt: string
  ruleDefinition?: {
    formatVersion: 1
    scopeKind: 'SUBJECT' | 'CATEGORY' | 'LEVEL' | 'GROUP'
    scopeRefs: string[]
    dimensions: { dimTypeId: string; required: boolean; multiValue: boolean }[]
    sourceSnapshotRef?: string | null
  } | null
  scopeKnown?: boolean | null
  scopeMembers?: { stableSubjectId: string; subjectCode: string; subjectName: string }[]
  sourceRuleRevision?: string
}

export interface AuxiliaryRuleImpactItem {
  moduleName: string
  impactType: string
  status: string
  impactScope: string
  handlingSuggestion: string
  source?: AuxiliaryRuleImpactSource | null
  missingByCombination?: { ordinal: number; dimTypeIds: string[] }[]
  multipleValueDimTypeIds?: string[]
}

export interface AuxiliaryRuleImpactSource {
  state: string
  year: number
  versionCode: string
  subjectCode: string
  subjectId: string
  stableSubjectId: string
  periodId: string
  voucherId: string | null
  entryId: string | null
}

export type AuxiliarySupplementOwner = 'VOUCHER' | 'INITIAL_BALANCE'

export interface AuxiliarySupplementCandidate {
  year: number
  periodId: string
  subjectCode: string
  subjectName: string | null
  stableSubjectId: string
  voucherId: string | null
  entryId: string | null
  documentNo: string | null
  summary: string | null
  debit: string | null
  credit: string | null
  status: string
  impactKnown: boolean
  missingByCombination: { ordinal: number; dimTypeIds: string[] }[]
  multipleValueDimTypeIds: string[]
}

export interface AuxiliarySupplementCandidates {
  scopeKnown: boolean
  rows: AuxiliarySupplementCandidate[]
}

export interface AuxiliarySupplementValue {
  valueId: string
  valueCode: string
  valueName: string
}

export interface AuxiliarySupplementDimension {
  dimTypeId: string
  name: string
  required: boolean
  values: AuxiliarySupplementValue[]
}

export interface AuxiliarySupplementGroup {
  debit: string
  credit: string
  items: { dimTypeId: string; valueId: string; valueName?: string }[]
}

export interface AuxiliarySupplementEditorState {
  expectedState: string
  debit: string
  credit: string
  balanceDirection: '借' | '贷' | null
  groups: AuxiliarySupplementGroup[]
  dimensions: AuxiliarySupplementDimension[]
}

type SupplementIdentity = { ownerType: 'VOUCHER'; voucherId: string; entryId: string }
  | { ownerType: 'INITIAL_BALANCE'; year: number; periodId: string; subjectCode: string; stableSubjectId: string }

type SupplementVoucherTarget = Pick<VoucherEntry, 'entryId'> & { voucherId: string; expectedState: string; combinations: VoucherCombinationInput[] }
type SupplementBalanceTarget = Omit<Extract<SupplementIdentity, { ownerType: 'INITIAL_BALANCE' }>, 'ownerType'>
  & { expectedState: string; combinations: InitialBalanceCombinationInput[] }

export type AuxiliarySupplementSubmission = { tenantCode: string; reason: string } & (
  { ownerType: 'VOUCHER'; targets: SupplementVoucherTarget[] }
  | { ownerType: 'INITIAL_BALANCE'; targets: SupplementBalanceTarget[] }
)

export interface AuxiliarySupplementResult {
  impact: AuxiliaryRuleImpact | null
  impactStatus: 'REFRESHED' | 'UNKNOWN'
}

export interface AuxiliarySupplementFileLine {
  rowNumber: number
  target: string
  expectedState: string
  group: number
  debit: string
  credit: string
  dimension: string
  valueCode: string
}

export interface AuxiliarySupplementFileProblem {
  rowNumber: number
  subject: string
  message: string
}

export interface AuxiliarySupplementFilePreview {
  lines: AuxiliarySupplementFileLine[]
  errors: AuxiliarySupplementFileProblem[]
}

export interface AuxiliaryRuleImpact {
  ruleId: number
  ruleIdText?: string
  ruleName: string
  subjectScope: string
  versionCode: string
  conclusion: string
  hasBlockingImpact: boolean
  impacts: AuxiliaryRuleImpactItem[]
  coverage?: 'COMPLETE' | 'UNKNOWN'
}

export interface InitialBalanceDetail {
  dimensionName: string
  dimensionValue: string
  debitAmount: string | number
  creditAmount: string | number
  remark: string
}

export interface InitialBalanceCombinationInput {
  amount: string
  items: { dimTypeId: string; valueId: string }[]
}

export interface InitialBalanceCombination {
  key: string
  amount: string
  amountText: string
  items: { dimTypeId: string; valueId: string; dimName: string; valueCode: string; valueName: string }[]
}

export interface InitialBalanceRow {
  tenantCode: string
  year: number
  subjectCode: string
  subjectName: string
  parentCode: string
  category: string
  direction: string
  balanceDirection?: '借' | '贷' | null
  level: number
  enabled: boolean
  leaf: boolean
  editable: boolean
  debitAmount: string | number
  creditAmount: string | number
  auxiliaryStatus: string
  initialDate: string | null
  remark: string
  details: InitialBalanceDetail[]
  combinations?: InitialBalanceCombination[]
}

export interface InitialBalanceSummary {
  debitTotal: string | number
  creditTotal: string | number
  difference: string | number
  balanced: boolean
}

export interface InitialBalanceList {
  tenantCode: string
  year: number
  enabledPeriodCode: string
  sealed: boolean
  trialed: boolean
  rows: InitialBalanceRow[]
  summary: InitialBalanceSummary
  bookkeeping?: {
    accountingStandard: 'small' | 'enterprise'
    bookStartFiscalYear: number
    bookStartPeriod: string
    migrationMode: 'BALANCE_MIGRATION' | 'FULL_HISTORY'
  }
}

export type MigrationSupplementPurpose = 'CASH_FLOW' | 'COMPARATIVE' | 'LEDGER_YTD' | 'NORMAL_PROFIT' | 'REPORT_OPENING'

export type MigrationSupplementColumn = 'purpose' | 'metricCode' | 'businessYear' | 'rangeStart' | 'rangeEnd' | 'direction'
  | 'functionalCurrency' | 'functionalAmount' | 'objectCode' | 'originalCurrency' | 'originalAmount' | 'combination'
  | 'sourceNamespace' | 'sourceLedgerKey' | 'sourceObjectKey' | 'sourceLineKey' | 'componentKeys'

export type MigrationSupplementEvidenceColumn = Exclude<MigrationSupplementColumn, 'componentKeys'>
  | 'sourceRevision' | 'recordType' | 'recordStatus' | 'postingDate' | 'originalObjectKey' | 'originalLineKey'
  | 'subjectVersionCode' | 'transferDate' | 'fiscalYearStart' | 'population' | 'debitAmount' | 'creditAmount'
  | 'originalDebitAmount' | 'originalCreditAmount'

export interface MigrationSupplementEvidenceRow {
  originalText: string
  columns: Partial<Record<MigrationSupplementEvidenceColumn, string>>
}

export type MigrationSupplementOriginalCurrencyStatus = 'PROVIDED' | 'NOT_PROVIDED' | 'NOT_APPLICABLE'

export interface MigrationSupplementSource {
  kind: 'RECONCILED_ORIGINAL_ROW'
  sourceNamespace: string
  sourceLedgerKey: string
  sourceObjectKey: string
  sourceLineKey: string
  originalCurrencyStatus: MigrationSupplementOriginalCurrencyStatus
  stableSubjectId?: string
  subjectVersionCode?: string
  cashFlowItemKey?: string
  combination?: { dimCode: string; valueId: string }[]
}

export interface MigrationSupplementItem {
  supplementId: string
  revision: string
  purpose: MigrationSupplementPurpose
  metricCode: string
  businessYear: number
  rangeStart: string
  rangeEnd: string
  direction: string
  functionalCurrency: string
  originalCurrency: string | null
  functionalAmount: string
  originalAmount: string | null
  basis: { formatVersion: number; evidence: Partial<MigrationSupplementSource> } | null
  operatedAt: string
}

export interface MigrationSupplementPage {
  migrationId: string | null
  revision: string | null
  items: MigrationSupplementItem[]
  coverage: Partial<Record<MigrationSupplementPurpose, string>>
  nextCursor: string | null
}

export interface MigrationSupplementSaveRequest {
  operationId: string
  expectedMigrationId: string | null
  expectedRevision: string | null
  supplementId: string | null
  purpose: MigrationSupplementPurpose
  metricCode: string
  businessYear: number
  rangeStart: string
  rangeEnd: string
  direction: string
  functionalCurrency: string
  originalCurrency: string | null
  functionalAmount: string
  originalAmount: string | null
  basis: MigrationSupplementSource & {
    originalText: string
    columns: Partial<Record<MigrationSupplementColumn, string>>
    negativeEvidence?: { rows: MigrationSupplementEvidenceRow[] }
    openingEvidence?: { transferRow: MigrationSupplementEvidenceRow; annualRow: MigrationSupplementEvidenceRow }
  }
}

export interface MigrationSupplementOperationResult {
  migrationId: string
  supplementId: string
  revision: string
  operationId: string
  changed: boolean
  item: MigrationSupplementItem
}

export interface InitialBalanceFileResult {
  fileName: string
  contentType: string
  content: string
}

export interface InitialBalanceImportError {
  rowNumber: number
  message: string
}

export interface InitialBalanceImportResult {
  successCount: number
  failureCount: number
  errors: InitialBalanceImportError[]
  importedRows: InitialBalanceRow[]
}

export interface InitialBalanceTrialResult {
  tenantCode: string
  year: number
  debitTotal: string | number
  creditTotal: string | number
  difference: string | number
  balanced: boolean
  sealed: boolean
  trialed: boolean
}

export interface InitialBalanceSealStatus {
  tenantCode: string
  year: number
  sealed: boolean
  trialed: boolean
}

export interface AccountingPeriod {
  id: string
  tenantCode: string
  year: number
  month: number
  periodName: string
  startDate: string
  endDate: string
  status: '进行中' | '已结转' | '已关账' | '已结账' | '停用'
  current: boolean
  carriedRuleCount: number
  enabledRuleCount: number
  draftVoucherCount: number
  impacts: PeriodImpact[]
}

export interface AccountingPeriodList {
  tenantCode: string
  year: number
  periods: AccountingPeriod[]
}

export interface EnabledAccountingPeriod {
  tenantCode: string
  year: number
  month: number
  periodId: string
  periodCode: string
  startDate: string
  endDate: string
  adjustable: boolean
  restrictionReason: string
}

export interface PeriodImpact {
  module: string
  impact: string
  handlingSuggestion: string
}

export interface ClosingCheckResult {
  periodId: string
  canClose: boolean
  checkItems: ClosingCheckItem[]
  blockingItems: string[]
  warningItems: string[]
  reminders?: string[]
}

export interface ClosingCheckItem {
  itemName: string
  level: '阻断项' | '提醒项'
  passed: boolean
  message: string
  references: string[]
}

export interface CarryForwardRule {
  ruleCode: string
  tenantCode: string
  ruleName: string
  sourceScope: string
  targetSubjectCode: string
  direction: string
  frequency: string
  enabled: boolean
  systemPreset: boolean
}

export interface CarryForwardRulePayload {
  tenantCode: string
  ruleName: string
  sourceScope: string
  targetSubjectCode: string
  direction: string
  frequency: string
  enabled: boolean
}

export interface CarryForwardPreset {
  presetId: string
  templateCode: string
  sourceVersionNo: string
  sourceRevision: string
  versionCode: string
  definition: {
    ruleType: string
    accountingStandard: string
    sourceAccount: string
    targetAccount: string
    direction: string
    frequency: string
    accountingRuleSource?: { presetId: string; versionNo: string }
  }
}

export interface CarryForwardPresetAdoption {
  requestKey: string
  presetId: string
  sourceVersionNo: string
  expectedSourceRevision: string
  targetYear: number
}

export interface CarryForwardPresetAdoptionResult {
  ruleCode: string
  ruleId: string
  ruleVersionId: string
  presetId: string
  sourceVersionNo: string
  sourceRevision: string
}

export interface CarryForwardEntry {
  ruleCode: string
  ruleName: string
  targetSubjectCode: string
  direction: string
  amount: number
}

export interface CarryForwardResult {
  periodId: string
  previewOnly: boolean
  status: string
  draftVoucherCount: number
  entries: CarryForwardEntry[]
}

export interface VoucherEntry {
  entryId: string
  lineNo: number
  subjectCode: string
  subjectName: string
  summary: string
  debitAmount: number
  creditAmount: number
  debitAmountText?: string
  creditAmountText?: string
  auxiliaries: VoucherEntryAuxiliary[]
  combinations?: VoucherEntryCombination[] | null
  cashFlowItemKey?: string | null
  sourceLineNo?: string | null
  sourceAggregationKey?: string | null
  sourceRuleEntrySequence?: number | null
  sourceLineNos?: string[]
}

export interface CashFlowItemOption {
  itemKey: string
  itemName: string
}

export interface VoucherEntryAuxiliary {
  dimCode: string
  dimName: string
  valueCode: string
  valueName: string
}

export interface VoucherCombinationInput {
  debit: string
  credit: string
  items: Array<{ dimTypeId: string; valueId: string }>
}

export interface VoucherEntryCombination {
  debit?: string | null
  credit?: string | null
  items: Array<VoucherCombinationInput['items'][number] & VoucherEntryAuxiliary>
}

export interface VoucherOperationRecord {
  eventId: string
  actionType: string
  changeSummary: string
  occurredAt: string
  operatorUsername: string | null
  operatorName: string | null
  actorKind: string | null
}

export interface VoucherRecord {
  voucherId: string
  tenantCode: string
  year: number
  month: number
  versionCode: string
  voucherType: string
  voucherTypeId?: string | null
  sequenceNo?: number | null
  businessNo?: string | null
  postedAt?: string | null
  internalNo: string
  formalNo: string
  voucherDate: string
  summary: string | null
  attachmentCount?: number | null
  source: string
  sourceNo: string
  sourceVersion?: number | null
  sourceRequestId?: string | null
  sourceDocumentType?: string | null
  status: '草稿' | '待复核' | '已审核' | '已记账' | '已作废'
  entryTemplateRef?: { templateId: string; templateVersionNo: string | null }
  createdBy?: string | null
  createdAt?: string | null
  reviewedBy?: string | null
  reviewedAt?: string | null
  postedBy?: string | null
  submissionVersion?: number
  draftRevision?: string
  totalDebit: number
  totalCredit: number
  entries: VoucherEntry[]
  operationHistory?: VoucherOperationRecord[]
}

export interface VoucherFileResult {
  fileName: string
  contentType: string
  content: string
}

export interface VoucherExportRequest {
  tenantCode: string
  year: number
  month?: number
  format: 'csv' | 'excel'
  voucherIds: string[]
  requestKey: string
}

export interface VoucherExportReceipt {
  exportId: string
  expiresAt: string
  downloadUrl: string
}

interface VoucherImportError {
  rowNumber: number
  message: string
  importGroupNo: string | null
  sourceLineNo: string | null
}

interface VoucherImportGroup {
  importGroupNo: string
  ordinal: number
  status: 'IMPORTED' | 'VALIDATED' | 'INVALID' | 'NOT_VALIDATED'
  validatedRowCount: number
  importedRowCount: number
  voucherId: string | null
  rows: Array<{ rowNumber: number; worksheet: string | null; sourceLineNo: string; validated: boolean }>
  errors: VoucherImportError[]
}

export interface VoucherImportResult {
  batchId: string
  status: 'PROCESSING' | 'COMPLETED' | 'COMPLETED_WITH_ERRORS' | 'FAILED'
  successCount: number
  failureCount: number
  validatedGroupCount: number
  validatedRowCount: number
  importedRowCount: number
  errors: VoucherImportError[]
  voucherIds: string[]
  groups: VoucherImportGroup[]
}

export interface VoucherCreatePayload {
  tenantCode: string
  year: number
  month: number
  versionCode?: string
  voucherType: string
  voucherTypeId?: string
  voucherDate: string
  summary?: string | null
  attachmentCount?: number | null
  source?: string
  sourceNo?: string
  entryTemplateRef?: VoucherEntryTemplateReference
  entries: Array<{
    subjectCode: string
    summary: string
    debitAmount: number | string
    creditAmount: number | string
    auxiliaries?: Array<{ dimCode: string; valueCode: string }>
    combinations?: VoucherCombinationInput[]
    cashFlowItemKey?: string | null
  }>
}

export interface VoucherEntryTemplateReference {
  templateId: string
  templateVersionNo: string
}

export interface VoucherTemplateEntry {
  lineNo: number
  subjectCode: string
  subjectName: string
  summary: string
  direction: '借' | '贷'
  amount?: number | string | null
  auxiliaries: VoucherEntryAuxiliary[] | null
  combinations?: Array<Pick<VoucherEntryCombination, 'debit' | 'credit'> & { items: VoucherCombinationInput['items'] }> | null
}

export interface VoucherTemplateRecord {
  templateId: number
  tenantCode: string
  year: number
  versionCode: string
  templateName: string
  entries: VoucherTemplateEntry[] | null
  entryTemplateRef?: { templateId: string; templateVersionNo: string | null }
  sourcePreset?: VoucherTemplateChangeRecord['sourcePreset']
  createdBy: string
  createdAt: string
  updatedAt: string
}

export interface VoucherArchivedTemplate {
  tenantCode: string
  year: number
  templateName: string
  entryTemplateRef: NonNullable<VoucherTemplateRecord['entryTemplateRef']>
}

export interface VoucherEntryTemplateSnapshot {
  templateSourceKind: 'ENTRY'
  voucherId: string
  templateId: string | null
  templateName: string | null
  templateVersionNo: string | null
  applications: Array<VoucherEntryTemplateReference & {
    historyId: string
    templateName: string
    appliedAt: string
    versionBody: {
      templateVersionNo: string
      template: Pick<VoucherTemplateRecord, 'year' | 'versionCode' | 'templateName' | 'entries'> & { templateId: string }
      sourcePreset?: { templateId: string; versionNo: string } | null
    }
  }>
}

export interface VoucherSummaryRecord {
  summaryId: number
  tenantCode: string
  category: string | null
  summaryText: string
  usageCount: number
  enabled: boolean
  updatedAt: string
}

export interface VoucherTypeRecord {
  tenantCode: string
  typeCode: string
  typeName: string
  voucherWord: string
  numberPrefix: string
  numberRule: 'MONTHLY' | 'YEARLY' | 'CONTINUOUS'
  defaultType: boolean
  enabled: boolean
  systemPreset: boolean
}

export type VoucherTemplateCreatePayload = ({ templateId: string; expectedVersionNo: string }
  | { templateId?: never; expectedVersionNo?: never }) & {
  tenantCode: string
  year: number
  versionCode?: string
  templateName: string
  entries: Array<{
    subjectCode: string
    summary: string
    direction: '借' | '贷'
    amount: number
    auxiliaries?: Array<{ dimCode: string; valueCode: string }>
    combinations?: VoucherCombinationInput[]
  }>
}

export interface UnifiedVoucherTemplate {
  templateId: number
  tenantCode: string
  templateName: string
  templateType: 'MANUAL' | 'BUSINESS'
  businessModule: string
  businessType: string
  defaultTemplate: boolean
  autoGenerateOnSave: boolean
  enabled: boolean
  archived: boolean
  matchCondition: Record<string, string>
  subjectMapping: Record<string, string>
  subjectDirectionMapping: Record<string, string>
  dimensionMapping: Record<string, string>
  createdAt: string
  updatedAt: string
}

export interface UnifiedVoucherTemplatePayload {
  tenantCode: string
  templateName: string
  templateType: 'MANUAL' | 'BUSINESS'
  businessModule: string
  businessType: string
  defaultTemplate: boolean
  autoGenerateOnSave: boolean
  matchCondition: Record<string, string>
  subjectMapping: Record<string, string>
  subjectDirectionMapping: Record<string, string>
  dimensionMapping: Record<string, string>
}

export interface VoucherTemplateChangeRecord {
  changeId: number
  templateId: number
  operationType: string
  beforeTemplate: UnifiedVoucherTemplate | null
  afterTemplate: UnifiedVoucherTemplate
  templateVersionNo?: string | null
  sourcePreset?: {
    owner: 'PLATFORM'
    recordType: string
    templateId: string
    versionNo: string
  } | null
  createdAt: string
}

export interface VoucherGenerationSnapshotRecord {
  snapshotId: number
  tenantCode: string
  voucherId: number
  templateId: number
  templateName: string
  businessType: string
  businessId: number
  matchCondition: Record<string, string>
  subjectMapping: Record<string, string>
  subjectDirectionMapping: Record<string, string>
  dimensionMapping: Record<string, string>
  businessData: Record<string, string>
  createdAt: string
  templateVersion?: {
    sourceKind: 'MAPPING'
    historyId: string
    versionNo: string
    sourcePreset?: VoucherTemplateChangeRecord['sourcePreset']
  } | null
}

export interface AssetCategoryRecord {
  categoryId: number
  tenantCode: string
  categoryCode: string
  parentCode: string
  categoryName: string
  level: number
  defaultUsefulYears: number
  residualRate: number
  defaultMethod: string
  assetSubjectCode: string
  accumulatedDepreciationSubjectCode: string
  impairmentSubjectCode: string
  enabled: boolean
  sourceType: 'SYSTEM_COPY' | 'CUSTOM'
  originalCategoryCode: string
  createdAt: string
  updatedAt: string
}

export interface AssetCategoryPayload {
  tenantCode: string
  year: number
  categoryCode: string
  parentCode: string
  categoryName: string
  defaultUsefulYears: number
  residualRate: number
  defaultMethod: string
  assetSubjectCode: string
  accumulatedDepreciationSubjectCode: string
  impairmentSubjectCode: string
  enabled: boolean
}

export interface FixedAssetRecord {
  assetId: number
  assetIdText?: string
  tenantCode: string
  assetCode: string
  assetName: string
  categoryCode: string
  specification: string
  manufacturer: string
  factoryNumber: string
  purchaseDate: string
  capitalizationDate: string
  originalValue: number | string
  taxAmount: number | string
  capitalizableTaxAmount?: number | string | null
  deductibleTaxAmount?: number | string | null
  otherCapitalizableAmount?: number | string | null
  freightAmount: number | string
  installationAmount: number | string
  capitalizationValue: number | string
  accumulatedDepreciation: number
  depreciationMethod: string
  defaultUsefulYears: number
  residualRate: number | string
  residualValue: number | string
  totalWorkload: number | string | null
  autoDepreciationEnabled: boolean
  custodianUserId: number | null
  location: string
  status: 'IN_USE' | 'IDLE' | 'MAINTENANCE' | 'DISPOSED'
  postingStatus: 'PENDING' | 'DRAFT_CREATED' | 'REVIEWED' | 'POSTED'
  fullyDepreciated: boolean
  dimensions: Record<string, string>
  remark: string
  netValue: number
  createdAt: string
  updatedAt: string
}

export interface FixedAssetPayload {
  tenantCode: string
  assetCode: string
  assetName: string
  categoryCode: string
  specification: string
  manufacturer: string
  factoryNumber: string
  purchaseDate: string
  capitalizationDate: string
  originalValue: number | string
  taxAmount: number | string
  capitalizableTaxAmount?: number | string | null
  deductibleTaxAmount?: number | string | null
  otherCapitalizableAmount?: number | string | null
  freightAmount: number | string
  installationAmount: number | string
  depreciationMethod: string
  defaultUsefulYears: number
  residualRate: number | string | null
  totalWorkload: number | string | null
  autoDepreciationEnabled: boolean
  custodianUserId: number | null
  location: string
  status: 'IN_USE' | 'IDLE' | 'MAINTENANCE'
  dimensions?: Record<string, string>
  remark: string
}

export interface AssetDisposalPayload {
  tenantCode: string
  disposalMethod: '报废' | '出售' | '捐赠' | '盘亏'
  disposalDate: string
  reason: string
  incomeAmount: number
  expenseAmount: number
}

export interface AssetDisposalResult {
  disposalId: number
  disposalNo: string
  assetId: number
  assetCode: string
  assetName: string
  disposalMethod: string
  disposalDate: string
  netValue: number
  disposalIncome: number
  disposalExpense: number
  gainOrLoss: number
  voucherId: number
  voucherInternalNo: string
}

export interface FixedAssetAttachment {
  attachmentId: number
  attachmentIdText?: string
  assetId: number
  assetIdText?: string
  tenantCode: string
  fileName: string
  contentType: string
  fileSize: number
  createdAt: string
}

export interface FixedAssetFileResult {
  fileName: string
  contentType: string
  content: string
  rowCount?: number
}

export type FixedAssetLabelOptions = {
  tenantCode: string
  style: 'BARCODE' | 'QR'
  layout: 'SINGLE' | 'A4'
}

export type FixedAssetLabelCalibration = {
  scaleX: string
  scaleY: string
  offsetXmm: string
  offsetYmm: string
}

export type FixedAssetLabelTemplate = {
  templateId: string
  templateCode: string
  name: string
  builtIn: boolean
  enabled: boolean
  revision: string
  templateVersionId: string | null
  versionNo: string | null
}

export type FixedAssetLabelConfiguration = {
  device: string
  driver: string
  paper: FixedAssetLabelOptions['layout']
  configurationId: string
}

export type FixedAssetLabelMeasurements = {
  measuredWidthMm: string
  measuredHeightMm: string
  measuredOffsetXmm: string
  measuredOffsetYmm: string
}

type FixedAssetLabelVersionOptions = Omit<FixedAssetLabelOptions, 'style'>
  & ({ style: FixedAssetLabelOptions['style'] } | { templateId: string; templateVersionId: string })

type FixedAssetLabelPreviewRequest = FixedAssetLabelVersionOptions & {
  assetIds: string[]
  configuration?: FixedAssetLabelConfiguration
}

export interface FixedAssetLabelFile extends FixedAssetFileResult {
  previewId?: string | null
  templateVersionId?: string | null
  calibrationRevision?: string | null
}

export type FixedAssetLabelSavedCalibration = {
  calibrationId: string
  calibrationRevision: string
  calibration: FixedAssetLabelCalibration & FixedAssetLabelMeasurements
}

export type FixedAssetLabelOperation = {
  operationId: string
  status: 'COMMITTED' | 'UNKNOWN'
  file?: FixedAssetFileResult | null
  result?: { calibrationRevision?: string | null } | null
}

export interface FixedAssetReportRow {
  values: Record<string, string>
}

export interface FixedAssetReportResult {
  reportType: string
  title: string
  columns: string[]
  rows: FixedAssetReportRow[]
  totals: Record<string, string>
}

export interface FixedAssetReportQuery {
  tenantCode: string
  type: string
  year?: number
  month?: number
  months?: number[]
  keyword?: string
  categoryCode?: string
  departmentCode?: string
  status?: string
}

export interface FixedAssetImportResult {
  successCount: number
  failureCount: number
  errors: Array<{ rowNumber: number; message: string }>
  importedAssets: FixedAssetRecord[]
}

export type FixedAssetImportSource = { file: File } | { content: string }

export interface FixedAssetImportPreview {
  batchId: string
  requestKey: string
  validCount: number
  invalidCount: number
  rows: Array<{ rowNumber: number; assetName: string; error: string | null }>
}

export interface FixedAssetImportReceipt {
  batchId: string
  requestKey: string
  status: 'PROCESSING' | 'COMPLETED' | 'COMPLETED_WITH_ERRORS' | 'FAILED'
  remainingCount: number
  preview: FixedAssetImportPreview
  result: FixedAssetImportResult
}

export interface FixedAssetPostingEntry {
  subjectCode: string
  subjectName: string
  summary: string
  debitAmount: number
  creditAmount: number
  auxiliaries: Array<{ dimCode: string; valueCode: string }>
}

export interface FixedAssetPostingPreview {
  assetId: number
  templateId: number | null
  templateName: string
  voucherDate: string
  voucherType: string
  summary: string
  entries: FixedAssetPostingEntry[]
  warnings: string[]
}

export interface FixedAssetPostingStatus {
  assetId: number
  postingStatus: 'PENDING' | 'DRAFT_CREATED' | 'REVIEWED' | 'POSTED'
  linkedVoucherId: number | null
  internalNo: string
  formalNo: string
  voucherStatus: string
  manualModified: boolean
  differenceStatus: 'NONE' | 'DIFFERENT'
  templateName: string
  voucherDate: string | null
}

export interface AssetWorkloadRecord {
  tenantCode: string
  assetId: number
  year: number
  month: number
  workload: number
  updatedAt: string
}

export interface AssetDepreciationPreviewItem {
  assetId: number
  assetCode: string
  assetName: string
  categoryCode: string
  capitalizationValue: number
  accumulatedBefore: number
  currentDepreciation: number
  accumulatedAfter: number
  netValueAfter: number
  depreciationMethod: string
  totalWorkload: number | null
  currentWorkload: number | null
}

export interface AssetDepreciationPreview {
  year: number
  month: number
  assetCount: number
  totalAmount: number
  items: AssetDepreciationPreviewItem[]
  blockers: string[]
  canProceed: boolean
}

export interface AssetDepreciationPostingResult {
  batchId: number
  batchNo: string
  year: number
  month: number
  assetCount: number
  totalAmount: number
  voucherId: number
  voucherInternalNo: string
  status: string
  details: AssetDepreciationBatchDetail[]
}

export interface AssetDepreciationBatchDetail {
  assetId: number
  assetCode: string
  assetName: string
  departmentCode: string
  expenseSubjectCode: string
  currentDepreciation: number
  accumulatedBefore: number
  netValueBefore: number
  accumulatedAfter: number
  netValueAfter: number
  depreciationMethod: string
  usefulYears: number
  residualRate: number
  calculationFormula: string
}

export interface AssetInventoryItem {
  itemId: number
  inventoryId: number
  tenantCode: string
  assetId: number
  assetCode: string
  assetName: string
  categoryCode: string
  bookDepartmentCode: string
  bookLocation: string
  actualStatus: 'NORMAL' | 'DAMAGED' | 'LOST' | 'SURPLUS'
  actualDepartmentCode: string
  actualLocation: string
  remark: string
  bookQuantity: number
  actualQuantity: number
  differenceQuantity: number
  bookAmount: number
  differenceAmount: number
  differenceReason: string
  voucherId: number
  voucherInternalNo: string
}

export interface AssetInventoryResult {
  inventoryId: number
  inventoryNo: string
  inventoryName: string
  inventoryDate: string
  status: string
  items: AssetInventoryItem[]
}

export interface AssetInventoryCreatePayload {
  tenantCode: string
  inventoryName: string
  inventoryDate: string
  scopeCategoryCode: string
  scopeDepartmentCode: string
}

export interface AssetInventoryItemPayload {
  assetId: number
  actualStatus: 'NORMAL' | 'DAMAGED' | 'LOST' | 'SURPLUS'
  actualDepartmentCode: string
  actualLocation: string
  remark: string
  surplusAmount?: number
}

export interface AssetInventoryVoucherResult {
  itemId: number
  voucherId: number
  voucherInternalNo: string
  status: string
}

const http = axios.create({
  baseURL: '/api/v1',
  timeout: 8000
})
let sessionRefresh: { instance: string | null; promise: Promise<void> } | undefined
let lastRefreshedAccess: { instance: string | null; accessToken: string } | undefined
const SESSION_REFRESH_LOCK = 'fms-session-refresh'
const IDLE_LOGOUT_MESSAGE = '长时间未操作，已自动退出'

export function applyTenantHeader<T extends { headers?: Record<string, unknown> }>(config: T, tenantCode: string): T {
  config.headers = config.headers || {}
  config.headers['X-Tenant'] = tenantCode
  return config
}

export function clearAuthStorage() {
  lastRefreshedAccess = undefined
  clearPendingThemeOperation()
  clearPendingCrossAuthorizationRequests()
  window.localStorage.removeItem('fms_token')
  window.localStorage.removeItem('fms_refresh_token')
  window.localStorage.removeItem('fms_tenant')
  window.localStorage.removeItem('fms_permissions')
  window.localStorage.removeItem('fms_auth_tenants')
  window.localStorage.removeItem('fms_force_change_password')
  window.localStorage.removeItem('fms_auth_source')
  window.localStorage.removeItem('fms_login_instance')
  window.localStorage.removeItem('fms_home_session')
  window.localStorage.removeItem('fms_cross_session')
}

function endAuthSession(source: string | null, code: number, message: unknown) {
  if ((source === 'wecom' && code === 1099) || (source === 'password-session' && message === IDLE_LOGOUT_MESSAGE)) {
    try {
      window.sessionStorage.setItem('fms_auth_notice', message === IDLE_LOGOUT_MESSAGE
        ? IDLE_LOGOUT_MESSAGE : '会话已失效，请重新登录')
    } catch { /* 本机提示不影响会话退出。 */ }
  }
  clearAuthStorage()
  if (window.location.pathname !== '/login') window.location.assign('/login')
}

function isTemporaryWecomRefreshFailure(source: string | null, failure: unknown) {
  return source === 'wecom' && axios.isAxiosError(failure) && failure.response?.status === 503
    && Number((failure.response.data as { code?: unknown } | undefined)?.code) === 1100
}

type SessionBoundRequest = {
  _authInstance?: string | null
  _accessToken?: string | null
  _tenantCode?: string | null
  _tenantGeneration?: number
  _authSource?: string | null
  _crossSession?: string | null
  _permissions?: string | null
  _forceChangePassword?: string | null
  _passwordRetried?: boolean
}

function currentRequestScope() {
  return {
    _tenantGeneration: tenantQueryContext.generation,
    _authInstance: window.localStorage.getItem('fms_login_instance'),
    _tenantCode: window.localStorage.getItem('fms_tenant'),
    _authSource: window.localStorage.getItem('fms_auth_source'),
    _crossSession: window.localStorage.getItem(CROSS_SESSION_STORAGE_KEY)
  }
}

function matchesRequestScope(request: SessionBoundRequest | undefined, current = currentRequestScope()) {
  return request !== undefined && request._tenantGeneration === current._tenantGeneration
    && request._authInstance === current._authInstance && request._tenantCode === current._tenantCode
    && request._authSource === current._authSource && request._crossSession === current._crossSession
}

http.interceptors.request.use((config) => {
  const tracked = config as typeof config & SessionBoundRequest
  const token = window.localStorage.getItem('fms_token')
  const scope = currentRequestScope()
  // 活动、主动退出和重发请求在排队前已绑定发起时的会话。
  if (tracked._tenantGeneration !== undefined && (!token || !matchesRequestScope(tracked, scope))) {
    throw new axios.CanceledError('请求所属会话已变化')
  }
  Object.assign(tracked, scope)
  tracked._accessToken = token
  tracked._permissions = window.localStorage.getItem('fms_permissions')
  tracked._forceChangePassword = window.localStorage.getItem('fms_force_change_password')
  if (lastRefreshedAccess && (lastRefreshedAccess.instance !== tracked._authInstance || lastRefreshedAccess.accessToken !== token)) {
    lastRefreshedAccess = undefined
  }
  const url = config.url || ''
  const isLoginRequest =
    url === '/auth/login' || url === '/auth/select-tenant' || url === '/auth/refresh' || url === '/wecom/login' || url === '/wecom/auth-url'
  if (isLoginRequest) {
    config.headers.delete('Authorization')
    config.headers.delete('X-Tenant')
    return config
  }
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  if (scope._tenantCode) {
    applyTenantHeader(config, scope._tenantCode)
  }
  return config
})

http.interceptors.response.use(
  (response) => {
    const request = response.config as typeof response.config & SessionBoundRequest
    const accessToken = window.localStorage.getItem('fms_token')
    // 普通续签沿用同一登录实例。跨企投影仍核发出请求时的凭据。
    const renewed = lastRefreshedAccess
    const sameRenewedSession = request._authInstance && request._tenantCode && request._accessToken
      && request._crossSession === null && renewed !== undefined
      && renewed.instance === request._authInstance && renewed.accessToken === accessToken
      && request._permissions === window.localStorage.getItem('fms_permissions')
      && request._forceChangePassword === window.localStorage.getItem('fms_force_change_password')
    if (!matchesRequestScope(request) || (request._accessToken !== accessToken && !sameRenewedSession)) {
      return Promise.reject(new axios.CanceledError('请求所属会话已变化'))
    }
    return response
  },
  async (error) => {
    if (!axios.isAxiosError(error)) return Promise.reject(error)
    const request = error.config as (NonNullable<typeof error.config> & SessionBoundRequest) | undefined
    if (request?._tenantGeneration !== undefined && request._tenantGeneration !== tenantQueryContext.generation) {
      return Promise.reject(new axios.CanceledError('请求所属会话已变化'))
    }
    if (error.response?.status !== 401) return Promise.reject(error)
    const url = request?.url || ''
    if (['/auth/login', '/auth/select-tenant', '/auth/refresh', '/wecom/login', '/wecom/auth-url'].includes(url)) {
      return Promise.reject(error)
    }
    if (!matchesRequestScope(request)) return Promise.reject(error)
    const source = window.localStorage.getItem('fms_auth_source')
    const crossTenant = isCrossTenantSession(window.localStorage)
    const method = (request?.method || 'get').toLowerCase()
    const canRetry = method === 'get'
      || (method === 'post' && url === '/auth/logout' && source === 'password-session' && !crossTenant)
    if (request && request._accessToken !== window.localStorage.getItem('fms_token')) {
      if (!request._passwordRetried && canRetry) {
        request._passwordRetried = true
        return http.request(request)
      }
      return Promise.reject(error)
    }
    const data = error.response?.data as { code?: unknown; message?: unknown } | undefined
    const errorCode = Number(data?.code)
    if (source === 'password-session' && (errorCode === 401 || errorCode === 2007)
      && data?.message === IDLE_LOGOUT_MESSAGE) {
      endAuthSession(source, errorCode, data.message)
      return Promise.reject(error)
    }
    // 目标企业拒绝访问时，保留原会话以便用户通过固定入口返回本企业。
    if (crossTenant && (url !== '/cross-auth/switch' || request?.method?.toLowerCase() !== 'post')) {
      return Promise.reject(error)
    }
    if (!crossTenant && (source === 'password-session' || (source === 'wecom' && errorCode === 1098))
      && request && !request._passwordRetried) {
      try {
        const instance = request._authInstance ?? null
        if (!sessionRefresh || sessionRefresh.instance !== instance) {
          const pending = { instance, promise: Promise.resolve() }
          pending.promise = refreshCurrentSession(request).finally(() => {
            if (sessionRefresh === pending) sessionRefresh = undefined
          })
          sessionRefresh = pending
        }
        await sessionRefresh.promise
        if (!matchesRequestScope(request)) return Promise.reject(error)
        request._passwordRetried = true
        if (canRetry) return http.request(request)
        return Promise.reject(error)
      } catch (failure) {
        return Promise.reject(isTemporaryWecomRefreshFailure(source, failure) ? failure : error)
      }
    }
    if (!matchesRequestScope(request)) return Promise.reject(error)
    endAuthSession(source, errorCode, data?.message)
    return Promise.reject(error)
  }
)

async function refreshCurrentSession(request: SessionBoundRequest) {
  const instance = request._authInstance ?? null
  const tenant = request._tenantCode ?? null
  const source = request._authSource ?? null
  const refreshToken = window.localStorage.getItem('fms_refresh_token')
  const accessToken = request._accessToken
  const isSameSession = () => window.localStorage.getItem('fms_login_instance') === instance
    && window.localStorage.getItem('fms_tenant') === tenant
    && window.localStorage.getItem('fms_auth_source') === source
    && window.localStorage.getItem(CROSS_SESSION_STORAGE_KEY) === null
  const usesOriginalCredentials = () => isSameSession()
    && window.localStorage.getItem('fms_token') === accessToken
    && window.localStorage.getItem('fms_refresh_token') === refreshToken

  const renew = async () => {
    // 另一页面已换发或退出后，本次请求不再消费原刷新凭据。
    if (!usesOriginalCredentials()) return
    let savingResult = false
    try {
      if (!refreshToken || !tenant) throw new Error('续签凭据缺失')
      const response = await axios.post<ApiEnvelope<LoginResult>>('/api/v1/auth/refresh', { refreshToken }, { timeout: 8000 })
      const result = response.data.data
      if (!usesOriginalCredentials()) return
      if (!result || typeof result.accessToken !== 'string' || !result.accessToken
        || typeof result.refreshToken !== 'string' || !result.refreshToken || result.user?.tenantCode !== tenant
        || typeof result.forceChangePassword !== 'boolean'
        || !Array.isArray(result.permissions) || result.permissions.some(permission => typeof permission !== 'string')
        || !Array.isArray(result.tenants) || result.tenants.some(item => !item || typeof item.tenantCode !== 'string'
          || typeof item.tenantName !== 'string' || typeof item.defaultTenant !== 'boolean')) {
        throw new Error('续签结果不完整')
      }
      savingResult = true
      window.localStorage.setItem('fms_permissions', JSON.stringify(result.permissions))
      window.localStorage.setItem('fms_auth_tenants', JSON.stringify(result.tenants))
      window.localStorage.setItem('fms_force_change_password', String(result.forceChangePassword))
      window.localStorage.setItem('fms_refresh_token', result.refreshToken)
      window.localStorage.setItem('fms_token', result.accessToken)
      lastRefreshedAccess = { instance, accessToken: result.accessToken }
    } catch (failure) {
      if (!isSameSession() || (!savingResult && !usesOriginalCredentials())) return
      if (!isTemporaryWecomRefreshFailure(source, failure)) {
        // 续签提交未知时先清共享凭据，再释放锁，避免等待页面重用旧值。
        const data = axios.isAxiosError(failure)
          ? failure.response?.data as { code?: unknown; message?: unknown } | undefined
          : undefined
        endAuthSession(source, Number(data?.code), data?.message)
      }
      throw failure
    }
  }

  const locks = window.navigator.locks
  return locks ? locks.request(SESSION_REFRESH_LOCK, renew) : renew()
}

export function isUnauthorizedError(error: unknown) {
  return axios.isAxiosError(error) && error.response?.status === 401
}

export function getApiErrorMessage(error: unknown, fallback: string) {
  if (axios.isAxiosError(error)) {
    const message = (error.response?.data as { message?: string } | undefined)?.message
    return message || fallback
  }
  return fallback
}

async function unwrap<T>(request: Promise<{ data: ApiEnvelope<T> }>) {
  const response = await request
  return response.data.data
}

export function login(payload: { method: PasswordLoginMethod; account: string; password: string; tenantCode?: string }) {
  return unwrap<LoginResult>(http.post('/auth/login', payload))
}

export function selectLoginTenant(identityToken: string, tenantCode: string) {
  return unwrap<LoginResult>(http.post('/auth/select-tenant', { identityToken, tenantCode }))
}

export function isTenantSelectionUnconfirmed(error: unknown) {
  return axios.isAxiosError(error) && (!error.response || error.response.status >= 500)
}

export function logoutPasswordSession() {
  return unwrap<void>(http.request<ApiEnvelope<void>>({ ...currentRequestScope(), method: 'post', url: '/auth/logout' }))
}

export function logoutIdentityOnly(identityToken: string) {
  return unwrap<void>(axios.post('/api/v1/auth/logout', null, {
    timeout: 8000,
    headers: { Authorization: `Bearer ${identityToken}` }
  }))
}

export interface RecoveryRequestItem {
  recoveryRequestId: string
  state: 'PENDING' | 'COMPLETED'
  requestedAt: string
  completedAt: string | null
}

export function listMyRecoveryRequests(token: string, page = 1, pageSize = 20, recoveryRequestId?: string) {
  return unwrap<{ records: RecoveryRequestItem[]; total: number; page: number; pageSize: number }>(
    axios.get('/api/v1/auth/recovery/requests', {
      timeout: 8000, headers: { Authorization: `Bearer ${token}` }, params: { page, pageSize, recoveryRequestId }
    }))
}

export function completeMyPasswordRecovery(recoveryRequestId: string, currentPassword: string, newPassword: string) {
  return unwrap<{ recoveryRequestId: string; state: 'COMPLETED' }>(axios.post('/api/v1/auth/recovery/complete',
    { recoveryRequestId, currentPassword, newPassword }, { timeout: 8000 }))
}

export function startWecomPasswordRecovery(recoveryRequestId: string, entryReference: string, identityToken?: string) {
  return unwrap<{ authorizationUrl: string; expiresAt: string }>(axios.post('/api/v1/auth/recovery/wecom/start',
    { recoveryRequestId, entryReference }, {
      timeout: 8000,
      headers: identityToken ? { Authorization: `Bearer ${identityToken}` } : undefined
    }))
}

export function verifyWecomPasswordRecovery(state: string, code: string) {
  return unwrap<{ verificationToken: string; expiresAt: string }>(axios.post('/api/v1/auth/recovery/wecom/verify',
    { state, code }, { timeout: 15000 }))
}

export function completeWecomPasswordRecovery(recoveryRequestId: string, verificationToken: string, newPassword: string) {
  return unwrap<{ recoveryRequestId: string; state: 'COMPLETED' }>(axios.post('/api/v1/auth/recovery/complete',
    { recoveryRequestId, verificationToken, newPassword }, { timeout: 8000 }))
}

export function isRecoveryResultUnknown(error: unknown) {
  return axios.isAxiosError(error) && (!error.response || error.response.data?.code === 1108
    || error.response.status >= 500 && error.response.data?.code !== 1107)
}

export function recordPasswordActivity() {
  return unwrap<{ serverTime: string; idleExpiresAt: string | null }>(http.request({
    ...currentRequestScope(), method: 'post', url: '/auth/password-activity'
  }))
}

export function recordWecomActivity() {
  return unwrap<{ serverTime: string; idleExpiresAt: string | null }>(http.request({
    ...currentRequestScope(), method: 'post', url: '/auth/activity'
  }))
}

export function getWecomAuthUrl(tenantCode: string) {
  return unwrap<WecomAuthUrlResponse>(http.get('/wecom/auth-url', { params: { tenantCode } }))
}

export function wecomLogin(payload: {
  state: string
  code: string
  verificationCode?: string
  tenantCode?: string
}) {
  return unwrap<LoginResult>(http.post('/wecom/login', payload))
}

export function getCurrentUser(signal?: AbortSignal) {
  return unwrap<CurrentUserResult>(http.request<ApiEnvelope<CurrentUserResult>>({
    ...currentRequestScope(), method: 'get', url: '/auth/me', signal
  }))
}

export function changePassword(payload: { oldPassword: string; newPassword: string }) {
  return unwrap<void>(http.request<ApiEnvelope<void>>({
    ...currentRequestScope(), method: 'put', url: '/auth/change-password', data: payload
  }))
}

export function listTenants(params: TenantListQuery = {}, signal?: AbortSignal) {
  return unwrap<TenantListPage>(http.get('/tenants', { params, signal }))
}

export function exportTenants(params: Pick<TenantListQuery, 'keyword' | 'status'> & {
  tenantCode?: string[]; format?: 'csv' | 'xlsx'
} = {}, signal?: AbortSignal) {
  const query = new URLSearchParams()
  if (params.keyword) query.set('keyword', params.keyword)
  if (params.status) query.set('status', params.status)
  if (params.format) query.set('format', params.format)
  for (const code of params.tenantCode ?? []) query.append('tenantCode', code)
  return unwrap<{ fileName: string; contentType: string; content: string }>(http.get('/tenants/export', { params: query, signal }))
}

export interface TenantArchiveFile {
  fileName: string
  contentType: string
  content: string
  sha256: string
  recordCount: number
}

export function createTenantArchive(tenantCode: string, password: string) {
  return unwrap<TenantArchiveFile>(http.post(`/tenants/${tenantCode}/archive`, { password }))
}

export function resetTenantData(tenantCode: string, archiveSha256: string) {
  return unwrap<{ action: string; tenantCode: string; removedRecordCount: number }>(http.post(`/tenants/${tenantCode}/reset`, { archiveSha256 }))
}

export function deleteTenant(tenantCode: string, archiveSha256: string) {
  return unwrap<{ action: string; tenantCode: string; removedRecordCount: number }>(http.post(`/tenants/${tenantCode}/delete`, { archiveSha256 }))
}

export function getTenantEditInput(tenantCode: string, signal?: AbortSignal) {
  return unwrap<TenantEditInput>(http.request({ ...currentRequestScope(), method: 'get',
    url: `/tenants/${encodeURIComponent(tenantCode)}/edit-input`, signal }))
}
export function getTenantConfigInput(tenantCode: string, signal?: AbortSignal) {
  return unwrap<TenantConfigInput>(http.request({ ...currentRequestScope(), method: 'get',
    url: `/tenants/${encodeURIComponent(tenantCode)}/config-input`, signal }))
}
export function searchCrossTargetTenants(params: { keyword: string; page: number; pageSize: number }, signal?: AbortSignal) {
  return unwrap<CrossTargetTenantPage>(http.get('/cross-auth/target-tenants', { params, signal }))
}

export function getTenantSelfSummary(signal?: AbortSignal) {
  return unwrap<TenantSelfSummary>(http.get('/tenants/self/summary', { signal }))
}

export function getTenantSelfSummaryAccess(signal?: AbortSignal) {
  return unwrap<{ available: boolean }>(http.get('/tenants/self/summary-access', { signal }))
}

export interface TenantThemeAppearance {
  themeId: 'BLUE' | 'TEAL' | 'VIOLET'
  definitionVersion: string
  revision: string
  fallbackReason?: 'INVALID_CONFIGURATION' | 'INCOMPATIBLE_DEFINITION' | 'UNKNOWN_THEME'
}

export function getTenantTheme(tenantCode: string, signal?: AbortSignal) {
  return unwrap<TenantThemeAppearance>(http.request<ApiEnvelope<TenantThemeAppearance>>({
    ...currentRequestScope(), method: 'get', url: `/tenants/${encodeURIComponent(tenantCode)}/theme`, signal
  }))
}

export interface TenantThemeChange {
  themeId: TenantThemeAppearance['themeId']
  expectedRevision: string
  operationId: string
}

export interface TenantThemeOperation {
  operationId: string
  result: 'CHANGED' | 'NO_CHANGE'
  revision: string
  themeId: TenantThemeAppearance['themeId']
  definitionVersion: 'THEME_SET_1'
}

export function saveTenantTheme(tenantCode: string, change: TenantThemeChange, signal?: AbortSignal) {
  const { themeId, expectedRevision, operationId } = change
  return unwrap<TenantThemeOperation>(http.request<ApiEnvelope<TenantThemeOperation>>({
    ...currentRequestScope(), method: 'put', url: `/tenants/${encodeURIComponent(tenantCode)}/theme`,
    data: { themeId, expectedRevision, operationId }, signal
  }))
}

export function getTenantThemeOperation(tenantCode: string, operationId: string, signal?: AbortSignal) {
  return unwrap<TenantThemeOperation>(http.request<ApiEnvelope<TenantThemeOperation>>({
    ...currentRequestScope(), method: 'get',
    url: `/tenants/${encodeURIComponent(tenantCode)}/theme/operations/${encodeURIComponent(operationId)}`, signal
  }))
}

export function getTenant(tenantCode: string, signal?: AbortSignal) {
  return unwrap<TenantPlatformDetail>(http.get(`/tenants/${encodeURIComponent(tenantCode)}`, { signal }))
}

export function getTenantInitializationResults(tenantCode: string, signal?: AbortSignal) {
  return unwrap<TenantInitializationResults>(http.get(
    `/tenants/${encodeURIComponent(tenantCode)}/initialization-results`, { signal }
  ))
}

export function submitTenantManualInitialization(tenantCode: string, request: TenantManualInitializationRequest,
    signal?: AbortSignal) {
  const { requestKey, selectedComponents } = request
  return unwrap<TenantManualInitializationResult>(http.request<ApiEnvelope<TenantManualInitializationResult>>({
    ...currentRequestScope(), method: 'post', url: `/tenants/${encodeURIComponent(tenantCode)}/initialization`,
    data: { requestKey, selectedComponents }, signal
  }))
}

export function getTenantManualInitializationOperation(tenantCode: string, requestKey: string, signal?: AbortSignal) {
  return getTenantInitializationOperation(tenantCode, requestKey, 'MANUAL', signal)
}

export function submitTenantInitializationRetry(tenantCode: string, request: TenantInitializationRetryRequest,
    signal?: AbortSignal) {
  const { requestKey, componentCode, expectedResultSeq } = request
  return unwrap<TenantInitializationRetryResult>(http.request<ApiEnvelope<TenantInitializationRetryResult>>({
    ...currentRequestScope(), method: 'post', url: `/tenants/${encodeURIComponent(tenantCode)}/initialization-retry`,
    data: { requestKey, componentCode, expectedResultSeq }, signal
  }))
}

export function getTenantInitializationRetryOperation(tenantCode: string, requestKey: string, signal?: AbortSignal) {
  return getTenantInitializationOperation(tenantCode, requestKey, 'RETRY', signal)
}

function getTenantInitializationOperation<Action extends 'MANUAL' | 'RETRY'>(
    tenantCode: string, requestKey: string, action: Action, signal?: AbortSignal) {
  return unwrap<TenantInitializationOperationResult<Action>>(http.request<ApiEnvelope<TenantInitializationOperationResult<Action>>>({
    ...currentRequestScope(), method: 'get',
    url: `/tenants/${encodeURIComponent(tenantCode)}/initialization-operations/${encodeURIComponent(requestKey)}`,
    params: { action }, signal
  }))
}

export interface TenantInitializationPackageOption {
  packageId: string
  displayName: string
}

export function listTenantInitializationPackages(params: {
  accountingStandard: 'small' | 'enterprise'
  initializationMode: 'auto' | 'skip'
  bookStartFiscalYear?: number
}, signal?: AbortSignal) {
  return unwrap<TenantInitializationPackageOption[]>(http.request<ApiEnvelope<TenantInitializationPackageOption[]>>({
    ...currentRequestScope(), method: 'get', url: '/tenants/initialization-packages', params, signal
  }))
}

export async function createTenant(payload: {
  tenantCode: string
  tenantName: string
  shortName?: string
  accountingStandard: string
  bookStartFiscalYear: number
  bookStartPeriod: string
  migrationMode: string
  initializationPackage: string
  carryForwardMethod: string
  initializationMode: string
  subjectPresetVersionCode?: string
  maxUserCount: string
  remark?: string
}, signal?: AbortSignal) {
  // 建企需完成整组建表和核验，接收原响应才能展示本次一次性初管凭据。
  const created = await unwrap<Tenant & {
    initialAdminUsername: string
    initialAdminPassword?: string | null
  }>(http.request({ ...currentRequestScope(), method: 'post', url: '/tenants', data: payload, timeout: 0, signal }))
  const { initialAdminUsername, initialAdminPassword, ...tenant } = created
  return { tenant, initialAdminUsername, initialAdminPassword }
}

export function updateTenant(
  tenantCode: string,
  payload: { tenantName: string; shortName: string | null; maxUserCount: string; remark: string | null; expectedConfigRevision: string }
) {
  return unwrap<Tenant>(http.request({ ...currentRequestScope(), method: 'put',
    url: `/tenants/${encodeURIComponent(tenantCode)}`, data: payload }))
}

export function updateTenantConfig(
  tenantCode: string,
  payload: { modules: Record<string, boolean>; systemParameters: Record<string, unknown>; expectedConfigRevision: string }
) {
  return unwrap<Tenant>(http.request({ ...currentRequestScope(), method: 'put',
    url: `/tenants/${encodeURIComponent(tenantCode)}/config`, data: payload }))
}

export function updateTenantStatus(tenantCode: string, status: 'enabled' | 'disabled') {
  return unwrap<Tenant>(http.request({ ...currentRequestScope(), method: 'put',
    url: `/tenants/${encodeURIComponent(tenantCode)}/status`, data: { status } }))
}

export function listUsers() {
  return unwrap<UserRecord[]>(http.get('/users'))
}

export function listUserCreationRoles(signal: AbortSignal) {
  type CreationRoles = Pick<RoleRecord, 'roleCode' | 'roleName'>[]
  return unwrap<CreationRoles>(http.request<ApiEnvelope<CreationRoles>>({
    ...currentRequestScope(), method: 'get', url: '/users/creation-roles', signal
  }))
}

export function listUserPage(params: {
  page: number
  pageSize: number
  keyword: string
  roleCode: string
  enabled?: boolean
}, signal: AbortSignal) {
  return unwrap<UserListPage>(http.request<ApiEnvelope<UserListPage>>({
    ...currentRequestScope(), method: 'get', url: '/users', params, signal
  }))
}

export function getUserDetail(userId: string, signal: AbortSignal) {
  return unwrap<UserQueryRecord>(http.request<ApiEnvelope<UserQueryRecord>>({
    ...currentRequestScope(), method: 'get', url: `/users/${encodeURIComponent(userId)}`, signal
  }))
}

export function getUserEditContext(userId: string, signal: AbortSignal) {
  return unwrap<UserEditContext>(http.request<ApiEnvelope<UserEditContext>>({
    ...currentRequestScope(), method: 'get', url: `/users/${encodeURIComponent(userId)}/edit-context`, signal
  }))
}

export async function createUserExport(payload: UserExportRequest, signal: AbortSignal) {
  const receipt = await unwrap<UserExportReceipt>(http.request<ApiEnvelope<UserExportReceipt>>({
    ...currentRequestScope(), method: 'post', url: '/users/exports', data: payload, signal
  }))
  if (typeof receipt?.fileRef !== 'string' || !receipt.fileRef || typeof receipt.fileName !== 'string'
    || !receipt.fileName.trim() || typeof receipt.expiresAt !== 'string' || !Number.isFinite(Date.parse(receipt.expiresAt))) {
    throw new Error('用户导出回执不完整')
  }
  return receipt
}

export async function downloadUserExport(fileRef: string, format: UserExportRequest['format'], signal: AbortSignal) {
  return downloadPrivateFile(`/users/exports/${encodeURIComponent(fileRef)}/download`,
    exportFileContentType(format === 'CSV' ? 'csv' : 'excel'), signal, '用户导出文件响应无效')
}

function exportFileContentType(format: 'csv' | 'excel') {
  return format === 'csv' ? 'text/csv' : 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
}

async function downloadPrivateFile(url: string, expectedContentType: string, signal: AbortSignal,
  invalidResponse: string, expectedFileName?: string, expectedSize?: number, params?: Record<string, string>) {
  const response = await http.request<ArrayBuffer>({
    ...currentRequestScope(), method: 'get', url, params,
    responseType: 'arraybuffer', signal,
    // 二进制请求也要让会话续签和错误提示读到服务端的 JSON 错误。
    transformResponse(data, headers) {
      const contentType = String(headers['content-type'] || '').split(';')[0].trim().toLowerCase()
      const disposition = String(headers['content-disposition'] || '')
      if (data instanceof ArrayBuffer && contentType === 'application/json' && !/^attachment(?:;|$)/i.test(disposition.trim())) {
        try {
          return JSON.parse(new TextDecoder().decode(data))
        } catch {
          return data
        }
      }
      return data
    }
  })
  const disposition = String(response.headers['content-disposition'] || '')
  const contentType = String(response.headers['content-type'] || '')
  if (response.status !== 200 || !(response.data instanceof ArrayBuffer) || !response.data.byteLength
    || contentType.split(';')[0].trim().toLowerCase() !== expectedContentType
    || (expectedSize !== undefined && response.data.byteLength !== expectedSize)
    || !/^attachment(?:;|$)/i.test(disposition.trim())) {
    throw new Error(invalidResponse)
  }
  if (expectedFileName !== undefined) {
    const encodedName = disposition.match(/;\s*filename\*=UTF-8''([^;]+)/i)?.[1]
    const fileName = encodedName === undefined
      ? disposition.match(/;\s*filename="([^"]+)"/i)?.[1]
      : decodeURIComponent(encodedName.trim())
    if (fileName !== expectedFileName) throw new Error(invalidResponse)
  }
  return new Blob([response.data], { type: contentType })
}

export function isUserExportExpired(error: unknown) {
  return axios.isAxiosError(error) && error.response?.status === 410
}

export function listNotices(params: { unreadOnly?: boolean; type?: string } = {}) {
  return unwrap<NoticeRecord[]>(http.get('/notifications', { params }))
}

export interface NoticePage { page: number; pageSize: number; total: number; records: NoticeRecord[] }
export function listNoticePage(params: { page?: number; unreadOnly?: boolean; read?: boolean; type?: string; fromDate?: string; toDate?: string } = {}) {
  return unwrap<NoticePage>(http.request<ApiEnvelope<NoticePage>>({
    ...currentRequestScope(), method: 'get', url: '/notifications/page', params
  }))
}

export function getNoticeChannelPreference() {
  return unwrap<NoticeChannelPreference>(http.request<ApiEnvelope<NoticeChannelPreference>>({
    ...currentRequestScope(), method: 'get', url: '/notifications/preferences/channels'
  }))
}
export type NoticeChannelAvailability = 'AVAILABLE' | 'UNBOUND' | 'UNAVAILABLE' | 'UNKNOWN' | 'MODULE_DISABLED' | 'APP_DISABLED'
export function getNoticeChannelAvailability() {
  return unwrap<NoticeChannelAvailability>(http.request<ApiEnvelope<NoticeChannelAvailability>>({
    ...currentRequestScope(), method: 'get', url: '/notifications/preferences/channel-availability'
  }))
}
export function updateNoticeChannelPreference(payload: { inAppEnabled: boolean; wecomEnabled: boolean }) {
  return unwrap<NoticeChannelPreference>(http.request<ApiEnvelope<NoticeChannelPreference>>({
    ...currentRequestScope(), method: 'put', url: '/notifications/preferences/channels', data: payload
  }))
}
export function listNoticePreferences() {
  return unwrap<NoticePreference[]>(http.request<ApiEnvelope<NoticePreference[]>>({
    ...currentRequestScope(), method: 'get', url: '/notifications/preferences'
  }))
}
export function updateNoticePreference(type: string, payload: { inAppEnabled: boolean; wecomEnabled: boolean }) {
  return unwrap<NoticePreference>(http.request<ApiEnvelope<NoticePreference>>({
    ...currentRequestScope(), method: 'put', url: `/notifications/preferences/${encodeURIComponent(type)}`, data: payload
  }))
}

export function unreadNoticeCount() { return unwrap<number>(http.get('/notifications/unread-count')) }
export function getNoticeUnreadSummary() { return unwrap<NoticeUnreadSummary>(http.get('/notifications/unread-summary')) }
export function getNoticeDetail(noticeId: string) {
  return unwrap<NoticeDetail>(http.request<ApiEnvelope<NoticeDetail>>({
    ...currentRequestScope(), method: 'get', url: `/notifications/${encodeURIComponent(noticeId)}`,
    headers: { 'Cache-Control': 'no-cache' }
  }))
}
export function markNoticeRead(noticeId: string) {
  return unwrap<NoticeRecord>(http.request<ApiEnvelope<NoticeRecord>>({
    ...currentRequestScope(), method: 'put', url: `/notifications/${encodeURIComponent(noticeId)}/read`
  }))
}
export function markAllNoticesRead() {
  return unwrap<void>(http.request<ApiEnvelope<void>>({
    ...currentRequestScope(), method: 'put', url: '/notifications/read-all'
  }))
}
export function deleteNotice(noticeId: string) {
  return unwrap<void>(http.request<ApiEnvelope<void>>({
    ...currentRequestScope(), method: 'delete', url: `/notifications/${encodeURIComponent(noticeId)}`
  }))
}
export function deleteNotices(noticeIds: string[]) { return unwrap<number>(http.delete('/notifications/batch', { data: { noticeIds } })) }
export function deleteNoticeBatch(noticeIds: string[]) {
  return unwrap<{ uniqueCount: string; deletedCount: string }>(http.request<ApiEnvelope<{ uniqueCount: string; deletedCount: string }>>({
    ...currentRequestScope(), method: 'post', url: '/notifications/batch-delete', data: { noticeIds }
  }))
}

export function listAuditLogs(params: AuditLogQuery = {}) { return unwrap<AuditLogRecord[]>(http.get('/audit-logs', { params })) }
export function getAuditLogDetail(eventRef: string) { return unwrap<AuditLogRecord>(http.get(`/audit-logs/${encodeURIComponent(eventRef)}`)) }
export function getAuditLogPage(params: AuditLogPageQuery) {
  return unwrap<AuditLogPage>(http.request<ApiEnvelope<AuditLogPage>>({
    ...currentRequestScope(), method: 'get', url: '/audit-logs', params
  }))
}
export function getAuditEventDetail(eventRef: string) {
  return unwrap<AuditLogDetail>(http.request<ApiEnvelope<AuditLogDetail>>({
    ...currentRequestScope(), method: 'get', url: `/audit-logs/${encodeURIComponent(eventRef)}`,
    headers: { 'Cache-Control': 'no-cache' }
  }))
}
export function exportAuditLogs(params: AuditLogQuery = {}) {
  return unwrap<{ fileName: string; contentType: string; content: string }>(http.post('/audit-logs/export', null, { params }))
}

interface CrossAuthorizationWire {
  authorizationId: string
  sourceTenantId: string
  targetTenantId: string
  sourceName: string
  targetName: string
  sourceCode: string
  targetCode: string
  permissions: CrossAuthorizationPermission[]
  permissionSemanticsVersion: string
  validFrom: string
  validUntil: string
  description: string | null
  status: 'ACTIVE' | 'EXPIRED' | 'REVOKED'
  revision: string
  createdAt: string
  updatedAt: string
  history?: CrossAuthorizationHistory[]
  packageMetadata?: CrossAuthorizationPackageMetadata[]
}

export interface CrossAuthorizationPage {
  records: CrossAuthorization[]
  total: string
  page: number
  pageSize: number
}

export interface CrossAuthorizationFilters {
  counterpartyKeyword?: string
  permission?: CrossAuthorizationPermission
  status?: CrossAuthorization['status']
  validFrom?: string
  validUntil?: string
}

export interface CrossAuthorizationPackageMetadata {
  permission: CrossAuthorizationPermission
  permissionSemanticsVersion: string
  packageActions: string[]
  currentAvailableActions: string[]
  unavailableActions: Array<{ actionCode: string; reasonCode: string }>
}

const validCrossId = (value: unknown): value is string => typeof value === 'string'
  && /^[1-9][0-9]{0,18}$/.test(value) && BigInt(value) <= 9223372036854775807n

function crossAuthorizationRow(row: CrossAuthorizationWire, direction?: 'issued' | 'received'): CrossAuthorization {
    if (!row || !validCrossId(row.authorizationId) || !validCrossId(row.sourceTenantId) || !validCrossId(row.targetTenantId)
      || !validCrossId(row.revision) || typeof row.permissionSemanticsVersion !== 'string'
      || !row.permissionSemanticsVersion || !Array.isArray(row.permissions)
      || row.permissions.some(item => !['QUERY', 'VOUCHER_REVIEW', 'AUDIT'].includes(item))
      || !['ACTIVE', 'EXPIRED', 'REVOKED'].includes(row.status)) throw new Error('跨企业授权资料不可核')
    return {
      id: row.authorizationId, sourceTenantId: row.sourceTenantId, targetTenantId: row.targetTenantId,
      sourceTenantCode: row.sourceCode, targetTenantCode: row.targetCode, sourceTenantName: row.sourceName,
      targetTenantName: row.targetName, revision: row.revision, permissionSemanticsVersion: row.permissionSemanticsVersion,
      permissions: row.permissions, validFrom: row.validFrom, validUntil: row.validUntil,
      description: row.description, status: row.status, createTime: row.createdAt, updateTime: row.updatedAt,
      direction: direction && (direction === 'issued' ? 'ISSUED' : 'RECEIVED'),
      history: row.history, packageMetadata: row.packageMetadata
    }
}

async function crossAuthorizationPage(direction: 'issued' | 'received', page: number, pageSize: number,
    filters?: CrossAuthorizationFilters) {
  type WirePage = Omit<CrossAuthorizationPage, 'records'> & { records: CrossAuthorizationWire[] }
  const result = await unwrap(http.request<ApiEnvelope<WirePage>>({
    ...currentRequestScope(), method: 'get', url: `/cross-auth/${direction}`,
    params: { page, pageSize, ...filters }
  }))
  if (!Array.isArray(result?.records) || typeof result.total !== 'string' || !/^(0|[1-9][0-9]*)$/.test(result.total)
    || result.page !== page || result.pageSize !== pageSize || result.records.length > pageSize) {
    throw new Error('跨企业授权分页结果不可核')
  }
  const records = result.records.map(row => crossAuthorizationRow(row, direction))
  if (new Set(records.map(record => record.id)).size !== records.length) {
    throw new Error('跨企业授权分页含重复记录')
  }
  return { records, total: result.total, page: result.page, pageSize: result.pageSize } satisfies CrossAuthorizationPage
}

export function listOutgoingCrossAuthorizations(page: number, pageSize: number, filters?: CrossAuthorizationFilters) {
  return crossAuthorizationPage('issued', page, pageSize, filters)
}

export function listIncomingCrossAuthorizations(page: number, pageSize: number, filters?: CrossAuthorizationFilters) {
  return crossAuthorizationPage('received', page, pageSize, filters)
}

export function getCrossAuthorizationPackages(authorizationId?: string) {
  return unwrap(http.request<ApiEnvelope<CrossAuthorizationPackageMetadata[]>>({
    ...currentRequestScope(), method: 'get', url: '/cross-auth/permission-packages',
    params: authorizationId ? { authorizationId } : undefined
  }))
}
export async function getCrossAuthorizationDetail(authorizationId: string) {
  const result = await unwrap(http.request<ApiEnvelope<CrossAuthorizationWire>>({
    ...currentRequestScope(), method: 'get', url: `/cross-auth/${authorizationId}`
  }))
  if (result?.authorizationId !== authorizationId || !Array.isArray(result.history) || !Array.isArray(result.packageMetadata)) {
    throw new Error('跨企业授权详情不可核')
  }
  return crossAuthorizationRow(result)
}

export type CrossAuthorizationCreatePayload = {
  targetTenantId: string
  permissions: CrossAuthorizationPermission[]
  permissionSemanticsVersion: string
  requestKey: string
  validFrom: string
  validUntil: string
  description: string | null
}

export async function createCrossAuthorization(payload: CrossAuthorizationCreatePayload) {
  type CreatedAuthorization = { authorizationId: string; revision: string; permissionSemanticsVersion: string;
    currentAvailableActions: string[]; unavailableActions: Array<{ actionCode: string; reasonCode: string }> }
  const result = await unwrap(http.request<ApiEnvelope<CreatedAuthorization>>({
    ...currentRequestScope(), method: 'post', url: '/cross-auth', data: payload
  }))
  if (!result || !validCrossId(result.authorizationId) || result.revision !== '1'
    || result.permissionSemanticsVersion !== payload.permissionSemanticsVersion
    || !Array.isArray(result.currentAvailableActions) || !Array.isArray(result.unavailableActions)) {
    throw new Error('跨企业授权原请求结果不可核')
  }
  return result
}

export interface CrossAuthorizationEditPayload {
  expectedRevision: string
  permissions: CrossAuthorizationPermission[]
  permissionSemanticsVersion?: string
  validUntil: string
  description?: string | null
  requestKey?: string
}

type UpdatedAuthorization = { authorizationId: string; revision: string; permissionSemanticsVersion: string;
  narrowedAssignmentCount: number }

export type CrossAuthorizationEditResult = UpdatedAuthorization & {
  status: 'APPLIED' | 'NO_CHANGE'
  expectedRevision: string
}

function isOriginalEditResult(result: UpdatedAuthorization | null | undefined, authorizationId: string,
    expectedRevision: string, expectedVersion?: string): result is UpdatedAuthorization {
  if (result?.authorizationId !== authorizationId || !validCrossId(result.revision) || !validCrossId(expectedRevision)
    || typeof result.permissionSemanticsVersion !== 'string' || !result.permissionSemanticsVersion
    || (expectedVersion !== undefined && result.permissionSemanticsVersion !== expectedVersion)
    || !Number.isSafeInteger(result.narrowedAssignmentCount) || result.narrowedAssignmentCount < 0) return false
  return result.revision === expectedRevision ? result.narrowedAssignmentCount === 0
    : BigInt(result.revision) === BigInt(expectedRevision) + 1n
}

export async function updateCrossAuthorization(authorizationId: string, payload: CrossAuthorizationEditPayload) {
  const result = await unwrap(http.request<ApiEnvelope<UpdatedAuthorization>>({
    ...currentRequestScope(), method: 'put', url: `/cross-auth/${authorizationId}`, data: payload
  }))
  if (!isOriginalEditResult(result, authorizationId, payload.expectedRevision, payload.permissionSemanticsVersion)) {
    throw new Error('跨企业授权编辑结果不可核')
  }
  return result
}

export async function getCrossAuthorizationEditResult(authorizationId: string, requestKey: string,
    expectedRevision: string, expectedVersion: string) {
  const result = await unwrap(http.request<ApiEnvelope<CrossAuthorizationEditResult>>({
    ...currentRequestScope(), method: 'get', url: `/cross-auth/${encodeURIComponent(authorizationId)}/edit-result`,
    params: { requestKey }
  }))
  if (!isOriginalEditResult(result, authorizationId, expectedRevision, expectedVersion)
    || result.expectedRevision !== expectedRevision
    || result.status !== (result.revision === expectedRevision ? 'NO_CHANGE' : 'APPLIED')) {
    throw new Error('原授权编辑结果不可核')
  }
  return result
}

export function assignCrossAuthorizationUsers(authorizationId: string, payload: {
  expectedRevision: string
  items: Array<{ userId: string; assignedPermissions: CrossAuthorizationPermission[];
    expectedAssignmentRevision: string | null; assignedPermissionSemanticsVersion?: string }>
}) {
  type AssignmentResult = { userId: string; state: 'ACTIVE' | 'REMOVED'; assignmentRevision: string;
    assignedPermissionSemanticsVersion: string; assignedPermissions: CrossAuthorizationPermission[] }
  return unwrap(http.request<ApiEnvelope<AssignmentResult[]>>({
    ...currentRequestScope(), method: 'post', url: `/cross-auth/${authorizationId}/assign-users`, data: payload
  }))
}

export async function listCrossAuthorizationAssignments(authorizationId: string, page: number, pageSize: number) {
  type AssignmentPage = Omit<CrossAuthorizationPage, 'records'> & { records: CrossAuthorizationAssignment[] }
  const result = await unwrap(http.request<ApiEnvelope<AssignmentPage>>({
    ...currentRequestScope(), method: 'get', url: `/cross-auth/${authorizationId}/assignments`,
    params: { page, pageSize }
  }))
  if (!Array.isArray(result?.records) || typeof result.total !== 'string' || !/^(0|[1-9][0-9]*)$/.test(result.total) || result.page !== page
    || result.pageSize !== pageSize || result.records.some(row => !validCrossId(row.userId) || !validCrossId(row.assignmentRevision)
      || typeof row.assignedPermissionSemanticsVersion !== 'string' || !row.assignedPermissionSemanticsVersion
      || !Array.isArray(row.assignedPermissions) || row.assignedPermissions.some(item => !['QUERY', 'VOUCHER_REVIEW', 'AUDIT'].includes(item))
      || row.userDisplay !== null && typeof row.userDisplay !== 'string')) throw new Error('分配分页结果不可核')
  return result
}

export async function listCrossAuthorizationEligibleUsers(authorizationId: string, page: number, pageSize: number, keyword = '') {
  type EligiblePage = { records: CrossEligibleUser[]; total: string; page: number; pageSize: number }
  const result = await unwrap(http.request<ApiEnvelope<EligiblePage>>({
    ...currentRequestScope(), method: 'get', url: `/cross-auth/${authorizationId}/eligible-users`,
    params: { page, pageSize, keyword }
  }))
  if (!Array.isArray(result?.records) || typeof result.total !== 'string' || !/^(0|[1-9][0-9]*)$/.test(result.total) || result.page !== page
    || result.pageSize !== pageSize || result.records.some(row => !validCrossId(row.userId)
      || row.userDisplay !== null && typeof row.userDisplay !== 'string'
      || row.assignmentRevision === null && (row.assignmentState !== null || row.assignedPermissionSemanticsVersion !== null || row.assignedPermissions !== null)
      || row.assignmentRevision !== null && (!validCrossId(row.assignmentRevision)
        || !['ACTIVE', 'REMOVED'].includes(row.assignmentState ?? '') || typeof row.assignedPermissionSemanticsVersion !== 'string'
        || !Array.isArray(row.assignedPermissions) || row.assignedPermissions.some(item => !['QUERY', 'VOUCHER_REVIEW', 'AUDIT'].includes(item))))) {
    throw new Error('可选成员分页结果不可核')
  }
  return result
}

export function removeCrossAuthorizationUser(authorizationId: string, userId: string,
    expectedRevision: string, expectedAssignmentRevision: string) {
  type RemovalResult = { userId: string; state: 'ACTIVE' | 'REMOVED'; assignmentRevision: string }
  return unwrap(http.request<ApiEnvelope<RemovalResult>>({
    ...currentRequestScope(), method: 'delete', url: `/cross-auth/${authorizationId}/assignments/${userId}`,
    params: { expectedRevision, expectedAssignmentRevision }
  }))
}

export async function revokeCrossAuthorization(authorizationId: string, expectedRevision: string, reason: string | null) {
  type RevokedAuthorization = { authorizationId: string; status: 'REVOKED'; revision: string }
  const result = await unwrap(http.request<ApiEnvelope<RevokedAuthorization>>({
    ...currentRequestScope(), method: 'post', url: `/cross-auth/${authorizationId}/revoke`,
    data: { expectedRevision, reason }
  }))
  if (result?.authorizationId !== authorizationId || result.status !== 'REVOKED' || !validCrossId(result.revision)
    || BigInt(result.revision) !== BigInt(expectedRevision) + 1n) {
    throw new Error('跨企业授权撤销结果不可核')
  }
  return result
}

interface VersionedCrossSwitchResult {
  contextRef: string
  targetTenantId: string
  menuActions: string[]
  expiresAt: string
}

export interface CrossSwitchTarget {
  authorizationId: string | null
  targetTenantId: string
  targetName: string
  targetCode: string
  permissions: CrossAuthorizationPermission[]
}

export async function listCrossSwitchTargets(page: number, pageSize: number) {
  type SwitchTargetPage = { records: CrossSwitchTarget[]; total: string; page: number; pageSize: number }
  const result = await unwrap(http.request<ApiEnvelope<SwitchTargetPage>>({
    ...currentRequestScope(), method: 'get', url: '/cross-auth/switch-targets', params: { page, pageSize }
  }))
  if (!Array.isArray(result?.records) || typeof result.total !== 'string' || !/^(0|[1-9][0-9]*)$/.test(result.total)
    || result.page !== page || result.pageSize !== pageSize || result.records.some(row =>
      row.authorizationId !== null && !validCrossId(row.authorizationId) || !validCrossId(row.targetTenantId)
      || typeof row.targetName !== 'string' || typeof row.targetCode !== 'string' || !Array.isArray(row.permissions)
      || row.permissions.some(item => !['QUERY', 'VOUCHER_REVIEW', 'AUDIT'].includes(item)))) {
    throw new Error('切换目标分页结果不可核')
  }
  return result
}

export async function switchCrossAuthorizationTenant(authorizationId: string, targetTenantId: string,
    targetTenantCode: string, isStillOpen: () => boolean) {
  if (!validCrossId(authorizationId) || !validCrossId(targetTenantId) || !targetTenantCode) throw new Error('切换目标无效')
  const storage = window.localStorage
  const scope = currentRequestScope()
  const homeTenantCode = scope._tenantCode
  if (!scope._authInstance || !homeTenantCode || scope._crossSession !== null) throw new Error('本企业会话不可用')
  const permissions = storage.getItem('fms_permissions')
  const forceChangePassword = storage.getItem('fms_force_change_password')
  const request: SessionBoundRequest & AxiosRequestConfig = scope
  const result = await unwrap<VersionedCrossSwitchResult>(http.post('/cross-auth/switch', { authorizationId, targetTenantId }, request))
  const expiresAt = Date.parse(result?.expiresAt ?? '')
  if (result?.targetTenantId !== targetTenantId || typeof result.contextRef !== 'string' || !result.contextRef
    || !Array.isArray(result.menuActions) || result.menuActions.some(action => typeof action !== 'string')
    || !Number.isFinite(expiresAt)) {
    throw new Error('切换结果不可核')
  }
  const activate = () => {
    const remaining = expiresAt - Date.now()
    if (!isStillOpen() || !matchesRequestScope(scope) || !storage.getItem('fms_token')
      || permissions !== storage.getItem('fms_permissions')
      || forceChangePassword !== storage.getItem('fms_force_change_password') || remaining <= 0) {
      throw new axios.CanceledError('切换所用的会话或结果已失效')
    }
    const session: CrossTenantSwitchResult = { accessToken: result.contextRef, expiresInSeconds: Math.floor(remaining / 1000),
      activeTenantCode: targetTenantCode, permissions: result.menuActions }
    activateCrossTenantSession(storage, session, { authorizationId, homeTenantCode })
    return session
  }
  // 先让在途续签保存本企凭据，再锁内留存本企快照并切换当前视图。
  const locks = window.navigator.locks
  if (locks) return locks.request(SESSION_REFRESH_LOCK, activate)
  const renewal = sessionRefresh
  if (renewal && renewal.instance === scope._authInstance) await renewal.promise
  return activate()
}

export async function returnCrossAuthorizationHome() {
  const result = await unwrap(http.request<ApiEnvelope<VersionedCrossSwitchResult>>({
    ...currentRequestScope(), method: 'post', url: '/cross-auth/switch',
    data: { authorizationId: null, targetTenantId: null }
  }))
  if (!validCrossId(result?.targetTenantId)) throw new Error('返回本企业结果不可核')
  return result
}

export async function createUser(payload: {
  username: string
  realName: string
  phone: string
  email: string
  roleCodes: string[]
  loginPhone?: string
  loginEmail?: string
}) {
  type CreatedUser = UserRecord & { initialPassword: string }
  const created = await unwrap<CreatedUser>(http.request<ApiEnvelope<CreatedUser>>({
    ...currentRequestScope(), method: 'post', url: '/users', data: payload
  }))
  const { initialPassword, ...user } = created
  return { user, initialPassword }
}

export function updateUserStatus(userId: string, enabled: boolean, expectedMemberRevision: string) {
  type StatusResult = Pick<UserEditRecord, 'exportUserId' | 'enabled' | 'memberRevision'>
  return unwrap<StatusResult>(http.request<ApiEnvelope<StatusResult>>({
    ...currentRequestScope(), method: 'put', url: `/users/${userId}/status`, data: { enabled, expectedMemberRevision }
  }))
}

export function updateBatchUserStatus(members: { userId: string; expectedMemberRevision: string }[], enabled: boolean) {
  type BatchResult = { members: { userId: string; enabled: boolean; memberRevision: string }[]; changedCount: number }
  return unwrap<BatchResult>(http.request<ApiEnvelope<BatchResult>>({
    ...currentRequestScope(), method: 'put', url: '/users/batch-status', data: { members, enabled }
  }))
}

export function updateUser(
  userId: string,
  payload: { realName: string; phone: string | null; email: string | null; roleCodes: string[]; expectedMemberRevision: string }
) {
  return unwrap<UserEditRecord>(http.request<ApiEnvelope<UserEditRecord>>({
    ...currentRequestScope(), method: 'put', url: `/users/${encodeURIComponent(userId)}`, data: payload
  }))
}

export function deleteUser(userId: string, expectedMemberRevision: string) {
  return unwrap<void>(http.request<ApiEnvelope<void>>({
    ...currentRequestScope(), method: 'delete', url: `/users/${userId}`, params: { expectedMemberRevision }
  }))
}

export function resetUserPassword(userId: number | string, requestKey: string) {
  return unwrap<UserResetPasswordResult>(http.post(`/users/${userId}/reset-password`, { requestKey }))
}

export function listRoles() {
  return unwrap<RoleRecord[]>(http.request<ApiEnvelope<RoleRecord[]>>({
    ...currentRequestScope(), method: 'get', url: '/roles'
  }))
}

export function getRoleFieldPermissions(roleId: number) {
  return unwrap<RoleFieldPermission[]>(http.request<ApiEnvelope<RoleFieldPermission[]>>({
    ...currentRequestScope(), method: 'get', url: `/roles/${roleId}/field-permissions`
  }))
}

export function getRoleFieldPermissionCatalog() {
  return unwrap<RoleFieldPermission[]>(http.request<ApiEnvelope<RoleFieldPermission[]>>({
    ...currentRequestScope(), method: 'get', url: '/roles/field-permission-catalog'
  }))
}

export function getRoleActionCatalog() {
  return unwrap<RoleAction[]>(http.request<ApiEnvelope<RoleAction[]>>({
    ...currentRequestScope(), method: 'get', url: '/roles/action-catalog'
  }))
}

export function createRole(payload: {
  roleCode: string
  roleName: string
  remark?: string | null
  copyFromRoleCode?: string
  dataScope: string
  permissions: string[]
  fieldPermissions?: RoleFieldSetting[]
  expectedCopyRoleRevision?: string
  adjustCopy?: boolean
}) {
  return unwrap<RoleRecord>(http.request<ApiEnvelope<RoleRecord>>({
    ...currentRequestScope(), method: 'post', url: '/roles', data: payload
  }))
}

export function updateRole(
  roleId: number,
  payload: { roleName: string; remark?: string | null; expectedRoleRevision: string; dataScope?: string;
    permissions?: string[]; enabled?: boolean; fieldPermissions?: RoleFieldSetting[] }
) {
  return unwrap<RoleRecord>(http.request<ApiEnvelope<RoleRecord>>({
    ...currentRequestScope(), method: 'put', url: `/roles/${roleId}`, data: payload
  }))
}

export function deleteRole(roleId: number) {
  return unwrap<void>(http.request<ApiEnvelope<void>>({
    ...currentRequestScope(), method: 'delete', url: `/roles/${roleId}`
  }))
}

export function captureWecomConfigurationScope() {
  return currentRequestScope()
}

type WecomConfigurationScope = ReturnType<typeof captureWecomConfigurationScope>

export function isWecomConfigurationScopeCurrent(scope: WecomConfigurationScope) {
  return matchesRequestScope(scope)
}

async function requestWecomConfiguration<T>(
  scope: WecomConfigurationScope, method: 'get' | 'put' | 'post', url: string, data?: WecomConfigRequest
) {
  if (!matchesRequestScope(scope)) {
    throw new axios.CanceledError('企微配置请求所属会话已变化')
  }
  const result = await unwrap<T>(http.request({ ...scope, method, url, data }))
  if (!matchesRequestScope(scope)) {
    throw new axios.CanceledError('企微配置请求所属会话已变化')
  }
  return result
}

export function getWecomConfig(scope?: WecomConfigurationScope) {
  return scope
    ? requestWecomConfiguration<WecomConfig>(scope, 'get', '/wecom/config')
    : unwrap<WecomConfig>(http.get('/wecom/config'))
}

export function saveWecomConfig(payload: WecomConfigRequest, scope?: WecomConfigurationScope) {
  return scope
    ? requestWecomConfiguration<WecomConfig>(scope, 'put', '/wecom/config', payload)
    : unwrap<WecomConfig>(http.put('/wecom/config', payload))
}

export function testWecomConfig(payload: WecomConfigRequest, scope?: WecomConfigurationScope) {
  return scope
    ? requestWecomConfiguration<WecomConfigTestResult>(scope, 'post', '/wecom/config/test', payload)
    : unwrap<WecomConfigTestResult>(http.post('/wecom/config/test', payload))
}

export function syncWecomEmployees() {
  return unwrap<WecomSyncResult>(http.post('/wecom/sync-departments'))
}

export function listWecomEmployees() {
  return unwrap<WecomEmployee[]>(http.get('/wecom/employees'))
}

export function listAccountingSubjects(tenantCode: string, year: number, versionCode?: string) {
  return unwrap<AccountingSubjectTree>(http.request<ApiEnvelope<AccountingSubjectTree>>({
    ...currentRequestScope(), method: 'get', url: '/subjects', params: { tenantCode, year, versionCode }
  }))
}

export function createAccountingSubjectRoot(
  tenantCode: string,
  year: number,
  versionCode: string | undefined,
  payload: { subjectName: string; category: string; direction: string; remark?: string; enabled?: boolean }
) {
  return unwrap<AccountingSubject>(http.request<ApiEnvelope<AccountingSubject>>({
    ...currentRequestScope(), method: 'post', url: `/subjects/${encodeURIComponent(tenantCode)}/${year}`,
    data: payload, params: { versionCode }
  }))
}

export function createAccountingSubjectChild(
  tenantCode: string,
  year: number,
  versionCode: string | undefined,
  parentCode: string,
  payload: { subjectName: string; remark?: string; enabled?: boolean }
) {
  return unwrap<AccountingSubject>(http.request<ApiEnvelope<AccountingSubject>>({
    ...currentRequestScope(), method: 'post', url: `/subjects/${encodeURIComponent(tenantCode)}/${year}/${encodeURIComponent(parentCode)}/children`,
    data: payload, params: { versionCode }
  }))
}

export function updateAccountingSubject(
  tenantCode: string,
  year: number,
  versionCode: string | undefined,
  subjectCode: string,
  payload: {
    subjectName: string; remark?: string; changeReason?: string
    expectedContentRevision?: string; expectedSubjectId?: string
  }
) {
  return unwrap<AccountingSubject>(http.request<ApiEnvelope<AccountingSubject>>({
    ...currentRequestScope(), method: 'put', url: `/subjects/${encodeURIComponent(tenantCode)}/${year}/${encodeURIComponent(subjectCode)}`,
    data: payload, params: { versionCode }
  }))
}

export function checkAccountingSubjectReferences(tenantCode: string, year: number, subjectCode: string, versionCode?: string) {
  return unwrap<AccountingSubjectReferenceResult>(http.request<ApiEnvelope<AccountingSubjectReferenceResult>>({
    ...currentRequestScope(), method: 'get', url: `/subjects/${encodeURIComponent(tenantCode)}/${year}/${encodeURIComponent(subjectCode)}/references`,
    params: { versionCode }
  }))
}

export interface AccountingSubjectDeletePrecheck {
  canDelete: boolean
  reason: 'TARGET_CHANGED' | 'VERSION_READ_ONLY' | 'HAS_CHILDREN' | 'HAS_REFERENCES' | 'REFERENCE_UNKNOWN' | null
  message: string | null
}

export function precheckAccountingSubjectDeletion(
  tenantCode: string, year: number, subjectCode: string, versionCode: string, expectedSubjectId: string
) {
  return unwrap<AccountingSubjectDeletePrecheck>(http.request<ApiEnvelope<AccountingSubjectDeletePrecheck>>({
    ...currentRequestScope(),
    method: 'get',
    url: `/subjects/${encodeURIComponent(tenantCode)}/${year}/${encodeURIComponent(subjectCode)}/delete-precheck`,
    params: { versionCode, expectedSubjectId }
  }))
}

function requestSubjectVersion<T>(method: 'get' | 'post' | 'put' | 'delete', url: string, data?: unknown) {
  return unwrap<T>(http.request<ApiEnvelope<T>>({ ...currentRequestScope(), method, url, data }))
}

export function listAccountingSubjectVersions(tenantCode: string, year: number) {
  return requestSubjectVersion<AccountingSubjectVersion[]>('get', `/subjects/${encodeURIComponent(tenantCode)}/${year}/versions`)
}

async function requestSubjectCopySource(url: string, tenantCode: string, year: number, versionCode: string) {
  const rows = await unwrap(http.request<ApiEnvelope<AccountingSubjectVersion[]>>({
    ...currentRequestScope(), method: 'get', url,
    params: { copySourceVersionCode: versionCode }
  }))
  const source = Array.isArray(rows) && rows.length === 1 ? rows[0] : undefined
  if (!source || source.tenantCode !== tenantCode || source.year !== year || source.versionCode !== versionCode
    || typeof source.copySourceRevision !== 'string' || !/^[0-9a-f]{64}$/.test(source.copySourceRevision)) {
    throw new Error('来源科目版本不可核实')
  }
  return source
}

export function getAccountingSubjectCopySource(tenantCode: string, year: number, versionCode: string) {
  return requestSubjectCopySource(`/subjects/${encodeURIComponent(tenantCode)}/${year}/versions`, tenantCode, year, versionCode)
}

export function getSystemPresetSubjectCopySource(year: number, versionCode: string) {
  return requestSubjectCopySource(`/subjects/system-presets/${year}/versions`, 'SYSTEM', year, versionCode)
}

export function createAccountingSubjectVersion(tenantCode: string, year: number, payload: { versionCode: string; autoReuse: boolean }) {
  return requestSubjectVersion<AccountingSubjectVersion>('post', `/subjects/${encodeURIComponent(tenantCode)}/${year}/versions`, payload)
}

export function listSystemPresetSubjectVersions(year: number) {
  return requestSubjectVersion<AccountingSubjectVersion[]>('get', `/subjects/system-presets/${year}/versions`)
}

export interface AccountingSubjectFixedDefinition {
  year: number
  accountingStandard: 'enterprise' | 'small'
  versionCode: string
  initialDefinitionSha256: string
}

export function listFixedSystemPresetSubjectDefinitions(year: number) {
  return requestSubjectVersion<AccountingSubjectFixedDefinition[]>('get', `/subjects/system-presets/${year}/fixed-definitions`)
}

export function getSystemPresetSubjectTree(year: number, versionCode: string) {
  return requestSubjectVersion<AccountingSubjectTree>('get', `/subjects/system-presets/${year}/versions/${encodeURIComponent(versionCode)}`)
}

interface SystemPresetSubjectChange {
  expectedContentRevision: string
  changeReason: string
  subjectName?: string
  parentCode?: string
  category?: string
  direction?: string
  remark?: string
}

export function changeSystemPresetSubject(year: number, versionCode: string, action: 'create' | 'edit' | 'disable',
  subjectCode: string, change: SystemPresetSubjectChange) {
  const path = `/subjects/system-presets/${year}/versions/${encodeURIComponent(versionCode)}/subjects`
  if (action === 'create') return requestSubjectVersion<AccountingSubjectVersion>('post', path, change)
  const subject = `${path}/${encodeURIComponent(subjectCode)}`
  return requestSubjectVersion<AccountingSubjectVersion>('put', action === 'disable' ? `${subject}/disable` : subject, change)
}

export function copySystemPresetDraftVersion(year: number, sourceVersionCode: string,
  payload: { versionCode: string; autoReuse: boolean; expectedSourceRevision: string }) {
  return requestSubjectVersion<AccountingSubjectVersion>('post',
    `/subjects/system-presets/${year}/versions/${encodeURIComponent(sourceVersionCode)}/copy`, payload)
}

export function publishSystemPresetSubjectVersion(year: number, versionCode: string, initialDefinitionSha256?: string) {
  const payload = initialDefinitionSha256 === undefined ? undefined : { initialDefinitionSha256 }
  return requestSubjectVersion<AccountingSubjectVersion>('put', `/subjects/system-presets/${year}/versions/${encodeURIComponent(versionCode)}/publish`, payload)
}

export function cancelPublishSystemPresetSubjectVersion(year: number, versionCode: string) {
  return requestSubjectVersion<AccountingSubjectVersion>('put', `/subjects/system-presets/${year}/versions/${encodeURIComponent(versionCode)}/cancel-publish`)
}

export function copyAccountingSubjectVersion(
  tenantCode: string,
  year: number,
  sourceVersionCode: string,
  payload: { versionCode: string; autoReuse: boolean; expectedSourceRevision: string }
) {
  return requestSubjectVersion<AccountingSubjectVersion>('post',
    `/subjects/${encodeURIComponent(tenantCode)}/${year}/versions/${encodeURIComponent(sourceVersionCode)}/copy`, payload)
}

export function copySystemPresetSubjectVersion(
  tenantCode: string,
  year: number,
  presetVersionCode: string,
  payload: { versionCode: string; autoReuse: boolean; expectedSourceRevision: string }
) {
  return requestSubjectVersion<AccountingSubjectVersion>('post',
    `/subjects/${encodeURIComponent(tenantCode)}/${year}/versions/from-system-preset/${encodeURIComponent(presetVersionCode)}`, payload)
}

function subjectPresetSupplementPath(tenantCode: string, year: number, versionCode: string) {
  return `/subjects/${encodeURIComponent(tenantCode)}/${year}/versions/${encodeURIComponent(versionCode)}/preset-supplement`
}

export function previewAccountingSubjectPresetSupplement(
  tenantCode: string, year: number, versionCode: string, presetVersionCode: string
) {
  return unwrap<AccountingSubjectPresetSupplementPreview>(http.request<ApiEnvelope<AccountingSubjectPresetSupplementPreview>>({
    ...currentRequestScope(), method: 'get', url: subjectPresetSupplementPath(tenantCode, year, versionCode),
    params: { presetVersionCode }
  }))
}

export function applyAccountingSubjectPresetSupplement(
  tenantCode: string, year: number, versionCode: string, command: AccountingSubjectPresetSupplementCommand
) {
  return requestSubjectVersion<AccountingSubjectPresetSupplementResult>('post',
    subjectPresetSupplementPath(tenantCode, year, versionCode), command)
}

export function enableAccountingSubjectVersion(tenantCode: string, year: number, versionCode: string) {
  return requestSubjectVersion<AccountingSubjectVersion>('put',
    `/subjects/${encodeURIComponent(tenantCode)}/${year}/versions/${encodeURIComponent(versionCode)}/enable`)
}

export function precheckAccountingSubjectVersion(tenantCode: string, year: number, versionCode: string) {
  return requestSubjectVersion<AccountingSubjectEnablePrecheck>('get',
    `/subjects/${encodeURIComponent(tenantCode)}/${year}/versions/${encodeURIComponent(versionCode)}/enable-precheck`)
}

export function disableAccountingSubjectVersion(tenantCode: string, year: number, versionCode: string) {
  return requestSubjectVersion<AccountingSubjectVersion>('put',
    `/subjects/${encodeURIComponent(tenantCode)}/${year}/versions/${encodeURIComponent(versionCode)}/disable`)
}

export function archiveAccountingSubjectVersion(tenantCode: string, versionCode: string) {
  return requestSubjectVersion<{ versionCode: string; lifecycleStatus: 'ARCHIVED' }>('put',
    `/subjects/${encodeURIComponent(tenantCode)}/versions/${encodeURIComponent(versionCode)}/archive`)
}

export function updateAccountingSubjectVersion(
  tenantCode: string,
  year: number,
  versionCode: string,
  payload: { effectiveYears: string; autoReuse: boolean }
) {
  return requestSubjectVersion<AccountingSubjectVersion>('put',
    `/subjects/${encodeURIComponent(tenantCode)}/${year}/versions/${encodeURIComponent(versionCode)}`, payload)
}

export function deleteAccountingSubjectVersion(tenantCode: string, year: number, versionCode: string) {
  return requestSubjectVersion<void>('delete', `/subjects/${encodeURIComponent(tenantCode)}/${year}/versions/${encodeURIComponent(versionCode)}`)
}

export function listAccountingSubjectChanges(tenantCode: string, year: number, subjectCode?: string) {
  return unwrap<AccountingSubjectChangeRecord[]>(http.get(`/subjects/${tenantCode}/${year}/changes`, { params: { subjectCode } }))
}

export function deleteAccountingSubject(
  tenantCode: string, year: number, versionCode: string | undefined, subjectCode: string, expectedSubjectId?: string
) {
  return unwrap<void>(http.request<ApiEnvelope<void>>({
    ...currentRequestScope(),
    method: 'delete',
    url: `/subjects/${encodeURIComponent(tenantCode)}/${year}/${encodeURIComponent(subjectCode)}`,
    params: { versionCode, expectedSubjectId }
  }))
}

export function updateAccountingSubjectStatus(payload: {
  tenantCode: string
  year: number
  versionCode?: string
  subjectCodes: string[]
  enabled: boolean
  confirmedImpact: boolean
  changeReason?: string
}) {
  return unwrap<AccountingSubject[]>(http.request<ApiEnvelope<AccountingSubject[]>>({
    ...currentRequestScope(), method: 'put', url: '/subjects/batch-status', data: payload
  }))
}

export function downloadAccountingSubjectTemplate(format: 'csv' | 'excel') {
  return unwrap(http.request<ApiEnvelope<AccountingSubjectExportResult>>({
    ...currentRequestScope(), method: 'get', url: '/subjects/template', params: { format }
  }))
}

export function exportAccountingSubjects(payload: {
  tenantCode: string
  year: number
  versionCode?: string
  format: 'csv' | 'excel'
  subjectCodes?: string[]
  keyword?: string
  category?: string
  level?: string
  status?: string
  source?: string
  leaf?: string
  auxiliaryRule?: string
  showParents?: boolean
}) {
  return unwrap<AccountingSubjectExportResult>(http.request<ApiEnvelope<AccountingSubjectExportResult>>({
    ...currentRequestScope(), method: 'post', url: '/subjects/export', data: payload
  }))
}

export function importAccountingSubjectsCsv(payload: { tenantCode: string; year: number; versionCode?: string; requestKey: string; file: File }) {
  const formData = new FormData()
  formData.append('tenantCode', payload.tenantCode)
  formData.append('year', String(payload.year))
  if (payload.versionCode) {
    formData.append('versionCode', payload.versionCode)
  }
  formData.append('file', payload.file)
  formData.append('requestKey', payload.requestKey)
  return unwrap<AccountingSubjectImportResult>(http.request<ApiEnvelope<AccountingSubjectImportResult>>({
    ...currentRequestScope(), method: 'post', url: '/subjects/import', data: formData
  }))
}

export function getAccountingSubjectImportBatch(tenantCode: string, requestKey: string) {
  return unwrap<AccountingSubjectImportResult>(http.request<ApiEnvelope<AccountingSubjectImportResult>>({
    ...currentRequestScope(), method: 'get', url: '/subjects/import/batches', params: { tenantCode, requestKey }
  }))
}

export function initializeAuxiliaryTypes(tenantCode: string) {
  return unwrap<AuxiliaryType[]>(http.post('/aux-dim-types/initialize', { tenantCode }))
}

export function listAuxiliaryTypes(tenantCode: string) {
  return unwrap<AuxiliaryType[]>(http.get('/aux-dim-types', { params: { tenantCode } }))
}

export function getPlatformAuxiliaryTypePresets() {
  return unwrap<PlatformAuxiliaryTypePresets>(http.request<ApiEnvelope<PlatformAuxiliaryTypePresets>>({
    ...currentRequestScope(), method: 'get', url: '/aux-dim-types/system-presets'
  }))
}

export function setPlatformAuxiliaryTypeDefault(dimCode: string, expectedVersion: string, enabledByDefault: boolean) {
  return unwrap<PlatformAuxiliaryTypePresets>(http.request<ApiEnvelope<PlatformAuxiliaryTypePresets>>({
    ...currentRequestScope(), method: 'put', url: `/aux-dim-types/system-presets/${encodeURIComponent(dimCode)}`,
    data: { expectedVersion, enabledByDefault }
  }))
}

export function updateAuxiliaryType(
  dimCode: string,
  payload: { tenantCode: string; expectedState: string; displayName?: string; enabled?: boolean; groupEnabled?: boolean }
) {
  return unwrap<AuxiliaryType>(http.request<ApiEnvelope<AuxiliaryType>>({
    ...currentRequestScope(), method: 'put', url: `/aux-dim-types/${dimCode}`, data: payload
  }))
}

type AuxiliaryValueFilters = {
  nameKeyword?: string
  codeKeyword?: string
  status?: 'all' | 'enabled' | 'disabled'
  parentGroupId?: string
}

export function listAuxiliaryValues(tenantCode: string, dimCode: string, filters?: AuxiliaryValueFilters & {
  page?: number
  pageSize?: number
}) {
  return unwrap<AuxiliaryValueList>(http.request<ApiEnvelope<AuxiliaryValueList>>({
    ...currentRequestScope(), method: 'get', url: '/aux-dim-values', params: { tenantCode, dimCode, ...filters }
  }))
}

export function getAuxiliaryValue(tenantCode: string, dimCode: string, valueId: string) {
  return unwrap<AuxiliaryValue>(http.request<ApiEnvelope<AuxiliaryValue>>({
    ...currentRequestScope(), method: 'get', url: `/aux-dim-values/${encodeURIComponent(valueId)}`, params: { tenantCode, dimCode }
  }))
}

export type AuxiliaryValueUsageStatus = 'USED' | 'UNUSED' | 'UNKNOWN'

export function getAuxiliaryValueUsage(tenantCode: string, dimCode: string, valueId: string) {
  type Usage = { id: string; tenantCode: string; dimCode: string; status: AuxiliaryValueUsageStatus }
  return unwrap(http.request<ApiEnvelope<Usage>>({
    ...currentRequestScope(), method: 'get', url: `/aux-dim-values/${encodeURIComponent(valueId)}/usage`,
    params: { tenantCode, dimCode }
  }))
}

export function createAuxiliaryGroup(payload: {
  tenantCode: string
  dimCode: string
  groupName: string
  parentGroupId?: string | number | null
  operationId: string
}) {
  return unwrap<AuxiliaryGroupMutationResult>(http.request<ApiEnvelope<AuxiliaryGroupMutationResult>>({
    ...currentRequestScope(), method: 'post', url: '/aux-dim-groups', data: payload
  }))
}

type AuxiliaryGroupMutationResult = { operationId: string } & (
  { status: 'UNKNOWN' } | (Omit<AuxiliaryGroup, 'id' | 'parentGroupId'> & { id: string; parentGroupId: string | null })
)

export type AuxiliaryGroupAction = 'GROUP_CREATE' | 'GROUP_RENAME'

export function renameAuxiliaryGroup(groupId: string, payload: {
  tenantCode: string; dimCode: string; expectedGroupName: string; groupName: string; operationId: string
}) {
  return unwrap<AuxiliaryGroupMutationResult>(http.request<ApiEnvelope<AuxiliaryGroupMutationResult>>({
    ...currentRequestScope(), method: 'put', url: `/aux-dim-groups/${encodeURIComponent(groupId)}`, data: payload
  }))
}

export function getAuxiliaryGroupOperationResult(operationId: string, action: AuxiliaryGroupAction) {
  type Result = { operationId: string; status: 'COMMITTED' | 'NO_CHANGE' | 'UNKNOWN'; result?: { id: string } }
  return unwrap<Result>(http.request<ApiEnvelope<Result>>({
    ...currentRequestScope(), method: 'get', url: `/aux-operations/${encodeURIComponent(operationId)}`, params: { action }
  }))
}

export function createAuxiliaryValue(payload: {
  tenantCode: string
  dimCode: string
  valueCode?: string
  valueName: string
  parentGroupId?: string | null
  projectParentValueId?: string | null
  groupName?: string
  remark?: string
}) {
  return unwrap(http.request<ApiEnvelope<AuxiliaryValue>>({
    ...currentRequestScope(), method: 'post', url: '/aux-dim-values', data: payload
  }))
}

export function updateAuxiliaryValue(
  id: string,
  payload: {
    tenantCode: string
    valueName: string
    expectedValueName: string
    parentGroupId?: string | null
    projectParentValueId?: string | null
    groupName?: string
    remark?: string
  }
) {
  return unwrap(http.request<ApiEnvelope<AuxiliaryValue>>({
    ...currentRequestScope(), method: 'put', url: `/aux-dim-values/${encodeURIComponent(id)}`, data: payload
  }))
}

export function updateAuxiliaryValueStatus(payload: { tenantCode: string; ids: Array<string | number>; enabled: boolean }) {
  return unwrap<AuxiliaryValue[]>(http.request<ApiEnvelope<AuxiliaryValue[]>>({
    ...currentRequestScope(), method: 'put', url: '/aux-dim-values/batch-status', data: payload
  }))
}

export function checkAuxiliaryValueDeletion(tenantCode: string, id: string) {
  return unwrap<void>(http.request<ApiEnvelope<void>>({
    ...currentRequestScope(), method: 'get', url: `/aux-dim-values/${encodeURIComponent(id)}/deletion-check`, params: { tenantCode }
  }))
}

export function deleteAuxiliaryValue(tenantCode: string, id: string | number) {
  return unwrap<void>(http.request<ApiEnvelope<void>>({
    ...currentRequestScope(), method: 'delete', url: `/aux-dim-values/${encodeURIComponent(id)}`, params: { tenantCode }
  }))
}

export function downloadAuxiliaryValueTemplate(dimCode: string, format: 'csv' | 'excel', signal: AbortSignal) {
  return unwrap<AuxiliaryValueExportResult>(http.request<ApiEnvelope<AuxiliaryValueExportResult>>({
    ...currentRequestScope(), method: 'get', url: '/aux-dim-values/template', params: { dimCode, format }, signal
  }))
}

export function exportAuxiliaryValues(payload: AuxiliaryValueFilters & {
  tenantCode: string
  dimCode: string
  format: 'csv' | 'excel'
  selectedIds?: string[]
}, signal: AbortSignal) {
  return unwrap<AuxiliaryValueExportResult>(http.request<ApiEnvelope<AuxiliaryValueExportResult>>({
    ...currentRequestScope(), method: 'post', url: '/aux-dim-values/export', data: payload, signal
  }))
}

type AuxiliaryValueImportIdentity = { tenantCode: string; dimCode: string; operationId: string }

export function importAuxiliaryValues(payload: AuxiliaryValueImportIdentity & { file: File }) {
  const formData = new FormData()
  formData.append('tenantCode', payload.tenantCode)
  formData.append('dimCode', payload.dimCode)
  formData.append('operationId', payload.operationId)
  formData.append('file', payload.file)
  return unwrap<AuxiliaryValueImportResult>(http.request<ApiEnvelope<AuxiliaryValueImportResult>>({
    ...currentRequestScope(), method: 'post', url: '/aux-dim-values/import', data: formData
  }))
}

export function getAuxiliaryValueImportResult(params: AuxiliaryValueImportIdentity) {
  return unwrap<AuxiliaryValueImportResult>(http.request<ApiEnvelope<AuxiliaryValueImportResult>>({
    ...currentRequestScope(), method: 'get', url: '/aux-dim-values/import-result', params
  }))
}

export function listAuxiliaryRuleTemplates(tenantCode: string) {
  return unwrap<AuxiliaryRuleTemplate[]>(http.request<ApiEnvelope<AuxiliaryRuleTemplate[]>>({
    ...currentRequestScope(), method: 'get', url: '/aux-rules/templates', params: { tenantCode }
  }))
}

export function listPlatformAuxiliaryRuleTemplates() {
  return unwrap<AuxiliaryRuleTemplate[]>(http.request<ApiEnvelope<AuxiliaryRuleTemplate[]>>({
    ...currentRequestScope(), method: 'get', url: '/aux-rules/system-presets'
  }))
}

export function getPlatformAuxiliaryRuleTemplateVersion(templateId: string, versionNo: string) {
  return unwrap<PlatformAuxiliaryRuleTemplateVersion>(http.request<ApiEnvelope<PlatformAuxiliaryRuleTemplateVersion>>({
    ...currentRequestScope(), method: 'get',
    url: `/aux-rules/system-presets/${encodeURIComponent(templateId)}/versions/${encodeURIComponent(versionNo)}`
  }))
}

export function createPlatformAuxiliaryRuleTemplate(draft: PlatformAuxiliaryRuleTemplateDraft) {
  return unwrap<AuxiliaryRuleTemplate>(http.request<ApiEnvelope<AuxiliaryRuleTemplate>>({
    ...currentRequestScope(), method: 'post', url: '/aux-rules/system-presets', data: draft
  }))
}

export function updatePlatformAuxiliaryRuleTemplate(templateId: string,
  patch: Partial<PlatformAuxiliaryRuleTemplateDraft> & { expectedRevision: string }) {
  return unwrap<AuxiliaryRuleTemplate>(http.request<ApiEnvelope<AuxiliaryRuleTemplate>>({
    ...currentRequestScope(), method: 'put', url: `/aux-rules/system-presets/${encodeURIComponent(templateId)}`, data: patch
  }))
}

export interface AuxiliaryRuleListFilters {
  subjectScope?: string
  dimCode?: string
  required?: '必填' | '选填'
  business?: string
  status?: '草稿' | '待校验' | '启用' | '停用'
  keyword?: string
}

export function listAuxiliaryRules(tenantCode: string, year?: number, versionCode?: string,
  filters?: AuxiliaryRuleListFilters) {
  return unwrap<AuxiliaryRule[]>(http.request<ApiEnvelope<AuxiliaryRule[]>>({
    ...currentRequestScope(), method: 'get', url: '/aux-rules', params: { ...filters, tenantCode, year, versionCode }
  }))
}

export function getAuxiliaryRule(tenantCode: string, ruleId: string) {
  return unwrap<AuxiliaryRule>(http.request<ApiEnvelope<AuxiliaryRule>>({
    ...currentRequestScope(), method: 'get', url: `/aux-rules/${encodeURIComponent(ruleId)}`, params: { tenantCode }
  }))
}

export function previewAuxiliaryRuleTemplates(selection: AuxiliaryRuleTemplateSelection) {
  type Result = { items: AuxiliaryRuleTemplatePreviewItem[] }
  return unwrap<Result>(http.request<ApiEnvelope<Result>>({
    ...currentRequestScope(), method: 'post', url: '/aux-rules/apply-template', data: { ...selection, mode: 'PREVIEW' }
  }))
}

export function applyAuxiliaryRuleTemplates(selection: AuxiliaryRuleTemplateSelection & { operationId: string }) {
  return unwrap<AuxiliaryRuleTemplateApplyOutcome>(http.request<ApiEnvelope<AuxiliaryRuleTemplateApplyOutcome>>({
    ...currentRequestScope(), method: 'post', url: '/aux-rules/apply-template', data: { ...selection, mode: 'APPLY' }
  }))
}

export function getAuxiliaryRuleTemplateApplyResult(operationId: string) {
  return unwrap<AuxiliaryRuleTemplateApplyOutcome>(http.request<ApiEnvelope<AuxiliaryRuleTemplateApplyOutcome>>({
    ...currentRequestScope(), method: 'get', url: `/aux-operations/${encodeURIComponent(operationId)}`,
    params: { action: 'RULE_TEMPLATE_APPLY' }
  }))
}

export function validateAuxiliaryRuleImpact(tenantCode: string, ruleId: string) {
  return unwrap<AuxiliaryRuleImpact>(http.request<ApiEnvelope<AuxiliaryRuleImpact>>({
    ...currentRequestScope(), method: 'get', url: `/aux-rules/${encodeURIComponent(ruleId)}/impact`, params: { tenantCode }
  }))
}

export function listAuxiliarySupplementCandidates(ruleId: string, params: {
  tenantCode: string
  ownerType: AuxiliarySupplementOwner
  year: number
}) {
  return unwrap<AuxiliarySupplementCandidates>(http.request<ApiEnvelope<AuxiliarySupplementCandidates>>({
    ...currentRequestScope(), method: 'get', url: `/aux-rules/${encodeURIComponent(ruleId)}/supplements/candidates`, params
  }))
}

export function getAuxiliarySupplementEditor(ruleId: string, params: { tenantCode: string } & SupplementIdentity) {
  return unwrap<AuxiliarySupplementEditorState>(http.request<ApiEnvelope<AuxiliarySupplementEditorState>>({
    ...currentRequestScope(), method: 'get', url: `/aux-rules/${encodeURIComponent(ruleId)}/supplements/editor`, params
  }))
}

export function submitAuxiliarySupplement(ruleId: string, data: AuxiliarySupplementSubmission) {
  return unwrap<AuxiliarySupplementResult>(http.request<ApiEnvelope<AuxiliarySupplementResult>>({
    ...currentRequestScope(), method: 'post', url: `/aux-rules/${encodeURIComponent(ruleId)}/supplements`, data
  }))
}

export function exportAuxiliarySupplementFile(ruleId: string, data: {
  tenantCode: string; ownerType: AuxiliarySupplementOwner; format: 'xlsx' | 'csv'; rows: string[][]
}) {
  type Download = { fileName: string; contentType: string; content: string }
  return unwrap<Download>(http.request<ApiEnvelope<Download>>({
    ...currentRequestScope(), method: 'post', url: `/aux-rules/${encodeURIComponent(ruleId)}/supplements/file/export`, data
  }))
}

export function previewAuxiliarySupplementFile(ruleId: string, tenantCode: string, ownerType: AuxiliarySupplementOwner, file: File) {
  const data = new FormData()
  data.append('tenantCode', tenantCode)
  data.append('ownerType', ownerType)
  data.append('file', file)
  return unwrap<AuxiliarySupplementFilePreview>(http.request<ApiEnvelope<AuxiliarySupplementFilePreview>>({
    ...currentRequestScope(), method: 'post', url: `/aux-rules/${encodeURIComponent(ruleId)}/supplements/file/preview`, data
  }))
}

export type AuxiliaryRuleOperationAction = 'RULE_CREATE' | 'RULE_EDIT' | 'RULE_COPY' | 'RULE_STATUS' | 'RULE_DELETE' | 'RULE_TEMPLATE_APPLY'

export interface AuxiliaryRuleOperationInput {
  operationId: string
  expectedState: string
  reason?: string
}

export interface AuxiliaryRuleDraftInput {
  operationId: string
  subjectVersionId: string
  name: string
  scopeKind: NonNullable<AuxiliaryRule['ruleDefinition']>['scopeKind']
  scopeRefs: string[]
  dimensions: NonNullable<AuxiliaryRule['ruleDefinition']>['dimensions']
  businesses: string[]
  changeReason?: string
}

export interface AuxiliaryRuleStatusInput extends AuxiliaryRuleOperationInput {
  enabled: boolean
  confirmedImpact?: boolean
}

export interface AuxiliaryRuleBatchStatusInput extends Omit<AuxiliaryRuleStatusInput, 'expectedState'> {
  items: { ruleId: string; expectedState: string }[]
}

export interface AuxiliaryRuleBatchStatusResult {
  inputCount: number
  successCount: number
  failedCount: number
  unknownCount: number
  items: { rowNumber: number; id: string; changed: boolean; status: string; expectedState: string }[]
}

export interface AuxiliaryRuleCopyInput {
  operationId: string
  targetYear: number
  targetSubjectVersionId: string
  items: { sourceRuleId: string; sourceState: string; targetName: string }[]
}

export interface AuxiliaryRuleCopyResult extends Omit<AuxiliaryRuleBatchStatusResult, 'items'> {
  items: (AuxiliaryRuleBatchStatusResult['items'][number] & { sourceRuleId: string })[]
}

interface AuxiliaryRuleSingleResult { id: string; changed?: boolean; status?: string; expectedState?: string }

export interface AuxiliaryRuleOperationOutcome<Result = AuxiliaryRuleSingleResult> {
  operationId: string
  status: 'COMMITTED' | 'NO_CHANGE' | 'UNKNOWN'
  result?: Result
}

export function createAuxiliaryRule(data: AuxiliaryRuleDraftInput) {
  return unwrap<AuxiliaryRuleOperationOutcome>(http.request<ApiEnvelope<AuxiliaryRuleOperationOutcome>>({
    ...currentRequestScope(), method: 'post', url: '/aux-rules', data
  }))
}

export function editAuxiliaryRule(ruleId: string, data: AuxiliaryRuleDraftInput & { expectedState: string }) {
  return unwrap<AuxiliaryRuleOperationOutcome>(http.request<ApiEnvelope<AuxiliaryRuleOperationOutcome>>({
    ...currentRequestScope(), method: 'put', url: `/aux-rules/${encodeURIComponent(ruleId)}`, data
  }))
}

export function copyAuxiliaryRules(data: AuxiliaryRuleCopyInput) {
  type Outcome = AuxiliaryRuleOperationOutcome<AuxiliaryRuleCopyResult>
  return unwrap<Outcome>(http.request<ApiEnvelope<Outcome>>({
    ...currentRequestScope(), method: 'post', url: '/aux-rules/copy', data
  }))
}

export function updateAuxiliaryRuleStatus(ruleId: string, data: AuxiliaryRuleStatusInput) {
  return unwrap<AuxiliaryRuleOperationOutcome>(http.request<ApiEnvelope<AuxiliaryRuleOperationOutcome>>({
    ...currentRequestScope(), method: 'put', url: `/aux-rules/${encodeURIComponent(ruleId)}/status`, data
  }))
}

export function updateAuxiliaryRuleBatchStatus(data: AuxiliaryRuleBatchStatusInput) {
  type Outcome = AuxiliaryRuleOperationOutcome<AuxiliaryRuleBatchStatusResult>
  return unwrap<Outcome>(http.request<ApiEnvelope<Outcome>>({
    ...currentRequestScope(), method: 'put', url: '/aux-rules/batch-status', data
  }))
}

export async function deleteAuxiliaryRule(tenantCode: string, ruleId: string, data: AuxiliaryRuleOperationInput) {
  const response = await http.request<ApiEnvelope<AuxiliaryRuleOperationOutcome | null>>({
    ...currentRequestScope(), method: 'delete', url: `/aux-rules/${encodeURIComponent(ruleId)}`, params: { tenantCode }, data
  })
  if (String(response.data?.code) !== '0') throw new Error(response.data?.message || '删除辅助规则结果待确认')
  return response.data.data
}

export function getAuxiliaryRuleOperationResult<Result = AuxiliaryRuleSingleResult>(operationId: string, action: AuxiliaryRuleOperationAction) {
  return unwrap<AuxiliaryRuleOperationOutcome<Result>>(http.request<ApiEnvelope<AuxiliaryRuleOperationOutcome<Result>>>({
    ...currentRequestScope(), method: 'get', url: `/aux-operations/${encodeURIComponent(operationId)}`, params: { action }
  }))
}

export function listInitialBalances(payload: {
  tenantCode: string
  year: number
  category?: string
  keyword?: string
  auxiliaryStatus?: string
}) {
  return unwrap<InitialBalanceList>(http.request({
    ...currentRequestScope(), method: 'get', url: '/initial-balances', params: payload
  }))
}

export function listMigrationSupplements(params: {
  purpose?: MigrationSupplementPurpose
  cursor?: string
} = {}, signal?: AbortSignal) {
  return unwrap<MigrationSupplementPage>(http.request({
    ...currentRequestScope(), method: 'get', url: '/initial-balances/migration-supplements', params, signal
  }))
}

export function saveMigrationSupplement(data: MigrationSupplementSaveRequest) {
  return unwrap<MigrationSupplementOperationResult>(http.request({
    ...currentRequestScope(), method: 'put', url: '/initial-balances/migration-supplements', data
  }))
}

export function getMigrationSupplementOperation(operationId: string) {
  return unwrap<MigrationSupplementOperationResult>(http.request({
    ...currentRequestScope(), method: 'get', url: `/initial-balances/migration-supplements/operations/${encodeURIComponent(operationId)}`
  }))
}

export function saveInitialBalance(
  subjectCode: string,
  payload: {
    tenantCode: string
    year: number
    amount?: string
    debitAmount?: string | number
    creditAmount?: string | number
    initialDate?: string
    remark?: string
    details?: InitialBalanceDetail[]
    combinations?: InitialBalanceCombinationInput[]
  }
) {
  return unwrap<InitialBalanceRow>(http.request({
    ...currentRequestScope(), method: 'put', url: `/initial-balances/${encodeURIComponent(subjectCode)}`, data: payload
  }))
}

export function deleteInitialBalance(tenantCode: string, year: number, subjectCode: string) {
  return unwrap<void>(http.delete(`/initial-balances/${subjectCode}`, { params: { tenantCode, year } }))
}

export function downloadInitialBalanceTemplate(format: 'csv' | 'excel') {
  return unwrap<InitialBalanceFileResult>(http.get('/initial-balances/template', { params: { format } }))
}

export function importInitialBalances(payload: { tenantCode: string; year: number; file: File }) {
  const formData = new FormData()
  formData.append('tenantCode', payload.tenantCode)
  formData.append('year', String(payload.year))
  formData.append('file', payload.file)
  return unwrap<InitialBalanceImportResult>(http.post('/initial-balances/import', formData))
}

export function pasteInitialBalancesCsv(payload: { tenantCode: string; year: number; content: string }) {
  return unwrap<InitialBalanceImportResult>(http.post('/initial-balances/paste-csv', payload))
}

export function exportInitialBalances(payload: {
  tenantCode: string
  year: number
  format: 'csv' | 'excel'
  category?: string
  keyword?: string
  auxiliaryStatus?: string
}) {
  return unwrap<InitialBalanceFileResult>(http.post('/initial-balances/export', payload))
}

export function trialInitialBalances(tenantCode: string, year: number) {
  return unwrap<InitialBalanceTrialResult>(http.get('/initial-balances/trial', { params: { tenantCode, year } }))
}

export function sealInitialBalances(payload: { tenantCode: string; year: number }) {
  return unwrap<InitialBalanceSealStatus>(http.post('/initial-balances/seal', payload))
}

export function unsealInitialBalances(payload: { tenantCode: string; year: number }) {
  return unwrap<InitialBalanceSealStatus>(http.post('/initial-balances/unseal', payload))
}

export function clearInitialBalances(payload: { tenantCode: string; year: number }) {
  return unwrap<void>(http.post('/initial-balances/clear', payload))
}

export function listAccountingPeriods(payload: { tenantCode: string; year: number; status?: string }) {
  return unwrap(http.request<ApiEnvelope<AccountingPeriodList>>({
    ...currentRequestScope(), method: 'get', url: '/periods', params: payload
  }))
}

export function listLedgerPeriods(ledgerType: LedgerType, tenantCode: string, year: number) {
  return unwrap<{ businessYear: string; periods: LedgerFilterPeriod[] }>(http.get(`/ledger/${ledgerType}/filter-options`, {
    params: { tenantCode, businessYear: String(year).padStart(4, '0'), option: 'PERIODS' }
  }))
}

export function listLedgerSubjects(ledgerType: LedgerType, tenantCode: string, year: number) {
  return unwrap<{ businessYear: string; subjects: LedgerFilterSubject[] }>(http.get(`/ledger/${ledgerType}/filter-options`, {
    params: { tenantCode, businessYear: String(year).padStart(4, '0'), option: 'SUBJECTS' }
  }))
}

export function listLedgerDimensions(ledgerType: LedgerType, tenantCode: string, year: number) {
  return unwrap<{ businessYear: string; dimensions: LedgerFilterDimension[] }>(http.get(`/ledger/${ledgerType}/filter-options`, {
    params: { tenantCode, businessYear: String(year).padStart(4, '0'), option: 'DIMENSIONS' }
  }))
}

export function listLedgerDimensionValues(ledgerType: LedgerType, tenantCode: string, year: number, dimensionCode: string) {
  return unwrap<{ businessYear: string; values: LedgerFilterValue[] }>(http.get(`/ledger/${ledgerType}/filter-options`, {
    params: { tenantCode, businessYear: String(year).padStart(4, '0'), option: 'VALUES', dimensionCode }
  }))
}

export function listLedgerDimensionGroups(ledgerType: LedgerType, tenantCode: string, year: number, dimensionCode: string) {
  return unwrap<{ businessYear: string; groups: LedgerFilterGroup[] }>(http.get(`/ledger/${ledgerType}/filter-options`, {
    params: { tenantCode, businessYear: String(year).padStart(4, '0'), option: 'GROUPS', dimensionCode }
  }))
}

export function createAccountingPeriod(payload: {
  tenantCode: string
  year: number
  month: number
  periodName: string
  startDate: string
  endDate: string
}) {
  return unwrap(http.request<ApiEnvelope<AccountingPeriod>>({
    ...currentRequestScope(), method: 'post', url: '/periods', data: payload
  }))
}

export function updateAccountingPeriod(
  id: string,
  payload: { tenantCode: string; periodName: string; startDate: string; endDate: string }
) {
  return unwrap(http.request<ApiEnvelope<AccountingPeriod>>({
    ...currentRequestScope(), method: 'put', url: `/periods/${encodeURIComponent(id)}`, data: payload
  }))
}

export function deleteAccountingPeriod(id: string, tenantCode: string) {
  return unwrap<void>(http.delete(`/periods/${id}`, { params: { tenantCode } }))
}

export function getEnabledAccountingPeriod(tenantCode: string, year: number) {
  return unwrap(http.request<ApiEnvelope<EnabledAccountingPeriod>>({
    ...currentRequestScope(), method: 'get', url: '/periods/enabled-period', params: { tenantCode, year }
  }))
}

export function updateEnabledAccountingPeriod(payload: { tenantCode: string; year: number; month: number }) {
  return unwrap(http.request<ApiEnvelope<EnabledAccountingPeriod>>({
    ...currentRequestScope(), method: 'put', url: '/periods/enabled-period', data: payload
  }))
}

export function closingCheckAccountingPeriod(id: string) {
  return unwrap<ClosingCheckResult>(http.post(`/periods/${id}/closing-check`)).then((result) => ({
    ...result,
    checkItems: result.checkItems || [],
    blockingItems: result.blockingItems || [],
    warningItems: result.warningItems || result.reminders || []
  }))
}

export function closeAccountingPeriod(id: string) {
  return unwrap<AccountingPeriod>(http.post(`/periods/${id}/close`))
}

export function accountCloseAccountingPeriod(id: string) {
  return unwrap<AccountingPeriod>(http.post(`/periods/${id}/account-close`))
}

export function cancelAccountCloseAccountingPeriod(id: string) {
  return unwrap<AccountingPeriod>(http.post(`/periods/${id}/cancel-account-close`))
}

export function reverseCloseAccountingPeriod(id: string) {
  return unwrap<AccountingPeriod>(http.post(`/periods/${id}/reverse-close`))
}

export function simulateCarryForward(id: string) {
  return unwrap<CarryForwardResult>(http.post(`/periods/${id}/simulate-carry-forward`))
}

export function executeCarryForward(id: string) {
  return unwrap<CarryForwardResult>(http.post(`/periods/${id}/carry-forward`))
}

export function cancelCarryForward(id: string) {
  return unwrap<AccountingPeriod>(http.post(`/periods/${id}/cancel-carry-forward`))
}

export function listCarryForwardRules(tenantCode: string) {
  return unwrap<CarryForwardRule[]>(http.get('/carry-forward-rules', { params: { tenantCode } }))
}

export function listCarryForwardPresets() {
  return unwrap<CarryForwardPreset[]>(http.request({
    ...currentRequestScope(), method: 'get', url: '/carry-forward-rules/system-presets'
  }))
}

export function adoptCarryForwardPreset(payload: CarryForwardPresetAdoption) {
  return unwrap<CarryForwardPresetAdoptionResult>(http.request({
    ...currentRequestScope(), method: 'post', url: '/carry-forward-rules/system-presets/adopt', data: payload
  }))
}

export function createCarryForwardRule(payload: CarryForwardRulePayload) {
  return unwrap<CarryForwardRule>(http.post('/carry-forward-rules', payload))
}

export function updateCarryForwardRule(ruleCode: string, payload: CarryForwardRulePayload) {
  return unwrap<CarryForwardRule>(http.put(`/carry-forward-rules/${ruleCode}`, payload))
}

export function updateCarryForwardRuleStatus(tenantCode: string, ruleCode: string, enabled: boolean) {
  return unwrap<CarryForwardRule>(http.put(`/carry-forward-rules/${ruleCode}/status`, { tenantCode, enabled }))
}

export function deleteCarryForwardRule(tenantCode: string, ruleCode: string) {
  return unwrap<void>(http.delete(`/carry-forward-rules/${ruleCode}`, { params: { tenantCode } }))
}

export function listVouchers(payload: { tenantCode: string; year: number; month?: number }) {
  return unwrap<VoucherRecord[]>(http.get('/vouchers', { params: payload }))
}

export interface VoucherPage {
  records: VoucherRecord[]
  total: number
  page: number
  pageSize: number
  statusTotals: Partial<Record<VoucherRecord['status'], number>>
  sources: string[]
  types: string[]
}

export function pageVouchers(payload: {
  tenantCode: string; year: number; month?: number; page: number; pageSize: number
  type?: string; typeCode?: string; statuses?: string; fromDate?: string; toDate?: string
  summary?: string; subject?: string; source?: string; keyword?: string
  sort?: 'voucherDate' | 'postedAt' | 'businessNo'
}) {
  return unwrap(http.request<ApiEnvelope<VoucherPage>>({
    ...currentRequestScope(), method: 'get', url: '/vouchers', params: payload
  }))
}

interface VoucherNumberReference {
  voucherId: string
  businessNo: string | null
  formalNo: string | null
}

export interface VoucherNumberCheck {
  missing: Array<{ first: number; last: number }>
  duplicates: Array<{ sequence: number; vouchers: VoucherNumberReference[] }>
  unknown: VoucherNumberReference[]
  duplicateFormalNumbers?: Array<{ formalNo: string; vouchers: VoucherNumberReference[] }>
}

export function checkVoucherNumbers(params: { tenantCode: string; year: number; month: number; typeCode: string }) {
  return unwrap<VoucherNumberCheck>(http.request<ApiEnvelope<VoucherNumberCheck>>({
    ...currentRequestScope(), method: 'get', url: '/vouchers/number-check', params
  }))
}

/** 深链按无损十进制ID走原凭证详情及字段权限投影。 */
export function getVoucherDetail(voucherId: string) {
  return unwrap<VoucherRecord>(http.request<ApiEnvelope<VoucherRecord>>({
    ...currentRequestScope(), method: 'get', url: `/vouchers/${encodeURIComponent(voucherId)}`
  }))
}

export interface VoucherAttachment {
  attachmentId: string
  fileName: string
  contentType: string
  fileSize: number
  createdAt: string
}

interface VoucherAttachmentCommand {
  expectedDraftRevision: string
  operationId: string
}

interface VoucherAttachmentResult {
  attachmentId: string
  draftRevision: string
}

function voucherAttachmentPath(voucherId: string) {
  return `/vouchers/${encodeURIComponent(voucherId)}/attachments`
}

export function listVoucherAttachments(voucherId: string, signal: AbortSignal) {
  return unwrap<VoucherAttachment[]>(http.request<ApiEnvelope<VoucherAttachment[]>>({
    ...currentRequestScope(), method: 'get', url: voucherAttachmentPath(voucherId), signal
  }))
}

export function uploadVoucherAttachment(voucherId: string, file: File, command: VoucherAttachmentCommand) {
  const data = new FormData()
  data.append('file', file)
  data.append('expectedDraftRevision', command.expectedDraftRevision)
  data.append('operationId', command.operationId)
  return unwrap<VoucherAttachmentResult>(http.request<ApiEnvelope<VoucherAttachmentResult>>({
    ...currentRequestScope(), method: 'post', url: voucherAttachmentPath(voucherId), data
  }))
}

export function unlinkVoucherAttachment(voucherId: string, attachmentId: string, data: VoucherAttachmentCommand & { reason: string }) {
  return unwrap<VoucherAttachmentResult>(http.request<ApiEnvelope<VoucherAttachmentResult>>({
    ...currentRequestScope(), method: 'delete', url: `${voucherAttachmentPath(voucherId)}/${encodeURIComponent(attachmentId)}`, data
  }))
}

export function downloadVoucherAttachment(voucherId: string, attachment: VoucherAttachment, signal: AbortSignal) {
  const url = `${voucherAttachmentPath(voucherId)}/${encodeURIComponent(attachment.attachmentId)}/file`
  return downloadPrivateFile(url, attachment.contentType.toLowerCase(), signal, '凭证附件文件响应无效',
    attachment.fileName, attachment.fileSize)
}

type VoucherMutationResult = Pick<VoucherRecord, 'voucherId' | 'status'> & Partial<VoucherRecord>
type VoucherDraftSaveResult = VoucherMutationResult & { draftRevision: string }

export function createVoucher(payload: VoucherCreatePayload) {
  return unwrap<VoucherDraftSaveResult>(http.request<ApiEnvelope<VoucherDraftSaveResult>>({
    ...currentRequestScope(), method: 'post', url: '/vouchers', data: payload
  }))
}

export function updateVoucher(voucherId: string, payload: VoucherCreatePayload & { expectedDraftRevision: string }) {
  return unwrap<VoucherDraftSaveResult>(http.request<ApiEnvelope<VoucherDraftSaveResult>>({
    ...currentRequestScope(), method: 'put', url: `/vouchers/${encodeURIComponent(voucherId)}`, data: payload
  }))
}

export function submitVoucher(voucherId: string | number) {
  return unwrap<VoucherMutationResult>(http.request({ ...currentRequestScope(), method: 'put',
    url: `/vouchers/${encodeURIComponent(voucherId)}/submit` }))
}

export function reviewVoucher(voucherId: string | number, expectedVersion?: number) {
  return unwrap<VoucherMutationResult>(http.put(`/vouchers/${voucherId}/review`, undefined, { params: { expectedVersion } }))
}

export function returnVoucher(voucherId: string | number, expectedVersion: number, reason: string) {
  return unwrap<VoucherMutationResult>(http.put(`/vouchers/${voucherId}/return`, { reason }, { params: { expectedVersion } }))
}

export function cancelVoucherReview(voucherId: string | number, expectedVersion: number) {
  return unwrap<VoucherMutationResult>(http.put(`/vouchers/${voucherId}/return-to-draft`, undefined, { params: { expectedVersion } }))
}

export function postVoucher(voucherId: string | number) {
  return unwrap<VoucherMutationResult>(http.put(`/vouchers/${voucherId}/post`))
}

export function voidVoucher(voucherId: string | number) {
  return unwrap<VoucherMutationResult>(http.request<ApiEnvelope<VoucherMutationResult>>({
    ...currentRequestScope(), method: 'put', url: `/vouchers/${voucherId}/void`
  }))
}

export function restoreVoucher(voucherId: string | number) {
  return unwrap<VoucherMutationResult>(http.request<ApiEnvelope<VoucherMutationResult>>({
    ...currentRequestScope(), method: 'put', url: `/vouchers/${voucherId}/restore`
  }))
}

export interface VoucherDeletePrecheck {
  voucherId: string
  businessNo: string | null
  status: VoucherRecord['status']
  canDelete: boolean
  coverage: 'COMPLETE' | 'UNKNOWN'
  references: { moduleCode: string; objectType: string; count: number | null; status: string; blocking: boolean }[]
  impact: { category: string; disposition: string; count: number | null }[]
  blockers: { category: string; message: string }[]
  expectedImpact: string | null
}

export function precheckVoucherDeletion(voucherId: string) {
  return unwrap<VoucherDeletePrecheck>(http.request<ApiEnvelope<VoucherDeletePrecheck>>({
    ...currentRequestScope(),
    method: 'get',
    url: `/vouchers/${encodeURIComponent(voucherId)}/delete-precheck`
  }))
}

export function permanentlyDeleteVoucher(voucherId: string, expectedImpact: string) {
  return unwrap<void>(http.request<ApiEnvelope<void>>({
    ...currentRequestScope(),
    method: 'delete',
    url: `/vouchers/${encodeURIComponent(voucherId)}/force`,
    params: { confirmed: true, expectedImpact }
  }))
}

export function redReversalVoucher(voucherId: string | number) {
  return unwrap<VoucherMutationResult>(http.post(`/vouchers/${voucherId}/red-reversal`))
}

export function downloadVoucherTemplate(format: 'csv' | 'excel') {
  return unwrap<VoucherFileResult>(http.get('/vouchers/template', { params: { format } }))
}

type VoucherImportCommand = { tenantCode: string; year: number; month: number; requestKey: string }
const voucherImportTemplateVersion = 'VOUCHER_IMPORT_V1'

export function importVouchers(payload: VoucherImportCommand & { file: File }, signal: AbortSignal) {
  const formData = new FormData()
  formData.append('tenantCode', payload.tenantCode)
  formData.append('year', String(payload.year))
  formData.append('month', String(payload.month))
  formData.append('requestKey', payload.requestKey)
  formData.append('templateVersion', voucherImportTemplateVersion)
  formData.append('file', payload.file)
  return unwrap<VoucherImportResult>(http.request<ApiEnvelope<VoucherImportResult>>({
    ...currentRequestScope(), method: 'post', url: '/vouchers/imports', data: formData, signal
  }))
}

export function pasteVouchersCsv(payload: VoucherImportCommand & { content: string }, signal: AbortSignal) {
  return unwrap<VoucherImportResult>(http.request<ApiEnvelope<VoucherImportResult>>({
    ...currentRequestScope(), method: 'post', url: '/vouchers/paste-csv', signal,
    data: { ...payload, templateVersion: voucherImportTemplateVersion }
  }))
}

export function getVoucherImport(tenantCode: string, batchId: string, signal: AbortSignal) {
  return unwrap<VoucherImportResult>(http.request<ApiEnvelope<VoucherImportResult>>({
    ...currentRequestScope(), method: 'get', url: `/vouchers/imports/${encodeURIComponent(batchId)}`, params: { tenantCode }, signal
  }))
}

export function exportVouchers(payload: {
  tenantCode: string; year: number; month?: number; format: 'csv' | 'excel'; voucherIds: string[]
}, signal: AbortSignal) {
  return unwrap<VoucherFileResult>(http.request({
    ...currentRequestScope(), method: 'post', url: '/vouchers/export', data: payload, signal
  }))
}

function voucherExportFilePath(exportId: string) {
  if (typeof exportId !== 'string' || exportId.length !== 36
    || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(exportId)) {
    throw new Error('凭证导出编号无效')
  }
  return `/vouchers/exports/${exportId}/file`
}

export async function createVoucherExport(payload: VoucherExportRequest, signal: AbortSignal) {
  const receipt = await unwrap<VoucherExportReceipt>(http.request<ApiEnvelope<VoucherExportReceipt>>({
    ...currentRequestScope(), method: 'post', url: '/vouchers/exports', data: payload, signal
  }))
  if (receipt?.exportId !== payload.requestKey || typeof receipt.expiresAt !== 'string'
    || !Number.isFinite(Date.parse(receipt.expiresAt))
    || receipt.downloadUrl !== `/api/v1${voucherExportFilePath(receipt.exportId)}`) {
    throw new Error('凭证导出回执无效')
  }
  return receipt
}

export function downloadVoucherExport(exportId: string, format: VoucherExportRequest['format'], fileName: string,
  signal: AbortSignal) {
  return downloadPrivateFile(voucherExportFilePath(exportId), exportFileContentType(format), signal, '凭证导出文件响应无效', fileName)
}

export function listVoucherTemplates(payload: { tenantCode: string; year: number } & Partial<VoucherEntryTemplateReference>) {
  return unwrap<VoucherTemplateRecord[]>(http.request<ApiEnvelope<VoucherTemplateRecord[]>>({
    ...currentRequestScope(), method: 'get', url: '/vouchers/templates', params: payload
  }))
}

export function listArchivedVoucherTemplates(payload: { tenantCode: string; year: number }) {
  return unwrap<VoucherArchivedTemplate[]>(http.request<ApiEnvelope<VoucherArchivedTemplate[]>>({
    ...currentRequestScope(), method: 'get', url: '/vouchers/templates', params: { ...payload, archived: true }
  }))
}

export function getVoucherEntryTemplateSnapshot(voucherId: string) {
  return unwrap<VoucherEntryTemplateSnapshot>(http.request<ApiEnvelope<VoucherEntryTemplateSnapshot>>({
    ...currentRequestScope(), method: 'get', url: `/voucher-templates/snapshots/${encodeURIComponent(voucherId)}`
  }))
}

export function saveVoucherTemplate(payload: VoucherTemplateCreatePayload) {
  return unwrap<VoucherTemplateRecord>(http.request<ApiEnvelope<VoucherTemplateRecord>>({
    ...currentRequestScope(), method: 'post', url: '/vouchers/templates', data: payload
  }))
}

export function deleteVoucherTemplate(templateId: string | number, tenantCode: string) {
  return unwrap<void>(http.request<ApiEnvelope<void>>({
    ...currentRequestScope(), method: 'delete', url: `/vouchers/templates/${encodeURIComponent(String(templateId))}`,
    params: { tenantCode }
  }))
}

export function listUnifiedVoucherTemplates(tenantCode: string) {
  return unwrap<UnifiedVoucherTemplate[]>(http.get('/voucher-templates', { params: { tenantCode } }))
}

export function createUnifiedVoucherTemplate(payload: UnifiedVoucherTemplatePayload) {
  return unwrap<UnifiedVoucherTemplate>(http.post('/voucher-templates', payload))
}

export function updateUnifiedVoucherTemplate(templateId: number, payload: UnifiedVoucherTemplatePayload) {
  return unwrap<UnifiedVoucherTemplate>(http.put(`/voucher-templates/${templateId}`, payload))
}

export function archiveUnifiedVoucherTemplate(templateId: number, tenantCode: string) {
  return unwrap<UnifiedVoucherTemplate>(http.post(`/voucher-templates/${templateId}/archive`, null, { params: { tenantCode } }))
}

export function listUnifiedVoucherTemplateChanges(templateId: number, tenantCode: string) {
  return unwrap<VoucherTemplateChangeRecord[]>(http.get(`/voucher-templates/${templateId}/changes`, { params: { tenantCode } }))
}

export function listUnifiedVoucherTemplateSnapshots(templateId: number, tenantCode: string) {
  return unwrap<VoucherGenerationSnapshotRecord[]>(http.get(`/voucher-templates/${templateId}/snapshots`, { params: { tenantCode } }))
}

export interface FormalVoucherDefinitionInput {
  templateName: string
  voucherTypeCode: string
  summaryText: string | null
  presentation: { layoutCode: 'STANDARD' }
  businessModule: string | null
  businessType: string | null
}

export interface FormalVoucherDefinition extends FormalVoucherDefinitionInput {
  schemaVersion: 1
  usage: 'BUSINESS_GENERATION'
}

export interface FormalVoucherPresetOption {
  presetId: string
  templateCode: string
  sourceVersionNo: string
  sourceRevision: string
  versionCode: string
  definition: FormalVoucherDefinition
}

export interface FormalVoucherTemplateResult {
  templateId: string
  templateVersionNo: string
  sourcePreset: {
    owner: 'PLATFORM'
    recordType: 'VOUCHER_MAPPING_PRESET'
    presetId: string
    sourceVersionNo: string
    sourceRevision: string
  }
}

export interface FormalVoucherTemplateView extends FormalVoucherTemplateResult {
  definition: FormalVoucherDefinition
}

export interface FormalVoucherAdoption {
  requestKey: string
  presetId: string
  sourceVersionNo: string
  expectedSourceRevision: string
}

const formalVoucherTemplatePath = '/voucher-templates/business-generation'

export function listFormalVoucherPresets() {
  return unwrap<FormalVoucherPresetOption[]>(http.request<ApiEnvelope<FormalVoucherPresetOption[]>>({
    ...currentRequestScope(), method: 'get', url: `${formalVoucherTemplatePath}/presets`
  }))
}

export function adoptFormalVoucherPreset(data: FormalVoucherAdoption) {
  return unwrap<FormalVoucherTemplateResult>(http.request<ApiEnvelope<FormalVoucherTemplateResult>>({
    ...currentRequestScope(), method: 'post', url: `${formalVoucherTemplatePath}/adopt`, data
  }))
}

export function listFormalVoucherTemplates() {
  return unwrap<FormalVoucherTemplateView[]>(http.request<ApiEnvelope<FormalVoucherTemplateView[]>>({
    ...currentRequestScope(), method: 'get', url: formalVoucherTemplatePath
  }))
}

export function getFormalVoucherTemplateVersion(templateId: string, versionNo: string) {
  return unwrap<FormalVoucherTemplateView>(http.request<ApiEnvelope<FormalVoucherTemplateView>>({
    ...currentRequestScope(), method: 'get',
    url: `${formalVoucherTemplatePath}/${encodeURIComponent(templateId)}/versions/${encodeURIComponent(versionNo)}`
  }))
}

export function updateFormalVoucherTemplate(templateId: string, data: {
  expectedVersionNo: string; definition: FormalVoucherDefinitionInput
}) {
  return unwrap<FormalVoucherTemplateResult>(http.request<ApiEnvelope<FormalVoucherTemplateResult>>({
    ...currentRequestScope(), method: 'put', url: `${formalVoucherTemplatePath}/${encodeURIComponent(templateId)}`, data
  }))
}

export function listAssetCategories(tenantCode: string) {
  return unwrap<AssetCategoryRecord[]>(http.get('/asset-categories', { params: { tenantCode } }))
}

export function getAssetCategory(categoryCode: string, tenantCode: string) {
  return unwrap<AssetCategoryRecord>(http.get(`/asset-categories/${categoryCode}`, { params: { tenantCode } }))
}

export interface AssetCategoryImpact {
  categoryCode: string
  categoryName: string
  enabled: boolean
  children: Array<{ categoryCode: string; categoryName: string; enabled: boolean }>
  cards: number
  inventoryScopes: number
  inventoryItems: number
  canDelete: boolean
  updatedAt: string | null
  expectedImpact: string
}

export function getAssetCategoryImpact(categoryCode: string, tenantCode: string) {
  return unwrap<AssetCategoryImpact>(http.request({ ...currentRequestScope(), method: 'get',
    url: `/asset-categories/${encodeURIComponent(categoryCode)}/impact`, params: { tenantCode } }))
}

export interface AssetCategoryBatchPrecheck {
  canSubmit: boolean
  expectedImpact: string | null
  items: Array<{
    categoryCode: string
    categoryId: string | null
    currentEnabled: boolean | null
    targetEnabled: boolean
    impact: AssetCategoryImpact | null
    reason: string | null
  }>
}

export interface AssetCategoryBatchStatusInput {
  tenantCode: string
  enabled: boolean
  categoryIds: string[]
  expectedImpact: string
  operationId: string
}

export type AssetCategoryBatchStatusOutcome = { operationId: string } & (
  { status: 'UNKNOWN' } | {
    status: 'COMMITTED' | 'NO_CHANGE'
    result: { items: Array<{ categoryId: string; enabled: boolean; changed: boolean }> }
  }
)

export function precheckAssetCategoryBatchStatus(data: { tenantCode: string; enabled: boolean; categoryCodes: string[] }) {
  return unwrap<AssetCategoryBatchPrecheck>(http.request({ ...currentRequestScope(), method: 'post',
    url: '/asset-categories/batch-status/precheck', data }))
}

export function updateAssetCategoryBatchStatus(data: AssetCategoryBatchStatusInput) {
  return unwrap<AssetCategoryBatchStatusOutcome>(http.request({ ...currentRequestScope(), method: 'put',
    url: '/asset-categories/batch-status', data }))
}

export function getAssetCategoryBatchStatusResult(tenantCode: string, operationId: string) {
  return unwrap<AssetCategoryBatchStatusOutcome>(http.request({ ...currentRequestScope(), method: 'get',
    url: `/asset-categories/batch-status/operations/${encodeURIComponent(operationId)}`, params: { tenantCode } }))
}

export function initializeAssetCategories(tenantCode: string, year: number) {
  return unwrap<AssetCategoryRecord[]>(http.post('/asset-categories/initialize', null, { params: { tenantCode, year } }))
}

export function createAssetCategory(payload: AssetCategoryPayload) {
  return unwrap<AssetCategoryRecord>(http.post('/asset-categories', payload))
}

export function updateAssetCategory(categoryCode: string, data: AssetCategoryPayload, expectedImpact?: string) {
  return unwrap<AssetCategoryRecord>(http.request({ ...currentRequestScope(), method: 'put',
    url: `/asset-categories/${encodeURIComponent(categoryCode)}`, params: { expectedImpact }, data }))
}

export function updateAssetCategoryStatus(categoryCode: string, tenantCode: string, enabled: boolean, expectedImpact: string) {
  return unwrap<AssetCategoryRecord>(http.request({ ...currentRequestScope(), method: 'put',
    url: `/asset-categories/${encodeURIComponent(categoryCode)}/status`, params: { tenantCode, enabled, expectedImpact } }))
}

export function deleteAssetCategory(categoryCode: string, tenantCode: string, expectedImpact: string) {
  return unwrap<void>(http.request({ ...currentRequestScope(), method: 'delete',
    url: `/asset-categories/${encodeURIComponent(categoryCode)}`, params: { tenantCode, expectedImpact } }))
}

const fixedAssetDecimalFields = new Set([
  'originalValue', 'taxAmount', 'capitalizableTaxAmount', 'deductibleTaxAmount', 'otherCapitalizableAmount',
  'freightAmount', 'installationAmount', 'capitalizationValue', 'residualRate', 'residualValue', 'totalWorkload'
])

export function fixedAssetIdentifier(value: number | string) {
  const text = String(value)
  if ((typeof value === 'number' && !Number.isSafeInteger(value))
    || !/^[1-9]\d{0,18}$/.test(text) || (text.length === 19 && text > '9223372036854775807')) {
    throw new Error('无法准确读取资产或附件标识，请刷新列表')
  }
  return text
}

// 在 JSON.parse 转换前保留编辑金额和操作标识的十进制原文。
const fixedAssetResponse: AxiosRequestConfig = {
  responseType: 'text',
  transformResponse(body) {
    if (typeof body !== 'string' || !body.trim()) return body
    const stringsAndNumbers = /"([^"\\]*(?:\\.[^"\\]*)*)"(\s*:\s*(-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?)(?=\s*[,}]))?/g
    const exact = body.replace(stringsAndNumbers, (token, key: string, property: string | undefined, number: string | undefined) => {
      if (!property || number === undefined) return token
      if ((key === 'assetId' || key === 'attachmentId') && /^[1-9]\d{0,18}$/.test(number)) {
        return `${token},"${key}Text":"${number}"`
      }
      if (!fixedAssetDecimalFields.has(key)) return token
      return `${token.slice(0, -number.length)}"${number}"`
    })
    try {
      return JSON.parse(exact)
    } catch {
      return body
    }
  }
}

const fixedAssetWrite: AxiosRequestConfig = {
  ...fixedAssetResponse,
  headers: { 'Content-Type': 'application/json' },
  transformRequest(payload: Record<string, unknown> | string) {
    if (typeof payload === 'string') return payload
    const fields = Object.entries(payload).filter(([, value]) => value !== undefined)
    const properties = fields.map(([key, value]) => {
      if (key === 'assetId' && (typeof value === 'string' || typeof value === 'number')) {
        return `"assetId":${fixedAssetIdentifier(value)}`
      }
      if (key === 'assetIds' && Array.isArray(value)) {
        return `"assetIds":[${value.map(fixedAssetIdentifier).join(',')}]`
      }
      if (fixedAssetDecimalFields.has(key) && typeof value === 'string') {
        if (!/^(?:0|[1-9]\d*)(?:\.\d+)?$/.test(value)) throw new Error('资产金额或折旧参数格式无效')
        return `${JSON.stringify(key)}:${value}`
      }
      return `${JSON.stringify(key)}:${JSON.stringify(value)}`
    })
    return `{${properties.join(',')}}`
  }
}

export function listFixedAssets(tenantCode: string) {
  return unwrap<FixedAssetRecord[]>(http.get('/fixed-assets', { ...fixedAssetResponse, params: { tenantCode } }))
}

export function getFixedAsset(assetId: number | string, tenantCode: string) {
  return unwrap<FixedAssetRecord>(http.get(`/fixed-assets/${fixedAssetIdentifier(assetId)}`, { ...fixedAssetResponse, params: { tenantCode } }))
}

export function getFixedAssetLabelTarget(assetId: string, tenantCode: string, signal?: AbortSignal) {
  return unwrap<FixedAssetRecord>(http.get(`/fixed-assets/${fixedAssetIdentifier(assetId)}/label-target`,
    { ...fixedAssetResponse, ...currentRequestScope(), params: { tenantCode }, signal }))
}

export function createFixedAsset(payload: FixedAssetPayload) {
  return unwrap<FixedAssetRecord>(http.post('/fixed-assets', payload, fixedAssetWrite))
}

export function updateFixedAsset(assetId: number | string, payload: FixedAssetPayload) {
  return unwrap<FixedAssetRecord>(http.put(`/fixed-assets/${fixedAssetIdentifier(assetId)}`, payload, fixedAssetWrite))
}

export function deleteFixedAsset(assetId: number | string, tenantCode: string) {
  return unwrap<void>(http.request({ ...currentRequestScope(), method: 'delete',
    url: `/fixed-assets/${fixedAssetIdentifier(assetId)}`, params: { tenantCode } }))
}

export function getFixedAssetDeletePrecheck(assetId: number | string, tenantCode: string) {
  return unwrap<{ assetId: string; blockers: Array<{ label: string; state: string; count: string | null; entry: string }> }>(
    http.request({ ...currentRequestScope(), method: 'get',
      url: `/fixed-assets/${fixedAssetIdentifier(assetId)}/delete-precheck`, params: { tenantCode } }))
}

export function disposeFixedAsset(assetId: number | string, payload: AssetDisposalPayload) {
  return unwrap<AssetDisposalResult>(http.post(`/fixed-assets/${fixedAssetIdentifier(assetId)}/disposal`, payload))
}

export function getFixedAssetDimensionConfig(tenantCode: string) {
  return unwrap<string[]>(http.get('/fixed-assets/dimension-config', { params: { tenantCode } }))
}

export function updateFixedAssetDimensionConfig(tenantCode: string, dimensionCodes: string[]) {
  return unwrap<string[]>(http.put('/fixed-assets/dimension-config', { tenantCode, dimensionCodes }))
}

export interface FundAccountRecord {
  accountId: number
  tenantCode: string
  accountCode: string
  accountName: string
  accountType: 'BANK' | 'CASH'
  accountTypeName: string
  subjectCode: string
  subjectName: string
  bankName: string
  bankAccountNo?: string | null
  branchInfo: string
  maskedAccountNo: string
  currencyCode: string
  currencyName: string
  enabled: boolean
  version: string
  currentBalance: number
  updatedAt: string
}

export interface FundAccountPayload {
  tenantCode: string
  accountCode: string
  accountName: string
  accountType: 'BANK' | 'CASH'
  subjectCode: string
  bankName: string
  bankAccountNo: string
  branchInfo: string
  currencyCode: string
  enabled: boolean
}

export interface SettlementMethodRecord {
  methodId: number
  tenantCode: string
  methodCode: string
  methodName: string
  systemPreset: boolean
  enabled: boolean
  version: string
  updatedAt: string
}

export interface SettlementMethodPayload {
  tenantCode: string
  methodCode: string
  methodName: string
  enabled: boolean
}

export type FundMasterAccount = Omit<FundAccountRecord, 'accountId' | 'bankAccountNo' | 'currentBalance' | 'maskedAccountNo'> & {
  accountId: string
  maskedAccountNo?: string
}

export type FundMasterAccountDetail = FundMasterAccount & { bankAccountNo?: string }

export type FundMasterSettlementMethod = Omit<SettlementMethodRecord, 'methodId'> & { methodId: string }
export type FundMasterStatusAction = 'ENABLE' | 'DISABLE'
export interface FundMasterAccountPage { page: number; pageSize: number; total: number; records: FundMasterAccount[] }

export function listFundMasterAccounts(params: { page: number; pageSize: number; keyword?: string; enabled?: boolean }) {
  return unwrap<FundMasterAccountPage>(http.request<ApiEnvelope<FundMasterAccountPage>>({
    ...currentRequestScope(), method: 'get', url: '/bank-accounts', params
  }))
}

export function getFundMasterAccount(accountId: string) {
  return unwrap<FundMasterAccountDetail>(http.request<ApiEnvelope<FundMasterAccountDetail>>({
    ...currentRequestScope(), method: 'get', url: `/bank-accounts/${encodeURIComponent(accountId)}`
  }))
}

export function listFundMasterSettlementMethods() {
  return unwrap<FundMasterSettlementMethod[]>(http.request<ApiEnvelope<FundMasterSettlementMethod[]>>({
    ...currentRequestScope(), method: 'get', url: '/settlement-methods'
  }))
}

export interface FundMasterCommandResult { version: string; accountId?: string; methodId?: string }
export interface FundMasterBatchStatusResult { committed: boolean; items: { accountId: string; version: string }[] }
type NewFundMasterAccount = { accountName: string; currencyCode: string; subjectId: string; enabled: boolean } & (
  { accountType: 'CASH' } | { accountType: 'BANK'; bankName: string; bankAccountNo: string; branchInfo: string }
)
export type FundMasterOperation =
  | { kind: 'createAccount'; data: NewFundMasterAccount }
  | { kind: 'editAccount'; id: string; data: { expectedAccountVersion: string; accountName: string; bankName?: string; branchInfo?: string } }
  | { kind: 'accountStatus'; id: string; data: { expectedAccountVersion: string; action: FundMasterStatusAction } }
  | { kind: 'accountStatusBatch'; data: { action: FundMasterStatusAction; items: { accountId: string; expectedAccountVersion: string }[] } }
  | { kind: 'createSettlement'; data: { methodCode: string; methodName: string; enabled: boolean } }
  | { kind: 'editSettlement'; id: string; data: { expectedVersion: string; methodName: string } }
  | { kind: 'settlementStatus'; id: string; data: { expectedVersion: string; action: FundMasterStatusAction; reason: string } }

export function sendFundMasterOperation(operation: FundMasterOperation, requestKey: string) {
  let method: 'post' | 'patch' = 'post'
  let url: string
  switch (operation.kind) {
    case 'createAccount': url = '/bank-accounts'; break
    case 'editAccount': method = 'patch'; url = `/bank-accounts/${encodeURIComponent(operation.id)}`; break
    case 'accountStatus': url = `/bank-accounts/${encodeURIComponent(operation.id)}/status`; break
    case 'accountStatusBatch': url = '/bank-accounts/status-batch'; break
    case 'createSettlement': url = '/settlement-methods'; break
    case 'editSettlement': method = 'patch'; url = `/settlement-methods/${encodeURIComponent(operation.id)}`; break
    case 'settlementStatus': url = `/settlement-methods/${encodeURIComponent(operation.id)}/status`; break
  }
  return unwrap(http.request<ApiEnvelope<FundMasterCommandResult | FundMasterBatchStatusResult>>({
    ...currentRequestScope(), method, url, data: { ...operation.data, requestKey }
  }))
}

export function fundMasterOutcomeUnknown(error: unknown) {
  return !axios.isAxiosError(error) || !error.response || error.response.status === 408 || error.response.status >= 500
}

export function fundMasterVersionConflict(error: unknown) {
  return axios.isAxiosError<ApiEnvelope<unknown>>(error)
    && error.response?.status === 409 && String(error.response.data?.code) === '409102'
}

export interface FundTransactionRecord {
  tenantCode: string
  transactionNo: string
  year: number
  month: number
  transactionDate: string
  businessType: '收款' | '付款' | '内部转账'
  direction: string
  accountCode: string
  accountName: string
  fromAccountCode: string
  fromAccountName: string
  toAccountCode: string
  toAccountName: string
  settlementMethodCode: string
  settlementMethodName: string
  incomeAmount: number
  expenseAmount: number
  amount: number
  settlementNo: string
  summary: string
  counterparty: string
  supplierValueCode: string
  remark: string
  voucherGenerated: boolean
  voucherNo: string
  status: string
}

export interface FundTransactionPayload {
  tenantCode: string
  year: number
  month: number
  transactionDate: string
  businessType: '收款' | '付款' | '内部转账'
  accountCode: string
  fromAccountCode: string
  toAccountCode: string
  settlementMethodCode: string
  amount: number
  settlementNo: string
  summary: string
  counterparty: string
  supplierValueCode: string
  remark: string
}

export interface FundTransactionImportResult {
  successCount: number
  failureCount: number
  errors: Array<{ rowNumber: number; message: string }>
  imported: FundTransactionRecord[]
}

export interface FundVoucherPostingPayload {
  tenantCode: string
  counterpartSubjectCode: string
}

export interface FundVoucherPreviewEntry {
  subjectCode: string
  subjectName: string
  summary: string
  debitAmount: number
  creditAmount: number
}

export interface FundVoucherPreview {
  transactionNo: string
  businessType: string
  templateId: number | null
  templateName: string
  voucherDate: string
  voucherType: string
  summary: string
  entries: FundVoucherPreviewEntry[]
  warnings: string[]
}

export interface FundVoucherPostingStatus {
  transactionNo: string
  postingStatus: string
  voucherId: number
  voucherNo: string
  voucherStatus: string
  voucherDate: string
}

export interface FundVoucherCandidate {
  voucherId: number
  voucherNo: string
  voucherDate: string
  summary: string
  voucherStatus: string
  amount: number
  matchReasons: string[]
}

export interface FundVoucherRecommendation {
  transactionNo: string
  actionGroup: '可自动处理' | '待确认关联' | '待生成草稿' | '资料不全/异常' | '已处理'
  recommendedAction: string
  accountingSource: string
  matchBasis: string
  blockerReason: string
  voucherStatus: string
  reconciliationStatus: string
  evidenceSummary: string
  candidateCount: number
  ruleId?: number
  ruleVersion?: number
}

export interface FundVoucherRule {
  ruleId: number
  tenantCode: string
  ruleName: string
  version: number
  accountCode: string
  direction: string
  settlementMethodCode: string
  counterpartyKeyword: string
  summaryKeyword: string
  minAmount: number
  maxAmount?: number
  effectiveStart: string
  effectiveEnd: string
  priority: number
  counterpartSubjectCode: string
  enabled: boolean
  automatic: boolean
}

export type FundVoucherRulePayload = Omit<FundVoucherRule, 'ruleId' | 'version'>

export interface FundVoucherAutomationItem {
  transactionNo: string
  status: string
  message: string
  ruleId?: number
  ruleVersion?: number
  voucherId?: number
  voucherNo?: string
}

export interface FundVoucherAutomationTask {
  taskId: number
  year: number
  month: number
  triggerSource: string
  operator: string
  status: string
  successCount: number
  failureCount: number
  items: FundVoucherAutomationItem[]
  startedAt: string
  finishedAt?: string
}

export function listFundAccounts(tenantCode: string, year: number) {
  return unwrap<FundAccountRecord[]>(http.get('/fund-accounts', { params: { tenantCode, year } }))
}

export function createFundAccount(year: number, payload: FundAccountPayload) {
  return unwrap<FundAccountRecord>(http.post('/fund-accounts', payload, { params: { year } }))
}

export function updateFundAccount(accountCode: string, year: number, payload: FundAccountPayload) {
  return unwrap<FundAccountRecord>(http.put(`/fund-accounts/${accountCode}`, payload, { params: { year } }))
}

export function updateFundAccountStatus(accountCode: string, tenantCode: string, year: number, enabled: boolean) {
  return unwrap<FundAccountRecord>(http.put(`/fund-accounts/${accountCode}/status`, null, { params: { tenantCode, year, enabled } }))
}

export function deleteFundAccount(accountCode: string, tenantCode: string) {
  return unwrap<void>(http.delete(`/fund-accounts/${accountCode}`, { params: { tenantCode } }))
}

export function listSettlementMethods(tenantCode: string) {
  return unwrap<SettlementMethodRecord[]>(http.get('/settlement-methods', { params: { tenantCode } }))
}

export function createSettlementMethod(payload: SettlementMethodPayload) {
  return unwrap<SettlementMethodRecord>(http.post('/settlement-methods', payload))
}

export function updateSettlementMethod(methodCode: string, payload: SettlementMethodPayload) {
  return unwrap<SettlementMethodRecord>(http.put(`/settlement-methods/${methodCode}`, payload))
}

export function listFundTransactions(query: {
  tenantCode: string
  year: number
  month?: number | ''
  startMonth?: number | ''
  endMonth?: number | ''
  minAmount?: number | ''
  maxAmount?: number | ''
  accountCode?: string
  direction?: string
  settlementMethodCode?: string
  keyword?: string
}) {
  return unwrap<FundTransactionRecord[]>(http.get('/fund-transactions', { params: query }))
}

export function createFundTransaction(payload: FundTransactionPayload) {
  return unwrap<FundTransactionRecord>(http.post('/fund-transactions', payload))
}

export function importFundTransactions(tenantCode: string, rows: FundTransactionPayload[]) {
  return unwrap<FundTransactionImportResult>(http.post('/fund-transactions/import', { tenantCode, rows }))
}

export function exportFundTransactions(query: {
  tenantCode: string
  year: number
  month?: number | ''
  startMonth?: number | ''
  endMonth?: number | ''
  minAmount?: number | ''
  maxAmount?: number | ''
  accountCode?: string
  direction?: string
  settlementMethodCode?: string
  keyword?: string
}) {
  return unwrap<FundTransactionRecord[]>(http.get('/fund-transactions/export', { params: query }))
}

export function updateFundTransaction(transactionNo: string, payload: FundTransactionPayload) {
  return unwrap<FundTransactionRecord>(http.put(`/fund-transactions/${transactionNo}`, payload))
}

export function updateLinkedFundTransaction(transactionNo: string, payload: FundTransactionPayload) {
  return unwrap<FundTransactionRecord>(http.put(`/fund-transactions/${transactionNo}/linked`, payload))
}

export function deleteFundTransaction(transactionNo: string, tenantCode: string) {
  return unwrap<void>(http.delete(`/fund-transactions/${transactionNo}`, { params: { tenantCode } }))
}

export function previewFundTransactionVoucher(transactionNo: string, payload: FundVoucherPostingPayload) {
  return unwrap<FundVoucherPreview>(http.post(`/fund-transactions/${transactionNo}/voucher-preview`, payload))
}

export function confirmFundTransactionVoucher(transactionNo: string, payload: FundVoucherPostingPayload) {
  return unwrap<FundVoucherPostingStatus>(http.post(`/fund-transactions/${transactionNo}/voucher-confirm`, payload))
}

export function getFundTransactionVoucherStatus(transactionNo: string, tenantCode: string) {
  return unwrap<FundVoucherPostingStatus>(http.get(`/fund-transactions/${transactionNo}/voucher-status`, { params: { tenantCode } }))
}

export function listFundTransactionVoucherCandidates(transactionNo: string, tenantCode: string) {
  return unwrap<FundVoucherCandidate[]>(http.get(`/fund-transactions/${transactionNo}/voucher-candidates`, { params: { tenantCode } }))
}

export function listFundVoucherRecommendations(tenantCode: string) {
  return unwrap<FundVoucherRecommendation[]>(http.get('/fund-transactions/voucher-recommendations', { params: { tenantCode } }))
}

export function ignoreFundTransactionVoucher(transactionNo: string, tenantCode: string, reason: string) {
  return unwrap<FundVoucherRecommendation>(http.post(`/fund-transactions/${transactionNo}/voucher-ignore`, { tenantCode, reason }))
}

export function linkFundTransactionVoucher(transactionNo: string, tenantCode: string, voucherId: number, confirmationBasis: string) {
  return unwrap<FundVoucherPostingStatus>(http.post(`/fund-transactions/${transactionNo}/voucher-link`, {
    tenantCode, voucherId, confirmationBasis
  }))
}

export function unlinkFundTransactionVoucher(transactionNo: string, tenantCode: string, reason: string) {
  return unwrap<FundVoucherPostingStatus>(http.post(`/fund-transactions/${transactionNo}/voucher-unlink`, {
    tenantCode, reason
  }))
}

export function listFundVoucherRules(tenantCode: string) {
  return unwrap<FundVoucherRule[]>(http.get('/fund-voucher-rules', { params: { tenantCode } }))
}

export function saveFundVoucherRule(payload: FundVoucherRulePayload) {
  return unwrap<FundVoucherRule>(http.post('/fund-voucher-rules', payload))
}

export function listFundVoucherTasks(tenantCode: string) {
  return unwrap<FundVoucherAutomationTask[]>(http.get('/fund-voucher-tasks', { params: { tenantCode } }))
}

export function synchronizeFundTransactionVoucher(transactionNo: string, tenantCode: string, counterpartSubjectCode: string, confirmOverwrite: boolean) {
  return unwrap<FundVoucherPostingStatus>(http.post(`/fund-transactions/${transactionNo}/voucher-sync`, {
    tenantCode,
    counterpartSubjectCode,
    confirmOverwrite
  }))
}

export interface BankStatementLinePayload {
  transactionDate: string
  summary: string
  incomeAmount: number
  expenseAmount: number
  balance: number
  bankSerialNo: string
}

export interface BankStatementImportPayload {
  tenantCode: string
  year: number
  month: number
  accountCode: string
  lines: BankStatementLinePayload[]
}

export interface BankStatementLineRecord extends BankStatementLinePayload {
  statementLineId: number
}

export interface BankMatchedItem {
  transactionNo: string
  statementLineId: number
  transactionDate: string
  summary: string
  direction: string
  amount: number
  matchType: string
}

export interface BankBalanceAdjustment {
  reconciliationId: number
  companyBookBalance: number
  bankStatementBalance: number
  bankReceivedCompanyUnreceived: number
  bankPaidCompanyUnpaid: number
  companyReceivedBankUnreceived: number
  companyPaidBankUnpaid: number
  adjustedCompanyBalance: number
  adjustedBankBalance: number
  difference: number
}

export interface BankReconciliationResult {
  reconciliationId: number
  tenantCode: string
  year: number
  month: number
  accountCode: string
  matched: BankMatchedItem[]
  companyUnmatched: FundTransactionRecord[]
  bankUnmatched: BankStatementLineRecord[]
  companyBookBalance: number
  bankStatementBalance: number
  completed: boolean
  adjustment: BankBalanceAdjustment | null
}

export function listBankReconciliations(tenantCode: string) {
  return unwrap<BankReconciliationResult[]>(http.get('/bank-reconciliations', { params: { tenantCode } }))
}

export function importBankStatement(payload: BankStatementImportPayload) {
  return unwrap<BankReconciliationResult>(http.post('/bank-reconciliations/import', payload))
}

export function manualMatchBankReconciliation(payload: {
  tenantCode: string
  reconciliationId: number
  transactionNo: string
  statementLineId: number
}) {
  return unwrap<BankReconciliationResult>(http.post('/bank-reconciliations/manual-match', payload))
}

export function routeBankStatementToFundTransaction(payload: {
  tenantCode: string
  reconciliationId: number
  statementLineId: number
  settlementMethodCode: string
  counterparty: string
  remark: string
}) {
  return unwrap<{ transaction: FundTransactionRecord; reconciliation: BankReconciliationResult }>(
    http.post('/bank-reconciliations/route-to-fund-transaction', payload)
  )
}

export function completeBankReconciliation(payload: { tenantCode: string; reconciliationId: number }) {
  return unwrap<BankBalanceAdjustment>(http.post('/bank-reconciliations/complete', payload))
}

export function listFixedAssetAttachments(assetId: number | string, tenantCode: string, signal?: AbortSignal) {
  return unwrap<FixedAssetAttachment[]>(http.get(`/fixed-assets/${fixedAssetIdentifier(assetId)}/attachments`,
    { ...fixedAssetResponse, ...currentRequestScope(), params: { tenantCode }, signal }))
}

export function downloadFixedAssetAttachment(assetId: number | string, tenantCode: string, attachment: FixedAssetAttachment,
  signal: AbortSignal) {
  const attachmentId = fixedAssetIdentifier(attachment.attachmentIdText ?? attachment.attachmentId)
  const url = `/fixed-assets/${fixedAssetIdentifier(assetId)}/attachments/${attachmentId}/file`
  return downloadPrivateFile(url, attachment.contentType.toLowerCase(), signal, '资产附件文件响应无效',
    attachment.fileName, attachment.fileSize, { tenantCode })
}

export function uploadFixedAssetAttachment(assetId: number | string, tenantCode: string, file: File) {
  const formData = new FormData()
  formData.append('tenantCode', tenantCode)
  formData.append('file', file)
  return unwrap<FixedAssetAttachment>(http.post(`/fixed-assets/${fixedAssetIdentifier(assetId)}/attachments`, formData, fixedAssetResponse))
}

export function deleteFixedAssetAttachment(assetId: number | string, attachmentId: number | string, tenantCode: string) {
  return unwrap<void>(http.delete(`/fixed-assets/${fixedAssetIdentifier(assetId)}/attachments/${fixedAssetIdentifier(attachmentId)}`,
    { ...currentRequestScope(), params: { tenantCode } }))
}

export function downloadFixedAssetTemplate(format: 'csv' | 'xlsx') {
  return unwrap<FixedAssetFileResult>(http.get('/fixed-assets/template', { params: { format } }))
}

export type FixedAssetExportInput = { tenantCode: string; format: 'csv' | 'xlsx' } & (
  { scope: 'SELECTED'; assetIds: string[] }
  | { scope: 'FILTERED'; filters: {
      keyword: string; categoryCode: string; departmentCode: string; status: string
      fullyDepreciatedOnly: boolean; purchasedFrom?: string; purchasedThrough?: string
    } }
)

export function exportFixedAssets(data: FixedAssetExportInput) {
  return unwrap<FixedAssetFileResult>(http.request({
    ...currentRequestScope(), method: 'post', url: '/fixed-assets/export', data
  }))
}

export function getFixedAssetReport(query: FixedAssetReportQuery) {
  return unwrap<FixedAssetReportResult>(http.get('/fixed-assets/reports', { params: query }))
}

export function exportFixedAssetReport(query: FixedAssetReportQuery & { format: 'csv' | 'xlsx' }) {
  return unwrap<FixedAssetFileResult>(http.get('/fixed-assets/reports/export', { params: query }))
}

export function listFixedAssetLabelTemplates(tenantCode: string, signal?: AbortSignal) {
  return unwrap<FixedAssetLabelTemplate[]>(http.get('/fixed-assets/labels/templates', {
    ...currentRequestScope(), params: { tenantCode }, signal
  }))
}

export const assetLabelDesignerApi: AssetLabelDesignerApi = {
  list(tenantCode, signal) {
    return unwrap<AssetLabelTemplate[]>(http.get('/fixed-assets/labels/templates', {
      ...currentRequestScope(), params: { tenantCode, includeDrafts: true }, signal
    }))
  },
  mutate(action, templateId, payload) {
    const base = '/fixed-assets/labels/templates'
    if (action === 'CREATE') return unwrap<AssetLabelOutcome>(http.request({ ...currentRequestScope(), method: 'post', url: base, data: payload }))
    if (!templateId) return Promise.reject(new Error('标签模板无法定位'))
    const template = `${base}/${encodeURIComponent(templateId)}`
    if (action === 'DRAFT') return unwrap<AssetLabelOutcome>(http.request({ ...currentRequestScope(), method: 'put', url: `${template}/draft`, data: payload }))
    if (action === 'DELETE_DRAFT') {
      return unwrap<AssetLabelOutcome>(http.delete(`${template}/draft`, { ...currentRequestScope(), data: payload }))
    }
    const suffix = { PUBLISH: 'publish', ACTIVATE: 'activate', DISABLE: 'disable' }[action]
    return unwrap<AssetLabelOutcome>(http.request({ ...currentRequestScope(), method: 'post', url: `${template}/${suffix}`, data: payload }))
  },
  result(tenantCode, action, operationId) {
    return unwrap<AssetLabelOutcome>(http.get(`/fixed-assets/labels/operations/${encodeURIComponent(operationId)}`, {
      ...currentRequestScope(), params: { tenantCode, action }
    }))
  }
}

export function previewFixedAssetLabels(data: FixedAssetLabelPreviewRequest, signal?: AbortSignal) {
  return unwrap<FixedAssetLabelFile>(http.post('/fixed-assets/labels/preview', data, { ...currentRequestScope(), signal }))
}

export function getFixedAssetLabelCalibrationSample(data: FixedAssetLabelVersionOptions & FixedAssetLabelCalibration, signal?: AbortSignal) {
  return unwrap<FixedAssetFileResult>(http.post('/fixed-assets/labels/calibration-sample', data, { ...currentRequestScope(), signal }))
}

export function getFixedAssetLabelCalibration(templateId: string, versionNo: string,
  params: FixedAssetLabelConfiguration & { tenantCode: string }, signal?: AbortSignal) {
  return unwrap<FixedAssetLabelSavedCalibration | null>(http.get(
    `/fixed-assets/labels/templates/${encodeURIComponent(templateId)}/versions/${encodeURIComponent(versionNo)}/calibrations`,
    { ...currentRequestScope(), params, signal }
  ))
}

export function saveFixedAssetLabelCalibration(templateId: string, versionNo: string,
  data: FixedAssetLabelConfiguration & FixedAssetLabelCalibration & FixedAssetLabelMeasurements
    & { tenantCode: string; operationId: string; expectedCalibrationRevision?: string }, signal?: AbortSignal) {
  return unwrap<FixedAssetLabelOperation>(http.put(
    `/fixed-assets/labels/templates/${encodeURIComponent(templateId)}/versions/${encodeURIComponent(versionNo)}/calibrations`,
    data, { ...currentRequestScope(), signal }
  ))
}

export function submitFixedAssetLabelOutput(data: { tenantCode: string; previewId: string; operationId: string }, signal?: AbortSignal) {
  return unwrap<FixedAssetLabelOperation>(http.post('/fixed-assets/labels', data, { ...currentRequestScope(), signal }))
}

export function getFixedAssetLabelOperation(tenantCode: string, action: 'OUTPUT' | 'CALIBRATE',
  operationId: string, signal?: AbortSignal) {
  return unwrap<FixedAssetLabelOperation>(http.get(`/fixed-assets/labels/operations/${encodeURIComponent(operationId)}`, {
    ...currentRequestScope(), params: { tenantCode, action }, signal
  }))
}

export function previewFixedAssetImport(tenantCode: string, requestKey: string, source: FixedAssetImportSource) {
  return submitFixedAssetImport<FixedAssetImportPreview>(tenantCode, { requestKey }, source, '/preview')
}

export function confirmFixedAssetImport(tenantCode: string, requestKey: string, batchId: string, source: FixedAssetImportSource) {
  return submitFixedAssetImport<FixedAssetImportReceipt>(tenantCode, { requestKey, batchId }, source, '')
}

function submitFixedAssetImport<T>(tenantCode: string, params: { requestKey: string; batchId?: string },
  source: FixedAssetImportSource, suffix: '' | '/preview') {
  const scope = { ...fixedAssetResponse, ...currentRequestScope() }
  if ('file' in source) {
    const data = new FormData()
    data.append('tenantCode', tenantCode)
    data.append('file', source.file)
    return unwrap<T>(http.request({ ...scope, method: 'post', url: `/fixed-assets/import${suffix}`, params, data }))
  }
  return unwrap<T>(http.request({ ...scope, method: 'post', url: `/fixed-assets/import/paste${suffix}`, params,
    data: { tenantCode, content: source.content } }))
}

export function getFixedAssetImportResult(tenantCode: string, requestKey: string, batchId: string) {
  return unwrap<FixedAssetImportReceipt>(http.request({ ...fixedAssetResponse, ...currentRequestScope(), method: 'get',
    url: '/fixed-assets/import/result', params: { tenantCode, requestKey, batchId } }))
}

export function previewFixedAssetPosting(assetId: number | string, tenantCode: string, counterpartSubjectCode: string) {
  return unwrap<FixedAssetPostingPreview>(http.post(`/fixed-assets/${fixedAssetIdentifier(assetId)}/posting/preview`, { tenantCode, counterpartSubjectCode }))
}

export function confirmFixedAssetPosting(assetId: number | string, tenantCode: string, counterpartSubjectCode: string) {
  return unwrap<FixedAssetPostingStatus>(http.post(`/fixed-assets/${fixedAssetIdentifier(assetId)}/posting/confirm`, { tenantCode, counterpartSubjectCode }))
}

export function getFixedAssetPostingStatus(assetId: number | string, tenantCode: string) {
  return unwrap<FixedAssetPostingStatus>(http.get(`/fixed-assets/${fixedAssetIdentifier(assetId)}/posting`, { params: { tenantCode } }))
}

export function synchronizeFixedAssetPosting(assetId: number | string, tenantCode: string, counterpartSubjectCode: string, confirmOverwrite: boolean) {
  return unwrap<FixedAssetPostingStatus>(http.post(`/fixed-assets/${fixedAssetIdentifier(assetId)}/posting/sync`, {
    tenantCode,
    counterpartSubjectCode,
    confirmOverwrite
  }))
}

export function listAssetWorkloads(tenantCode: string, year: number, month: number) {
  return unwrap<AssetWorkloadRecord[]>(http.get('/fixed-assets/workloads', { params: { tenantCode, year, month } }))
}

export function saveAssetWorkload(payload: {
  tenantCode: string
  assetId: number | string
  year: number
  month: number
  workload: number
  overwrite: boolean
}) {
  return unwrap<AssetWorkloadRecord>(http.post('/fixed-assets/workloads', payload, fixedAssetWrite))
}

export function previewAssetDepreciation(tenantCode: string, year: number, month: number) {
  return unwrap<AssetDepreciationPreview>(http.get('/fixed-assets/depreciation/preview', {
    params: { tenantCode, year, month }
  }))
}

export function postAssetDepreciation(tenantCode: string, year: number, month: number) {
  return unwrap<AssetDepreciationPostingResult>(http.post('/fixed-assets/depreciation/post', { tenantCode, year, month }))
}

export interface AssetDepreciationAutoSetting {
  tenantCode: string
  enabled: boolean
  updatedAt?: string
}

export interface AssetDepreciationReadiness {
  year: number
  month: number
  ready: boolean
  assetCount: number
  totalAmount: number
  blockers: string[]
}

export interface AssetDepreciationTask {
  taskId: number
  tenantCode: string
  year: number
  month: number
  triggerSource: string
  operator: string
  status: string
  blockers: string[]
  batchId?: number
  voucherId?: number
  voucherInternalNo?: string
  startedAt?: string
  finishedAt?: string
}

export function getAssetDepreciationAutoSetting(tenantCode: string) {
  return unwrap<AssetDepreciationAutoSetting>(http.get('/fixed-assets/depreciation/auto-setting', { params: { tenantCode } }))
}

export function updateAssetDepreciationAutoSetting(tenantCode: string, enabled: boolean, checkYear: number, checkMonth: number) {
  return unwrap<AssetDepreciationAutoSetting>(http.put('/fixed-assets/depreciation/auto-setting', { tenantCode, enabled, checkYear, checkMonth }))
}

export function getAssetDepreciationReadiness(tenantCode: string, year: number, month: number) {
  return unwrap<AssetDepreciationReadiness>(http.get('/fixed-assets/depreciation/readiness', { params: { tenantCode, year, month } }))
}

export function executeAssetDepreciationTask(tenantCode: string, year: number, month: number) {
  return unwrap<AssetDepreciationTask>(http.post('/fixed-assets/depreciation/tasks/execute', { tenantCode, year, month }))
}

export function listAssetDepreciationTasks(tenantCode: string) {
  return unwrap<AssetDepreciationTask[]>(http.get('/fixed-assets/depreciation/tasks', { params: { tenantCode } }))
}

export function listAssetDepreciationBatches(tenantCode: string, year?: number, month?: number) {
  return unwrap<AssetDepreciationPostingResult[]>(http.get('/fixed-assets/depreciation/batches', {
    params: { tenantCode, year, month }
  }))
}

export function getAssetDepreciationBatch(tenantCode: string, batchId: number) {
  return unwrap<AssetDepreciationPostingResult>(http.get(`/fixed-assets/depreciation/batches/${batchId}`, {
    params: { tenantCode }
  }))
}

export function cancelAssetDepreciationBatch(tenantCode: string, batchId: number) {
  return unwrap<AssetDepreciationPostingResult>(http.post(`/fixed-assets/depreciation/batches/${batchId}/cancel`, null, {
    params: { tenantCode }
  }))
}

export function listAssetInventories(tenantCode: string) {
  return unwrap<AssetInventoryResult[]>(http.get('/fixed-assets/inventories', { params: { tenantCode } }))
}

export function createAssetInventory(payload: AssetInventoryCreatePayload) {
  return unwrap<AssetInventoryResult>(http.post('/fixed-assets/inventories', payload))
}

export function getAssetInventory(inventoryId: number, tenantCode: string) {
  return unwrap<AssetInventoryResult>(http.get(`/fixed-assets/inventories/${inventoryId}`, { params: { tenantCode } }))
}

export function saveAssetInventoryItems(inventoryId: number, tenantCode: string, items: AssetInventoryItemPayload[]) {
  return unwrap<AssetInventoryResult>(http.put(`/fixed-assets/inventories/${inventoryId}/items`, { tenantCode, items }))
}

export function createAssetInventoryVoucher(inventoryId: number, itemId: number, tenantCode: string) {
  return unwrap<AssetInventoryVoucherResult>(http.post(
    `/fixed-assets/inventories/${inventoryId}/differences/${itemId}/voucher`,
    null,
    { params: { tenantCode } }
  ))
}

export function listVoucherSummaries(payload: { tenantCode: string; keyword?: string; includeDisabled?: boolean }) {
  return unwrap<VoucherSummaryRecord[]>(http.request<ApiEnvelope<VoucherSummaryRecord[]>>({
    ...currentRequestScope(), method: 'get', url: '/vouchers/summaries', params: payload
  }))
}

export function saveVoucherSummary(payload: { tenantCode: string; category: string; summaryText: string }) {
  return unwrap<VoucherSummaryRecord>(http.request<ApiEnvelope<VoucherSummaryRecord>>({
    ...currentRequestScope(), method: 'post', url: '/vouchers/summaries', data: payload
  }))
}

export function updateVoucherSummary(summaryId: number, payload: { tenantCode: string; category: string; summaryText: string }) {
  return unwrap<VoucherSummaryRecord>(http.request<ApiEnvelope<VoucherSummaryRecord>>({
    ...currentRequestScope(), method: 'put', url: `/vouchers/summaries/${summaryId}`, data: payload
  }))
}

export function updateVoucherSummaryStatus(summaryId: number, payload: { tenantCode: string; enabled: boolean }) {
  return unwrap<VoucherSummaryRecord>(http.request<ApiEnvelope<VoucherSummaryRecord>>({
    ...currentRequestScope(), method: 'put', url: `/vouchers/summaries/${summaryId}/status`, data: payload
  }))
}

export function listVoucherTypes(tenantCode: string) {
  return unwrap<VoucherTypeRecord[]>(http.request<ApiEnvelope<VoucherTypeRecord[]>>({
    ...currentRequestScope(), method: 'get', url: '/vouchers/types', params: { tenantCode }
  }))
}

export function listCashFlowItems(tenantCode: string) {
  return unwrap<CashFlowItemOption[]>(http.get('/vouchers/cash-flow-items', { params: { tenantCode } }))
}

export type VoucherTypeSavePayload = {
  tenantCode: string
  typeCode: string
  typeName: string
  voucherWord: string
  numberPrefix: string
  numberRule: 'MONTHLY' | 'YEARLY' | 'CONTINUOUS'
  defaultType: boolean
  enabled: boolean
}

export function saveVoucherType(payload: VoucherTypeSavePayload) {
  return unwrap<VoucherTypeRecord>(http.request<ApiEnvelope<VoucherTypeRecord>>({
    ...currentRequestScope(), method: 'post', url: '/vouchers/types', data: payload
  }))
}

export function updateVoucherType(typeCode: string, payload: VoucherTypeSavePayload) {
  return unwrap<VoucherTypeRecord>(http.request<ApiEnvelope<VoucherTypeRecord>>({
    ...currentRequestScope(), method: 'put', url: `/vouchers/types/${encodeURIComponent(typeCode)}`, data: payload
  }))
}

export function batchReviewVouchers(voucherIds: Array<string | number>, expectedVersions?: Record<string, number>) {
  return unwrap<VoucherBatchItemResult[] | Array<Pick<VoucherRecord, 'voucherId' | 'status' | 'submissionVersion'>>>(
    http.put('/vouchers/batch/review', { voucherIds, expectedVersions })
  )
}

export interface VoucherBatchItemResult {
  voucherId: string
  outcome: 'SUCCESS' | 'FAILED' | 'UNKNOWN' | 'NOT_ATTEMPTED'
  errorCode: number | null
  message: string | null
  status: VoucherRecord['status'] | null
  formalNo: string | null
}

export function batchSubmitVouchers(voucherIds: Array<string | number>) {
  return unwrap<VoucherBatchItemResult[]>(http.request({ ...currentRequestScope(), method: 'put',
    url: '/vouchers/batch/submit', data: { voucherIds } }))
}

export function batchPostVouchers(voucherIds: Array<string | number>) {
  return unwrap<VoucherBatchItemResult[]>(http.put('/vouchers/batch/post', { voucherIds }))
}

export function batchVoidVouchers(voucherIds: Array<string | number>) {
  return unwrap<VoucherBatchItemResult[]>(http.request<ApiEnvelope<VoucherBatchItemResult[]>>({
    ...currentRequestScope(), method: 'put', url: '/vouchers/batch/void', data: { voucherIds }
  }))
}

export function batchRestoreVouchers(voucherIds: Array<string | number>) {
  return unwrap<VoucherBatchItemResult[]>(http.request<ApiEnvelope<VoucherBatchItemResult[]>>({
    ...currentRequestScope(), method: 'put', url: '/vouchers/batch/restore', data: { voucherIds }
  }))
}

export function getTrialBalance(
  tenantCode: string,
  year: number,
  month: number,
  options?: LedgerPageRequest & LedgerBalanceFilter & LedgerPeriodFilter & LedgerAuxiliaryFilter & {
    basis?: 'FORMAL' | 'TRIAL'
    includeUnposted?: boolean
    keyword?: string
    startMonth?: number
    endMonth?: number
  }
) {
  return unwrap<TrialBalanceResult>(http.get('/ledgers/trial-balance', {
    params: { tenantCode, year, month, ...options }
  }))
}

export function getGeneralLedger(
  tenantCode: string,
  year: number,
  month: number,
  subjectCode: string,
  options?: LedgerPageRequest & LedgerPeriodFilter & LedgerGeneralFilter & LedgerAuxiliaryFilter & {
    subjectId?: string
    basis?: 'FORMAL' | 'TRIAL'
    includeUnposted?: boolean
    startMonth?: number
    endMonth?: number
    showChildLedgers?: boolean
  }
) {
  return unwrap<GeneralLedgerResult>(http.get('/ledgers/general', {
    params: { tenantCode, year, month, subjectCode: subjectCode || undefined, ...options }
  }))
}

export function getDetailLedger(
  tenantCode: string,
  year: number,
  month: number,
  subjectCode: string,
  options?: LedgerPageRequest & LedgerPeriodFilter & LedgerAuxiliaryFilter & {
    subjectId?: string
    basis?: 'FORMAL' | 'TRIAL'
    includeUnposted?: boolean
    startMonth?: number
    endMonth?: number
  }
) {
  return unwrap<DetailLedgerResult>(http.get('/ledgers/detail', {
    params: { tenantCode, year, month, subjectCode: subjectCode || undefined, ...options }
  }))
}

export function getCashBankJournal(
  tenantCode: string,
  year: number,
  month: number,
  auxiliaryFilter?: LedgerPageRequest & LedgerPeriodFilter & LedgerAuxiliaryFilter & {
    keyword?: string
    accountKind?: LedgerJournalAccountKind
    subjectId?: string
    basis?: 'FORMAL' | 'TRIAL'; includeUnposted?: boolean
  }
) {
  return unwrap<JournalLedgerResult>(http.get('/ledgers/cash-bank-journal', {
    params: { tenantCode, year, month, ...auxiliaryFilter }
  }))
}

export function getLedgerVoucherDetail(ledgerType: 'detail' | 'journal', params: {
  querySnapshotRef: string
  queryDigest: string
  sourceRowKey: string
}) {
  return unwrap<VoucherRecord>(http.get(`/ledger/${ledgerType}/voucher-detail`, { params }))
}

export interface LedgerParentSelection {
  parentQuerySnapshotRef: string
  parentQueryDigest: string
  sourceRowKey: string
}

type LedgerSnapshotResults = {
  'trial-balance': TrialBalanceResult
  general: GeneralLedgerResult
  detail: DetailLedgerResult
}

export function getLedgerSnapshot<K extends keyof LedgerSnapshotResults>(type: K, params: LedgerPageRequest | LedgerParentSelection) {
  return unwrap<LedgerSnapshotResults[K]>(http.get(`/ledger/${type}`, { params }))
}

interface LedgerSnapshotOutputRequest {
  ledgerType: 'trial-balance' | 'general' | 'detail' | 'cash-bank-journal'
  querySnapshotRef: string
  queryDigest: string
}

// 输出沿用已核身份的查询快照，避免页面筛选变化后重新拼装查询范围。
export function exportLedger({ ledgerType, ...params }: LedgerSnapshotOutputRequest & { format: 'csv' | 'xlsx' }) {
  return unwrap<LedgerFileResult>(http.get(`/ledger/${ledgerType}/export`, { ...currentRequestScope(), params }))
}

export function recordLedgerPrint<T>({ ledgerType, ...params }: LedgerSnapshotOutputRequest) {
  return unwrap<{ rows: T[] }>(http.get(`/ledger/${ledgerType}/print`, { ...currentRequestScope(), params }))
}

export function exportFinancialReport(params: {
  tenantCode: string
  year: number
  month: number
  periodType?: string
  templateCode?: string
  reportKind: 'balance-sheet' | 'profit-statement' | 'cash-flow-statement'
  format: 'csv' | 'xlsx'
}) {
  return unwrap<LedgerFileResult>(http.get('/reports/export', { params }))
}

export function exportFinancialReportSnapshot(snapshotId: string, format: 'csv' | 'xlsx') {
  return unwrap<LedgerFileResult>(http.get(`/reports/snapshots/${encodeURIComponent(snapshotId)}/export`, { params: { format } }))
}

export function exportFinancialReportsBatch(payload: {
  tenantCode: string
  reportKind: 'balance-sheet' | 'profit-statement' | 'cash-flow-statement'
  items: Array<{
    snapshotId?: string
    year: number
    month: number
    periodType?: string
    templateCode?: string
  }>
}) {
  return unwrap<LedgerFileResult>(http.post('/reports/batch-export', payload))
}

export function recordFinancialReportPrint(payload: {
  tenantCode: string
  year: number
  month: number
  reportKind: string
  periodType: string
  snapshotId?: string
}) {
  return unwrap<string>(http.post('/reports/print-audit', null, { params: payload }))
}

export function recordReportTemplateOutput(templateCode: string, tenantCode: string, operation: 'export' | 'print') {
  return unwrap<string>(http.post('/report-templates/' + templateCode + '/output-audit', null, {
    params: { tenantCode, operation }
  }))
}

export function getBalanceSheet(tenantCode: string, year: number, month: number, periodType = 'MONTH', templateCode = '') {
  return unwrap<FinancialReportResult>(http.get('/reports/balance-sheet', { params: { tenantCode, year, month, periodType, templateCode: templateCode || undefined } }))
}

export function getProfitStatement(tenantCode: string, year: number, month: number, periodType = 'MONTH', templateCode = '') {
  return unwrap<FinancialReportResult>(http.get('/reports/profit-statement', { params: { tenantCode, year, month, periodType, templateCode: templateCode || undefined } }))
}

export function getCashFlowStatement(tenantCode: string, year: number, month: number, periodType = 'MONTH', templateCode = '') {
  return unwrap<FinancialReportResult>(http.get('/reports/cash-flow-statement', { params: { tenantCode, year, month, periodType, templateCode: templateCode || undefined } }))
}

export function saveCashFlowManualItem(payload: CashFlowManualItemPayload) {
  return unwrap<FinancialReportResult>(http.put('/reports/cash-flow-statement/manual-items', payload))
}

export function listFinancialReportSnapshots(tenantCode: string, year: number, month?: number) {
  return unwrap<FinancialReportResult[]>(http.get('/reports/snapshots', { params: { tenantCode, year, month } }))
}

export function generateFinancialReport(
  tenantCode: string,
  year: number,
  month: number,
  reportKind: 'balance-sheet' | 'profit-statement' | 'cash-flow-statement',
  periodType = 'MONTH',
  templateCode = ''
) {
  return unwrap<FinancialReportResult>(http.post('/reports/generate', null, {
    params: { tenantCode, year, month, reportKind, periodType, templateCode: templateCode || undefined }
  }))
}

export function importFinancialReportSnapshot(payload: {
  tenantCode: string
  year: number
  month: number
  reportKind: 'balance-sheet' | 'profit-statement' | 'cash-flow-statement'
  periodType: string
  templateCode: string
  file: File
}) {
  const form = new FormData()
  form.append('file', payload.file)
  return unwrap<FinancialReportResult>(http.post('/reports/import', form, {
    params: {
      tenantCode: payload.tenantCode,
      year: payload.year,
      month: payload.month,
      reportKind: payload.reportKind,
      periodType: payload.periodType,
      templateCode: payload.templateCode
    }
  }))
}

export function reviewFinancialReportSnapshot(snapshotId: string) {
  return unwrap<FinancialReportResult>(http.post(`/reports/snapshots/${encodeURIComponent(snapshotId)}/review`))
}

export function lockFinancialReportSnapshot(snapshotId: string) {
  return unwrap<FinancialReportResult>(http.post(`/reports/snapshots/${encodeURIComponent(snapshotId)}/lock`))
}

export function unlockFinancialReportSnapshot(snapshotId: string) {
  return unwrap<FinancialReportResult>(http.post(`/reports/snapshots/${encodeURIComponent(snapshotId)}/unlock`))
}

export function voidFinancialReportSnapshot(snapshotId: string) {
  return unwrap<FinancialReportResult>(http.post(`/reports/snapshots/${encodeURIComponent(snapshotId)}/void`))
}

export function listReportTemplates(params: { tenantCode: string; reportType?: string; source?: string; status?: string }) {
  return unwrap<ReportTemplateRecord[]>(http.get('/report-templates', { params }))
}

export interface SystemReportInitialDefinitionOption {
  templateCode: string
  templateName: string
  accountingStandard: 'enterprise' | 'small'
  initialDefinitionSha256: string
}

export function listSystemReportInitialDefinitions() {
  return unwrap(http.request<ApiEnvelope<SystemReportInitialDefinitionOption[]>>({
    ...currentRequestScope(),
    method: 'get',
    url: '/report-templates/system/initial-definitions'
  }))
}

export function listReportGenerationRules(tenantCode: string) {
  return unwrap<ReportGenerationRule[]>(http.get('/report-templates/generation-rules', { params: { tenantCode } }))
}

export function updateReportGenerationRuleStatus(
  tenantCode: string,
  templateCode: string,
  enabled: boolean
) {
  return unwrap<ReportGenerationRule>(
    http.put(
      `/report-templates/${encodeURIComponent(templateCode)}/generation-rule/status`,
      null,
      { params: { tenantCode, enabled } }
    )
  )
}

export function saveReportGenerationRule(
  tenantCode: string,
  templateCode: string,
  payload: ReportGenerationRuleSavePayload
) {
  return unwrap<ReportGenerationRule>(http.put(
    `/report-templates/${encodeURIComponent(templateCode)}/generation-rule`,
    payload,
    { params: { tenantCode } }
  ))
}

export function getReportTemplate(templateCode: string, tenantCode: string) {
  return unwrap<ReportTemplateDetail>(http.get(`/report-templates/${encodeURIComponent(templateCode)}`, { params: { tenantCode } }))
}

export function copyReportTemplate(templateCode: string, tenantCode: string, expectedSourceVersion?: string) {
  return unwrap<ReportTemplateRecord>(http.request<ApiEnvelope<ReportTemplateRecord>>({
    ...currentRequestScope(), method: 'post', url: `/report-templates/${encodeURIComponent(templateCode)}/copy`,
    params: { tenantCode, expectedSourceVersion }
  }))
}

export function createReportTemplateFromPreset(
  templateCode: string,
  tenantCode: string,
  payload: { templateName: string; lines: ReportTemplateLine[] },
  expectedSourceVersion?: string
) {
  return unwrap<ReportTemplateRecord>(http.request<ApiEnvelope<ReportTemplateRecord>>({
    ...currentRequestScope(), method: 'post', url: `/report-templates/${encodeURIComponent(templateCode)}/create`,
    data: payload, params: { tenantCode, expectedSourceVersion }
  }))
}

export function isReportTemplateSourceVersionConflict(error: unknown) {
  return axios.isAxiosError<ApiEnvelope<unknown>>(error)
    && error.response?.status === 409 && String(error.response.data?.code) === '409102'
}

export function deleteReportTemplate(templateCode: string, tenantCode: string) {
  return unwrap<void>(http.delete(`/report-templates/${encodeURIComponent(templateCode)}`, { params: { tenantCode } }))
}

export function duplicateReportTemplate(templateCode: string, tenantCode: string) {
  return unwrap<ReportTemplateRecord>(http.post(`/report-templates/${encodeURIComponent(templateCode)}/duplicate`, null, { params: { tenantCode } }))
}

export function importReportTemplate(tenantCode: string, payload: ReportTemplateImportPayload) {
  return unwrap<ReportTemplateDetail>(http.post('/report-templates/import', payload, { params: { tenantCode } }))
}

export function importReportTemplateFile(tenantCode: string, payload: { templateName: string; accountingStandard: string; reportType: string; file: File }) {
  const form = new FormData()
  form.append('templateName', payload.templateName)
  form.append('accountingStandard', payload.accountingStandard)
  form.append('reportType', payload.reportType)
  form.append('file', payload.file)
  return unwrap<ReportTemplateDetail>(http.post('/report-templates/import/file', form, { params: { tenantCode } }))
}

export function getReportTemplateColumnSettings(templateCode: string, tenantCode: string) {
  return unwrap<ReportTemplateColumnSetting>(http.get(`/report-templates/${encodeURIComponent(templateCode)}/columns`, { params: { tenantCode } }))
}

export function saveReportTemplateColumnSettings(templateCode: string, tenantCode: string, visibleColumns: string[]) {
  return unwrap<ReportTemplateColumnSetting>(http.put(`/report-templates/${encodeURIComponent(templateCode)}/columns`, { visibleColumns }, { params: { tenantCode } }))
}

export function enableReportTemplate(templateCode: string, tenantCode: string) {
  return unwrap<ReportTemplateRecord>(http.post(`/report-templates/${encodeURIComponent(templateCode)}/enable`, null, { params: { tenantCode } }))
}

export function disableReportTemplate(templateCode: string, tenantCode: string) {
  return unwrap<ReportTemplateRecord>(http.post(`/report-templates/${encodeURIComponent(templateCode)}/disable`, null, { params: { tenantCode } }))
}

export function saveReportTemplateDraft(templateCode: string, tenantCode: string, payload: { templateName: string; lines: ReportTemplateLine[] }) {
  return unwrap<ReportTemplateDetail>(http.put(`/report-templates/${encodeURIComponent(templateCode)}/draft`, payload, { params: { tenantCode } }))
}

export function publishReportTemplate(templateCode: string, tenantCode: string, initialDefinitionSha256?: string) {
  const url = `/report-templates/${encodeURIComponent(templateCode)}/publish`
  const params = { tenantCode }
  if (initialDefinitionSha256 === undefined) {
    return unwrap<ReportTemplateDetail>(http.post(url, null, { params }))
  }
  // 首发确认绑定发起时的登录实例，避免切换会话后用新身份提交旧候选。
  return unwrap(http.request<ApiEnvelope<ReportTemplateDetail>>({
    ...currentRequestScope(), method: 'post', url, params, data: { initialDefinitionSha256 }
  }))
}

export function previewReportTemplate(templateCode: string, tenantCode: string, versionCode?: string) {
  return unwrap<ReportTemplatePreview>(http.get(`/report-templates/${encodeURIComponent(templateCode)}/preview`, { params: { tenantCode, versionCode } }))
}

export function listReportTemplateVersions(templateCode: string, tenantCode: string) {
  return unwrap<ReportTemplateVersion[]>(http.get(`/report-templates/${encodeURIComponent(templateCode)}/versions`, { params: { tenantCode } }))
}

export function listPrintTemplates(tenantCode: string) {
  return unwrap<PrintTemplateListRecord[]>(http.get('/print-templates', { params: { tenantCode } }))
}

export function initializeSystemPrintPresets() {
  return unwrap<PrintTemplateListRecord[]>(http.post('/print-templates/system-presets/initialize'))
}

export async function readPrintDesignFont(tenantCode: string, signal: AbortSignal) {
  const response = await http.request<ArrayBuffer>({
    ...currentRequestScope(), method: 'get', url: '/print-templates/design-resources/font',
    params: { tenantCode }, responseType: 'arraybuffer', signal
  })
  if (String(response.headers['content-type']).split(';')[0].trim().toLowerCase() !== 'font/ttf'
    || !(response.data instanceof ArrayBuffer)) {
    throw new Error('打印字体资源暂不可用')
  }
  return response.data
}

export interface PrintImageUpload {
  resourceId: string
  resourceSha256: string
  mediaType: 'image/png' | 'image/jpeg'
  widthPx: number
  heightPx: number
  bytes: number
}

export function uploadPrintTemplateImage(tenantCode: string, templateId: string, file: File, signal: AbortSignal) {
  const data = new FormData()
  data.set('file', file)
  return unwrap<PrintImageUpload>(http.request<ApiEnvelope<PrintImageUpload>>({
    ...currentRequestScope(), method: 'post', signal,
    url: `/print-templates/${encodeURIComponent(templateId)}/image-resources`,
    params: { tenantCode }, data
  }))
}

export async function readPrintTemplateImage(tenantCode: string, templateId: string, resourceId: string,
  versionId: string | undefined, signal: AbortSignal) {
  const response = await http.request<ArrayBuffer>({
    ...currentRequestScope(), method: 'get', responseType: 'arraybuffer', signal,
    url: `/print-templates/${encodeURIComponent(templateId)}/image-resources/${encodeURIComponent(resourceId)}/content`,
    params: { tenantCode, versionId }
  })
  const mediaType = String(response.headers['content-type']).split(';')[0].trim().toLowerCase()
  if ((mediaType !== 'image/png' && mediaType !== 'image/jpeg') || !(response.data instanceof ArrayBuffer)
    || response.data.byteLength === 0 || response.data.byteLength > 8 * 1024 * 1024) {
    throw new Error('打印图片资源暂不可用')
  }
  return { mediaType, bytes: response.data }
}

export function createPrintTemplate(tenantCode: string, data: PrintTemplateCreateCommand) {
  return unwrap<PrintTemplateListRecord>(http.request<ApiEnvelope<PrintTemplateListRecord>>({
    ...currentRequestScope(), method: 'post', url: '/print-templates', params: { tenantCode }, data
  }))
}

export function getPrintTemplateDetail(tenantCode: string, templateId: string) {
  return unwrap<PrintTemplateListRecord>(http.request<ApiEnvelope<PrintTemplateListRecord>>({
    ...currentRequestScope(), method: 'get', url: `/print-templates/${encodeURIComponent(templateId)}`,
    params: { tenantCode, identityKind: 'ID' }
  }))
}

export function listPrintTemplateVersions(tenantCode: string, templateId: string, page: number, pageSize: number) {
  type Page = { records: PrintTemplateVersion[]; total: string; page: number; pageSize: number }
  return unwrap<Page>(http.request<ApiEnvelope<Page>>({
    ...currentRequestScope(), method: 'get', url: `/print-templates/${encodeURIComponent(templateId)}/versions`,
    params: { tenantCode, page, pageSize }
  }))
}

export function getPrintTemplateVersion(tenantCode: string, templateId: string, versionId: string) {
  return unwrap<PrintTemplateVersionDetail>(http.request<ApiEnvelope<PrintTemplateVersionDetail>>({
    ...currentRequestScope(), method: 'get',
    url: `/print-templates/${encodeURIComponent(templateId)}/versions/${encodeURIComponent(versionId)}`,
    params: { tenantCode }
  }))
}

export function copyPrintTemplate(templateCode: string, tenantCode: string) {
  return unwrap<PrintTemplateRecord>(http.post(`/print-templates/${encodeURIComponent(templateCode)}/copy`, null, { params: { tenantCode } }))
}

export function enablePrintTemplate(templateCode: string, tenantCode: string) {
  return unwrap<PrintTemplateRecord>(http.put(`/print-templates/${encodeURIComponent(templateCode)}/enable`, null, { params: { tenantCode } }))
}

export function disablePrintTemplate(templateCode: string, tenantCode: string) {
  return unwrap<PrintTemplateRecord>(http.put(`/print-templates/${encodeURIComponent(templateCode)}/disable`, null, { params: { tenantCode } }))
}

export function setDefaultPrintTemplate(templateCode: string, tenantCode: string) {
  return unwrap<PrintTemplateRecord>(http.put(`/print-templates/${encodeURIComponent(templateCode)}/default`, null, { params: { tenantCode } }))
}

export function updatePrintTemplate(templateCode: string, tenantCode: string, data: {
  templateName: string; components: string[]; expectedVersion: string
}) {
  return unwrap<PrintTemplateRecord>(http.request<ApiEnvelope<PrintTemplateRecord>>({
    ...currentRequestScope(), method: 'put', url: `/print-templates/${encodeURIComponent(templateCode)}`,
    params: { tenantCode, identityKind: 'CODE' }, data
  }))
}

export function updatePrintTemplateLayout(tenantCode: string, templateId: string, data: {
  templateName: string
  expectedVersion: string
  layoutJson: string
}) {
  return unwrap<PrintTemplateListRecord>(http.request<ApiEnvelope<PrintTemplateListRecord>>({
    ...currentRequestScope(), method: 'put', url: `/print-templates/${encodeURIComponent(templateId)}`,
    params: { tenantCode, identityKind: 'ID' }, data
  }))
}

export function deletePrintTemplate(templateCode: string, tenantCode: string) {
  return unwrap<void>(http.delete(`/print-templates/${encodeURIComponent(templateCode)}`, { params: { tenantCode } }))
}

export function previewPrintTemplate(payload: { tenantCode: string; templateCode: string; voucherIds: string[] }) {
  return unwrap<PrintTemplatePreview>(http.post('/print-templates/preview', payload))
}

export function listExternalCredentials() {
  return unwrap<ExternalCredentialRecord[]>(http.get('/external/credentials'))
}

export function createExternalCredential(payload: ExternalCredentialCreatePayload) {
  return unwrap<ExternalCredentialCreatedRecord>(http.post('/external/credentials', payload))
}

export function updateExternalCredentialMetadata(credentialId: number, payload: { systemName: string; preparerName?: string; description?: string }) {
  return unwrap<ExternalCredentialRecord>(http.put(`/external/credentials/${credentialId}`, payload))
}

export function setExternalCredentialEnabled(credentialId: number, enabled: boolean) {
  return unwrap<ExternalCredentialRecord>(http.put(`/external/credentials/${credentialId}/enabled`, { enabled }))
}

export function setExternalCredentialQueryEnabled(credentialId: number, allowQuery: boolean) {
  return unwrap<ExternalCredentialRecord>(http.put(`/external/credentials/${credentialId}/query-enabled`, { allowQuery }))
}

export function regenerateExternalCredential(credentialId: number) {
  return unwrap<ExternalCredentialCreatedRecord>(http.post(`/external/credentials/${credentialId}/regenerate`))
}

export function rotateExternalCredential(credentialId: number) {
  return regenerateExternalCredential(credentialId)
}

export function emergencyRevokeExternalCredential(credentialId: number) {
  return unwrap<ExternalCredentialCreatedRecord>(http.post(`/external/credentials/${credentialId}/emergency-regenerate`))
}

export function listExternalDocumentTypes() {
  return unwrap<ExternalDocumentTypeRecord[]>(http.get('/external/document-types'))
}

export function createExternalDocumentType(payload: ExternalDocumentTypeCreatePayload) {
  return unwrap<ExternalDocumentTypeRecord>(http.post('/external/document-types', payload))
}

export function getExternalDocumentType(code: string, schemaVersion: number) {
  return unwrap<ExternalDocumentTypeRecord>(http.get(`/external/document-types/${encodeURIComponent(code)}/${schemaVersion}`))
}

export function updateExternalDocumentType(code: string, schemaVersion: number, payload: ExternalDocumentTypeCreatePayload) {
  return unwrap<ExternalDocumentTypeRecord>(http.put(`/external/document-types/${encodeURIComponent(code)}/${schemaVersion}`, payload))
}

export function publishExternalDocumentType(code: string, schemaVersion: number) {
  return unwrap<ExternalDocumentTypeRecord>(http.post(`/external/document-types/${encodeURIComponent(code)}/${schemaVersion}/publish`))
}

export function copyExternalDocumentType(code: string, schemaVersion: number) {
  return unwrap<ExternalDocumentTypeRecord>(http.post(`/external/document-types/${encodeURIComponent(code)}/${schemaVersion}/copy`))
}

export function retireExternalDocumentType(code: string, schemaVersion: number) {
  return unwrap<ExternalDocumentTypeRecord>(http.post(`/external/document-types/${encodeURIComponent(code)}/${schemaVersion}/retire`))
}

export function deleteExternalDocumentTypeDraft(code: string, schemaVersion: number) {
  return unwrap<void>(http.delete(`/external/document-types/${encodeURIComponent(code)}/${schemaVersion}`))
}

export function listExternalDocumentTypeReferences(code: string, schemaVersion: number) {
  return unwrap<NonNullable<ExternalDocumentTypeRecord['references']>>(http.get(`/external/document-types/${encodeURIComponent(code)}/${schemaVersion}/references`))
}

export function listExternalRuleVersions() {
  return unwrap<ExternalRuleVersionRecord[]>(http.get('/external/mapping-rules/versions'))
}

export function getExternalRuleVersion(versionId: number) {
  return unwrap<ExternalRuleVersionRecord>(http.get(`/external/mapping-rules/versions/${versionId}`))
}

export function createExternalRuleVersion(payload: ExternalRuleVersionDraftPayload) {
  return unwrap<ExternalRuleVersionRecord>(http.post('/external/mapping-rules/versions', payload))
}

export function updateExternalRuleVersion(versionId: number, payload: ExternalRuleVersionDraftPayload) {
  return unwrap<ExternalRuleVersionRecord>(http.put(`/external/mapping-rules/versions/${versionId}`, payload))
}

export function deleteExternalRuleDraft(versionId: number) {
  return unwrap<void>(http.delete(`/external/mapping-rules/versions/${versionId}`))
}

export function retireExternalRuleVersion(versionId: number) {
  return unwrap<ExternalRuleVersionRecord>(http.post(`/external/mapping-rules/versions/${versionId}/retire`))
}

export function publishExternalRuleVersion(versionId: number) {
  return unwrap<ExternalRuleVersionRecord>(http.post(`/external/mapping-rules/versions/${versionId}/publish`))
}

export function copyExternalRuleVersion(versionId: number) {
  return unwrap<ExternalRuleVersionRecord>(http.post(`/external/mapping-rules/versions/${versionId}/copy`))
}

export function simulateExternalRuleVersion(versionId: number, payload: { amount: number; taxAmount: number; details: unknown[]; businessDate?: string }) {
  return unwrap<ExternalRuleSimulationRecord>(http.post(`/external/mapping-rules/versions/${versionId}/simulate`, payload))
}

export function listExternalDocuments(params?: ExternalDocumentListParams) {
  return unwrap<ExternalDocumentSummaryRecord[]>(http.get('/external/documents', { params }))
}

export function getExternalDocumentFilterOptions() {
  return unwrap<ExternalDocumentFilterOptionsRecord>(http.get('/external/documents/filter-options'))
}

export function getExternalDocumentDetail(documentId: number) {
  return unwrap<ExternalDocumentDetailRecord>(http.get(`/external/documents/${documentId}`))
}

export function listExternalExceptions(limit = 100) {
  return unwrap<ExternalExceptionRecord[]>(http.get('/external/exceptions', { params: { limit } }))
}

export function reprocessExternalException(eventId: number) {
  return unwrap<unknown>(http.post(`/external/exceptions/${eventId}/reprocess`))
}

export function takeOverExternalDocument(documentId: number) {
  return unwrap<void>(http.post(`/external/exceptions/documents/${documentId}/takeover`))
}

export function restoreExternalDocumentManagement(documentId: number, eventId: number) {
  return unwrap<void>(http.post(`/external/exceptions/documents/${documentId}/restore`, { eventId, confirmed: true }))
}

export function listExternalCallLogs(params?: { source?: string; callType?: string; success?: boolean; startTime?: string; endTime?: string; page?: number; pageSize?: number }) {
  return unwrap<ExternalCallLogPageRecord>(http.get('/external/call-logs', { params }))
}

export function exportExternalCallLogs(params?: { source?: string; callType?: string; success?: boolean; startTime?: string; endTime?: string }) {
  return unwrap<LedgerFileResult>(http.post('/external/call-logs/export', null, { params }))
}

export function listExternalUnknownCodePolicies() {
  return unwrap<ExternalUnknownCodePolicyRecord[]>(http.get('/external/unknown-code-policies'))
}

export function saveExternalUnknownCodePolicies(payload: Array<{ dimensionType: string; mode: 'BLOCK' | 'AUTO_CREATE' }>) {
  return unwrap<ExternalUnknownCodePolicyRecord[]>(http.put('/external/unknown-code-policies', payload))
}

export function listExternalMappingRules() {
  return unwrap<ExternalMappingRuleRecord[]>(http.get('/external/mapping-rules'))
}

export function createExternalMappingRule(payload: Omit<ExternalMappingRuleRecord, 'ruleId' | 'tenantCode'>) {
  return unwrap<ExternalMappingRuleRecord>(http.post('/external/mapping-rules', payload))
}

export function updateExternalMappingRule(ruleId: number, payload: Omit<ExternalMappingRuleRecord, 'ruleId' | 'tenantCode'>) {
  return unwrap<ExternalMappingRuleRecord>(http.put(`/external/mapping-rules/${ruleId}`, payload))
}

export function setExternalMappingRuleEnabled(ruleId: number, enabled: boolean) {
  return unwrap<ExternalMappingRuleRecord>(http.put(`/external/mapping-rules/${ruleId}/enabled`, { enabled }))
}

export function deleteExternalMappingRule(ruleId: number) {
  return unwrap<void>(http.delete(`/external/mapping-rules/${ruleId}`))
}

export function listExternalCodeMappings() {
  return unwrap<ExternalCodeMappingRecord[]>(http.get('/external/code-mappings'))
}

export function listExternalCodeMappingSources() {
  return unwrap<ExternalCodeMappingSourceOption[]>(http.get('/external/code-mappings/sources'))
}

export function createExternalCodeMapping(payload: { source: string; dimensionType: string; externalCode: string; externalName: string; targetValueId: string }) {
  return unwrap<ExternalCodeMappingRecord>(http.post('/external/code-mappings', payload))
}

export function updateExternalCodeMapping(mappingId: number, payload: { source: string; dimensionType: string; externalCode: string; externalName: string; targetValueId: string }) {
  return unwrap<ExternalCodeMappingRecord>(http.put(`/external/code-mappings/${mappingId}`, payload))
}

export function getExternalCodeMappingDetail(mappingId: number) {
  return unwrap<ExternalCodeMappingRecord>(http.get(`/external/code-mappings/${mappingId}`))
}

export function confirmExternalCodeMapping(mappingId: number) {
  return unwrap<ExternalCodeMappingRecord>(http.post(`/external/code-mappings/${mappingId}/confirm`))
}

export function listExternalCodeMappingReferences(mappingId: number) {
  return unwrap<ExternalCodeMappingReferenceRecord[]>(http.get(`/external/code-mappings/${mappingId}/references`))
}

export function retireExternalCodeMapping(mappingId: number) {
  return unwrap<ExternalCodeMappingRecord>(http.post(`/external/code-mappings/${mappingId}/retire`))
}

export function deleteExternalCodeMapping(mappingId: number) {
  return unwrap<void>(http.delete(`/external/code-mappings/${mappingId}`))
}
