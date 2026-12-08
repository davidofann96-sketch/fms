package com.fms.notice;

import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 本人通知读写服务；调用方参数只用于与可信身份核对。 */
@Service
public class NoticeOwnPersistenceService {
    private final NoticeOwnWriteAccessService accessService;
    private final IdentityNoticeAccessService identityAccessService;
    private final TenantTableRouteService routes;
    private final NoticeMapper notices;
    private final NoticePreferenceMapper preferences;
    private final NoticeOwnMutationMapper writes;

    private final NoticeCurrentProjection projection;

    @Autowired
    public NoticeOwnPersistenceService(NoticeOwnWriteAccessService access, IdentityNoticeAccessService identityAccess,
        TenantTableRouteService routes, NoticeMapper notices, NoticePreferenceMapper preferences,
        NoticeOwnMutationMapper writes, NoticeCurrentProjection projection) {
        this.projection = projection;
        this.accessService = access;
        this.identityAccessService = identityAccess;
        this.routes = routes;
        this.notices = notices;
        this.preferences = preferences;
        this.writes = writes;
    }

    public NoticeOwnPersistenceService(NoticeOwnWriteAccessService access, IdentityNoticeAccessService identityAccess,
        TenantTableRouteService routes, NoticeMapper notices, NoticePreferenceMapper preferences,
        NoticeOwnMutationMapper writes) {
        this(access,identityAccess,routes,notices,preferences,writes,null);
    }

    private NoticeCurrentProjection sourceProjection() {
        if (projection == null) throw NoticeCurrentProjection.unavailable();
        return projection;
    }

    /** 保留既有写入探针的构造入口；本人读取仍须有可信Route。 */
    public NoticeOwnPersistenceService(NoticeOwnWriteAccessService access, IdentityNoticeAccessService identityAccess,
        NoticeMapper notices, NoticePreferenceMapper preferences, NoticeOwnMutationMapper writes) {
        this(access, identityAccess, null, notices, preferences, writes);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public List<Notice> listForUser(String tenantCode, long userId, boolean unreadOnly) {
        ReadScope scope = beginRead(tenantCode, userId);
        return readNotices(scope,notice -> !unreadOnly || !notice.read());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public List<Notice> listForUser(String tenantCode, long userId, boolean unreadOnly, NoticeType type) {
        ReadScope scope = beginRead(tenantCode, userId);
        return readNotices(scope, notice -> (!unreadOnly || !notice.read()) && (type == null || notice.type() == type));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public NoticePage pageForUser(String tenantCode, long userId, int page, boolean unreadOnly, Boolean read,
        NoticeType type, LocalDate fromDate, LocalDate toDate) {
        int normalizedPage = Math.max(page, 1);
        ReadScope scope = beginRead(tenantCode, userId);
        List<Notice> filtered = readNotices(scope, notice -> (!unreadOnly || !notice.read())
            && (read == null || notice.read() == read) && (type == null || notice.type() == type)
            && (fromDate == null || !notice.createdAt().toLocalDate().isBefore(fromDate))
            && (toDate == null || !notice.createdAt().toLocalDate().isAfter(toDate)));
        int fromIndex = (int) Math.min((long) (normalizedPage - 1) * 20, filtered.size());
        int toIndex = Math.min(fromIndex + 20, filtered.size());
        return new NoticePage(normalizedPage, 20, filtered.size(), filtered.subList(fromIndex, toIndex));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public NoticeDetail detail(String tenantCode, long userId, long id) {
        ReadScope read = beginRead(tenantCode,userId);
        var scope = NoticeCurrentProjection.Scope.read(read.route(),read.platform());
        return sourceProjection().detail(scope,id).detail();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public long unreadCount(String tenantCode, long userId) {
        return readNotices(beginRead(tenantCode,userId),notice -> !notice.read()).size();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public List<NoticePreference> listPreferences(String tenantCode, long userId) {
        ReadScope scope = beginRead(tenantCode, userId);
        List<NoticePreferenceRow> rows = scope.platform() == null
            ? preferences.findSavedForCurrentUser(scope.route())
            : preferences.findSavedForCurrentPlatformIdentity(scope.platform());
        scope.userId(); // SQL后也核对绑定，空结果不能跳过。
        if (rows == null) throw inconsistent();
        EnumMap<NoticeType, NoticePreference> saved = new EnumMap<>(NoticeType.class);
        for (NoticePreferenceRow row : rows) {
            if (row == null || row.userId() == null || row.userId() != scope.userId()) throw inconsistent();
            NoticePreference preference = row.toPreference(scope.tenantCode());
            if (saved.put(preference.type(), preference) != null) throw inconsistent();
        }
        return Arrays.stream(NoticeType.values())
            .map(type -> saved.getOrDefault(type, NoticePreference.defaults(scope.tenantCode(), scope.userId(), type, null)))
            .toList();
    }

    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public NoticeChannelPreference channelPreference(String tenantCode,long userId) {
        ReadScope scope=beginRead(tenantCode,userId);
        var rows=scope.platform()==null?preferences.findChannelForCurrentUser(scope.route())
            :preferences.findChannelForPlatformIdentity(scope.platform());
        scope.userId();return checkedChannelPreference(rows,scope.userId());
    }

    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public NoticeChannelPreference setChannelPreference(String tenantCode,long userId,boolean inApp,boolean wecom) {
        NoticeOwnAccess access=beginWrite(tenantCode,userId);lockPreferenceIdentity(access);
        var rows=preferences.findChannelForCurrentWrite(access);
        NoticeChannelPreference before=checkedChannelPreference(rows,userId);
        if(!before.configured()) {
            if(writes.insertChannelPreference(access,inApp?1:0,wecom?1:0)!=1)throw inconsistent();
        } else if(before.inAppEnabled()!=inApp || before.wecomEnabled()!=wecom) {
            if(before.revision()==Long.MAX_VALUE || writes.updateChannelPreference(access,inApp?1:0,wecom?1:0,before.revision())!=1)throw inconsistent();
        }
        NoticeChannelPreference after=checkedChannelPreference(preferences.findChannelForCurrentWrite(access),userId);
        long expectedRevision=before.configured()?before.revision()+((before.inAppEnabled()!=inApp || before.wecomEnabled()!=wecom)?1:0):1;
        if(!after.configured() || after.inAppEnabled()!=inApp || after.wecomEnabled()!=wecom || after.revision()!=expectedRevision)throw inconsistent();
        return after;
    }
    private NoticeChannelPreference checkedChannelPreference(List<NoticeChannelPreferenceRow> rows,long userId) {
        if(rows==null || rows.size()>1)throw inconsistent();
        return rows.isEmpty()?NoticeChannelPreference.defaults():rows.getFirst().toPreference(userId);
    }
    private void lockPreferenceIdentity(NoticeOwnAccess access) {
        var rows=preferences.lockCurrentIdentity(access);
        if(rows==null || rows.size()!=1 || !Long.valueOf(access.getNoticeUserId()).equals(rows.getFirst()))throw inconsistent();
    }
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Notice markRead(Long noticeId) {
        NoticeRowValues.positiveId(noticeId, "通知ID");
        NoticeOwnAccess access = beginWrite();
        prepareWrite(access);
        return markRead(access, noticeId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Notice markRead(String tenantCode, long userId, long noticeId) {
        NoticeRowValues.positiveId(noticeId, "通知ID");
        return markRead(beginWrite(tenantCode, userId), noticeId);
    }

    private Notice markRead(NoticeOwnAccess access, Long noticeId) {
        Notice current = owned(access, noticeId).toNotice(access.getLogicalTenantCode());
        var scope = sourceProjection().current(NoticeCurrentProjection.Scope.write(access));
        var visible = projection.requireVisible(scope,current).notice();
        if (current.read()) return visible;
        LocalDateTime now = LocalDateTime.now(NoticeDetail.BUSINESS_ZONE);
        if (writes.markRead(access, noticeId, status(now)) != 1) throw inconsistent();
        Notice expected = current.markRead(now);
        verifyNotice(access, expected);
        return visible.markRead(now);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public void markAllRead() {
        NoticeOwnAccess access = beginWrite();
        prepareWrite(access);
        markAllRead(access);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public void markAllRead(String tenantCode, long userId) {
        markAllRead(beginWrite(tenantCode, userId));
    }

    private void markAllRead(NoticeOwnAccess access) {
        List<NoticeRow> rows = notices.findUnreadForCurrentWrite(access);
        if (rows == null) throw inconsistent();
        if (rows.isEmpty()) return;
        var ids = new LinkedHashSet<Long>();
        var scope = sourceProjection().current(NoticeCurrentProjection.Scope.write(access));
        var visible = new ArrayList<Notice>();
        for (NoticeRow row : rows) {
            validateVisible(access,row,row == null ? null : row.noticeId());
            if (row.isRead()!=0 || !ids.add(row.noticeId())) throw inconsistent();
            var notice = row.toNotice(access.getLogicalTenantCode());
            if (projection.project(scope,notice)!=null) visible.add(notice);
        }
        LocalDateTime now = LocalDateTime.now(NoticeDetail.BUSINESS_ZONE);
        for (Notice notice : visible) {
            if (writes.markRead(access,notice.id(),status(now))!=1) throw inconsistent();
            verifyNotice(access,notice.markRead(now));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public void delete(Long noticeId) {
        NoticeRowValues.positiveId(noticeId, "通知ID");
        NoticeOwnAccess access = beginWrite();
        prepareWrite(access);
        delete(access, noticeId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public void delete(String tenantCode, long userId, long noticeId) {
        NoticeRowValues.positiveId(noticeId, "通知ID");
        delete(beginWrite(tenantCode, userId), noticeId);
    }

    private void delete(NoticeOwnAccess access, Long noticeId) {
        deleteValidated(access, List.of(noticeId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public int deleteBatch(List<Long> noticeIds) {
        validateNoticeIds(noticeIds);
        NoticeOwnAccess access = beginWrite();
        prepareWrite(access);
        return deleteValidated(access, List.copyOf(new LinkedHashSet<>(noticeIds)));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public int deleteBatch(String tenantCode, long userId, List<Long> noticeIds) {
        validateNoticeIds(noticeIds);
        return deleteValidated(beginWrite(tenantCode, userId), List.copyOf(new LinkedHashSet<>(noticeIds)));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public NoticePreference setInAppPreference(NoticeType type, boolean enabled) {
        NoticeRowValues.required(type, "通知类型");
        NoticeOwnAccess access = beginWrite();
        prepareWrite(access);
        return setInAppPreference(access, type, enabled);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public void setInAppPreference(String tenantCode, long userId, NoticeType type, boolean enabled) {
        NoticeRowValues.required(type, "通知类型");
        setInAppPreference(beginWrite(tenantCode, userId), type, enabled);
    }

    private NoticePreference setInAppPreference(NoticeOwnAccess access, NoticeType type, boolean enabled) {
        lockPreferenceIdentity(access);
        LocalDateTime now = LocalDateTime.now(NoticeDetail.BUSINESS_ZONE);
        NoticePreferenceRow saved = preferences.findSavedForCurrentWrite(access, type.name());
        NoticePreference current = saved == null
            ? NoticePreference.defaults(access.getLogicalTenantCode(), access.getNoticeUserId(), type, now)
            : preference(access, type, saved);
        return savePreference(access, current.withInAppEnabled(enabled, now));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public NoticePreference setPreference(NoticeType type, boolean inApp, boolean wecom) {
        NoticeRowValues.required(type, "通知类型");
        NoticeOwnAccess access = beginWrite();
        prepareWrite(access);
        return setPreference(access, type, inApp, wecom);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public NoticePreference setPreference(String tenantCode, long userId, NoticeType type,
        boolean inApp, boolean wecom) {
        NoticeRowValues.required(type, "通知类型");
        return setPreference(beginWrite(tenantCode, userId), type, inApp, wecom);
    }

    private NoticePreference setPreference(NoticeOwnAccess access, NoticeType type, boolean inApp, boolean wecom) {
        lockPreferenceIdentity(access);
        return savePreference(access, new NoticePreference(access.getLogicalTenantCode(), access.getNoticeUserId(),
            type, inApp, wecom, LocalDateTime.now(NoticeDetail.BUSINESS_ZONE)));
    }

    private ReadScope beginRead(String tenantCode, long userId) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
            && authentication.getPrincipal() instanceof JwtUserPrincipal principal
            && "system".equals(principal.tenantCode())) {
            IdentityNoticeAccessService.Access access = identityAccessService.forCurrentUser();
            if (!"system".equals(tenantCode) || access.getNoticeUserId() != userId
                || !"system".equals(access.getLogicalTenantCode())) throw forbidden();
            return new ReadScope(null, access);
        }
        if (routes == null) throw new TenantLifecycleFenceException("本人通知读取路由未配置");
        TenantTableRouteService.Route route = routes.currentView();
        if (!Objects.equals(route.getTenantCode(), tenantCode) || route.getNoticeUserId() != userId) throw forbidden();
        return new ReadScope(route, null);
    }

    private List<Notice> readNotices(ReadScope scope, java.util.function.Predicate<Notice> filter) {
        List<NoticeRow> rows = scope.platform() == null
            ? notices.findForCurrentUser(scope.route())
            : notices.findForCurrentPlatformIdentity(scope.platform());
        scope.userId(); // SQL后也核对绑定，空结果不能跳过。
        if (rows == null) throw inconsistent();
        var ids = new LinkedHashSet<Long>();
        List<Notice> result = new ArrayList<>(rows.size());
        NoticeCurrentProjection.Current current = null;
        for (NoticeRow row : rows) {
            if (row == null || row.noticeId() == null || row.userId() == null || row.isDeleted() == null || row.isDeleted() != 0
                || row.userId() != scope.userId() || !ids.add(row.noticeId())) throw inconsistent();
            var notice = row.toNotice(scope.tenantCode());
            if (!filter.test(notice)) continue;
            if (current == null) current = sourceProjection().current(NoticeCurrentProjection.Scope.read(scope.route(),scope.platform()));
            var visible = projection.project(current,notice);
            if (visible != null) result.add(visible.notice());
        }
        return List.copyOf(result);
    }

    private NoticeOwnAccess beginWrite() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        NoticeOwnAccess access = authentication != null && authentication.isAuthenticated()
            && authentication.getPrincipal() instanceof JwtUserPrincipal principal
            && "system".equals(principal.tenantCode())
                ? identityAccessService.forCurrentUser() : accessService.forCurrentUser();
        return access;
    }

    private NoticeOwnAccess beginWrite(String tenantCode, long userId) {
        NoticeOwnAccess access = beginWrite();
        requireRequestedOwner(access, tenantCode, userId);
        prepareWrite(access);
        return access;
    }

    private void prepareWrite(NoticeOwnAccess access) {
        writes.configureUtcSession(access);
    }

    private void requireRequestedOwner(NoticeOwnAccess access, String tenantCode, long userId) {
        if (!Objects.equals(access.getLogicalTenantCode(), tenantCode) || access.getNoticeUserId() != userId) throw forbidden();
    }

    private NoticeRow owned(NoticeOwnAccess access, Long id) {
        Integer allowed = writes.findOwnAccessStatus(access, id);
        if (allowed == null) throw new BusinessException(6002, "通知不存在", HttpStatus.NOT_FOUND);
        if (allowed == 0) throw forbidden();
        if (allowed != 1) throw inconsistent();
        NoticeRow row = notices.findOwnedVisibleForWrite(access, id);
        validateVisible(access, row, id);
        return row;
    }

    private void validateVisible(NoticeOwnAccess access, NoticeRow row, Long id) {
        if (row == null || row.noticeId() == null || row.userId() == null || row.isDeleted() == null
            || !row.noticeId().equals(id)
            || row.userId() != access.getNoticeUserId()
            || row.isDeleted() != 0) throw inconsistent();
    }

    private void verifyNotice(NoticeOwnAccess access, Notice expected) {
        NoticeRow actual = notices.findOwnedVisibleForWrite(access, expected.id());
        if (!NoticeRow.from(expected).equals(actual)) throw inconsistent();
    }

    private int deleteValidated(NoticeOwnAccess access, List<Long> ids) {
        var current = sourceProjection().current(NoticeCurrentProjection.Scope.write(access));
        for (Long id : ids) projection.requireVisible(current,owned(access,id).toNotice(access.getLogicalTenantCode()));
        NoticeStatusWrite change = status(LocalDateTime.now(NoticeDetail.BUSINESS_ZONE));
        for (Long id : ids) if (writes.markDeleted(access, id, change) != 1) throw inconsistent();
        return ids.size();
    }

    private void validateNoticeIds(List<Long> noticeIds) {
        NoticeRowValues.required(noticeIds, "通知列表");
        for (Long id : noticeIds) NoticeRowValues.positiveId(id, "通知ID");
    }

    private NoticePreference preference(NoticeOwnAccess access, NoticeType type, NoticePreferenceRow row) {
        if (row == null || row.userId() == null || row.userId() != access.getNoticeUserId()
            || !type.name().equals(row.noticeType())) throw inconsistent();
        return row.toPreference(access.getLogicalTenantCode());
    }

    private NoticePreference savePreference(NoticeOwnAccess access, NoticePreference expected) {
        NoticePreferenceRow row = NoticePreferenceRow.from(expected);
        int changed = writes.savePreference(access, new NoticePreferenceWrite(row.noticeType(), row.inAppEnabled(),
            row.wecomEnabled(), row.changedAtIso()));
        if (changed < 0 || changed > 2) throw inconsistent();
        NoticePreferenceRow actual = preferences.findSavedForCurrentWrite(access, row.noticeType());
        if (!row.equals(actual)) throw inconsistent();
        return preference(access, expected.type(), actual);
    }

    private NoticeStatusWrite status(LocalDateTime time) {
        return new NoticeStatusWrite(NoticeRowValues.encodeTime(time, "通知状态变更时间"));
    }

    private BusinessException forbidden() {
        return new BusinessException(6003, "无权操作该通知", HttpStatus.FORBIDDEN);
    }

    private IllegalStateException inconsistent() {
        return new IllegalStateException("本人通知持久化结果不一致");
    }

    private record ReadScope(TenantTableRouteService.Route route, IdentityNoticeAccessService.Access platform) {
        private String tenantCode() {
            return platform == null ? route.getTenantCode() : platform.getLogicalTenantCode();
        }

        private long userId() {
            return platform == null ? route.getNoticeUserId() : platform.getNoticeUserId();
        }
    }
}
