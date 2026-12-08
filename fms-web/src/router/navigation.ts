export const crossVoucherReviewPermissions = ['voucher:review'] as const

export const voucherTemplateNavigation = {
  routePath: 'voucher-templates',
  path: '/voucher-templates',
  label: '\u51ed\u8bc1\u6a21\u677f',
  permissions: ['voucher_template:view']
} as const

export const assetCategoryNavigation = {
  routePath: 'asset-categories',
  path: '/asset-categories',
  label: '\u8d44\u4ea7\u5206\u7c7b',
  permissions: ['asset:view', 'asset:manage']
} as const

export const fixedAssetNavigation = {
  routePath: 'fixed-assets',
  path: '/fixed-assets',
  label: '\u8d44\u4ea7\u5361\u7247',
  permissions: ['asset:view', 'asset:manage']
} as const

export const assetDepreciationNavigation = {
  routePath: 'asset-depreciation',
  path: '/asset-depreciation',
  label: '\u6298\u65e7\u7ba1\u7406',
  permissions: ['asset_depreciation:view']
} as const

export const assetInventoryNavigation = {
  routePath: 'asset-inventory',
  path: '/asset-inventory',
  label: '\u8d44\u4ea7\u76d8\u70b9',
  permissions: ['asset:view', 'asset:inventory']
} as const

export const assetReportNavigation = {
  routePath: 'asset-reports',
  path: '/asset-reports',
  label: '\u8d44\u4ea7\u62a5\u8868',
  permissions: ['asset:report:view', 'asset:export']
} as const

export const fundAccountNavigation = {
  routePath: 'fund-accounts',
  path: '/fund-accounts',
  label: '\u8d44\u91d1\u8d26\u6237',
  permissions: ['bank_account:view', 'settlement:view']
} as const

export const fundTransactionNavigation = {
  routePath: 'fund-transactions',
  path: '/fund-transactions',
  label: '\u8d44\u91d1\u6d41\u6c34',
  permissions: ['fund_flow:view']
} as const

export const bankReconciliationNavigation = {
  routePath: 'bank-reconciliation',
  path: '/bank-reconciliation',
  label: '\u94f6\u884c\u5bf9\u8d26',
  permissions: ['fund_reconciliation:manage']
} as const

export const ledgerBalanceNavigation = {
  routePath: 'ledger-balance',
  path: '/ledger-balance',
  label: '\u79d1\u76ee\u4f59\u989d\u8868',
  permissions: ['ledger:balance_view']
} as const

export const ledgerGeneralNavigation = {
  routePath: 'ledger-general',
  path: '/ledger-general',
  label: '\u603b\u8d26',
  permissions: ['ledger:general_view']
} as const

export const ledgerDetailNavigation = {
  routePath: 'ledger-detail',
  path: '/ledger-detail',
  label: '\u660e\u7ec6\u8d26',
  permissions: ['ledger:detail_view']
} as const

export const ledgerJournalNavigation = {
  routePath: 'ledger-journal',
  path: '/ledger-journal',
  label: '\u65e5\u8bb0\u8d26',
  permissions: ['ledger:journal_view']
} as const

export const reportBalanceNavigation = {
  routePath: 'report-balance',
  path: '/report-balance',
  label: '\u8d44\u4ea7\u8d1f\u503a\u8868',
  permissions: ['report:trial_view', 'report:formal_view', 'report:view']
} as const

export const reportProfitNavigation = {
  routePath: 'report-profit',
  path: '/report-profit',
  label: '\u5229\u6da6\u8868',
  permissions: ['report:trial_view', 'report:formal_view', 'report:view']
} as const

export const reportCashFlowNavigation = {
  routePath: 'report-cash-flow',
  path: '/report-cash-flow',
  label: '\u73b0\u91d1\u6d41\u91cf\u8868',
  permissions: ['report:trial_view', 'report:formal_view', 'report:view']
} as const

export const reportTemplateNavigation = {
  routePath: 'report-templates',
  path: '/report-templates',
  label: '\u62a5\u8868\u6a21\u677f',
  permissions: ['report:template_view', 'report:view']
} as const

export const printTemplateNavigation = {
  routePath: 'print-templates',
  path: '/print-templates',
  label: '\u6253\u5370\u6a21\u677f',
  permissions: ['print_template:view', 'print_template:manage']
} as const

export const userRoleNavigation = {
  routePath: 'users-roles',
  path: '/users-roles',
  label: '\u7528\u6237\u4e0e\u6743\u9650',
  permissions: ['user:view', 'user:create', 'role:view']
} as const

export const crossAuthorizationNavigation = {
  routePath: 'cross-authorizations',
  path: '/cross-authorizations',
  label: '跨企业授权',
  permissions: ['cross:manage', 'cross:assign']
} as const

export const auditLogNavigation = {
  routePath: 'audit-logs',
  path: '/audit-logs',
  label: '审计日志',
  permissions: ['audit:view']
} as const

export const externalCodeMappingNavigation = {
  routePath: 'external-code-mappings',
  path: '/external-code-mappings',
  label: '编码映射',
  permissions: ['external:code_mapping:manage']
} as const

export const externalCredentialNavigation = {
  routePath: 'external-credentials',
  path: '/external-credentials',
  label: '接入系统',
  permissions: ['external:manage']
} as const

export const externalCallLogNavigation = {
  routePath: 'external-call-logs',
  path: '/external-call-logs',
  label: '调用日志',
  permissions: ['external:log:view']
} as const

export const externalMappingRuleNavigation = {
  routePath: 'external-mapping-rules',
  path: '/external-mapping-rules',
  label: '映射规则',
  permissions: ['external:rule:edit', 'external:rule:publish']
} as const

export const externalDocumentNavigation = {
  routePath: 'external-documents',
  path: '/external-documents',
  label: '外部单据',
  permissions: ['external:document:view']
} as const

export const externalExceptionNavigation = {
  routePath: 'external-exceptions',
  path: '/external-exceptions',
  label: '异常处理',
  permissions: ['external:exception:handle']
} as const

export type AppMenuItem = {
  label: string
  index: string
  disabled?: boolean
  permissions?: readonly string[]
  children?: AppMenuItem[]
}

export const appMenuSections: AppMenuItem[] = [
  {
    label: '\u8d26\u52a1\u5904\u7406',
    index: 'accounting',
    children: [
      { label: '\u4f1a\u8ba1\u671f\u95f4', index: '/period', permissions: ['period:view'] },
      { label: '\u671f\u521d\u4f59\u989d', index: '/initial-balance', permissions: ['balance:view'] },
      { label: '\u51ed\u8bc1\u7ba1\u7406', index: '/vouchers', permissions: ['voucher:view'] }
    ]
  },
  {
    label: '\u8d26\u7c3f\u7ba1\u7406',
    index: 'ledger-management',
    children: [
      { label: ledgerBalanceNavigation.label, index: ledgerBalanceNavigation.path, permissions: ledgerBalanceNavigation.permissions },
      { label: ledgerGeneralNavigation.label, index: ledgerGeneralNavigation.path, permissions: ledgerGeneralNavigation.permissions },
      { label: ledgerDetailNavigation.label, index: ledgerDetailNavigation.path, permissions: ledgerDetailNavigation.permissions },
      { label: ledgerJournalNavigation.label, index: ledgerJournalNavigation.path, permissions: ledgerJournalNavigation.permissions }
    ]
  },
  {
    label: '\u8d22\u52a1\u62a5\u8868',
    index: 'financial-report',
    children: [
      { label: reportBalanceNavigation.label, index: reportBalanceNavigation.path, permissions: reportBalanceNavigation.permissions },
      { label: reportProfitNavigation.label, index: reportProfitNavigation.path, permissions: reportProfitNavigation.permissions },
      { label: reportCashFlowNavigation.label, index: reportCashFlowNavigation.path, permissions: reportCashFlowNavigation.permissions },
      { label: reportTemplateNavigation.label, index: reportTemplateNavigation.path, permissions: reportTemplateNavigation.permissions }
    ]
  },
  {
    label: '\u8d44\u91d1\u7ba1\u7406',
    index: 'funds-management',
    children: [
      { label: fundAccountNavigation.label, index: fundAccountNavigation.path, permissions: fundAccountNavigation.permissions },
      { label: fundTransactionNavigation.label, index: fundTransactionNavigation.path, permissions: fundTransactionNavigation.permissions },
      { label: bankReconciliationNavigation.label, index: bankReconciliationNavigation.path, permissions: bankReconciliationNavigation.permissions }
    ]
  },
  {
    label: '\u56fa\u5b9a\u8d44\u4ea7',
    index: 'fixed-assets',
    children: [
      { label: assetCategoryNavigation.label, index: assetCategoryNavigation.path, permissions: assetCategoryNavigation.permissions },
      { label: fixedAssetNavigation.label, index: fixedAssetNavigation.path, permissions: fixedAssetNavigation.permissions },
      { label: assetDepreciationNavigation.label, index: assetDepreciationNavigation.path, permissions: assetDepreciationNavigation.permissions },
      { label: assetInventoryNavigation.label, index: assetInventoryNavigation.path, permissions: assetInventoryNavigation.permissions },
      { label: assetReportNavigation.label, index: assetReportNavigation.path, permissions: assetReportNavigation.permissions }
    ]
  },
  {
    label: '\u57fa\u7840\u8d44\u6599',
    index: 'base',
    children: [
      { label: '\u4f1a\u8ba1\u79d1\u76ee', index: '/subject', permissions: ['subject:view'] },
      { label: '\u8f85\u52a9\u6838\u7b97', index: '/auxiliary',
        permissions: ['auxiliary:view', 'auxiliary:system_manage', 'auxiliary_rule_template:manage'] },
      { label: '\u51ed\u8bc1\u7c7b\u578b', index: '/voucher-types', permissions: ['voucher:view'] },
      { label: '\u5e38\u7528\u6458\u8981\u5e93', index: '/voucher-summaries', permissions: ['voucher:create'] },
      { label: voucherTemplateNavigation.label, index: voucherTemplateNavigation.path, permissions: voucherTemplateNavigation.permissions }
    ]
  },
  {
    label: '第三方接入',
    index: 'external-integration',
    children: [
      { label: '接入系统', index: externalCredentialNavigation.path, permissions: externalCredentialNavigation.permissions },
      { label: '外部单据', index: externalDocumentNavigation.path, permissions: ['external:document:view'] },
      { label: '映射规则', index: externalMappingRuleNavigation.path, permissions: externalMappingRuleNavigation.permissions },
      { label: '编码映射', index: externalCodeMappingNavigation.path, permissions: externalCodeMappingNavigation.permissions },
      { label: '异常处理', index: externalExceptionNavigation.path, permissions: ['external:exception:handle'] },
      { label: '调用日志', index: externalCallLogNavigation.path, permissions: externalCallLogNavigation.permissions }
    ]
  },
  {
    label: '\u7cfb\u7edf\u7ba1\u7406',
    index: 'system',
    children: [
      { label: '\u4f01\u4e1a\u914d\u7f6e', index: '/tenants', permissions: ['tenant:view', 'tenant:config', 'tenant:export'] },
      { label: userRoleNavigation.label, index: userRoleNavigation.path, permissions: userRoleNavigation.permissions },
      { label: '\u4f01\u4e1a\u5fae\u4fe1', index: '/wecom', permissions: ['wecom:config', 'wecom:sync'] },
      { label: crossAuthorizationNavigation.label, index: crossAuthorizationNavigation.path, permissions: crossAuthorizationNavigation.permissions },
      { label: auditLogNavigation.label, index: auditLogNavigation.path, permissions: auditLogNavigation.permissions },
      { label: printTemplateNavigation.label, index: printTemplateNavigation.path, permissions: printTemplateNavigation.permissions }
    ]
  }
]

export function authenticatedLandingPath(permissions: readonly string[]) {
  return permissions.some((permission) => permission === 'tenant:view' || permission === 'tenant:config')
    ? '/'
    : '/notifications'
}

export const enterpriseInformationNavigation = {
  routePath: 'enterprise-info', path: '/enterprise-info', label: '本企信息'
} as const

export function withEnterpriseInformationMenu(sections: AppMenuItem[], available: boolean): AppMenuItem[] {
  return sections.map(section => section.index === 'base' && available
    ? { ...section, children: [...(section.children || []), { label: enterpriseInformationNavigation.label, index: enterpriseInformationNavigation.path }] }
    : section)
}
