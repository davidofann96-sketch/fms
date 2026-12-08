package com.fms.tenant;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;

/** 固定平台模板原始行；不查询企业目录，不授予业务动作能力。 */
@Mapper
public interface PlatformPrintTemplateLockMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes
        FROM `platform_system_print_template`
        ORDER BY id
        FOR SHARE
        """)
    @Results(id = "platformTemplateLockRow")
    @ConstructorArgs({
        @Arg(name = "id", column = "id", javaType = Long.class,
            jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "templateCodeBytes", column = "templateCodeBytes", javaType = byte[].class,
            jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class)
    })
    List<LockedTemplateRow> lockAllForShare();

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes
        FROM `platform_system_print_template`
        WHERE template_code = CAST(#{templateCodeBytes,jdbcType=VARBINARY} AS BINARY)
        ORDER BY id
        FOR SHARE
        """)
    @ResultMap("platformTemplateLockRow")
    LockedTemplateRow lockByCodeForShare(@Param("templateCodeBytes") byte[] templateCodeBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes
        FROM `platform_system_print_template`
        WHERE id = #{templateId,jdbcType=BIGINT}
        FOR SHARE
        """)
    @ResultMap("platformTemplateLockRow")
    LockedTemplateRow lockByIdForShare(@Param("templateId") long templateId);

    /** NULL及坏原值交由Route判定；数组不与JDBC或调用方共享。 */
    record LockedTemplateRow(Long id, byte[] templateCodeBytes) {
        public LockedTemplateRow {
            templateCodeBytes = templateCodeBytes == null ? null : templateCodeBytes.clone();
        }

        @Override
        public byte[] templateCodeBytes() {
            return templateCodeBytes == null ? null : templateCodeBytes.clone();
        }
    }
}
