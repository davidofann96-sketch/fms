package com.fms.employee;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auxiliary.AuxiliaryValueCodeTypeHandler;
import com.fms.auxiliary.AuxiliaryValueNameKey;
import com.fms.common.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;
import org.springframework.http.HttpStatus;

/** 普通同步在原主事务中访问固定员工关联表。 */
@Mapper
interface EmployeeAuxiliaryLinkMapper {
    String ACCESS = "<script><bind name=\"checkedAccess\" value=\"@com.fms.employee.EmployeeAuxiliaryLinkMapper$Identity@requireAccess(access)\"/>";
    String CHANGE = "<bind name=\"checkedChange\" value=\"@com.fms.employee.EmployeeAuxiliaryLinkMapper$Identity@requireChange(change)\"/>";
    String NAME_KEY = "#{nameKey,jdbcType=LONGVARBINARY,typeHandler=org.apache.ibatis.type.ByteArrayTypeHandler}";

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(ACCESS + " SELECT dim_code,enabled FROM `${checkedAccess.employeeTypeLookupTable}`"
        + " WHERE dim_code='EMPLOYEE' AND BINARY dim_code=BINARY 'EMPLOYEE' FOR UPDATE</script>")
    @ConstructorArgs({
        @Arg(name = "dimensionCode", column = "dim_code", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "enabled", column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class)
    })
    TypeFacts lockEmployeeType(@Param("access") EmployeeSynchronizationAccessService.Access access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(ACCESS + "<bind name=\"checkedCode\" value=\"@com.fms.employee.EmployeeAuxiliaryLinkMapper$Identity@valueCode(employeeId)\"/>"
        + " SELECT value_id,dim_code,value_code,value_name,parent_group_id,enabled,remark,used_by_json,original_updated_at_iso"
        + " FROM `${checkedAccess.employeeValueLookupTable}` WHERE BINARY dim_code=BINARY 'EMPLOYEE'"
        + " AND BINARY value_code=#{checkedCode,jdbcType=VARBINARY,"
        + "typeHandler=com.fms.auxiliary.AuxiliaryValueCodeTypeHandler} FOR UPDATE</script>")
    @ConstructorArgs({
        @Arg(name = "valueId", column = "value_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "dimensionCode", column = "dim_code", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "valueCode", column = "value_code", javaType = String.class, jdbcType = JdbcType.VARBINARY,
            typeHandler = AuxiliaryValueCodeTypeHandler.class),
        @Arg(name = "valueName", column = "value_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "parentGroupId", column = "parent_group_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "enabled", column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "remark", column = "remark", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "usedByJson", column = "used_by_json", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "originalUpdatedAtIso", column = "original_updated_at_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    ValueFacts lockEmployeeValue(@Param("access") EmployeeSynchronizationAccessService.Access access, @Param("employeeId") Long employeeId);

    default int insertEmployeeValue(EmployeeSynchronizationAccessService.Access access, Change change) {
        byte[] nameKey = requireAvailableEmployeeValueName(access, change, null);
        int affected = insertEmployeeValueRow(access, change, nameKey);
        if (affected == 1) verifyStoredEmployeeValueName(access, change, nameKey);
        return affected;
    }

    default int updateEmployeeValueName(EmployeeSynchronizationAccessService.Access access, Long valueId, Change change) {
        Identity.requireValueId(valueId);
        Identity.requireChange(change);
        ValueFacts current = lockEmployeeValue(access, change.employeeId());
        if (current == null || !valueId.equals(current.valueId()) || current.valueName().equals(change.valueName())) {
            return 0;
        }
        byte[] nameKey = requireAvailableEmployeeValueName(access, change, valueId);
        int affected = updateEmployeeValueNameRow(access, valueId, current.valueName(), change, nameKey);
        if (affected == 1) verifyStoredEmployeeValueName(access, change, nameKey);
        return affected;
    }

    private byte[] requireAvailableEmployeeValueName(EmployeeSynchronizationAccessService.Access access,
        Change change, Long excludedValueId) {
        AuxiliaryValueNameKey.requireInstalled(findEmployeeValueNameSchemaDigest(access));
        byte[] nameKey = AuxiliaryValueNameKey.forNewName(Identity.requireChange(change).valueName());
        if (hasEmployeeValueNameConflict(access, excludedValueId, nameKey)) {
            throw new BusinessException(2106, "维度值名称不可用", HttpStatus.BAD_REQUEST);
        }
        return nameKey;
    }

    private void verifyStoredEmployeeValueName(EmployeeSynchronizationAccessService.Access access,
        Change change, byte[] nameKey) {
        if (!hasStoredEmployeeValueName(access, change, nameKey)) {
            throw new IllegalStateException("员工关联名称或完整比较键保存后事实不一致");
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(ACCESS + " SELECT template_sha256 FROM `${checkedAccess.employeeValueNameVersionTable}`"
        + " WHERE BINARY template_code=BINARY '" + AuxiliaryValueNameKey.SCHEMA_VERSION + "'</script>")
    String findEmployeeValueNameSchemaDigest(@Param("access") EmployeeSynchronizationAccessService.Access access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(ACCESS + " SELECT EXISTS (SELECT 1 FROM `${checkedAccess.employeeValueLookupTable}`"
        + " WHERE dim_code='EMPLOYEE' AND BINARY dim_code=BINARY 'EMPLOYEE'"
        + " AND value_name_n1_key=" + NAME_KEY
        + " <if test=\"excludedValueId != null\">AND value_id &lt;&gt; #{excludedValueId,jdbcType=BIGINT}</if>)</script>")
    boolean hasEmployeeValueNameConflict(@Param("access") EmployeeSynchronizationAccessService.Access access,
        @Param("excludedValueId") Long excludedValueId, @Param("nameKey") byte[] nameKey);

    @Insert(ACCESS + CHANGE + " INSERT INTO `${checkedAccess.employeeValueInsertTable}`"
        + " (dim_code,value_code,value_name,parent_group_id,enabled,remark,used_by_json,original_updated_at_iso,"
        + "value_name_n1_key,value_name_n1_version)"
        + " VALUES ('EMPLOYEE',#{checkedChange.valueCode,jdbcType=VARBINARY,"
        + "typeHandler=com.fms.auxiliary.AuxiliaryValueCodeTypeHandler},#{checkedChange.valueName,jdbcType=LONGVARCHAR},NULL,"
        + "#{checkedChange.employeeStatus,jdbcType=INTEGER},#{checkedChange.newValueRemark,jdbcType=VARCHAR},'[]',"
        + "#{checkedChange.updatedAtIso,jdbcType=VARCHAR}," + NAME_KEY + ",'"
        + AuxiliaryValueNameKey.ALGORITHM_VERSION + "')</script>")
    int insertEmployeeValueRow(@Param("access") EmployeeSynchronizationAccessService.Access access,
        @Param("change") Change change, @Param("nameKey") byte[] nameKey);

    @Update(ACCESS + CHANGE + "<bind name=\"checkedValueId\" value=\"@com.fms.employee.EmployeeAuxiliaryLinkMapper$Identity@requireValueId(valueId)\"/>"
        + " UPDATE `${checkedAccess.employeeValueNameUpdateTable}`"
        + " SET value_name=#{checkedChange.valueName,jdbcType=LONGVARCHAR},value_name_n1_key=" + NAME_KEY + ","
        + "value_name_n1_version='" + AuxiliaryValueNameKey.ALGORITHM_VERSION + "',"
        + "original_updated_at_iso=#{checkedChange.updatedAtIso,jdbcType=VARCHAR}"
        + " WHERE value_id=#{checkedValueId,jdbcType=BIGINT} AND BINARY dim_code=BINARY 'EMPLOYEE'"
        + " AND BINARY value_code=#{checkedChange.valueCode,jdbcType=VARBINARY,"
        + "typeHandler=com.fms.auxiliary.AuxiliaryValueCodeTypeHandler}"
        + " AND BINARY value_name=BINARY #{expectedValueName,jdbcType=LONGVARCHAR}</script>")
    int updateEmployeeValueNameRow(@Param("access") EmployeeSynchronizationAccessService.Access access,
        @Param("valueId") Long valueId, @Param("expectedValueName") String expectedValueName,
        @Param("change") Change change, @Param("nameKey") byte[] nameKey);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(ACCESS + CHANGE + " SELECT EXISTS (SELECT 1 FROM `${checkedAccess.employeeValueLookupTable}`"
        + " WHERE BINARY dim_code=BINARY 'EMPLOYEE' AND BINARY value_code=#{checkedChange.valueCode,jdbcType=VARBINARY,"
        + "typeHandler=com.fms.auxiliary.AuxiliaryValueCodeTypeHandler}"
        + " AND BINARY value_name=BINARY #{checkedChange.valueName,jdbcType=LONGVARCHAR}"
        + " AND value_name_n1_key=" + NAME_KEY
        + " AND BINARY value_name_n1_version=BINARY '" + AuxiliaryValueNameKey.ALGORITHM_VERSION + "')</script>")
    boolean hasStoredEmployeeValueName(@Param("access") EmployeeSynchronizationAccessService.Access access,
        @Param("change") Change change, @Param("nameKey") byte[] nameKey);

    record TypeFacts(String dimensionCode, Integer enabled) {
        public TypeFacts {
            Identity.requireDimension(dimensionCode);
            Identity.requireStatus(enabled);
        }
    }

    record ValueFacts(Long valueId, String dimensionCode, String valueCode, String valueName, Long parentGroupId,
        Integer enabled, String remark, String usedByJson, String originalUpdatedAtIso) {
        public ValueFacts {
            Identity.requireValueId(valueId);
            Identity.requireDimension(dimensionCode);
            Identity.requireStableCode(valueCode);
            Identity.requireUtf8Text(valueName);
            Identity.requireStatus(enabled);
            Identity.requireText(remark, 1024);
            Identity.requireReferences(usedByJson);
            Identity.requireTime(originalUpdatedAtIso);
        }

        @Override public String toString() { return "员工辅助值事实"; }
    }

    record Change(Long employeeId, String valueName, Integer employeeStatus, String updatedAtIso) {
        public Change {
            Identity.valueCode(employeeId);
            Identity.requireUtf8Text(valueName);
            Identity.requireStatus(employeeStatus);
            Identity.requireTime(updatedAtIso);
        }

        public String valueCode() { return Identity.valueCode(employeeId); }
        public String newValueRemark() { return "employeeId=" + employeeId; }
        @Override public String toString() { return "员工辅助值命令"; }
    }

    /** 普通类供OGNL执行固定校验；不接受表名、维度或权限输入。 */
    final class Identity {
        private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        private Identity() {}

        public static EmployeeSynchronizationAccessService.Access requireAccess(EmployeeSynchronizationAccessService.Access access) {
            if (access == null) throw new IllegalArgumentException("员工同步能力不能为空");
            return access;
        }

        public static Change requireChange(Change change) {
            if (change == null) throw new IllegalArgumentException("员工辅助值命令不能为空");
            return change;
        }

        public static Long requireValueId(Long valueId) {
            if (valueId == null || valueId <= 0) throw new IllegalArgumentException("辅助值ID必须为正数");
            return valueId;
        }

        public static String valueCode(Long employeeId) {
            if (employeeId == null || employeeId <= 0) throw new IllegalArgumentException("员工ID必须为正数");
            return String.format(Locale.ROOT, "EMP-%06d", employeeId);
        }

        private static void requireStableCode(String valueCode) {
            try {
                if (valueCode == null || !valueCode.startsWith("EMP-")
                    || !valueCode.equals(valueCode(Long.parseLong(valueCode.substring(4))))) {
                    throw new IllegalArgumentException("员工稳定编码不合法");
                }
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("员工稳定编码不合法");
            }
        }

        private static void requireDimension(String dimensionCode) {
            if (!"EMPLOYEE".equals(dimensionCode)) throw new IllegalArgumentException("员工辅助维度身份不符");
        }

        private static void requireStatus(Integer status) {
            if (status == null || (status != 0 && status != 1)) throw new IllegalArgumentException("员工辅助启停只能为0或1");
        }

        private static void requireText(String value, int maximum) {
            requireUtf8Text(value);
            if (value.codePointCount(0, value.length()) > maximum) {
                throw new IllegalArgumentException("员工辅助文本不符合字段范围");
            }
        }

        private static void requireUtf8Text(String value) {
            if (value == null || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
                throw new IllegalArgumentException("员工辅助文本不符合字段范围");
            }
        }

        private static void requireTime(String value) {
            requireText(value, 40);
            try {
                if (!value.endsWith("Z")) throw new IllegalArgumentException("员工辅助时间必须使用UTC文本");
                Instant.parse(value);
            } catch (DateTimeParseException invalid) {
                throw new IllegalArgumentException("员工辅助时间不合法");
            }
        }

        private static void requireReferences(String value) {
            if (value == null) throw new IllegalArgumentException("员工辅助引用必须为JSON数组");
            try {
                var node = JSON.readTree(value);
                if (node == null || !node.isArray()) throw new IllegalArgumentException("员工辅助引用必须为JSON数组");
                for (var item : node) {
                    if (!item.isTextual() || !StandardCharsets.UTF_8.newEncoder().canEncode(item.textValue())) {
                        throw new IllegalArgumentException("员工辅助引用必须保存合法文本");
                    }
                }
            } catch (JsonProcessingException invalid) {
                throw new IllegalArgumentException("员工辅助引用JSON不合法");
            }
        }
    }
}
