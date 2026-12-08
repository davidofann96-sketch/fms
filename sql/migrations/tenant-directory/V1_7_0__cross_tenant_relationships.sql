-- 未安装：按跨企业关系公共表技术方案准备授权及接收企业用户分配两表。
-- 仅公共跨企业关系事实，不存企业角色或业务数据，不从编码快照取得选表能力。
-- 永久执行须完整目录、精确备份/恢复、结构版本/来源校验和独立复核全部满足。
-- 不修改已执行版本，不自动迁入旧JSON；重复执行由固定流程核结构及逐值一致性。
-- DDL失败可能留下空表；精确恢复以迁移窗口对象清单及验证后的完整备份为准。
CREATE TABLE `cross_tenant_authorization` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '公共授权关系稳定编号，原值及引用保留，自增水位同批核验',
    source_tenant_id BIGINT NOT NULL COMMENT '授权方稳定企业身份，由可信公共目录及原来源核实，不由请求直接指定',
    target_tenant_id BIGINT NOT NULL COMMENT '被授权方稳定企业身份，参与有方向的唯一关系及双边生命周期校验',
    source_tenant_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原授权方逻辑编码快照，逐字节保留，不独立授予企业表组选取能力',
    target_tenant_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原被授权方逻辑编码快照，必须与核实后的稳定身份相符',
    permissions JSON NOT NULL COMMENT '原跨企业权限集合的稳定字符串数组，不存枚举序号、不派生业务权限',
    valid_from_iso VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原有效期开始ISO本地日期，含首日，服务按LocalDate比较而非字符串排序',
    valid_until_iso VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原有效期结束ISO本地日期，含末日，不缩到MySQL DATE范围或推断时区',
    description LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '原授权说明全文，保留空字符串及明确NULL，不截断或补造',
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原ACTIVE、EXPIRED或REVOKED稳定状态，未知代码拒绝，无自动生效默认值',
    created_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原授权创建LocalDateTime完整ISO文本及纳秒，不替代为迁入时间',
    updated_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原授权更新LocalDateTime完整ISO文本及纳秒，缺失来源停止迁入',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '新物理插入时间，连接明确记录会话时区，不替代原业务创建事实',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '新物理更新时间，不替代原业务更新事实',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_pair (source_tenant_id, target_tenant_id),
    KEY idx_target_status (target_tenant_id, status, id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='有方向的公共跨企业授权关系，撤销保留原编号及历史';

CREATE TABLE `cross_tenant_assignment` (
    authorization_id BIGINT NOT NULL COMMENT '公共授权关系编号，由该关系核定接收企业，原关联保留',
    user_id BIGINT NOT NULL COMMENT '稳定公共用户身份编号，须核接收企业有效成员及账号状态，不按同名合并',
    permissions JSON NOT NULL COMMENT '该接收企业用户的原分配稳定字符串数组，须为有效授权权限的子集',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '新物理插入时间，连接明确记录会话时区，不声称原分配时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '新物理更新时间，不声称旧来源未保存的业务时间',
    PRIMARY KEY (authorization_id, user_id),
    KEY idx_user_authorization (user_id, authorization_id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='跨企业授权的接收企业用户分配，非普通企业角色或业务授权';
