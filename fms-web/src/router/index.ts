import { createRouter, createWebHistory } from 'vue-router'
import { isAxiosError } from 'axios'
import LoginView from '../views/login-view.vue'
import ChangePasswordView from '../views/change-password-view.vue'
import MainLayout from '../views/main-layout.vue'
import ForbiddenView from '../views/forbidden-view.vue'
import TenantView from '../views/tenant-view.vue'
import EnterpriseInformationView from '../views/enterprise-info-view.vue'
import { getCurrentUser, getFixedAssetLabelTarget, getTenantSelfSummaryAccess } from '../api/p1'
import { refreshTenantQueryContext, tenantQueryContext } from '../utils/tenant-query-context'
import { applyCrossTenantTheme, clearTenantTheme, refreshTenantTheme } from '../utils/tenant-theme'
import { authenticatedLandingPath, crossVoucherReviewPermissions, enterpriseInformationNavigation } from './navigation'
import { CROSS_SESSION_STORAGE_KEY, crossTenantLandingPath, isCrossTenantSession, readCrossTenantSession } from '../utils/cross-tenant-session'
import { assetLabelPath, readAssetLabelTarget } from '../utils/asset-label-navigation'
import UserRoleView from '../views/user-role-view.vue'
import WecomView from '../views/wecom-integration-view.vue'
import SubjectView from '../views/subject-view.vue'
import AuxiliaryView from '../views/auxiliary-view.vue'
import InitialBalanceView from '../views/initial-balance-view.vue'
import PeriodView from '../views/period-view.vue'
import VoucherView from '../views/voucher-view.vue'
import VoucherTypeView from '../views/voucher-type-view.vue'
import VoucherSummaryView from '../views/voucher-summary-view.vue'
import VoucherTemplateView from '../views/voucher-template-view.vue'
import LedgerBalanceView from '../views/ledger-balance-view.vue'
import LedgerGeneralView from '../views/ledger-general-view.vue'
import LedgerDetailView from '../views/ledger-detail-view.vue'
import LedgerJournalView from '../views/ledger-journal-view.vue'
import FinancialReportView from '../views/financial-report-view.vue'
import ReportTemplateView from '../views/report-template-view.vue'
import PrintTemplateView from '../views/print-template-view.vue'
import AssetCategoryView from '../views/asset-category-view.vue'
import FixedAssetView from '../views/fixed-asset-view.vue'
import AssetDepreciationView from '../views/asset-depreciation-view.vue'
import AssetInventoryView from '../views/asset-inventory-view.vue'
import AssetReportView from '../views/asset-report-view.vue'
import FundAccountView from '../views/fund-account-view.vue'
import FundTransactionView from '../views/fund-transaction-view.vue'
import BankReconciliationView from '../views/bank-reconciliation-view.vue'
import CrossAuthorizationView from '../views/cross-authorization-view.vue'
import NoticeCenterView from '../views/notice-center-view.vue'
import AuditLogView from '../views/audit-log-view.vue'
import ExternalCodeMappingView from '../views/external-code-mapping-view.vue'
import ExternalCredentialView from '../views/external-credential-view.vue'
import ExternalCallLogView from '../views/external-call-log-view.vue'
import ExternalMappingRuleView from '../views/external-mapping-rule-view.vue'
import ExternalDocumentView from '../views/external-document-view.vue'
import ExternalExceptionView from '../views/external-exception-view.vue'
import { evaluateRouteAccess } from './guard'
import { assetCategoryNavigation, assetDepreciationNavigation, assetInventoryNavigation, assetReportNavigation, auditLogNavigation, bankReconciliationNavigation, externalCallLogNavigation, externalCredentialNavigation, externalDocumentNavigation, externalExceptionNavigation, externalMappingRuleNavigation, fixedAssetNavigation, fundAccountNavigation, fundTransactionNavigation, ledgerBalanceNavigation, ledgerDetailNavigation, ledgerGeneralNavigation, ledgerJournalNavigation, printTemplateNavigation, reportBalanceNavigation, reportCashFlowNavigation, reportProfitNavigation, reportTemplateNavigation, voucherTemplateNavigation } from './navigation'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', component: LoginView },
    { path: '/change-password', component: ChangePasswordView, meta: { requiresAuth: true, forceChangeAllowed: true } },
    { path: '/403', component: ForbiddenView },
    {
      path: '/',
      component: MainLayout,
      meta: { requiresAuth: true },
      children: [
        {
          path: enterpriseInformationNavigation.routePath, component: EnterpriseInformationView,
          meta: { requiresAuth: true, permissions: [] },
          beforeEnter: async () => {
            const generation = tenantQueryContext.generation
            if (tenantQueryContext.changing || window.localStorage.getItem('fms_tenant') === 'system') return '/403'
            try {
              const result = await getTenantSelfSummaryAccess()
              return generation === tenantQueryContext.generation && !tenantQueryContext.changing && result.available === true ? true : '/403'
            } catch { return '/403' }
          }
        },
        { path: 'tenants', component: TenantView, meta: { permissions: ['tenant:view', 'tenant:config', 'tenant:export'] } },
        { path: 'users-roles', component: UserRoleView, meta: { permissions: ['user:view', 'user:create', 'role:view'] } },
        { path: 'wecom', component: WecomView, meta: { permissions: ['wecom:config', 'wecom:sync'] } },
        { path: 'cross-authorizations', component: CrossAuthorizationView, meta: { permissions: ['cross:manage', 'cross:assign'] } },
        { path: 'notifications', component: NoticeCenterView },
        { path: 'external-code-mappings', component: ExternalCodeMappingView, meta: { permissions: ['external:code_mapping:manage'] } },
        { path: 'external-credentials', component: ExternalCredentialView, meta: { permissions: [...externalCredentialNavigation.permissions] } },
        { path: 'external-call-logs', component: ExternalCallLogView, meta: { permissions: [...externalCallLogNavigation.permissions] } },
        { path: 'external-mapping-rules', component: ExternalMappingRuleView, meta: { permissions: [...externalMappingRuleNavigation.permissions] } },
        { path: 'external-documents', component: ExternalDocumentView, meta: { permissions: [...externalDocumentNavigation.permissions] } },
        { path: 'external-exceptions', component: ExternalExceptionView, meta: { permissions: [...externalExceptionNavigation.permissions] } },
        { path: auditLogNavigation.routePath, component: AuditLogView, meta: { permissions: [...auditLogNavigation.permissions] } },
        { path: 'subject', component: SubjectView, meta: { permissions: ['subject:view'] } },
        { path: 'auxiliary', component: AuxiliaryView, meta: {
          permissions: ['auxiliary:view', 'auxiliary:system_manage', 'auxiliary_rule_template:manage']
        } },
        { path: 'voucher-types', component: VoucherTypeView, meta: { permissions: ['voucher:view'] } },
        { path: 'voucher-summaries', component: VoucherSummaryView, meta: { permissions: ['voucher:create'] } },
        { path: voucherTemplateNavigation.routePath, component: VoucherTemplateView, meta: { permissions: [...voucherTemplateNavigation.permissions] } },
        { path: assetCategoryNavigation.routePath, component: AssetCategoryView, meta: { permissions: [...assetCategoryNavigation.permissions] } },
        { path: fixedAssetNavigation.routePath, component: FixedAssetView, meta: { permissions: [...fixedAssetNavigation.permissions] } },
        { path: assetDepreciationNavigation.routePath, component: AssetDepreciationView, meta: { permissions: [...assetDepreciationNavigation.permissions] } },
        { path: assetInventoryNavigation.routePath, component: AssetInventoryView, meta: { permissions: [...assetInventoryNavigation.permissions] } },
        { path: assetReportNavigation.routePath, component: AssetReportView, meta: { permissions: [...assetReportNavigation.permissions] } },
        { path: fundAccountNavigation.routePath, component: FundAccountView, meta: { permissions: [...fundAccountNavigation.permissions] } },
        { path: fundTransactionNavigation.routePath, component: FundTransactionView, meta: { permissions: [...fundTransactionNavigation.permissions] } },
        { path: bankReconciliationNavigation.routePath, component: BankReconciliationView, meta: { permissions: [...bankReconciliationNavigation.permissions] } },
        { path: 'initial-balance', component: InitialBalanceView, meta: { permissions: ['balance:view'] } },
        { path: 'period', component: PeriodView, meta: { permissions: ['period:view'] } },
        { path: 'vouchers', name: 'vouchers', component: VoucherView, meta: { permissions: ['voucher:view'] } },
        { path: ledgerBalanceNavigation.routePath, component: LedgerBalanceView, meta: { permissions: [...ledgerBalanceNavigation.permissions] } },
        { path: ledgerGeneralNavigation.routePath, component: LedgerGeneralView, meta: { permissions: [...ledgerGeneralNavigation.permissions] } },
        { path: ledgerDetailNavigation.routePath, component: LedgerDetailView, meta: { permissions: [...ledgerDetailNavigation.permissions] } },
        { path: ledgerJournalNavigation.routePath, component: LedgerJournalView, meta: { permissions: [...ledgerJournalNavigation.permissions] } },
        { path: reportBalanceNavigation.routePath, component: FinancialReportView, meta: { permissions: [...reportBalanceNavigation.permissions], reportKind: 'balance-sheet' } },
        { path: reportProfitNavigation.routePath, component: FinancialReportView, meta: { permissions: [...reportProfitNavigation.permissions], reportKind: 'profit-statement' } },
        { path: reportCashFlowNavigation.routePath, component: FinancialReportView, meta: { permissions: [...reportCashFlowNavigation.permissions], reportKind: 'cash-flow-statement' } },
        { path: reportTemplateNavigation.routePath, component: ReportTemplateView, meta: { permissions: [...reportTemplateNavigation.permissions] } },
        { path: printTemplateNavigation.routePath, component: PrintTemplateView, meta: { permissions: [...printTemplateNavigation.permissions] } }
      ]
    }
  ]
})

let currentNavigation: AbortController | undefined

router.beforeEach(async (to) => {
  currentNavigation?.abort()
  currentNavigation = undefined
  if (!to.meta.requiresAuth || to.meta.forceChangeAllowed) clearTenantTheme()
  if (!to.meta.requiresAuth) return true
  if (tenantQueryContext.changing) return false

  const storage = window.localStorage
  const token = storage.getItem('fms_token')
  const assetLabelTarget = to.path === assetLabelPath ? readAssetLabelTarget(to.query) : null
  const loginForTarget = () => assetLabelTarget ? { path: '/login', query: assetLabelTarget } : '/login'
  // 只保留资产二维码的固定查询字段，不接受任意登录跳转地址。
  if (!token) return loginForTarget()
  if (to.meta.forceChangeAllowed) return isCrossTenantSession(storage) ? '/403' : true
  if (storage.getItem('fms_force_change_password') === 'true') {
    return assetLabelTarget && storage.getItem('fms_tenant') === assetLabelTarget.tenantCode
      ? { path: '/change-password', query: assetLabelTarget } : '/change-password'
  }

  const generation = tenantQueryContext.generation
  const tenant = storage.getItem('fms_tenant')
  const instance = storage.getItem('fms_login_instance')
  const source = storage.getItem('fms_auth_source')
  const crossReference = storage.getItem(CROSS_SESSION_STORAGE_KEY)
  const permissionsBeforeRead = storage.getItem('fms_permissions')
  const tenantsBeforeRead = storage.getItem('fms_auth_tenants')
  const controller = new AbortController()
  currentNavigation = controller
  const current = () => !controller.signal.aborted && !tenantQueryContext.changing
    && generation === tenantQueryContext.generation && tenant === storage.getItem('fms_tenant')
    && instance === storage.getItem('fms_login_instance')
    && source === storage.getItem('fms_auth_source') && crossReference === storage.getItem(CROSS_SESSION_STORAGE_KEY)

  try {
    const me = await getCurrentUser(controller.signal)
    if (!current()) return false
    if (!tenant || me?.user?.tenantCode !== tenant || !Array.isArray(me.permissions)
        || me.permissions.some(permission => typeof permission !== 'string' || permission.length === 0)
        || !Array.isArray(me.tenants) || me.tenants.some(row => !row || typeof row.tenantCode !== 'string'
          || typeof row.tenantName !== 'string' || typeof row.status !== 'string' || typeof row.defaultTenant !== 'boolean')) {
      return { path: '/403', query: { reason: 'session' } }
    }

    const cross = readCrossTenantSession(storage)
    if (assetLabelTarget && (cross || me.user.tenantCode !== assetLabelTarget.tenantCode)) return '/403'
    const permissions = to.name === 'vouchers' && cross
      ? [...crossVoucherReviewPermissions] : to.meta.permissions as string[] | undefined
    const verifiedPermissions = JSON.stringify(me.permissions)
    const verifiedTenants = JSON.stringify(me.tenants)
    const access = evaluateRouteAccess({ requiresAuth: true, permissions, token, storedPermissions: verifiedPermissions })
    if (assetLabelTarget && access === true) {
      // 先核二维码目标的资产范围，再挂载可能加载普通列表的资产页面。
      await getFixedAssetLabelTarget(assetLabelTarget.assetId, assetLabelTarget.tenantCode, controller.signal)
      if (!current()) return false
    }
    if (tenant === 'system') clearTenantTheme()
    else if (cross) {
      if (access === true && cross.activeTenantCode === tenant) applyCrossTenantTheme(cross, instance)
      else clearTenantTheme()
    } else if (access === true && to.path !== '/') {
      await refreshTenantTheme(tenant, instance, current, controller.signal)
      if (!current()) return false
    }
    const storedPermissions = storage.getItem('fms_permissions')
    const storedTenants = storage.getItem('fms_auth_tenants')
    if (storedPermissions !== verifiedPermissions) {
      storage.setItem('fms_permissions', verifiedPermissions)
    }
    if (storedTenants !== verifiedTenants) {
      storage.setItem('fms_auth_tenants', verifiedTenants)
    }
    if (permissionsBeforeRead !== verifiedPermissions || storedPermissions !== verifiedPermissions
        || tenantsBeforeRead !== verifiedTenants || storedTenants !== verifiedTenants) {
      refreshTenantQueryContext()
    }
    if (to.path === '/') {
      const landing = cross ? crossTenantLandingPath(me.permissions) : authenticatedLandingPath(me.permissions)
      return landing === '/' ? '/tenants' : landing
    }
    return access
  } catch (error) {
    if (!current()) return false
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (status === 401 && isCrossTenantSession(storage) && storage.getItem('fms_token')) {
      return { path: '/403', query: { reason: 'session' } }
    }
    if (status === 401) return loginForTarget()
    return status === 403 ? '/403' : { path: '/403', query: { reason: 'session' } }
  } finally {
    if (currentNavigation === controller) currentNavigation = undefined
  }
})
