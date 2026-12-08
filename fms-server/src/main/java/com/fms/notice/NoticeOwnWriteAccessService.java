package com.fms.notice;

import com.fms.tenant.TenantTableRouteService;
import java.util.Locale;
import org.springframework.stereotype.Service;

/** 模块14允许登录用户管理本人通知；企业与接收人均取认证事实。 */
@Service
public class NoticeOwnWriteAccessService {
    private final TenantTableRouteService routes;

    public NoticeOwnWriteAccessService(TenantTableRouteService routes) {
        this.routes = routes;
    }

    /** 必须作为本人业务主事务的首次路由调用，外层顺序在应用接入时核验。 */
    public Access forCurrentUser() {
        Access access = new Access(routes.currentNoticeExclusiveWrite());
        access.getNoticeUserId();
        access.getNoticeTable();
        return access;
    }

    /** 本人能力不可由请求构造，不授予内部发布或系统清理能力。 */
    public static final class Access implements NoticeOwnAccess {
        private final TenantTableRouteService.BusinessWriteRoute core;

        private Access(TenantTableRouteService.BusinessWriteRoute core) {
            this.core = core;
        }

        public String getNoticeTable() { return table("notice"); }
        public String getNoticePreferenceTable() { return table("notice_preference"); }
        public String getNoticeChannelPreferenceTable() { return table("notice_channel_preference"); }
        public String getLogicalTenantCode() { return core.getTenantCode(); }
        public long getNoticeUserId() { return core.getNoticeUserId(); }

        private String table(String fixedSuffix) {
            // 每次使用核心重新核验原身份、线程、可写主连接与事务。
            return core.getTenantCode().toLowerCase(Locale.ROOT) + "_" + fixedSuffix;
        }
    }
}
