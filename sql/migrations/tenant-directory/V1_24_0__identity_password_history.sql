-- 公共身份密码历史覆盖事实；旧身份不回填、不推定覆盖状态。
-- 所有散列列属于受保护数据，不输出实际值；不授予企业或平台访问权限。
-- DDL隐式提交，同名未知对象或结构漂移时停止并按精确恢复条件处理。
CREATE TABLE identity_password_history (
    user_id BIGINT NOT NULL COMMENT '公共身份稳定编号，与实际身份同事务核验',
    coverage_state VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '历史覆盖状态仅KNOWN或UNKNOWN，缺行不得推定',
    history_count INT NOT NULL COMMENT '已知真实旧散列数量，合法范围0至5',
    current_hash LONGTEXT NULL COMMENT '真实当前散列的受保护比较值，不得输出',
    history_1 LONGTEXT NULL COMMENT '最近一次真实旧散列的受保护比较值，不得输出',
    history_2 LONGTEXT NULL COMMENT '第二次真实旧散列的受保护比较值，不得输出',
    history_3 LONGTEXT NULL COMMENT '第三次真实旧散列的受保护比较值，不得输出',
    history_4 LONGTEXT NULL COMMENT '第四次真实旧散列的受保护比较值，不得输出',
    history_5 LONGTEXT NULL COMMENT '第五次真实旧散列的受保护比较值，不得输出',
    PRIMARY KEY (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='公共身份密码历史覆盖和受保护比较事实';
