package com.fms.auth;

/**
 * 绑定当前可信主体、企业和服务端登记动作的共享授权入口。
 *
 * <p>主体与企业来自可信上下文，动作与读写模式由服务端实际用例固定。
 * 主体缺失或失效、越权、企业不符或必要事实缺失、矛盾时，按原合同拒绝。
 * 资源、字段、记录和数据范围由原权威另行授权；接口本身不证明可信签发。
 *
 * <p>提供方必须参与调用服务已开启的同一实际主数据源、事务管理器、
 * SqlSessionFactory 和绑定连接事务，不另开资源。企业查询服务外部入口
 * 拒绝外来事务并创建规定事务，不应据此拒绝提供方参与该内部合法事务。
 */
public interface TrustedTenantAccess {
    /**
     * 核验当前主体、企业和实际业务动作。
     *
     * @param actionCode 服务端登记且与实际业务操作一致的动作
     * @param mode 由真实用例固定的读取或写入模式
     * @return 绑定本次主体、企业、动作、模式和事务的授权
     */
    TenantGrant requireCurrent(String actionCode, AccessMode mode);

    /** 由实际业务用例固定的访问模式。 */
    enum AccessMode {
        READ,
        WRITE
    }

    /**
     * 当前调用范围内的只读授权投影。
     *
     * <p>主体类型和主体标识仅为唯一 ActorPrincipal 的只读投影，
     * 不构造第二主体权威；企业编码不构成 SQL 路由授权。
     * 授权不得跨请求或线程使用，关闭或事务结束后不得使用。
     * 写入口须使用匹配实际动作的 WRITE 授权，不得以 READ 或其他动作授权代替。
     * 写入授权签发及重核时须校验企业状态，禁用企业拒绝写入；WRITE 须持有
     * 生命周期写锚直至事务提交或回滚。
     */
    interface TenantGrant extends AutoCloseable {
        String tenantId();

        String tenantCode();

        String subjectType();

        String subjectId();

        /** 在同一事务和连接重核原授权范围，不得扩大或升级权限。 */
        void revalidate();

        /** 仅关闭逻辑上下文，不提前释放事务锁，也不提交或回滚事务。 */
        @Override
        void close();
    }
}
