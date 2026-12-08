package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fms.asset.FixedAssetDimensionBinding;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 资产卡片和折旧制证使用的企业辅助核算固定只读映射。 */
@Mapper
public interface AuxiliaryAssetReadMapper {
    BusinessTableAccess TYPE_SELECT = BusinessTableAccess.select("auxiliary_type");
    BusinessTableAccess VALUE_SELECT = BusinessTableAccess.select("auxiliary_value");
    BusinessTableAccess GROUP_SELECT = BusinessTableAccess.select("auxiliary_group");

    default boolean isTypeEnabled(AssetBusinessScope scope, String dimCode) {
        if (scope == null) throw new IllegalArgumentException("资产辅助类型固定读取作用域无效");
        List<Integer> rows = withAssetSelect(scope, TYPE_SELECT, sqlScope -> queryTypeEnabled(sqlScope, dimCode));
        if (rows.isEmpty()) return false;
        Integer enabled = rows.get(0);
        if (rows.size() != 1 || enabled == null || (enabled != 0 && enabled != 1)) {
            throw new TenantLifecycleFenceException("资产辅助类型启用状态无法确认");
        }
        return enabled == 1;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="typeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('auxiliary_type')"/>
        SELECT enabled
        FROM `${scope.getTable(typeAccess)}`
        WHERE BINARY dim_code = BINARY #{dimCode}
        LIMIT 2
        </script>
        """)
    List<Integer> queryTypeEnabled(@Param("scope") AssetBusinessScope scope, @Param("dimCode") String dimCode);

    default FixedAssetDimensionBinding findDimensionBinding(AssetBusinessScope scope, String dimCode, String valueCode) {
        if (scope == null) throw new TenantLifecycleFenceException("固定资产维度绑定必须使用当前卡片写入范围");
        scope.requireDimensionBindingWrite();
        if (dimCode == null || dimCode.isBlank() || valueCode == null || valueCode.isBlank()) {
            throw new IllegalArgumentException("固定资产维度绑定编码无效");
        }

        List<AuxiliaryTypeWriteRow> types = withAssetSelect(scope, TYPE_SELECT,
            sqlScope -> queryBindingType(sqlScope, dimCode));
        if (types.isEmpty()) return null;
        AuxiliaryTypeWriteRow type = types.getFirst();
        if (types.size() != 1 || type == null || !dimCode.equals(type.dimCode()) || type.dimName() == null
            || type.category() == null || type.sortOrder() == null || !validFlag(type.preset())
            || !validFlag(type.enabled()) || !validFlag(type.groupEnabled()) || !validFlag(type.groupSupported())) {
            throw new TenantLifecycleFenceException("资产辅助类型绑定事实无法确认");
        }
        requireObservedUpdatedAt(type.originalUpdatedAtIso());
        if (type.enabled() == 0) return null;

        List<ValueRow> values = withAssetSelect(scope, VALUE_SELECT,
            sqlScope -> queryValueByCode(sqlScope, dimCode, valueCode));
        if (values.isEmpty()) return null;
        ValueRow value = values.getFirst();
        if (values.size() != 1 || value == null || value.valueId() == null || value.valueId() <= 0
            || !type.dimCode().equals(value.dimCode()) || !valueCode.equals(value.valueCode())
            || !validFlag(value.enabled())) {
            throw new TenantLifecycleFenceException("资产辅助值绑定事实无法确认");
        }
        requireObservedUpdatedAt(value.originalUpdatedAtIso());
        if (value.enabled() == 0) return null;

        var basis = JsonNodeFactory.instance.objectNode()
            .put("formatVersion", 1)
            .put("typeExpectedState", AuxiliaryService.typeExpectedState(scope.getTenantCode(), type))
            .put("valueObservedDigest", valueObservedDigest(value));
        return new FixedAssetDimensionBinding(value.valueId(), basis);
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(name = "dimCode", column = "dim_code", javaType = String.class),
        @Arg(name = "dimName", column = "dim_name", javaType = String.class),
        @Arg(name = "displayName", column = "display_name", javaType = String.class),
        @Arg(name = "category", column = "category", javaType = String.class),
        @Arg(name = "preset", column = "preset", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(name = "enabled", column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(name = "groupEnabled", column = "group_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(name = "groupSupported", column = "group_supported", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(name = "sortOrder", column = "sort_order", javaType = Integer.class, jdbcType = JdbcType.INTEGER,
            typeHandler = IntegerTypeHandler.class),
        @Arg(name = "originalUpdatedAtIso", column = "original_updated_at_iso", javaType = String.class)
    })
    @Select("""
        <script>
        <bind name="typeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('auxiliary_type')"/>
        SELECT dim_code, dim_name, display_name, category, preset, enabled,
               group_enabled, group_supported, sort_order, original_updated_at_iso
        FROM `${scope.getTable(typeAccess)}`
        WHERE dim_code = #{dimCode} AND BINARY dim_code = BINARY #{dimCode}
        LIMIT 2
        </script>
        """)
    List<AuxiliaryTypeWriteRow> queryBindingType(@Param("scope") AssetBusinessScope scope,
        @Param("dimCode") String dimCode);

    private static boolean validFlag(Integer value) {
        return value != null && (value == 0 || value == 1);
    }

    private static void requireObservedUpdatedAt(String text) {
        if (text == null) throw new TenantLifecycleFenceException("资产辅助维度原更新时间无法确认");
        try {
            Instant.parse(text);
        } catch (DateTimeParseException invalid) {
            throw new TenantLifecycleFenceException("资产辅助维度原更新时间无法确认");
        }
    }

    private static String valueObservedDigest(ValueRow value) {
        var facts = JsonNodeFactory.instance.arrayNode()
            .add(value.valueId()).add(value.dimCode()).add(value.valueCode())
            .add(value.enabled()).add(value.originalUpdatedAtIso());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(facts.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK未提供SHA-256", impossible);
        }
    }

    default Optional<AuxiliaryValueRecord> findValueByCode(
        AssetBusinessScope scope, String dimCode, String valueCode
    ) {
        if (scope == null) throw new IllegalArgumentException("资产辅助值固定读取作用域无效");
        String tenantCode = scope.getTenantCode();
        List<ValueRow> rows = withAssetSelect(scope, VALUE_SELECT,
            sqlScope -> queryValueByCode(sqlScope, dimCode, valueCode));
        if (rows.isEmpty()) return Optional.empty();
        if (rows.size() != 1) throw new IllegalStateException("企业辅助值编码读取结果不唯一");
        return Optional.of(RowMapping.toValueRecord(rows.get(0), tenantCode));
    }

    default List<AuxiliaryGroupRecord> findGroups(AssetBusinessScope scope, String dimCode) {
        if (scope == null) throw new IllegalArgumentException("资产辅助分组固定读取作用域无效");
        String tenantCode = scope.getTenantCode();
        return withAssetSelect(scope, GROUP_SELECT, sqlScope -> queryGroups(sqlScope, dimCode)).stream()
            .map(row -> RowMapping.toGroupRecord(row, tenantCode))
            .toList();
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(name = "valueId", column = "value_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(name = "dimCode", column = "dim_code", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(name = "valueCode", column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(name = "valueName", column = "value_name", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(name = "parentGroupId", column = "parent_group_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(name = "enabled", column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(name = "remark", column = "remark", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(name = "usedByJson", column = "used_by_json", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(name = "originalUpdatedAtIso", column = "original_updated_at_iso", javaType = String.class,
            jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="valueAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('auxiliary_value')"/>
        SELECT value_id, dim_code, value_code, value_name, parent_group_id, enabled, remark, used_by_json,
               original_updated_at_iso
        FROM `${scope.getTable(valueAccess)}`
        WHERE BINARY dim_code = BINARY #{dimCode}
          AND BINARY value_code = #{valueCode,jdbcType=VARBINARY,typeHandler=com.fms.auxiliary.AuxiliaryValueCodeTypeHandler}
        LIMIT 2
        </script>
        """)
    List<ValueRow> queryValueByCode(@Param("scope") AssetBusinessScope scope,
        @Param("dimCode") String dimCode, @Param("valueCode") String valueCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(name = "groupId", column = "group_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(name = "dimCode", column = "dim_code", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(name = "groupName", column = "group_name", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(name = "parentGroupId", column = "parent_group_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(name = "sortOrder", column = "sort_order", javaType = Integer.class, jdbcType = JdbcType.INTEGER,
            typeHandler = IntegerTypeHandler.class),
        @Arg(name = "originalUpdatedAtIso", column = "original_updated_at_iso", javaType = String.class,
            jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="groupAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('auxiliary_group')"/>
        SELECT group_id, dim_code, group_name, parent_group_id, sort_order, original_updated_at_iso
        FROM `${scope.getTable(groupAccess)}`
        WHERE BINARY dim_code = BINARY #{dimCode}
        ORDER BY sort_order, group_id
        </script>
        """)
    List<GroupRow> queryGroups(@Param("scope") AssetBusinessScope scope, @Param("dimCode") String dimCode);

    private static <T> T withAssetSelect(AssetBusinessScope scope, BusinessTableAccess access,
        Function<AssetBusinessScope, T> query) {
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            AssetBusinessScope sqlScope = AssetBusinessScope.requireForSql(scope, access);
            claimed = true;
            return query.apply(sqlScope);
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static void cleanup(Runnable action, Throwable failure) {
        try {
            action.run();
        } catch (RuntimeException | Error cleanupFailure) {
            if (failure == null) throw cleanupFailure;
            if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
        }
    }

    record ValueRow(Long valueId, String dimCode, String valueCode, String valueName, Long parentGroupId,
        Integer enabled, String remark, String usedByJson, String originalUpdatedAtIso) { }

    record GroupRow(Long groupId, String dimCode, String groupName, Long parentGroupId, Integer sortOrder,
        String originalUpdatedAtIso) { }

    /** 从原表字段转成现有业务记录；损坏的 JSON 或时间文本直接失败，不用本地当前时间替代。 */
    final class RowMapping {
        private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() { };

        private RowMapping() { }

        static AuxiliaryValueRecord toValueRecord(ValueRow row, String tenantCode) {
            try {
                List<String> usedBy = JSON.readValue(row.usedByJson(), STRING_LIST);
                return new AuxiliaryValueRecord(
                    row.valueId(), tenantCode, row.dimCode(), row.valueCode(), row.valueName(), row.parentGroupId(),
                    row.enabled() != 0, row.remark(), usedBy, Instant.parse(row.originalUpdatedAtIso()));
            } catch (JsonProcessingException | DateTimeParseException failure) {
                throw new IllegalStateException("企业辅助值固定记录无法映射", failure);
            }
        }

        static AuxiliaryGroupRecord toGroupRecord(GroupRow row, String tenantCode) {
            try {
                return new AuxiliaryGroupRecord(
                    row.groupId(), tenantCode, row.dimCode(), row.groupName(), row.parentGroupId(), row.sortOrder(),
                    Instant.parse(row.originalUpdatedAtIso()));
            } catch (DateTimeParseException failure) {
                throw new IllegalStateException("企业辅助分组固定记录无法映射", failure);
            }
        }
    }
}
