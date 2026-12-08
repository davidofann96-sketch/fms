package com.fms.importing;

import com.fms.auxiliary.AuxiliaryManagementAccessService.Access;
import com.fms.auxiliary.AuxiliaryManagementAccessService.SqlOperation;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 企业共用导入表。各导入沿自己的本企排他写作用域读写。 */
@Component
public class BusinessImportBatchStore {
    private static final String MIGRATION_DIGEST = "4B40E48B97EDE22E914A42A73915070213BBF30973D03DE9E8EB98531C05A569";
    private static final String SUBJECT_IMPORT = "ACCOUNTING_SUBJECT";
    private static final String AUXILIARY_VALUE_IMPORT = "AUXILIARY_VALUE";
    private static final String ASSET_CARD_IMPORT = "ASSET_CARD";
    private static final BusinessTableAccess READ_VERSION = BusinessTableAccess.select("schema_version");
    private static final BusinessTableAccess READ_BATCH = BusinessTableAccess.select("business_import_batch");
    private static final BusinessTableAccess INSERT_BATCH = BusinessTableAccess.insert("business_import_batch");
    private static final BusinessTableAccess UPDATE_BATCH = BusinessTableAccess.update("business_import_batch");

    private final BusinessImportBatchMapper mapper;
    private final SqlSessionTemplate sessions;

    BusinessImportBatchStore(BusinessImportBatchMapper mapper, SqlSessionTemplate sessions) {
        this.mapper = mapper;
        this.sessions = sessions;
    }

    public enum Status { PROCESSING, COMPLETED, COMPLETED_WITH_ERRORS, FAILED }

    public static final class Batch {
        private final long id;
        private final long actorUserId;
        private final byte[] requestBody;
        private final byte[] fileSha256;
        private final String templateVersion;
        private final String frozenTarget;
        private final String status;
        private final String resultJson;
        private final Access auxiliaryAccess;
        private final AssetBusinessScope assetScope;

        public Batch(long id, long actorUserId, byte[] requestBody, byte[] fileSha256, String templateVersion,
            String frozenTarget, String status, String resultJson) {
            this(id, actorUserId, requestBody, fileSha256, templateVersion, frozenTarget, status, resultJson, null);
        }

        private Batch(long id, long actorUserId, byte[] requestBody, byte[] fileSha256, String templateVersion,
            String frozenTarget, String status, String resultJson, Access auxiliaryAccess) {
            this(id, actorUserId, requestBody, fileSha256, templateVersion, frozenTarget, status, resultJson, auxiliaryAccess, null);
        }

        private Batch(long id, long actorUserId, byte[] requestBody, byte[] fileSha256, String templateVersion,
            String frozenTarget, String status, String resultJson, Access auxiliaryAccess, AssetBusinessScope assetScope) {
            this.id = id;
            this.actorUserId = actorUserId;
            this.requestBody = requestBody;
            this.fileSha256 = fileSha256;
            this.templateVersion = templateVersion;
            this.frozenTarget = frozenTarget;
            this.status = status;
            this.resultJson = resultJson;
            this.auxiliaryAccess = auxiliaryAccess;
            this.assetScope = assetScope;
        }

        public long id() { return id; }
        public long actorUserId() { return actorUserId; }
        public byte[] requestBody() { return requestBody; }
        public byte[] fileSha256() { return fileSha256; }
        public String templateVersion() { return templateVersion; }
        public String frozenTarget() { return frozenTarget; }
        public String status() { return status; }
        public String resultJson() { return resultJson; }

        public Status state() {
            try { return Status.valueOf(status); }
            catch (IllegalArgumentException | NullPointerException malformed) { throw unavailable(); }
        }
    }

    public record RowResult(String key, String status, String json) { }

    public record GroupRow(byte[] original, byte[] digest, String status, String json) { }

    /** 仅在已锁定原凭证批次和本企当前导入作用域的事务内使用。 */
    public final class VoucherBatch {
        private final VoucherBusinessScope scope;
        private final Batch header;

        private VoucherBatch(VoucherBusinessScope scope, Batch header) {
            requireBatchFields(header);
            requireOwner(scope.requireImportActorUserId(), header);
            if ((header.state() == Status.PROCESSING) != (header.resultJson() == null)) throw unavailable();
            this.scope = scope;
            this.header = header;
        }

        public Batch header() { return header; }

        public List<GroupRow> groups() {
            requireOwner(scope.requireImportActorUserId(), header);
            return execute(scope, READ_BATCH, table -> voucherMapper().voucherGroups(table, header.id()));
        }

        public void append(String groupNo, String status, String json) {
            requireProcessing();
            byte[] original = groupNo.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] digest = contentDigest(original);
            var candidates = execute(scope, READ_BATCH, table -> voucherMapper().voucherGroupCandidates(table, header.id(), digest));
            // 摘要仅缩小候选。原组完整字节才是身份，重复或碰撞都不能产生第二条结果。
            for (var candidate : candidates) {
                if (!Arrays.equals(candidate.original(), original)) throw unavailable();
            }
            if (!candidates.isEmpty() || execute(scope, INSERT_BATCH, table ->
                voucherMapper().insertVoucherGroup(table, header.id(), original, digest, status, json)) != 1) throw unavailable();
        }

        public void finish(Status state, String summary) {
            requireProcessing();
            if (state == Status.PROCESSING || execute(scope, UPDATE_BATCH, table ->
                voucherMapper().finish(table, header.id(), header.actorUserId(), state.name(), summary)) != 1) throw unavailable();
        }

        private void requireProcessing() {
            requireOwner(scope.requireImportActorUserId(), header);
            if (header.state() != Status.PROCESSING) throw unavailable();
        }
    }

    public VoucherBatch acceptVoucherBatch(VoucherBusinessScope scope, String key, byte[] body, byte[] digest,
        String version, String supportedVersion, String target) {
        requireVoucherVersion(scope);
        long actor = scope.requireImportActorUserId();
        Batch batch = execute(scope, READ_BATCH, table -> voucherMapper().find(table, "VOUCHER_IMPORT", key));
        if (batch == null) {
            if (!supportedVersion.equals(version)) throw new BusinessException(2433, "凭证导入模板版本不可用", HttpStatus.BAD_REQUEST);
            if (execute(scope, INSERT_BATCH, table ->
                voucherMapper().insertBatch(table, "VOUCHER_IMPORT", key, actor, body, digest, version, target)) != 1) throw unavailable();
            batch = requireNewBatch(execute(scope, READ_BATCH, table -> voucherMapper().find(table, "VOUCHER_IMPORT", key)),
                body, digest, version);
        }
        var bound = new VoucherBatch(scope, batch);
        requireOriginal(batch, body, digest);
        if (!version.equals(batch.templateVersion())) throw unavailable();
        return bound;
    }

    public VoucherBatch voucherBatch(VoucherBusinessScope scope, long id) {
        requireVoucherVersion(scope);
        String key = execute(scope, READ_BATCH, table -> voucherMapper().voucherRequestKey(table, id));
        if (key == null) throw new BusinessException(2401, "凭证导入批次不存在", HttpStatus.NOT_FOUND);
        Batch batch = execute(scope, READ_BATCH, table -> voucherMapper().find(table, "VOUCHER_IMPORT", key));
        if (batch == null || batch.id() != id) throw unavailable();
        return new VoucherBatch(scope, batch);
    }

    private void requireVoucherVersion(VoucherBusinessScope scope) {
        scope.requireSourceSession(sessions);
        scope.requireImportActorUserId();
        requireVersion(execute(scope, READ_VERSION, voucherMapper()::installedVersion));
        if (!"C3A840B7B073F0DB9F17132B07483035E18A01CD411440B8B0E54DF77CA8626D".equalsIgnoreCase(
            execute(scope, READ_VERSION, voucherMapper()::installedVoucherGroups))) throw unavailable();
    }

    private BusinessImportBatchMapper voucherMapper() {
        return sessions.getMapper(BusinessImportBatchMapper.class);
    }

    public static byte[] contentDigest(byte[] bytes) {
        try { return java.security.MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (java.security.NoSuchAlgorithmException missing) { throw new IllegalStateException(missing); }
    }

    private static <T> T execute(VoucherBusinessScope scope, BusinessTableAccess access, Function<Table, T> operation) {
        scope.beforeSql();
        try {
            VoucherBusinessScope.requireForSql(scope, access);
            return operation.apply(new Table(() -> scope.getTable(access)));
        } finally { scope.afterSql(); }
    }

    public Batch findSubjectBatch(SubjectContentWriteScope scope, String requestKey) {
        requireVersion(execute(scope, READ_VERSION, mapper::installedVersion));
        Batch batch = execute(scope, READ_BATCH, table -> mapper.find(table, SUBJECT_IMPORT, requestKey));
        if (batch == null) return null;
        requireOwner(scope, batch);
        requireBatchFields(batch);
        return batch;
    }

    public Batch insertSubjectBatch(SubjectContentWriteScope scope, String requestKey, byte[] body, byte[] fileSha256,
        String templateVersion, String target) {
        long actor = scope.getActorUserId();
        int count = execute(scope, INSERT_BATCH, table -> mapper.insertBatch(table,
            SUBJECT_IMPORT, requestKey, actor, body, fileSha256, templateVersion, target));
        if (count != 1) throw unavailable();
        Batch written = findSubjectBatch(scope, requestKey);
        return requireNewBatch(written, body, fileSha256, templateVersion);
    }

    public Batch findAuxiliaryValueBatch(Access access, String requestKey) {
        long actor = access.requireValueImportOperator(sessions);
        requireAuxiliaryVersion(access);
        return findAuxiliaryValueBatch(access, requestKey, actor);
    }

    public Batch findAssetCardBatch(AssetBusinessScope scope, String requestKey) {
        long actor = scope.requireImportActorUserId();
        requireVersion(execute(scope, READ_VERSION, mapper::installedVersion));
        Batch batch = execute(scope, READ_BATCH, table -> mapper.find(table, ASSET_CARD_IMPORT, requestKey));
        if (batch == null) return null;
        requireOwner(actor, batch);
        requireBatchFields(batch);
        if ((batch.state() == Status.PROCESSING) != (batch.resultJson() == null)) throw unavailable();
        return new Batch(batch.id(), batch.actorUserId(), batch.requestBody(), batch.fileSha256(),
            batch.templateVersion(), batch.frozenTarget(), batch.status(), batch.resultJson(), null, scope);
    }

    public Batch insertAssetCardBatch(AssetBusinessScope scope, String requestKey, byte[] body, byte[] fileSha256,
        String templateVersion, String target) {
        long actor = scope.requireImportActorUserId();
        requireVersion(execute(scope, READ_VERSION, mapper::installedVersion));
        int count = execute(scope, INSERT_BATCH, table -> mapper.insertBatch(table,
            ASSET_CARD_IMPORT, requestKey, actor, body, fileSha256, templateVersion, target));
        if (count != 1) throw unavailable();
        return requireNewBatch(findAssetCardBatch(scope, requestKey), body, fileSha256, templateVersion);
    }

    public RowResult findAssetCardRow(AssetBusinessScope scope, Batch batch, String rowKey) {
        requireAssetCardOwner(scope, batch);
        return execute(scope, READ_BATCH, table -> mapper.findRow(table, batch.id(), rowKey));
    }

    public List<RowResult> listAssetCardRows(AssetBusinessScope scope, Batch batch) {
        requireAssetCardOwner(scope, batch);
        return execute(scope, READ_BATCH, table -> mapper.listRows(table, batch.id()));
    }

    public void insertAssetCardRow(AssetBusinessScope scope, Batch batch, RowResult row) {
        requireAssetCardOwner(scope, batch);
        if (batch.state() != Status.PROCESSING ||
            execute(scope, INSERT_BATCH, table -> mapper.insertRow(table, batch.id(), row)) != 1) throw unavailable();
    }

    public void finishAssetCardBatch(AssetBusinessScope scope, Batch batch, Status status, String summary) {
        requireAssetCardOwner(scope, batch);
        if (batch.state() != Status.PROCESSING || status == Status.PROCESSING ||
            execute(scope, UPDATE_BATCH, table -> mapper.finish(table, batch.id(), batch.actorUserId(), status.name(), summary)) != 1) {
            throw unavailable();
        }
    }

    private static void requireAssetCardOwner(AssetBusinessScope scope, Batch batch) {
        if (scope == null || batch == null || batch.assetScope != scope) throw unavailable();
        requireOwner(scope.requireImportActorUserId(), batch);
    }

    public Batch insertAuxiliaryValueBatch(Access access, String requestKey, byte[] body, byte[] fileSha256,
        String templateVersion, String target) {
        long actor = access.requireValueImportOperator(sessions);
        requireAuxiliaryVersion(access);
        int count = execute(access, SqlOperation.VALUE_IMPORT_BATCH_INSERT, (bound, table) -> bound.insertBatch(table,
            AUXILIARY_VALUE_IMPORT, requestKey, actor, body, fileSha256, templateVersion, target));
        if (count != 1) throw unavailable();
        return requireNewBatch(findAuxiliaryValueBatch(access, requestKey, actor), body, fileSha256, templateVersion);
    }

    private void requireAuxiliaryVersion(Access access) {
        requireVersion(execute(access, SqlOperation.VALUE_IMPORT_BATCH_SCHEMA, BusinessImportBatchMapper::installedVersion));
    }

    private Batch findAuxiliaryValueBatch(Access access, String requestKey, long actor) {
        Batch batch = execute(access, SqlOperation.VALUE_IMPORT_BATCH_SELECT,
            (bound, table) -> bound.find(table, AUXILIARY_VALUE_IMPORT, requestKey));
        if (batch == null) return null;
        requireOwner(actor, batch);
        requireBatchFields(batch);
        if ((batch.state() == Status.PROCESSING) != (batch.resultJson() == null)) throw unavailable();
        return new Batch(batch.id(), batch.actorUserId(), batch.requestBody(), batch.fileSha256(), batch.templateVersion(),
            batch.frozenTarget(), batch.status(), batch.resultJson(), access);
    }

    private static void requireVersion(String digest) {
        if (!MIGRATION_DIGEST.equals(digest)) throw unavailable();
    }

    private static void requireBatchFields(Batch batch) {
        if (batch.requestBody() == null || batch.fileSha256() == null || batch.fileSha256().length != 32
            || batch.frozenTarget() == null || batch.templateVersion() == null || batch.templateVersion().isBlank()) throw unavailable();
        batch.state();
    }

    private Batch requireNewBatch(Batch written, byte[] body, byte[] fileSha256, String templateVersion) {
        if (written == null || written.state() != Status.PROCESSING || !templateVersion.equals(written.templateVersion())) {
            throw unavailable();
        }
        requireOriginal(written, body, fileSha256);
        return written;
    }

    public void requireOriginal(Batch batch, byte[] requestBody, byte[] fileSha256) {
        if (!Arrays.equals(batch.requestBody(), requestBody) || !Arrays.equals(batch.fileSha256(), fileSha256)) {
            throw new BusinessException(409101, "相同导入请求编号的文件或参数不一致", HttpStatus.CONFLICT);
        }
    }

    public RowResult findRow(SubjectContentWriteScope scope, Batch batch, String rowKey) {
        requireOwner(scope, batch);
        return execute(scope, READ_BATCH, table -> mapper.findRow(table, batch.id(), rowKey));
    }

    public List<RowResult> listRows(SubjectContentWriteScope scope, Batch batch) {
        requireOwner(scope, batch);
        return execute(scope, READ_BATCH, table -> mapper.listRows(table, batch.id()));
    }

    public void insertRow(SubjectContentWriteScope scope, Batch batch, RowResult row) {
        requireOwner(scope, batch);
        if (batch.state() != Status.PROCESSING || execute(scope, INSERT_BATCH,
            table -> mapper.insertRow(table, batch.id(), row)) != 1) throw unavailable();
    }

    public void finish(SubjectContentWriteScope scope, Batch batch, Status status, String terminalResult) {
        requireOwner(scope, batch);
        if (batch.state() != Status.PROCESSING || status == Status.PROCESSING || execute(scope, UPDATE_BATCH,
            table -> mapper.finish(table, batch.id(), batch.actorUserId(), status.name(), terminalResult)) != 1) {
            throw unavailable();
        }
    }

    public RowResult findRow(Access access, Batch batch, String rowKey) {
        requireAuxiliaryOwner(access, batch);
        return execute(access, SqlOperation.VALUE_IMPORT_BATCH_SELECT,
            (bound, table) -> bound.findRow(table, batch.id(), rowKey));
    }

    public List<RowResult> listRows(Access access, Batch batch) {
        requireAuxiliaryOwner(access, batch);
        return execute(access, SqlOperation.VALUE_IMPORT_BATCH_SELECT, (bound, table) -> bound.listRows(table, batch.id()));
    }

    public void insertRow(Access access, Batch batch, RowResult row) {
        requireAuxiliaryOwner(access, batch);
        if (batch.state() != Status.PROCESSING || execute(access, SqlOperation.VALUE_IMPORT_BATCH_INSERT,
            (bound, table) -> bound.insertAuxiliaryRow(table, batch.id(), batch.actorUserId(), row)) != 1) throw unavailable();
    }

    public void finish(Access access, Batch batch, Status status, String terminalResult) {
        requireAuxiliaryOwner(access, batch);
        if (batch.state() != Status.PROCESSING || status == null || status == Status.PROCESSING || terminalResult == null
            || execute(access, SqlOperation.VALUE_IMPORT_BATCH_UPDATE,
                (bound, table) -> bound.finish(table, batch.id(), batch.actorUserId(), status.name(), terminalResult)) != 1) {
            throw unavailable();
        }
    }

    private static void requireOwner(SubjectContentWriteScope scope, Batch batch) {
        if (batch == null || batch.auxiliaryAccess != null || batch.assetScope != null) throw unavailable();
        requireOwner(scope.getActorUserId(), batch);
    }

    private void requireAuxiliaryOwner(Access access, Batch batch) {
        long actor = access.requireValueImportOperator(sessions);
        if (batch == null || batch.auxiliaryAccess != access) throw unavailable();
        requireOwner(actor, batch);
    }

    private static void requireOwner(long actor, Batch batch) {
        if (batch.id() <= 0 || batch.actorUserId() <= 0) throw unavailable();
        if (batch.actorUserId() != actor) {
            throw new BusinessException(403101, "无权读取或续办该导入请求", HttpStatus.FORBIDDEN);
        }
    }

    private static <T> T execute(SubjectContentWriteScope scope, BusinessTableAccess access, Function<Table, T> operation) {
        scope.beforeSql();
        SubjectContentWriteScope.requireForSql(scope, access);
        try { return operation.apply(new Table(() -> scope.getTable(access))); }
        finally { scope.afterSql(); }
    }

    private static <T> T execute(AssetBusinessScope scope, BusinessTableAccess access, Function<Table, T> operation) {
        scope.beforeSql();
        AssetBusinessScope.requireForSql(scope, access);
        try { return operation.apply(new Table(() -> scope.getTable(access))); }
        finally { scope.afterSql(); }
    }

    private <T> T execute(Access access, SqlOperation sql, BiFunction<BusinessImportBatchMapper, Table, T> operation) {
        return access.execute(sql, () -> operation.apply(sessions.getMapper(BusinessImportBatchMapper.class),
            new Table(() -> access.getValueImportBatchTable(sql))));
    }

    /** 动态表只能由本类持有的原 SQL 能力解析。 */
    public static final class Table {
        private final Supplier<String> name;

        private Table(Supplier<String> name) { this.name = name; }

        public String getName() { return name.get(); }
    }

    private static TenantLifecycleFenceException unavailable() {
        return new TenantLifecycleFenceException("企业导入批次状态不可核");
    }
}
