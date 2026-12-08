package com.fms.printtemplate;

import com.fms.tenant.PlatformPrintTemplateLockMapper.LockedTemplateRow;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.PrintManageScope;
import com.fms.tenant.TenantTableRouteService.PrintUseScope;
import com.fms.tenant.TenantTableRouteService.PrintViewScope;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 固定平台打印事实映射；平台来源仅按当前查看、复制或使用能力读取。 */
@Mapper
interface SystemPrintTemplateMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `platform_system_print_template_version` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          NULL AS sourceDomain, NULL AS sourceTemplateId, NULL AS sourceVersionId
        FROM `platform_system_print_template` t
        ORDER BY template_code
        """)
    @Results(id = "systemPrintTemplateFacts")
    @ConstructorArgs({
        @Arg(name = "id", column = "id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "templateCodeBytes", column = "templateCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "templateName", column = "templateName", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "voucherTypeBytes", column = "voucherTypeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "source", column = "source", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "defaultTemplate", column = "defaultTemplate", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "enabled", column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "sourceTemplateCodeBytes", column = "sourceTemplateCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "componentsJson", column = "componentsJson", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "layoutJson", column = "layoutJson", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "revision", column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "currentVersionId", column = "currentVersionId", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "currentVersionNo", column = "currentVersionNo", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "sourceDomain", column = "sourceDomain", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "sourceTemplateId", column = "sourceTemplateId", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "sourceVersionId", column = "sourceVersionId", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    List<PrintTemplatePersistenceRow> selectRawTemplates();

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `platform_system_print_template_version` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          NULL AS sourceDomain, NULL AS sourceTemplateId, NULL AS sourceVersionId
        FROM `platform_system_print_template` t
        WHERE template_code=#{templateCodeBytes,jdbcType=VARBINARY}
        """)
    @ResultMap("systemPrintTemplateFacts")
    PrintTemplatePersistenceRow selectRawTemplate(@Param("templateCodeBytes") byte[] templateCodeBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `platform_system_print_template_version` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          NULL AS sourceDomain, NULL AS sourceTemplateId, NULL AS sourceVersionId
        FROM `platform_system_print_template` t
        WHERE id=#{id,jdbcType=BIGINT}
        """)
    @ResultMap("systemPrintTemplateFacts")
    PrintTemplatePersistenceRow selectById(@Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `platform_system_print_template_version` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          NULL AS sourceDomain, NULL AS sourceTemplateId, NULL AS sourceVersionId
        FROM `platform_system_print_template` t
        ORDER BY template_code FOR UPDATE
        """)
    @ResultMap("systemPrintTemplateFacts")
    List<PrintTemplatePersistenceRow> lockMasters();

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `platform_system_print_template_version` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          NULL AS sourceDomain, NULL AS sourceTemplateId, NULL AS sourceVersionId
        FROM `platform_system_print_template` t
        WHERE template_code=#{templateCodeBytes,jdbcType=VARBINARY} FOR SHARE
        """)
    @ResultMap("systemPrintTemplateFacts")
    PrintTemplatePersistenceRow selectCopySourceForShare(@Param("templateCodeBytes") byte[] templateCodeBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `platform_system_print_template_version` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          NULL AS sourceDomain, NULL AS sourceTemplateId, NULL AS sourceVersionId
        FROM `platform_system_print_template` t
        WHERE template_code=#{templateCodeBytes,jdbcType=VARBINARY} FOR UPDATE
        """)
    @ResultMap("systemPrintTemplateFacts")
    PrintTemplatePersistenceRow lockByCode(@Param("templateCodeBytes") byte[] templateCodeBytes);

    default List<PrintTemplatePersistenceRow> findTemplates(PrintViewScope scope) {
        if (scope == null) throw new TenantLifecycleFenceException("当前业务动作能力已失效或不符合固定用途");
        scope.beforeSql();
        PrintViewScope.requireForPlatformListSql(scope);
        List<PrintTemplatePersistenceRow> rows = selectRawTemplates();
        if (rows == null) throw invalid();
        List<LockedTemplateRow> actualLocks = rows.stream()
            .map(row -> new LockedTemplateRow(row.id(), row.templateCodeBytes()))
            .toList();
        scope.afterPlatformListSql(actualLocks);
        return checked(rows);
    }

    default Optional<PrintTemplatePersistenceRow> findCopySource(PrintManageScope scope) {
        if (scope == null) throw invalid();
        LockedTemplateRow locked = scope.getLockedPlatformCopySource();
        if (locked == null) return Optional.empty();
        scope.beforeSql();
        PrintManageScope.requireForPlatformCopySql(scope);
        PrintTemplatePersistenceRow row = selectCopySourceForShare(locked.templateCodeBytes());
        scope.afterPlatformCopySql(row == null ? null : new LockedTemplateRow(row.id(), row.templateCodeBytes()));
        return checked(row, locked.templateCodeBytes());
    }

    default Optional<PrintTemplatePersistenceRow> findUseSource(PrintUseScope scope) {
        if (scope == null) throw invalid();
        LockedTemplateRow locked = scope.getLockedPlatformSource();
        if (locked == null) return Optional.empty();
        scope.beforeSql();
        PrintUseScope.requireForPlatformSourceSql(scope);
        PrintTemplatePersistenceRow row = selectRawTemplate(locked.templateCodeBytes());
        scope.afterPlatformSourceSql(row == null ? null : new LockedTemplateRow(row.id(), row.templateCodeBytes()));
        return checked(row, locked.templateCodeBytes());
    }

    private static List<PrintTemplatePersistenceRow> checked(List<PrintTemplatePersistenceRow> rows) {
        if (rows == null) throw invalid();
        return rows.stream().map(row -> {
            if (row == null) throw invalid();
            return row.checked();
        }).toList();
    }

    private static Optional<PrintTemplatePersistenceRow> checked(PrintTemplatePersistenceRow row, byte[] code) {
        if (row == null) throw invalid();
        row.checked();
        if (!Arrays.equals(code, row.templateCodeBytes())) throw invalid();
        return Optional.of(row);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("平台打印模板事实读取不符合身份或完整性约束");
    }
}
