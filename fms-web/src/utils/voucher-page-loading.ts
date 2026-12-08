export interface VoucherPageLoaders<VoucherRows, Configuration> {
  loadVouchers: () => Promise<VoucherRows>
  loadConfiguration: () => Promise<Configuration>
}

export async function loadVoucherPageData<VoucherRows, Configuration>(
  crossTenantReviewMode: boolean,
  loaders: VoucherPageLoaders<VoucherRows, Configuration>
) {
  if (crossTenantReviewMode) {
    return { voucherRows: await loaders.loadVouchers(), configuration: null }
  }
  const [voucherRows, configuration] = await Promise.all([
    loaders.loadVouchers(),
    loaders.loadConfiguration()
  ])
  return { voucherRows, configuration }
}
