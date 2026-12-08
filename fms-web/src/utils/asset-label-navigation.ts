import { fixedAssetNavigation } from '../router/navigation'

export const assetLabelPath = `/${fixedAssetNavigation.routePath}`

export function readAssetLabelTarget(query: Record<string, unknown>) {
  const { tenantCode, assetId } = query
  if (typeof tenantCode !== 'string' || !/^[A-Za-z0-9]{1,32}$/.test(tenantCode)
    || tenantCode.toLowerCase() === 'system'
    || typeof assetId !== 'string' || !/^[1-9][0-9]{0,18}$/.test(assetId)
    || BigInt(assetId) > 9223372036854775807n) return null
  return { tenantCode, assetId }
}
