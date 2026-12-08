package com.fms.audit;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/**
 * 企业业务成功审计的公共契约；本接口不提供审计实现。
 *
 * <p>调用前必须通过可信平台机制确定当前主体及实际目标企业。提供方应使用可信装配的
 * {@link com.fms.auth.TrustedTenantAccess} 的 {@code requireCurrent(actionCode, WRITE)}
 * 自行取得并核验当前写入授权，不能把调用方自报的主体、企业或授权对象当作可信根。
 * 平台业务域、安全事件及确定失败事件使用各自适用的合同。
 * 旧审计入口须执行同等身份、动作、字段与事务校验，否则须停止生产可达并迁移调用者。
 */
public interface TenantBusinessAuditPort {

    /**
     * 在来源已确认的事务及锁序内绑定企业、主体、动作和事件身份。
     *
     * <p>提供方必须核对权限动作与可信来源、审计动作及实际对象归属的映射；未知或
     * 矛盾时拒绝。来源没有可信的当前主体或目标企业时，不得伪造上下文。
     * 提供方负责在成功、异常、未追加及事务结束时收尾其取得的授权，且不得提前释放事务锁。
     *
     * @param actionCode 与实际业务操作一致的服务端登记权限动作
     * @param facts 来源真实业务动作事实，提供方仍须校验和去敏
     * @param identity 来源真实业务事件的稳定身份
     * @param requestId 可信链路标识；缺省是否允许依来源正式合同处理，不参与事件去重
     * @return 仅在当前事务、线程和企业范围内有效的审计上下文
     */
    AuditContext begin(
            String actionCode,
            TenantBusinessAuditWriter.ActionFacts facts,
            AuditEventIdentity identity,
            String requestId);

    /**
     * 来源业务服务产生的稳定事件身份。
     *
     * <p>完整去重身份还包括提供方核定的可信企业域，不能仅依赖本记录的相等比较。
     * 字符串键按严格UTF-8原字节解释，不修剪、折叠、规范化或截断；NULL与空串不同。
     * 同一业务事件重试须复用事件键；无真实事件键时保留NULL，不由本记录生成替代键。
     *
     * @param sourceNamespace 经服务端核验的来源命名空间
     * @param eventKey 从真实持久业务事件取得的稳定事件键；真实缺失时为NULL
     * @param subEventKey 真实子事件键；仅真实没有子事件时可为 {@code null}
     */
    record AuditEventIdentity(String sourceNamespace, String eventKey, String subEventKey) {
        public AuditEventIdentity {
            if (sourceNamespace == null || sourceNamespace.isEmpty() || sourceNamespace.length() > 128
                    || sourceNamespace.chars().anyMatch(value -> value > 0x7f)) {
                throw new IllegalArgumentException("审计来源命名空间必须为1至128字节ASCII");
            }
            requireUtf8(eventKey);
            requireUtf8(subEventKey);
        }

        /**
         * 正式15技术§5.1的版本1完整身份候选摘要；不证明命名空间已登记或域已获授权。
         * 提供方仍须比较可信域、来源原键与子事件的完整元组，不能以本摘要建立唯一约束。
         * 没有真实事件键时返回NULL，后续只能沿来源已有的真实追加身份处理。
         */
        public byte[] candidateHash(String auditDomain, String ownerIdentity) {
            return candidateHash(auditDomain, ownerIdentity, sourceNamespace.getBytes(StandardCharsets.US_ASCII),
                bytes(eventKey), bytes(subEventKey));
        }

        /** 用于核对数据库保存的身份原字节，不经过字符串解码或替换。 */
        public static byte[] candidateHash(String auditDomain, String ownerIdentity,
            byte[] sourceNamespace, byte[] eventKey, byte[] subEventKey) {
            if (auditDomain == null || auditDomain.isEmpty() || ownerIdentity == null || ownerIdentity.isEmpty()) {
                throw new IllegalArgumentException("审计域及稳定所有者身份缺失");
            }
            requireUtf8(auditDomain);
            requireUtf8(ownerIdentity);
            if (eventKey == null) return null;
            if (sourceNamespace == null || sourceNamespace.length == 0 || sourceNamespace.length > 128) {
                throw new IllegalArgumentException("审计来源命名空间必须为1至128字节ASCII");
            }
            for (byte value : sourceNamespace) {
                if (value < 0) throw new IllegalArgumentException("审计来源命名空间必须为ASCII");
            }
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                digest.update((byte) 1);
                appendIdentityPart(digest, bytes(auditDomain));
                appendIdentityPart(digest, bytes(ownerIdentity));
                appendIdentityPart(digest, sourceNamespace);
                appendIdentityPart(digest, eventKey);
                appendIdentityPart(digest, subEventKey);
                return digest.digest();
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException("审计事件身份摘要算法不可用");
            }
        }

        private static void appendIdentityPart(MessageDigest digest, byte[] value) {
            digest.update((byte) (value == null ? 0 : 1));
            digest.update(ByteBuffer.allocate(Long.BYTES).putLong(value == null ? 0 : value.length).array());
            if (value != null) digest.update(value);
        }

        private static byte[] bytes(String value) {
            return value == null ? null : value.getBytes(StandardCharsets.UTF_8);
        }

        private static void requireUtf8(String value) {
            if (value != null && !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
                throw new IllegalArgumentException("审计事件身份不是合法UTF-8");
            }
        }
    }

    /** 绑定原事务的成功审计上下文；事务结束后不得复用。 */
    interface AuditContext {

        /**
         * 追加本次真实业务变更的成功审计事实。
         *
         * <p>业务写入与审计须使用同一主数据源、连接、线程及原事务。必需审计失败
         * 必须使原事务不可提交并传播失败，即使来源捕获异常也不得提交业务。
         * 同身份同稳定事实复用，异事实拒绝；并发及跨在线／归档均按原事实完整比较，
         * 请求标识的变化不得单独造成冲突。
         *
         * <p>提供方须对同一份稳定副本按动作校验允许字段、类型、值及嵌套结构并去敏，
         * 不得存储或回显秘密、凭据、完整请求、异常全文或未获准字段。
         *
         * @param beforeFields 真实变更前事实；字段及空值语义由适用动作合同确定
         * @param afterFields 真实变更后事实；字段及空值语义由适用动作合同确定
         * @return 审计事件标识
         */
        long appendSanitizedSuccess(Map<String, ?> beforeFields, Map<String, ?> afterFields);
    }
}
