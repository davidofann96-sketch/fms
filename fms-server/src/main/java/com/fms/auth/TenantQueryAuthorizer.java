package com.fms.auth;

import java.sql.Connection;

/**
 * 企业查询的封闭平台读取动作及本企公司管理员资格入口。
 *
 * <p>唯一主体来自可信 ActorPrincipal，平台身份与权限沿正式指定的
 * PlatformIdentityAuthorizationReader 权威；本企沿原成员及完整当前角色接口，不另建主体或权限权威。
 * 本接口及其返回类型不证明可信签发，也不授予其他业务动作、资源范围或表路由权限。
 * 生产消费者必须使用经核定装配的真实提供方，不得默认或兜底放行。
 */
public interface TenantQueryAuthorizer {

    /**
     * 在调用服务已经开启的合格主事务内取得平台查询授权。
     *
     * <p>参与原主数据源、事务管理器、会话工厂和绑定连接，不另开资源。
     * 主体失效、无权或必要事实缺失、矛盾时按原合同拒绝，不以空值代替拒绝。
     *
     * @return 绑定本次主体、固定动作和事务的非空授权范围
     */
    PlatformScope openPlatformView();

    /** 平台目录的具名用途；导出须显式授权，查看权不能派生导出。 */
    enum PlatformRead {
        VIEW("tenant:view"), EDIT("tenant:edit"), CONFIG("tenant:config"), EXPORT("tenant:export"),
        INITIALIZATION_RESULTS("tenant:initialize_view");
        private final String permission;
        PlatformRead(String permission) { this.permission = permission; }
        public String permission() { return permission; }
    }
    PlatformScope openPlatformRead(PlatformRead action);

    /**
     * 绑定本次请求、线程、主体、固定动作和实际事务连接的逻辑授权范围。
     *
     * <p>关闭、跨线程或事务结束后不得使用；不得迁移、重新绑定或扩大授权。
     */
    interface ReadScope extends AutoCloseable {
        void assertBound(Connection connection);
        void revalidate();
        @Override void close();
    }

    /** 在调用方原主事务和会话中取得封闭定位值；原主体或资源变化即失效，定位本身不授权。 */
    CurrentPlatformTenantQueryAuthorizer.HomeLocator locateHome(PrimaryTransactionContexts owner,
        org.apache.ibatis.session.SqlSessionFactory factory);

    CurrentPlatformTenantQueryAuthorizer.HomeLocator locateCrossTargetHome(PrimaryTransactionContexts owner,
        org.apache.ibatis.session.SqlSessionFactory factory);

    /** 目录已锁后复核同一稳定目标，再锁当前成员、用户及完整引用角色，仅签本企只读资格。 */
    HomeScope openHomeSummary(CurrentPlatformTenantQueryAuthorizer.HomeLocator locator,
        Long expectedTenantId, String expectedTenantCode);

    HomeScope openHomeTheme(CurrentPlatformTenantQueryAuthorizer.HomeLocator locator,
        Long expectedTenantId, String expectedTenantCode);

    HomeScope openCrossTargetSearch(CurrentPlatformTenantQueryAuthorizer.HomeLocator locator, Long expectedTenantId, String expectedTenantCode);

    default HomeScope openHomeInitializationResults(CurrentPlatformTenantQueryAuthorizer.HomeLocator locator,
        Long expectedTenantId, String expectedTenantCode) {
        throw new IllegalStateException("缺少本企初始化结果查看授权提供方");
    }

    enum HomeRead {
        SUMMARY, THEME, CROSS_TARGET_SEARCH, INITIALIZATION_RESULTS,
        MANUAL_INITIALIZATION_OPERATION, RETRY_INITIALIZATION_OPERATION
    }

    /** false只表示合法当前成员没有本项资格，来源矛盾或窗口失效仍须抛错。 */
    interface HomeScope extends ReadScope {
        boolean available();
        void requirePurpose(HomeRead expected);
    }

    interface PlatformScope extends ReadScope {
        void requireAction(PlatformRead expected);

        default long initializationReservationOwner() {
            throw new IllegalStateException("缺少平台初始化预留的查看主体");
        }

        /** 按当前平台导出授权读取目标和字段。只有动作码时，没有足够事实签发数据范围。 */
        default com.fms.tenant.TenantDirectoryExport.Visibility exportVisibility() {
            requireAction(PlatformRead.EXPORT);
            throw new com.fms.common.exception.BusinessException(1090, "平台企业导出范围暂不可核",
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        }

        /**
         * 核对当前范围及原绑定连接是否仍然有效。
         *
         * <p>传入的连接仅供身份核对，不得据此重新绑定授权。
         */
        void assertBound(Connection connection);

        /**
         * 在原事务和连接内重核原主体与原权限。
         *
         * <p>撤权或必要来源不可用时拒绝，不升级授权，也不转换为成功结果。
         */
        void revalidate();

        /** 只结束逻辑范围，不提交、回滚或提前释放事务锁。 */
        @Override
        void close();
    }
}
