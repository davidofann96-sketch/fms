package com.fms.tenant;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;

/** 主DataSource上的固定公共控制读取；启动仅核事实，不建立或修复身份。 */
@Mapper
interface TenantLifecycleControlMapper {
    @Select("""
        SELECT COUNT(*) FROM flyway_schema_history WHERE version = '1.10.0' AND type = 'SQL' AND success = 1 AND checksum IS
        NOT NULL
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Integer countInstalledVersion();

    @Select("""
        SELECT table_name AS name, COALESCE(engine,'') AS engine, table_type AS `table_type`, COALESCE(table_collation,'') AS collation FROM
        information_schema.tables WHERE table_schema=DATABASE() AND table_name IN
        ('fms_tenant_code_lock','fms_tenant_identity_registry','fms_tenant_lifecycle_fence')
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Map<String, Object>> controlTables();

    @Select("""
        SELECT table_name AS `table`, column_name AS name, ordinal_position AS ordinal, column_type AS `column_type`, is_nullable AS
        nullable, IF(column_default IS NULL,1,0) AS default_is_null, COALESCE(column_default,'') AS default_value, extra AS `extra`,
        COALESCE(character_set_name,'') AS character_set, COALESCE(collation_name,'') AS collation,
        COALESCE(generation_expression,'') AS generation_expression FROM information_schema.columns WHERE
        table_schema=DATABASE() AND table_name IN
        ('fms_tenant_code_lock','fms_tenant_identity_registry','fms_tenant_lifecycle_fence')
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Map<String, Object>> controlColumns();

    @Select("""
        SELECT table_name AS `table`, index_name AS name, seq_in_index AS ordinal, COALESCE(column_name,'') AS `column`,
        non_unique AS `non_unique`, IF(sub_part IS NULL,1,0) AS prefix_is_null, index_type AS `index_type` FROM information_schema.statistics WHERE
        table_schema=DATABASE() AND table_name IN
        ('fms_tenant_code_lock','fms_tenant_identity_registry','fms_tenant_lifecycle_fence')
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Map<String, Object>> controlIndexes();

    @Select("""
        SELECT COUNT(*) FROM ( SELECT tenant_code FROM fms_tenant_identity_registry UNION ALL SELECT tenant_code FROM
        fms_tenant_lifecycle_fence ) history WHERE tenant_code IS NULL OR CHAR_LENGTH(tenant_code) NOT BETWEEN 1 AND 32 OR
        REGEXP_LIKE(tenant_code, '[^A-Za-z0-9]', 'c')
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Integer countInvalidHistoricalCodes();

    @Select("""
        SELECT COUNT(*) FROM fms_tenant_code_lock WHERE tenant_code_key IS NULL OR CHAR_LENGTH(tenant_code_key) NOT BETWEEN
        1 AND 32 OR REGEXP_LIKE(tenant_code_key, '[^A-Z0-9]', 'c')
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Integer countInvalidStableKeys();

    @Select("""
        SELECT COUNT(*) FROM fms_tenant_lifecycle_fence f LEFT JOIN fms_tenant_identity_registry r ON r.tenant_id =
        f.tenant_id AND r.tenant_code = f.tenant_code WHERE f.tenant_id IS NULL OR f.tenant_id <= 0 OR r.tenant_id IS NULL
        OR r.retired_at IS NOT NULL
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Integer countInvalidBindings();

    @Select("""
        SELECT COUNT(*) FROM ( SELECT tenant_id FROM fms_tenant_lifecycle_fence GROUP BY tenant_id HAVING COUNT(*) > 1 )
        duplicated
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Integer countDuplicateBindings();

    @Select("""
        SELECT COUNT(*) FROM fms_tenant_identity_registry r LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_id =
        r.tenant_id AND f.tenant_code = r.tenant_code WHERE r.retired_at IS NULL AND f.tenant_id IS NULL
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Integer countOrphanActiveIdentities();

    @Select("""
        SELECT COUNT(*) FROM ( SELECT tenant_code FROM fms_tenant_identity_registry WHERE retired_at IS NULL GROUP BY
        tenant_code HAVING COUNT(*) > 1 ) duplicated
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Integer countDuplicateActiveCodes();

    @Select("""
        SELECT COUNT(*) FROM ( SELECT DISTINCT UPPER(tenant_code) AS tenant_code_key FROM fms_tenant_identity_registry )
        history LEFT JOIN fms_tenant_code_lock stable ON stable.tenant_code_key = history.tenant_code_key WHERE
        stable.tenant_code_key IS NULL
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Integer countMissingCodeLocks();

}
