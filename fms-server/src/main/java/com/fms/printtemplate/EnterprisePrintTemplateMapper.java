package com.fms.printtemplate;

import com.fms.tenant.TenantTableRouteService.PrintViewScope;
import com.fms.tenant.TenantTableRouteService.PrintUseScope;
import com.fms.tenant.TenantTableRouteService.PrintManageScope;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 企业打印模板固定表映射；业务入口必须先认领当前打印动作能力。 */
@Mapper
interface EnterprisePrintTemplateMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `${scope.enterprisePrintTemplateVersionTable}` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          source_domain AS sourceDomain, source_template_id AS sourceTemplateId, source_version_id AS sourceVersionId
        FROM `${scope.enterprisePrintTemplateTable}` t
        ORDER BY template_code
        """)
    @Results(id = "printTemplateFacts")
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
    List<PrintTemplatePersistenceRow> selectRawTemplates(@Param("scope") Object scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `${scope.enterprisePrintTemplateVersionTable}` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          source_domain AS sourceDomain, source_template_id AS sourceTemplateId, source_version_id AS sourceVersionId
        FROM `${scope.enterprisePrintTemplateTable}` t
        WHERE template_code=#{templateCodeBytes,jdbcType=VARBINARY}
        """)
    @ResultMap("printTemplateFacts")
    PrintTemplatePersistenceRow selectRawTemplate(@Param("scope") Object scope,
        @Param("templateCodeBytes") byte[] templateCodeBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `${scope.enterprisePrintTemplateVersionTable}` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          source_domain AS sourceDomain, source_template_id AS sourceTemplateId, source_version_id AS sourceVersionId
        FROM `${scope.enterprisePrintTemplateTable}` t
        WHERE id=#{id,jdbcType=BIGINT}
        """)
    @ResultMap("printTemplateFacts")
    PrintTemplatePersistenceRow selectTemplateById(@Param("scope") PrintViewScope scope, @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `${scope.enterprisePrintTemplateVersionTable}` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          source_domain AS sourceDomain, source_template_id AS sourceTemplateId, source_version_id AS sourceVersionId
        FROM `${scope.enterprisePrintTemplateTable}` t ORDER BY template_code FOR UPDATE
        """)
    @ResultMap("printTemplateFacts")
    List<PrintTemplatePersistenceRow> selectManagedTemplatesForUpdate(@Param("scope") PrintManageScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, template_code AS templateCodeBytes, template_name AS templateName,
          voucher_type AS voucherTypeBytes, source, is_default AS defaultTemplate, enabled,
          source_template_code AS sourceTemplateCodeBytes, components_json AS componentsJson,
          layout_json AS layoutJson, revision, current_version_id AS currentVersionId,
          (SELECT v.version_no FROM `${scope.enterprisePrintTemplateVersionTable}` v WHERE v.id=t.current_version_id AND v.template_id=t.id) AS currentVersionNo,
          source_domain AS sourceDomain, source_template_id AS sourceTemplateId, source_version_id AS sourceVersionId
        FROM `${scope.enterprisePrintTemplateTable}` t
        WHERE template_code=#{templateCodeBytes,jdbcType=VARBINARY} FOR UPDATE
        """)
    @ResultMap("printTemplateFacts")
    PrintTemplatePersistenceRow selectManagedTemplateForUpdate(@Param("scope") PrintManageScope scope,
        @Param("templateCodeBytes") byte[] templateCodeBytes);

    @Insert("""
        INSERT INTO `${scope.enterprisePrintTemplateWriteTable}`
          (template_code, template_name, voucher_type, source, is_default, enabled,
           source_template_code, components_json, layout_json, source_domain, source_template_id, source_version_id)
        VALUES
          (#{row.templateCodeBytes,jdbcType=VARBINARY}, #{row.templateName,jdbcType=LONGVARCHAR},
           #{row.voucherTypeBytes,jdbcType=VARBINARY}, #{row.source,jdbcType=LONGVARCHAR},
           #{row.defaultTemplate,jdbcType=TINYINT}, #{row.enabled,jdbcType=TINYINT},
           #{row.sourceTemplateCodeBytes,jdbcType=VARBINARY}, #{row.componentsJson,jdbcType=LONGVARCHAR},
           #{row.layoutJson,jdbcType=LONGVARCHAR}, #{row.sourceDomain,jdbcType=VARCHAR},
           #{row.sourceTemplateId,jdbcType=BIGINT}, #{row.sourceVersionId,jdbcType=BIGINT})
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int insertTemplate(@Param("scope") PrintManageScope scope, @Param("row") PrintTemplatePersistenceRow row);

    @Update("""
        UPDATE `${scope.enterprisePrintTemplateWriteTable}`
        SET template_name=#{templateName,jdbcType=LONGVARCHAR},
            components_json=#{componentsJson,jdbcType=LONGVARCHAR}
        WHERE template_code=#{templateCodeBytes,jdbcType=VARBINARY}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int updateTemplateFields(@Param("scope") PrintManageScope scope,
        @Param("templateCodeBytes") byte[] templateCodeBytes, @Param("templateName") String templateName,
        @Param("componentsJson") String componentsJson);

    @Update("""
        UPDATE `${scope.enterprisePrintTemplateWriteTable}`
           SET template_name=#{name}, components_json=#{components}, layout_json=#{layout}
         WHERE id=#{id} AND revision=#{revision}
        """)
    int updateLayout(@Param("scope") PrintManageScope scope, @Param("id") long id, @Param("revision") long revision,
        @Param("name") String name, @Param("components") String components, @Param("layout") String layout);

    @Update("""
        UPDATE `${scope.enterprisePrintTemplateWriteTable}`
        SET enabled=#{flag,jdbcType=TINYINT}, revision=revision+1
        WHERE template_code=#{templateCodeBytes,jdbcType=VARBINARY}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int updateEnabled(@Param("scope") PrintManageScope scope,
        @Param("templateCodeBytes") byte[] templateCodeBytes, @Param("flag") int flag);

    @Update("""
        UPDATE `${scope.enterprisePrintTemplateWriteTable}`
        SET is_default=#{flag,jdbcType=TINYINT}, revision=revision+1
        WHERE template_code=#{templateCodeBytes,jdbcType=VARBINARY}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int updateDefault(@Param("scope") PrintManageScope scope,
        @Param("templateCodeBytes") byte[] templateCodeBytes, @Param("flag") int flag);

    @Delete("""
        DELETE FROM `${scope.enterprisePrintTemplateTable}`
        WHERE id=#{id,jdbcType=BIGINT}
          AND template_code=#{templateCodeBytes,jdbcType=VARBINARY}
          AND is_default=0
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int deleteTemplate(@Param("scope") PrintManageScope scope,
        @Param("id") long id,
        @Param("templateCodeBytes") byte[] templateCodeBytes);

    default List<PrintTemplatePersistenceRow> findTemplates(PrintViewScope scope) {
        requireScope(scope);
        scope.beforeSql();
        PrintViewScope.requireForSql(scope);
        List<PrintTemplatePersistenceRow> rows = selectRawTemplates(scope);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(EnterprisePrintTemplateMapper::checked).toList();
    }

    default List<PrintTemplatePersistenceRow> findTemplates(PrintManageScope scope) {
        requireScope(scope);
        scope.beforeSql();
        PrintManageScope.requireForSql(scope);
        List<PrintTemplatePersistenceRow> rows = selectRawTemplates(scope);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(EnterprisePrintTemplateMapper::checked).toList();
    }

    default List<PrintTemplatePersistenceRow> findTemplatesForWrite(PrintManageScope scope) {
        requireScope(scope);
        scope.beforeSql();
        PrintManageScope.requireForSql(scope);
        List<PrintTemplatePersistenceRow> rows = selectManagedTemplatesForUpdate(scope);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(EnterprisePrintTemplateMapper::checked).toList();
    }

    default Optional<PrintTemplatePersistenceRow> findTemplate(PrintViewScope scope, String templateCode) {
        requireScope(scope);
        byte[] code = PrintTemplatePersistenceRow.encodeTemplateCode(templateCode);
        scope.beforeSql();
        PrintViewScope.requireForSql(scope);
        PrintTemplatePersistenceRow row = selectRawTemplate(scope, code);
        scope.afterSql();
        if (row == null) return Optional.empty();
        checked(row);
        if (!Arrays.equals(code, row.templateCodeBytes())) throw invalid();
        return Optional.of(row);
    }

    default Optional<PrintTemplatePersistenceRow> findTemplate(PrintManageScope scope, String templateCode) {
        requireScope(scope);
        byte[] code = PrintTemplatePersistenceRow.encodeTemplateCode(templateCode);
        scope.beforeSql();
        PrintManageScope.requireForSql(scope);
        PrintTemplatePersistenceRow row = selectRawTemplate(scope, code);
        scope.afterSql();
        if (row == null) return Optional.empty();
        checked(row);
        if (!Arrays.equals(code, row.templateCodeBytes())) throw invalid();
        return Optional.of(row);
    }

    default Optional<PrintTemplatePersistenceRow> findTemplateForWrite(PrintManageScope scope, String templateCode) {
        requireScope(scope);
        byte[] code = PrintTemplatePersistenceRow.encodeTemplateCode(templateCode);
        scope.beforeSql();
        PrintManageScope.requireForSql(scope);
        PrintTemplatePersistenceRow row = selectManagedTemplateForUpdate(scope, code);
        scope.afterSql();
        if (row == null) return Optional.empty();
        checked(row);
        if (!Arrays.equals(code, row.templateCodeBytes())) throw invalid();
        return Optional.of(row);
    }

    default Optional<PrintTemplatePersistenceRow> findTemplate(PrintUseScope scope) {
        requireScope(scope);
        scope.beforeSql();
        PrintUseScope.requireForSql(scope);
        byte[] code = scope.getTemplateCodeBytes();
        PrintTemplatePersistenceRow row = selectRawTemplate(scope, code);
        scope.afterSql();
        if (row == null) return Optional.empty();
        checked(row);
        if (!Arrays.equals(code, row.templateCodeBytes())) throw invalid();
        return Optional.of(row);
    }

    default int insert(PrintManageScope scope, PrintTemplatePersistenceRow row) {
        requireScope(scope);
        scope.beforeWrite(PrintManageScope.WriteKind.INSERT, row.templateCode());
        try {
            PrintManageScope.requireForWrite(scope);
            int affected = insertTemplate(scope, row);
            scope.afterWrite(affected);
            return affected;
        } catch (RuntimeException | Error failure) {
            scope.failWrite();
            throw failure;
        }
    }

    default int updateTemplateFields(PrintManageScope scope, String templateCode,
        String templateName, String componentsJson) {
        requireScope(scope);
        byte[] code = PrintTemplatePersistenceRow.encodeTemplateCode(templateCode);
        scope.beforeWrite(PrintManageScope.WriteKind.EDIT, templateCode);
        try {
            PrintManageScope.requireForWrite(scope);
            int affected = updateTemplateFields(scope, code, templateName, componentsJson);
            scope.afterWrite(affected);
            return affected;
        } catch (RuntimeException | Error failure) {
            scope.failWrite();
            throw failure;
        }
    }

    default int updateEnabled(PrintManageScope scope, String templateCode, boolean enabled) {
        requireScope(scope);
        byte[] code = PrintTemplatePersistenceRow.encodeTemplateCode(templateCode);
        scope.beforeWrite(enabled ? PrintManageScope.WriteKind.ENABLE : PrintManageScope.WriteKind.DISABLE, templateCode);
        try {
            PrintManageScope.requireForWrite(scope);
            int affected = updateEnabled(scope, code, enabled ? 1 : 0);
            scope.afterWrite(affected);
            return affected;
        } catch (RuntimeException | Error failure) {
            scope.failWrite();
            throw failure;
        }
    }

    default int updateDefault(PrintManageScope scope, String templateCode, boolean isDefault) {
        requireScope(scope);
        byte[] code = PrintTemplatePersistenceRow.encodeTemplateCode(templateCode);
        scope.beforeWrite(isDefault ? PrintManageScope.WriteKind.SET_DEFAULT : PrintManageScope.WriteKind.CLEAR_DEFAULT,
            templateCode);
        try {
            PrintManageScope.requireForWrite(scope);
            int affected = updateDefault(scope, code, isDefault ? 1 : 0);
            scope.afterWrite(affected);
            return affected;
        } catch (RuntimeException | Error failure) {
            scope.failWrite();
            throw failure;
        }
    }

    default int delete(PrintManageScope scope, long id, String templateCode) {
        requireScope(scope);
        if (id <= 0) throw invalid();
        byte[] code = PrintTemplatePersistenceRow.encodeTemplateCode(templateCode);
        scope.beforeSql();
        PrintManageScope.requireForSql(scope);
        int affected = deleteTemplate(scope, id, code);
        scope.afterSql();
        if (affected > 1) throw invalid();
        return affected;
    }

    private static void requireScope(PrintViewScope scope) {
        if (scope == null) throw invalid();
    }

    private static void requireScope(PrintManageScope scope) {
        if (scope == null) throw invalid();
    }

    private static void requireScope(PrintUseScope scope) {
        if (scope == null) throw invalid();
    }

    private static PrintTemplatePersistenceRow checked(PrintTemplatePersistenceRow row) {
        if (row == null) throw invalid();
        return row.checked();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业打印模板读取不符合身份或完整性约束");
    }
}
