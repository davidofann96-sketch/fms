package com.fms.asset;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** 附件元数据只从企业附件表读取和保存，文件内容仍由附件服务管理。 */
@Repository
@Profile("test")
class JdbcFixedAssetAttachmentRepository implements FixedAssetAttachmentRepository {
    private final AssetAttachmentMapper mapper;

    JdbcFixedAssetAttachmentRepository(AssetAttachmentMapper mapper) { this.mapper = mapper; }

    @Override
    public boolean supportsTransactionalWrites() {
        return true;
    }

    @Override
    public long nextId(AssetBusinessScope scope) {
        requireTenant(scope, scope == null ? null : scope.getTenantCode());
        return 0;
    }

    @Override
    public AssetAttachment save(AssetBusinessScope scope, AssetAttachment attachment) {
        requireTenant(scope, attachment == null ? null : attachment.tenantCode());
        AssetAttachmentPersistenceRow value;
        try { value = AssetAttachmentPersistenceRow.from(attachment); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
        AssetAttachmentPersistenceRow savedRow;
        int affected;
        if (value.id() == null) {
            GeneratedAssetId key = new GeneratedAssetId();
            affected = sql(scope, () -> mapper.insert(scope, value, key));
            if (key.getValue() == null) throw invalid();
            try { savedRow = value.withId(key.getValue()); }
            catch (IllegalArgumentException invalidId) { throw invalid(); }
        } else {
            affected = sql(scope, () -> mapper.update(scope, value));
            savedRow = value;
        }
        if (affected != 1) throw invalid();
        return toAttachment(savedRow, scope.getTenantCode());
    }

    @Override
    public List<AssetAttachment> findByAsset(AssetBusinessScope scope, String tenantCode, long assetId) {
        requireTenant(scope, tenantCode);
        List<AssetAttachmentPersistenceRow> rows = sql(scope, () -> mapper.selectByAsset(scope, assetId));
        if (rows == null || rows.stream().anyMatch(row -> row == null)) throw invalid();
        return rows.stream().map(row -> toAttachment(row, tenantCode)).toList();
    }

    @Override
    public Optional<AssetAttachment> findById(AssetBusinessScope scope, String tenantCode,
        long assetId, long attachmentId) {
        return findById(scope, tenantCode, attachmentId).filter(item -> item.assetId() == assetId);
    }

    @Override
    public Optional<AssetAttachment> findById(AssetBusinessScope scope, String tenantCode, long attachmentId) {
        requireTenant(scope, tenantCode);
        AssetAttachmentPersistenceRow row = sql(scope, () -> mapper.selectById(scope, attachmentId));
        if (row == null) return Optional.empty();
        return Optional.of(toAttachment(row, tenantCode));
    }

    @Override
    public void delete(AssetBusinessScope scope, String tenantCode, long assetId, long attachmentId) {
        requireTenant(scope, tenantCode);
        if (sql(scope, () -> mapper.delete(scope, attachmentId, assetId)) != 1) throw invalid();
    }

    @Override public long nextId() { throw invalid(); }
    @Override public AssetAttachment save(AssetAttachment attachment) { throw invalid(); }
    @Override public List<AssetAttachment> findByAsset(long assetId) { throw invalid(); }
    @Override public Optional<AssetAttachment> findById(long attachmentId) { throw invalid(); }
    @Override public void delete(long attachmentId) { throw invalid(); }

    private static AssetAttachment toAttachment(AssetAttachmentPersistenceRow row, String tenantCode) {
        try { return row.toAttachment(tenantCode); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
    }

    private static void requireTenant(AssetBusinessScope scope, String tenantCode) {
        if (scope == null || tenantCode == null || !tenantCode.equals(scope.getTenantCode())) throw invalid();
        scope.checkCurrentAction();
    }

    private static <T> T sql(AssetBusinessScope scope, Supplier<T> query) {
        scope.beforeSql();
        try { return query.get(); }
        finally { scope.afterSql(); }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("资产附件存取未取得有效企业范围或完整附件事实");
    }
}
