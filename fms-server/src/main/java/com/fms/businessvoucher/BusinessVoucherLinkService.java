package com.fms.businessvoucher;

import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BusinessVoucherLinkService {
    private final BusinessVoucherLinkRepository repository;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final BusinessVoucherLinkMapper mapper;
    private final TenantTableRouteService routes;
    private final PermissionService permissionService;

    /** 旧构造器仅供原内存夹具。Spring生产构造器始终注入固定表Mapper。 */
    public BusinessVoucherLinkService(BusinessVoucherLinkRepository repository) {
        this(repository, null, null, null, null);
    }

    @Autowired
    public BusinessVoucherLinkService(
        BusinessVoucherLinkRepository repository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        BusinessVoucherLinkMapper mapper,
        TenantTableRouteService routes,
        PermissionService permissionService
    ) {
        this.repository = repository;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.mapper = mapper;
        this.routes = routes;
        this.permissionService = permissionService;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BusinessVoucherLink create(AssetBusinessScope scope, String businessType, long businessId,
        String businessAction, long voucherId) {
        if (find(scope, businessType, businessId, businessAction).isPresent()) throw duplicateLink();
        return insert(scope, businessType, businessId, businessAction, voucherId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BusinessVoucherLink create(FundBusinessScope scope, String businessType, long businessId,
        String businessAction, long voucherId) {
        if (find(scope, businessType, businessId, businessAction).isPresent()) throw duplicateLink();
        return insert(scope, businessType, businessId, businessAction, voucherId);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Optional<BusinessVoucherLink> find(AssetBusinessScope scope, String businessType, long businessId,
        String businessAction) {
        return toOptional(mapper.findByBusiness(scope, businessType, businessId, businessAction),
            scope.getTenantCode());
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Optional<BusinessVoucherLink> find(FundBusinessScope scope, String businessType, long businessId,
        String businessAction) {
        return toOptional(mapper.findByBusiness(scope, businessType, businessId, businessAction),
            scope.getTenantCode());
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Optional<BusinessVoucherLink> findByVoucherId(FundBusinessScope scope, long voucherId) {
        return toOptional(mapper.findByVoucherId(scope, voucherId), scope.getTenantCode());
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Optional<BusinessVoucherLink> findByVoucherId(VoucherBusinessScope scope, long voucherId) {
        return toOptional(mapper.findByVoucherId(scope, voucherId), scope.getTenantCode());
    }

    public boolean hasReferenceForRestore(VoucherBusinessScope scope, long voucherId) {
        return mapper.hasReferenceForRestore(scope, voucherId);
    }

    public long countForPermanentDelete(VoucherBusinessScope scope, long voucherId) {
        return mapper.countForPermanentDelete(scope, voucherId);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Optional<BusinessVoucherLink> findByVoucherId(ExternalVoucherWriteScope scope, long voucherId) {
        return toOptional(mapper.findByVoucherId(scope, voucherId), scope.getTenantCode());
    }

    /** 裸凭证ID仅按可信当前用户企业查找，绝不跨企业枚举。 */
    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Optional<BusinessVoucherLink> findByVoucherId(long voucherId) {
        if (mapper == null) return repository.findByVoucherId(voucherId);
        if (routes == null || permissionService == null) throw missingTrustedScope();
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        VoucherBusinessScope scope = routes.currentVoucherBusiness(principal.tenantCode(),
            VoucherBusinessAction.BUSINESS_LINK_VIEW);
        try {
            return findByVoucherId(scope, voucherId);
        } finally {
            scope.close();
        }
    }

    /** 仅更新原同一凭证关联查询所选首行，并在原事务核验实际写后事实。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public void updateCrossVoucherReviewStatus(
            com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope) {
        if (scope == null || mapper == null) throw missingTrustedScope();
        scope.requireCurrent();
        BusinessVoucherLinkMapper.BusinessVoucherLinkRow original = mapper.lockForCrossVoucherReview(scope);
        if (original == null) return;
        BusinessVoucherLink before = toDomain(original, scope.getTenantCode());
        if (before.voucherId() != scope.getVoucherId()) throw new IllegalStateException("跨企凭证关联目标不一致");
        BusinessVoucherLink expected = before.withVoucherStatus(scope.isReturnAction() ? "DRAFT" : "REVIEWED");
        requireOne(mapper.updateForCrossVoucherReview(scope, toRow(expected)), "跨企凭证关联状态更新");
        BusinessVoucherLinkMapper.BusinessVoucherLinkRow written = mapper.lockForCrossVoucherReview(scope);
        if (written == null || !expected.equals(toDomain(written, scope.getTenantCode()))) {
            throw new IllegalStateException("跨企凭证关联写后事实不一致");
        }
    }
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherLinkStatusChange updateVoucherStatus(VoucherBusinessScope scope, long voucherId, String status) {
        return findByVoucherId(scope, voucherId)
            .map(before -> new VoucherLinkStatusChange(before, update(scope, before.withVoucherStatus(status))))
            .orElse(null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherLinkStatusChange updateVoucherStatus(ExternalVoucherWriteScope scope, long voucherId, String status) {
        return findByVoucherId(scope, voucherId)
            .map(before -> new VoucherLinkStatusChange(before, update(scope, before.withVoucherStatus(status))))
            .orElse(null);
    }

    public record VoucherLinkStatusChange(BusinessVoucherLink before, BusinessVoucherLink after) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<VoucherLinkStatusChange> voidVoucherLinks(VoucherBusinessScope scope, long voucherId) {
        String tenantCode = scope.getTenantCode();
        var before = mapper.lockForVoucherVoid(scope, voucherId).stream().map(row -> toDomain(row, tenantCode)).toList();
        if (before.isEmpty()) return List.of();
        LocalDateTime changedAt = LocalDateTime.now();
        var expected = before.stream().map(link -> link.withVoucherStatus("VOIDED", changedAt)).toList();
        if (mapper.voidLinks(scope, voucherId, changedAt.toString()) != expected.size()) {
            throw new IllegalStateException("凭证关联作废更新数量不符");
        }
        var actual = mapper.lockForVoucherVoid(scope, voucherId).stream().map(row -> toDomain(row, tenantCode)).toList();
        if (!expected.equals(actual)) throw new IllegalStateException("凭证关联作废读回不符");
        var changes = new ArrayList<VoucherLinkStatusChange>(actual.size());
        for (int index = 0; index < actual.size(); index++) {
            changes.add(new VoucherLinkStatusChange(before.get(index), actual.get(index)));
        }
        return List.copyOf(changes);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void markVoucherChanged(VoucherBusinessScope scope, long voucherId) {
        String tenantCode = scope.getTenantCode();
        LocalDateTime changedAt = LocalDateTime.now();
        var expected = mapper.lockForDraftEdit(scope, voucherId).stream()
            .map(row -> toDomain(row, tenantCode).withVoucherChanged(changedAt)).toList();
        if (expected.isEmpty()) return;
        if (mapper.markDraftLinksChanged(scope, voucherId, changedAt.toString()) != expected.size()) {
            throw new IllegalStateException("凭证关联修改标记更新数量不符");
        }
        var actual = mapper.lockForDraftEdit(scope, voucherId).stream().map(row -> toDomain(row, tenantCode)).toList();
        if (!expected.equals(actual)) throw new IllegalStateException("凭证关联修改标记读回不符");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void markBusinessChanged(AssetBusinessScope scope, String businessType, long businessId,
        String action) {
        find(scope, businessType, businessId, action)
            .ifPresent(link -> update(scope, link.withBusinessChanged()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void markBusinessChanged(FundBusinessScope scope, String businessType, long businessId,
        String action) {
        find(scope, businessType, businessId, action)
            .ifPresent(link -> update(scope, link.withBusinessChanged()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BusinessVoucherLink synchronize(FundBusinessScope scope, BusinessVoucherLink link) {
        requireSameTenant(scope.getTenantCode(), link);
        BusinessVoucherLinkMapper.BusinessVoucherLinkRow stored = mapper.findById(scope, link.linkId());
        if (stored == null) throw missingStoredLink();
        BusinessVoucherLink current = toDomain(stored, scope.getTenantCode());
        requireSameLink(current, link);
        BusinessVoucherLink synchronizedLink = current.synchronizedRevisions();
        return update(scope, synchronizedLink);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BusinessVoucherLink synchronize(AssetBusinessScope scope, BusinessVoucherLink link) {
        requireSameTenant(scope.getTenantCode(), link);
        BusinessVoucherLinkMapper.BusinessVoucherLinkRow stored = mapper.findById(scope, link.linkId());
        if (stored == null) throw missingStoredLink();
        BusinessVoucherLink current = toDomain(stored, scope.getTenantCode());
        requireSameLink(current, link);
        BusinessVoucherLink synchronizedLink = current.synchronizedRevisions();
        return update(scope, synchronizedLink);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(FundBusinessScope scope, BusinessVoucherLink link) {
        requireSameTenant(scope.getTenantCode(), link);
        BusinessVoucherLinkMapper.BusinessVoucherLinkRow stored = mapper.findById(scope, link.linkId());
        if (stored == null) return;
        BusinessVoucherLink current = toDomain(stored, scope.getTenantCode());
        requireSameLink(current, link);
        int affected = mapper.delete(scope, toRow(current));
        requireOne(affected, "业务凭证关联删除");
    }

    /* 兼容旧内存夹具；生产实例拒绝进入JSON Repository。 */
    @Transactional
    public BusinessVoucherLink create(String tenantCode, String businessType, long businessId,
        String businessAction, long voucherId) {
        requireLegacyFixture();
        guard(tenantCode);
        if (find(tenantCode, businessType, businessId, businessAction).isPresent()) throw duplicateLink();
        LocalDateTime now = LocalDateTime.now();
        return repository.save(new BusinessVoucherLink(repository.nextId(), tenantCode, businessType, businessId,
            businessAction, voucherId, "DRAFT", 1, 1, "NONE", now, now));
    }

    public Optional<BusinessVoucherLink> find(String tenantCode, String businessType, long businessId,
        String businessAction) {
        requireLegacyFixture();
        return repository.findByBusiness(tenantCode, businessType, businessId, businessAction);
    }

    @Transactional
    public void updateVoucherStatus(long voucherId, String status) {
        requireLegacyFixture();
        repository.findByVoucherId(voucherId).ifPresent(link -> {
            guard(link.tenantCode());
            repository.save(link.withVoucherStatus(status));
        });
    }

    @Transactional
    public void markVoucherChanged(long voucherId) {
        requireLegacyFixture();
        repository.findByVoucherId(voucherId).ifPresent(link -> {
            guard(link.tenantCode());
            repository.save(link.withVoucherChanged());
        });
    }

    @Transactional
    public void markBusinessChanged(String tenantCode, String businessType, long businessId, String action) {
        requireLegacyFixture();
        guard(tenantCode);
        find(tenantCode, businessType, businessId, action)
            .ifPresent(link -> repository.save(link.withBusinessChanged()));
    }

    @Transactional
    public BusinessVoucherLink synchronize(BusinessVoucherLink link) {
        requireLegacyFixture();
        guard(link.tenantCode());
        return repository.save(link.synchronizedRevisions());
    }

    @Transactional
    public void delete(BusinessVoucherLink link) {
        requireLegacyFixture();
        guard(link.tenantCode());
        repository.delete(link.linkId());
    }

    private BusinessVoucherLink insert(AssetBusinessScope scope, String businessType, long businessId,
        String businessAction, long voucherId) {
        return insertRow(scope, scope.getTenantCode(), businessType, businessId, businessAction, voucherId);
    }

    private BusinessVoucherLink insert(FundBusinessScope scope, String businessType, long businessId,
        String businessAction, long voucherId) {
        return insertRow(scope, scope.getTenantCode(), businessType, businessId, businessAction, voucherId);
    }

    private BusinessVoucherLink insertRow(Object scope, String tenantCode, String businessType, long businessId,
        String businessAction, long voucherId) {
        LocalDateTime now = LocalDateTime.now();
        BusinessVoucherLink candidate = new BusinessVoucherLink(0, tenantCode, businessType, businessId,
            businessAction, voucherId, "DRAFT", 1, 1, "NONE", now, now);
        BusinessVoucherLinkMapper.BusinessVoucherLinkRow row = toRow(candidate);
        int affected = scope instanceof AssetBusinessScope asset ? mapper.insert(asset, row)
            : mapper.insert((FundBusinessScope) scope, row);
        requireOne(affected, "业务凭证关联创建");
        if (row.id == null || row.id <= 0) throw new IllegalStateException("业务凭证关联未取得数据库生成主键");
        var written = scope instanceof AssetBusinessScope asset ? mapper.findById(asset, row.id)
            : mapper.findById((FundBusinessScope) scope, row.id);
        return requireWrittenVoucherLink(withId(candidate, row.id), toOptional(written, tenantCode));
    }

    private BusinessVoucherLink update(AssetBusinessScope scope, BusinessVoucherLink link) {
        requireSameTenant(scope.getTenantCode(), link);
        requireOne(mapper.update(scope, toRow(link)), "业务凭证关联更新");
        return requireWrittenVoucherLink(link, toOptional(mapper.findById(scope, link.linkId()), scope.getTenantCode()));
    }

    private BusinessVoucherLink update(FundBusinessScope scope, BusinessVoucherLink link) {
        requireSameTenant(scope.getTenantCode(), link);
        requireOne(mapper.update(scope, toRow(link)), "业务凭证关联更新");
        return requireWrittenVoucherLink(link, toOptional(mapper.findById(scope, link.linkId()), scope.getTenantCode()));
    }

    private BusinessVoucherLink update(VoucherBusinessScope scope, BusinessVoucherLink link) {
        requireSameTenant(scope.getTenantCode(), link);
        requireOne(mapper.update(scope, toRow(link)), "业务凭证关联更新");
        return requireWrittenVoucherLink(link, findByVoucherId(scope, link.voucherId()));
    }

    private BusinessVoucherLink update(ExternalVoucherWriteScope scope, BusinessVoucherLink link) {
        requireSameTenant(scope.getTenantCode(), link);
        requireOne(mapper.update(scope, toRow(link)), "业务凭证关联更新");
        return requireWrittenVoucherLink(link, findByVoucherId(scope, link.voucherId()));
    }

    private static BusinessVoucherLink requireWrittenVoucherLink(BusinessVoucherLink expected, Optional<BusinessVoucherLink> written) {
        BusinessVoucherLink actual = written.orElse(null);
        if (!expected.equals(actual)) {
            throw new IllegalStateException("业务凭证关联写后事实不一致");
        }
        return actual;
    }

    private Optional<BusinessVoucherLink> toOptional(BusinessVoucherLinkMapper.BusinessVoucherLinkRow row,
        String tenantCode) {
        return row == null ? Optional.empty() : Optional.of(toDomain(row, tenantCode));
    }

    private BusinessVoucherLink toDomain(BusinessVoucherLinkMapper.BusinessVoucherLinkRow row,
        String tenantCode) {
        return new BusinessVoucherLink(
            requirePositive(row.id, "关联ID"), tenantCode, row.businessType, requirePresent(row.businessId),
            row.businessAction, requirePositive(row.voucherId, "凭证ID"), row.linkStatus,
            requirePresent(row.businessRevision), requirePresent(row.voucherRevision), row.differenceStatus,
            parseTime(row.createdAt), parseTime(row.updatedAt)
        );
    }

    private BusinessVoucherLinkMapper.BusinessVoucherLinkRow toRow(BusinessVoucherLink link) {
        BusinessVoucherLinkMapper.BusinessVoucherLinkRow row = new BusinessVoucherLinkMapper.BusinessVoucherLinkRow();
        row.id = link.linkId() == 0 ? null : link.linkId();
        row.businessType = link.businessType();
        row.businessId = link.businessId();
        row.businessAction = link.businessAction();
        row.voucherId = link.voucherId();
        row.linkStatus = link.linkStatus();
        row.businessRevision = link.businessRevision();
        row.voucherRevision = link.voucherRevision();
        row.differenceStatus = link.differenceStatus();
        row.createdAt = iso(link.createdAt());
        row.updatedAt = iso(link.updatedAt());
        return row;
    }

    private BusinessVoucherLink withId(BusinessVoucherLink link, Long id) {
        return new BusinessVoucherLink(id, link.tenantCode(), link.businessType(), link.businessId(),
            link.businessAction(), link.voucherId(), link.linkStatus(), link.businessRevision(),
            link.voucherRevision(), link.differenceStatus(), link.createdAt(), link.updatedAt());
    }

    private void requireSameTenant(String tenantCode, BusinessVoucherLink link) {
        if (link == null || !tenantCode.equals(link.tenantCode())) {
            throw new BusinessException(4404, "不能访问其他企业的业务凭证关联", HttpStatus.FORBIDDEN);
        }
    }

    private void requireSameLink(BusinessVoucherLink stored, BusinessVoucherLink requested) {
        if (stored.linkId() != requested.linkId()
            || !stored.businessType().equals(requested.businessType())
            || stored.businessId() != requested.businessId()
            || !stored.businessAction().equals(requested.businessAction())
            || stored.voucherId() != requested.voucherId()) {
            throw new IllegalStateException("业务凭证关联对象与固定表当前记录不一致");
        }
    }

    private BusinessException duplicateLink() {
        return new BusinessException(4451, "该业务已存在关联凭证，请勿重复操作", HttpStatus.BAD_REQUEST);
    }

    private IllegalStateException missingStoredLink() {
        return new IllegalStateException("业务凭证关联当前记录不存在");
    }

    private IllegalStateException missingTrustedScope() {
        return new IllegalStateException("业务凭证生产持久化必须通过可信固定表作用域");
    }

    private void requireLegacyFixture() {
        if (mapper != null) throw missingTrustedScope();
    }

    private static void requireOne(int affected, String operation) {
        if (affected != 1) throw new IllegalStateException(operation + "受影响行数不是1");
    }

    private static long requirePositive(Long value, String field) {
        if (value == null || value <= 0) throw new IllegalStateException(field + "缺少有效值");
        return value;
    }

    private static long requirePresent(Long value) {
        if (value == null) throw new IllegalStateException("业务凭证关联字段缺少有效值");
        return value;
    }

    private static String iso(LocalDateTime value) {
        return value == null ? null : value.toString();
    }

    private static LocalDateTime parseTime(String value) {
        return value == null ? null : LocalDateTime.parse(value);
    }

    private void guard(String tenantCode) {
        if (lifecycleWriteGuard != null) lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
    }
}
