package com.fms.employee;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Set;

/**
 * 企业员工的不可变目标行。
 *
 * <p>企业归属由后续可信Mapper能力确定，行本身不授予访问能力。原同步时间保持
 * 无偏移本地时间文本；关联结果、历史未核实与辅助值启停是不同事实。</p>
 */
public record EmployeeRow(
    Long employeeId,
    String wxUserId,
    String realName,
    String phone,
    String email,
    Long departmentId,
    String departmentName,
    String positionName,
    Long userId,
    Integer status,
    String originalLastSyncAtIso,
    String associationStatus,
    String associationValueCode,
    String associationCheckedAtIso
) {
    private static final Set<String> ASSOCIATION_STATUSES = Set.of(
        "VERIFIED", "PENDING_TYPE_MISSING", "PENDING_TYPE_DISABLED", "LEGACY_UNVERIFIED");

    public EmployeeRow {
        if (employeeId == null || employeeId <= 0) {
            throw new IllegalArgumentException("员工ID必须为正数");
        }
        requireText(wxUserId, 64, "企微匹配标识", true);
        if (wxUserId != null && wxUserId.isBlank()) {
            throw new IllegalArgumentException("无企微匹配标识应保存NULL");
        }
        requireText(realName, 64, "员工姓名", false);
        requireText(phone, 20, "员工手机号", false);
        requireText(email, 128, "员工邮箱", false);
        if (departmentId == null) {
            throw new IllegalArgumentException("原部门ID事实不能为空");
        }
        requireText(departmentName, 128, "部门名称", false);
        requireText(positionName, 128, "职位名称", false);
        if (userId != null && userId <= 0) {
            throw new IllegalArgumentException("绑定用户ID必须为正数，未绑定应保存NULL");
        }
        if (status == null || (status != 0 && status != 1)) {
            throw new IllegalArgumentException("员工启停标志只能为0或1");
        }
        requireText(originalLastSyncAtIso, 40, "原业务同步时刻", false);
        try {
            LocalDateTime.parse(originalLastSyncAtIso);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("原业务同步时刻必须是无偏移的合法本地时间");
        }
        if (associationStatus == null || !ASSOCIATION_STATUSES.contains(associationStatus)) {
            throw new IllegalArgumentException("员工关联状态未知");
        }
        requireText(associationValueCode, 64, "已核实稳定关联码", true);
        String stableCode = String.format(Locale.ROOT, "EMP-%06d", employeeId);
        if (associationValueCode != null && !associationValueCode.equals(stableCode)) {
            throw new IllegalArgumentException("稳定关联码不对应本员工ID");
        }
        if (associationStatus.equals("LEGACY_UNVERIFIED")) {
            if (associationValueCode != null || associationCheckedAtIso != null) {
                throw new IllegalArgumentException("未核实历史不能声称核实关联或新核验时间");
            }
        } else {
            if (associationStatus.equals("VERIFIED") && associationValueCode == null) {
                throw new IllegalArgumentException("已核实关联必须有稳定关联码");
            }
            requireText(associationCheckedAtIso, 40, "实际关联核验时刻", false);
            if (!associationCheckedAtIso.endsWith("Z")) {
                throw new IllegalArgumentException("实际关联核验时刻必须使用UTC文本");
            }
            try {
                Instant.parse(associationCheckedAtIso);
            } catch (DateTimeParseException exception) {
                throw new IllegalArgumentException("实际关联核验时刻必须是合法UTC时刻");
            }
        }
    }

    private static void requireText(String value, int maximumCharacters, String field, boolean nullable) {
        if (value == null) {
            if (!nullable) {
                throw new IllegalArgumentException(field + "不能为空");
            }
            return;
        }
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value)
            || value.codePointCount(0, value.length()) > maximumCharacters) {
            throw new IllegalArgumentException(field + "不符合UTF-8或物理字段范围");
        }
    }
}
