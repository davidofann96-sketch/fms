package com.fms.notice;

import com.fms.asset.AssetDepreciationTaskService;
import com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions;
import com.fms.common.exception.BusinessException;
import com.fms.role.DataScope;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.voucher.VoucherService;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 本人通知查询和状态变更共用当前来源、资格和固定内容投影。 */
@Service
public class NoticeCurrentProjection {
    private final NoticeCurrentSourceMapper sources;
    private final PermissionService permissions;
    private final ObjectProvider<VoucherService> vouchers;
    private final ObjectProvider<AssetDepreciationTaskService> depreciation;

    public NoticeCurrentProjection(NoticeCurrentSourceMapper sources, PermissionService permissions,
            ObjectProvider<VoucherService> vouchers, ObjectProvider<AssetDepreciationTaskService> depreciation) {
        this.sources = sources;
        this.permissions = permissions;
        this.vouchers = vouchers;
        this.depreciation = depreciation;
    }

    /** 只能由当前事务内已经签发的读取或写入范围构成。 */
    public static final class Scope {
        private final TenantTableRouteService.Route route;
        private final NoticeOwnAccess access;
        private Scope(TenantTableRouteService.Route route, NoticeOwnAccess access) {
            if ((route == null) == (access == null)) throw unavailable();
            this.route = route;
            this.access = access;
        }
        static Scope read(TenantTableRouteService.Route route, IdentityNoticeAccessService.Access platform) {
            return new Scope(route, platform);
        }
        static Scope write(NoticeOwnAccess access) { return new Scope(null, access); }
        public long getUserId() { return route == null ? access.getNoticeUserId() : route.getNoticeUserId(); }
        public String getNoticeTable() { return route == null ? access.getNoticeTable() : route.getNoticeTable(); }
        public String getTenantCode() {
            getUserId();
            return route == null ? access.getLogicalTenantCode() : route.getTenantCode();
        }
        private String enterpriseTable(String name) {
            String code = getTenantCode();
            if ("system".equals(code)) throw unavailable();
            return code.toLowerCase(Locale.ROOT) + "_" + name;
        }
        public String getVoucherTable() { return enterpriseTable("voucher"); }
        public String getPeriodTable() { return enterpriseTable("accounting_period"); }
        public String getPeriodEnabledTable() { return enterpriseTable("accounting_period_enabled"); }
        public String getCloseCommandTable() { return enterpriseTable("accounting_period_close_command"); }
        public String getAssetTable() { return enterpriseTable("fixed_asset"); }
        public String getInitializationConfigTable() { return enterpriseTable("tenant_config"); }
    }

    record Visible(Notice notice, NoticeDetail.Target target, NoticeDetail.Delivery delivery) {
        NoticeDetail detail() { return NoticeDetail.from(notice, target, delivery); }
    }
    private record Content(String title,String text,String path,String targetType,String ref) { }
    record Current(Scope scope, long owner, CurrentHomePermissions grants) { }

    Current current(Scope scope) {
        if ("system".equals(scope.getTenantCode())) return new Current(scope,scope.getUserId(),null);
        var actor = permissions.currentPrincipal();
        if (actor.isCrossTenant()) throw unavailable();
        var grants = permissions.currentHomeFacts(scope.getTenantCode());
        Long owner = sources.tenantId(scope);
        if (owner == null || owner <= 0 || !Long.valueOf(scope.getUserId()).equals(grants.userId())
                || !scope.getTenantCode().equals(grants.homeTenantCode())) throw unavailable();
        return new Current(scope,owner,grants);
    }

    Visible detail(Scope scope,long id) {
        Integer status=sources.status(scope,id);
        if (status==null) throw new BusinessException(6002,"通知不存在",HttpStatus.NOT_FOUND);
        if (status==0) throw forbidden();
        var row=sources.visible(scope,id);
        if (status!=1 || row==null || !Long.valueOf(scope.getUserId()).equals(row.userId())
                || !Long.valueOf(id).equals(row.noticeId()) || !Integer.valueOf(0).equals(row.isDeleted())) throw unavailable();
        return requireVisible(current(scope),row.toNotice(scope.getTenantCode()));
    }

    Visible requireVisible(Current current,Notice notice) {
        Visible visible=project(current,notice);
        if (visible==null) throw forbidden();
        return visible;
    }

    Visible project(Current current,Notice notice) {
        Scope scope=current.scope();
        if (notice.deleted() || notice.userId()!=scope.getUserId() || !scope.getTenantCode().equals(notice.tenantCode())) throw unavailable();
        var rows=sources.source(scope,notice);
        if (rows==null || rows.size()!=1) throw unavailable();
        var source=rows.getFirst();
        if (source.ownerId()!=current.owner() || source.intentId()<=0 || source.revision()==null || source.objectRef()==null)
            throw unavailable();
        Content content=content(current,notice,source);
        if (content==null) return null;
        var expiry=NoticeDetail.zoned(notice.createdAt()).plusHours(24);
        boolean live=expiry.toInstant().isAfter(java.time.Instant.now());
        var target=live && content.targetType()!=null ? new NoticeDetail.Target(content.targetType(),content.ref(),expiry) : null;
        var result=new Notice(notice.id(),notice.tenantCode(),notice.userId(),notice.eventKey(),notice.type(),
            content.title(),content.text(),target==null?null:content.path(),notice.read(),notice.readAt(),false,null,notice.createdAt());
        return new Visible(result,target,delivery(source));
    }

    private static NoticeDetail.Delivery delivery(NoticeCurrentSourceMapper.Source source) {
        String state=source.channelState();
        if (state!=null) {
            if (!"QUEUED".equals(source.outcome()) || !Set.of("PENDING","CLAIMED","IN_FLIGHT","RETRY_WAIT","ACCEPTED",
                    "FAILED","UNKNOWN","BLOCKED").contains(state)) throw unavailable();
        } else {
            state=switch (source.outcome()) {
                case "CREATED" -> "SKIPPED_PREFERENCE";
                case "CHANNEL_UNPROVEN" -> "CHANNEL_UNPROVEN";
                case null, default -> throw unavailable();
            };
        }
        return new NoticeDetail.Delivery("CREATED",state);
    }

    private Content content(Current current, Notice notice, NoticeCurrentSourceMapper.Source source) {
        Scope scope=current.scope();
        if (notice.type()==NoticeType.PASSWORD_EXPIRING) {
            if (!"PASSWORD_EXPIRATION".equals(source.sourceCode()) || !Long.toString(scope.getUserId()).equals(source.objectRef())) throw unavailable();
            var changed=sources.passwordRevision(scope);
            if (changed==null) throw unavailable();
            if (!source.revision().equals(changed)) return null;
            LocalDate expires;
            try { expires=PasswordExpirationReminderScheduler.expiryDate(changed); }
            catch (java.time.DateTimeException malformed) { throw unavailable(); }
            if (!PasswordExpirationReminderScheduler.eventKey(scope.getUserId(),expires).equals(notice.eventKey())) throw unavailable();
            LocalDate today=LocalDate.now(NoticeDetail.BUSINESS_ZONE);
            if (today.isBefore(expires.minusDays(PasswordExpirationReminderScheduler.REMINDER_LEAD_DAYS)) || today.isAfter(expires)) return null;
            return new Content("密码即将过期","您的登录密码将在 7 天后过期，请及时修改。","/change-password","profile",null);
        }
        if (current.grants()==null) throw unavailable();
        var closure=NoticeClosure.of(notice.type().name());
        if (closure==null) return periodResult(current,notice,source);
        if (!closure.source.name().equals(source.sourceCode())) throw unavailable();
        long object=positive(source.objectRef());
        if (!closure.eventKey(scope.getTenantCode(),object,source.revision()).equals(notice.eventKey())) throw unavailable();
        if (closure == NoticeClosure.TENANT_INITIALIZATION_COMPLETED) {
            if (!granted(current, "tenant:initialize_view")) return null;
            if (object != current.owner() || !InitializationNoticeSource.valid(source.initiatorId(), source.proofRef(), source.revision())) {
                throw unavailable();
            }
            var proof = new InitializationNoticeSource(source.initiatorId(), source.proofRef(), source.revision());
            if (!Integer.valueOf(1).equals(sources.initializationCompleted(scope, proof))) throw unavailable();
            return new Content(closure.title, closure.summary, closure.target(object), "tenant_initialization", null);
        }
        if (closure.voucherSource()) return voucher(current,closure,object,source.revision());
        if (closure==NoticeClosure.CROSS_AUTHORIZATION_EXPIRED || closure==NoticeClosure.CROSS_AUTHORIZATION_REVOKED) {
            if (!all(current,"cross:assign")) return null;
            var row=sources.cross(object,current.owner());
            if (row==null || row.status()==null) throw unavailable();
            String expected=closure==NoticeClosure.CROSS_AUTHORIZATION_EXPIRED?"EXPIRED":"REVOKED";
            if (!expected.equals(row.status()) || !Long.toString(row.revision()).equals(source.revision())) return null;
            return new Content(closure.title,closure.summary,closure.target(object),"cross_auth",null);
        }
        if (closure==NoticeClosure.CLOSING_REMINDER) {
            if (!all(current,"period:view")) return null;
            var month=NoticeClosure.reminderPeriod(object);
            if (!NoticeInternalPersistenceService.closingReminderIsDue(month)) return null;
            var periods=sources.period(scope,month.getYear(),month.getMonthValue());
            if (periods==null || periods.size()>1) throw unavailable();
            if (periods.isEmpty()) return null;
            var period=periods.getFirst();
            if (period.id()==null || !NoticeInternalPersistenceService.knownPeriodStatus(period.status())) throw unavailable();
            if (!NoticeInternalPersistenceService.closingReminderIsOpen(List.of(period.status()))) return null;
            return new Content(closure.title,closure.summary,closure.target(object),"closing",period.id());
        }
        if (closure==NoticeClosure.DEPRECIATION_PENDING) {
            if (!granted(current,"asset_depreciation:view") || !granted(current,"asset_depreciation:execute")
                    || !granted(current,"voucher:create")) return null;
            var month=NoticeClosure.reminderPeriod(object);
            if (!YearMonth.now(NoticeDetail.BUSINESS_ZONE).equals(month)) return null;
            var service=depreciation.getObject();
            boolean completed=service.list(scope.getTenantCode()).stream().anyMatch(task -> task.year()==month.getYear()
                && task.month()==month.getMonthValue() && "草稿已生成".equals(task.status()));
            if (completed || !service.readiness(scope.getTenantCode(),month.getYear(),month.getMonthValue()).ready()) return null;
            return new Content(closure.title,closure.summary,closure.target(object),"depreciation",null);
        }
        throw unavailable();
    }

    private Content voucher(Current current,NoticeClosure closure,long id,String revision) {
        if (!granted(current,"voucher:view")) return null;
        var rows=sources.voucher(current.scope(),id);
        if (rows==null || rows.size()!=1) throw unavailable();
        var v=rows.getFirst();
        if (v.status()==null || v.submission()==null || v.everPosted()==null) throw unavailable();
        boolean creator=Long.valueOf(current.scope().getUserId()).equals(v.creator());
        if (closure==NoticeClosure.VOUCHER_PENDING_REVIEW) {
            if (!granted(current,"voucher:review")) return null;
            if (v.creator()==null || !NoticeInternalPersistenceService.knownPeriodStatus(v.periodStatus())) throw unavailable();
            if ((!creator && !(all(current,"voucher:view") && all(current,"voucher:review"))) ||
                    (creator && !vouchers.getObject().allowSameAuditorForOwnNotice(current.scope()))) return null;
            if (!"待复核".equals(v.status()) || v.everPosted()!=0 || !v.submission().toString().equals(revision)
                    || !List.of("进行中","已结转").contains(v.periodStatus())) return null;
        } else {
            if (!creator) return null;
            if (closure==NoticeClosure.VOUCHER_POSTED) {
                if (!"已记账".equals(v.status()) || v.everPosted()!=1 || !revision.equals(v.postedAt())) return null;
            } else if (!"草稿".equals(v.status()) || !v.submission().toString().equals(revision)) return null;
        }
        return new Content(closure.title,closure.summary,closure.target(id),"voucher",Long.toString(id));
    }

    private Content periodResult(Current current,Notice notice,NoticeCurrentSourceMapper.Source source) {
        NoticeType type=notice.type();
        boolean failed=type==NoticeType.CLOSING_FAILED;
        boolean aged=type==NoticeType.AGED_ASSET_REMINDER;
        if (!failed && !aged && type!=NoticeType.CLOSING_COMPLETED) throw unavailable();
        if (!(failed?"closing-failed:":"closing-completed:").concat(source.revision()).equals(notice.eventKey())
                || !(failed?"PERIOD_CLOSE_FAILED":"PERIOD_CLOSED").equals(source.sourceCode())
                || !source.revision().equals(source.proofRef()) || !source.revision().matches("[0-9a-f]{32}")) throw unavailable();
        if (aged ? !all(current,"asset:view") : !all(current,"period:view") || failed && !all(current,"period:close")) return null;
        var row=sources.close(current.scope(),source);
        if (row==null || !(failed?"FAILED":"SUCCEEDED").equals(row.result())
                || !NoticeInternalPersistenceService.knownPeriodStatus(row.status())) throw unavailable();
        if (row.newer() || (failed == "已结账".equals(row.status())) || aged && !sources.agedAssets(current.scope())) return null;
        return new Content(aged?"逾龄资产提醒":failed?"结账失败":"结账完成",NoticeReliableMapper.periodSummary(type.name()),
                NoticeReliableMapper.periodTarget(type.name()),aged?null:"closing",aged?null:source.objectRef());
    }

    private static boolean all(Current current,String action) {
        return current.grants().forAction(action).map(grant -> grant.dataScope()==DataScope.ALL).orElse(false);
    }
    private static boolean granted(Current current,String action) { return current.grants().forAction(action).isPresent(); }
    private static long positive(String value) {
        try { return NoticeIdDeserializer.parse(value); } catch (IllegalArgumentException invalid) { throw unavailable(); }
    }
    private static BusinessException forbidden() { return new BusinessException(6003,"无权操作该通知",HttpStatus.FORBIDDEN); }
    static BusinessException unavailable() { return new BusinessException(90140001,"当前通知来源或接收资格不可核",HttpStatus.SERVICE_UNAVAILABLE); }
}
