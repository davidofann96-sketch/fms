package com.fms.auxiliary;

import com.fms.common.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Set;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.springframework.http.HttpStatus;

/** 辅助类型业务所用的固定锁行、更新及读回。 */
@Mapper
interface AuxiliaryTypeWriteMapper {
    default AuxiliaryTypeWriteRow lockType(AuxiliaryTypeWriteAccessService.Access access, String dimCode) {
        return access.execute(AuxiliaryTypeWriteAccessService.SqlOperation.TYPE_LOCK,
            () -> queryLockedType(access, dimCode));
    }

    @Select("""
        SELECT dim_code, dim_name, display_name, category, preset, enabled,
               group_enabled, group_supported, sort_order, original_updated_at_iso
          FROM `${access.auxiliaryTypeLockTable}`
         WHERE dim_code=#{dimCode} AND BINARY dim_code=BINARY #{dimCode}
         FOR UPDATE
        """)
    @ConstructorArgs({
        @Arg(name = "dimCode", column = "dim_code", javaType = String.class),
        @Arg(name = "dimName", column = "dim_name", javaType = String.class),
        @Arg(name = "displayName", column = "display_name", javaType = String.class),
        @Arg(name = "category", column = "category", javaType = String.class),
        @Arg(name = "preset", column = "preset", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "enabled", column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "groupEnabled", column = "group_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "groupSupported", column = "group_supported", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "sortOrder", column = "sort_order", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "originalUpdatedAtIso", column = "original_updated_at_iso", javaType = String.class)
    })
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    AuxiliaryTypeWriteRow queryLockedType(@Param("access") AuxiliaryTypeWriteAccessService.Access access,
        @Param("dimCode") String dimCode);

    default int updateEnabledRow(AuxiliaryTypeWriteAccessService.Access access, String dimCode,
        boolean enabled, String updatedAt) {
        return access.execute(AuxiliaryTypeWriteAccessService.SqlOperation.TYPE_STATUS_UPDATE,
            () -> updateEnabledRowRaw(access, dimCode, enabled, updatedAt));
    }

    @Update("""
        UPDATE `${access.auxiliaryTypeStatusTable}`
           SET enabled=#{enabled}, original_updated_at_iso=#{updatedAt}
         WHERE dim_code=#{dimCode} AND BINARY dim_code=BINARY #{dimCode}
        """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int updateEnabledRowRaw(@Param("access") AuxiliaryTypeWriteAccessService.Access access,
        @Param("dimCode") String dimCode, @Param("enabled") boolean enabled,
        @Param("updatedAt") String updatedAt);

    default int updateDisplayNameRow(AuxiliaryTypeWriteAccessService.Access access, String dimCode,
        String displayName, String updatedAt) {
        return access.execute(AuxiliaryTypeWriteAccessService.SqlOperation.TYPE_CUSTOM_NAME_UPDATE,
            () -> updateDisplayNameRowRaw(access, dimCode, displayName, updatedAt));
    }

    @Update("""
        UPDATE `${access.customNameTable}`
           SET display_name=#{displayName}, original_updated_at_iso=#{updatedAt}
         WHERE dim_code=#{dimCode} AND BINARY dim_code=BINARY #{dimCode}
           AND dim_code IN ('CUSTOM1','CUSTOM2','CUSTOM3')
        """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int updateDisplayNameRowRaw(@Param("access") AuxiliaryTypeWriteAccessService.Access access,
        @Param("dimCode") String dimCode, @Param("displayName") String displayName,
        @Param("updatedAt") String updatedAt);

    default Change setEnabled(AuxiliaryTypeWriteAccessService.Access access, String dimCode,
        boolean enabled, Instant updatedAt) {
        validateInput(dimCode, updatedAt);
        AuxiliaryTypeWriteRow before = requireLockedRow(access, dimCode);
        int flag = enabled ? 1 : 0;
        if (before.enabled() == flag) {
            return new Change(before, before, false);
        }
        requireSingleUpdate(updateEnabledRow(access, dimCode, enabled, updatedAt.toString()));
        AuxiliaryTypeWriteRow after = new AuxiliaryTypeWriteRow(before.dimCode(), before.dimName(), before.displayName(),
            before.category(), before.preset(), flag, before.groupEnabled(), before.groupSupported(), before.sortOrder(), updatedAt.toString());
        return readBackChange(access, before, after);
    }

    default Change changeCustomDisplayName(AuxiliaryTypeWriteAccessService.Access access,
        String dimCode, String displayName, Instant updatedAt) {
        validateInput(dimCode, updatedAt);
        if (!Set.of("CUSTOM1", "CUSTOM2", "CUSTOM3").contains(dimCode)) {
            throw new BusinessException(2102, "系统预置维度不允许修改名称", HttpStatus.BAD_REQUEST);
        }
        if (displayName == null || displayName.isBlank() || displayName.codePointCount(0, displayName.length()) > 128
            || !StandardCharsets.UTF_8.newEncoder().canEncode(displayName)) {
            throw new IllegalArgumentException("辅助维度显示名称须为非空白且不超过128个字符");
        }
        AuxiliaryTypeWriteRow before = requireLockedRow(access, dimCode);
        if (Objects.equals(before.displayName(), displayName)) {
            return new Change(before, before, false);
        }
        requireSingleUpdate(updateDisplayNameRow(access, dimCode, displayName, updatedAt.toString()));
        AuxiliaryTypeWriteRow after = new AuxiliaryTypeWriteRow(before.dimCode(), before.dimName(), displayName,
            before.category(), before.preset(), before.enabled(), before.groupEnabled(), before.groupSupported(), before.sortOrder(), updatedAt.toString());
        return readBackChange(access, before, after);
    }

    private static void validateInput(String dimCode, Instant updatedAt) {
        if (dimCode == null || dimCode.isBlank() || dimCode.codePointCount(0, dimCode.length()) > 64 || updatedAt == null) {
            throw new IllegalArgumentException("辅助类型编码或更新时间无效");
        }
    }

    default AuxiliaryTypeWriteRow requireLockedRow(AuxiliaryTypeWriteAccessService.Access access, String dimCode) {
        if (dimCode == null || dimCode.isBlank() || dimCode.codePointCount(0, dimCode.length()) > 64) {
            throw new IllegalArgumentException("辅助类型编码无效");
        }
        AuxiliaryTypeWriteRow row = lockType(access, dimCode);
        if (row == null) {
            throw new BusinessException(2112, "辅助核算维度不存在", HttpStatus.NOT_FOUND);
        }
        // 不以默认值修补未知物理事实；锁行保留整数标志以识别驱动布尔转换前的异常值。
        if (!dimCode.equals(row.dimCode()) || row.dimName() == null || row.category() == null || row.sortOrder() == null
            || !validFlag(row.preset()) || !validFlag(row.enabled())
            || !validFlag(row.groupEnabled()) || !validFlag(row.groupSupported()) || row.originalUpdatedAtIso() == null) {
            throw new IllegalStateException("辅助类型持久化事实无效");
        }
        try {
            Instant.parse(row.originalUpdatedAtIso());
        } catch (DateTimeParseException invalid) {
            throw new IllegalStateException("辅助类型原更新时间无效");
        }
        return row;
    }

    private Change readBackChange(AuxiliaryTypeWriteAccessService.Access access, AuxiliaryTypeWriteRow before,
        AuxiliaryTypeWriteRow expected) {
        AuxiliaryTypeWriteRow written = requireLockedRow(access, expected.dimCode());
        if (!expected.equals(written)) throw new IllegalStateException("辅助类型写入与实际读回不一致");
        return new Change(before, written, true);
    }

    private static boolean validFlag(Integer value) {
        return value != null && (value == 0 || value == 1);
    }

    private static void requireSingleUpdate(int count) {
        if (count != 1) {
            throw new IllegalStateException("辅助类型更新未影响唯一目标行");
        }
    }

    record Change(AuxiliaryTypeWriteRow before, AuxiliaryTypeWriteRow after, boolean changed) { }

    default int updateGroupEnabledRow(AuxiliaryTypeWriteAccessService.Access access, String dimCode,
        boolean groupEnabled, String updatedAt) {
        return access.execute(AuxiliaryTypeWriteAccessService.SqlOperation.TYPE_GROUP_UPDATE,
            () -> updateGroupEnabledRowRaw(access, dimCode, groupEnabled, updatedAt));
    }

    @Update("""
        UPDATE `${access.auxiliaryTypeGroupTable}`
           SET group_enabled=#{groupEnabled}, original_updated_at_iso=#{updatedAt}
         WHERE dim_code=#{dimCode} AND BINARY dim_code=BINARY #{dimCode}
           AND group_supported=1
        """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int updateGroupEnabledRowRaw(@Param("access") AuxiliaryTypeWriteAccessService.Access access,
        @Param("dimCode") String dimCode, @Param("groupEnabled") boolean groupEnabled,
        @Param("updatedAt") String updatedAt);

    default Change setGroupEnabled(AuxiliaryTypeWriteAccessService.Access access, String dimCode,
        boolean groupEnabled, Instant updatedAt) {
        validateInput(dimCode, updatedAt);
        AuxiliaryTypeWriteRow before = requireLockedRow(access, dimCode);
        if (before.groupSupported() == 0 && before.groupEnabled() == 1) {
            throw new IllegalStateException("辅助类型分组能力事实矛盾");
        }
        int flag = groupEnabled ? 1 : 0;
        if (before.groupEnabled() == flag) {
            return new Change(before, before, false);
        }
        if (before.groupSupported() == 0) {
            throw new BusinessException(2101, "该维度不支持维度值分组/层级", HttpStatus.BAD_REQUEST);
        }
        requireSingleUpdate(updateGroupEnabledRow(access, dimCode, groupEnabled, updatedAt.toString()));
        AuxiliaryTypeWriteRow after = new AuxiliaryTypeWriteRow(before.dimCode(), before.dimName(), before.displayName(),
            before.category(), before.preset(), before.enabled(), flag, before.groupSupported(), before.sortOrder(), updatedAt.toString());
        return readBackChange(access, before, after);
    }
}
