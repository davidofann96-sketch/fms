package com.fms.employee;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Objects;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 在普通员工同步的原事务内保存员工资料和关联辅助值。 */
@Component
class EmployeeSynchronizationWriter {
    private final EmployeeSynchronizationAccessService accesses;
    private final EmployeeSynchronizationMapper employees;
    private final EmployeeAuxiliaryLinkMapper values;
    private final SqlSessionTemplate sessions;

    @Autowired
    EmployeeSynchronizationWriter(EmployeeSynchronizationAccessService accesses, SqlSessionTemplate sessions) {
        this(accesses, null, null, Objects.requireNonNull(sessions));
    }

    EmployeeSynchronizationWriter(EmployeeSynchronizationAccessService accesses,
        EmployeeSynchronizationMapper employees, EmployeeAuxiliaryLinkMapper values) {
        this(accesses, employees, values, null);
    }

    private EmployeeSynchronizationWriter(EmployeeSynchronizationAccessService accesses,
        EmployeeSynchronizationMapper employees, EmployeeAuxiliaryLinkMapper values, SqlSessionTemplate sessions) {
        this.accesses = accesses;
        this.employees = employees;
        this.values = values;
        this.sessions = sessions;
    }

    Result synchronize(Profile profile, LocalDateTime synchronizedAt, Instant checkedAt) {
        if (profile == null || synchronizedAt == null || checkedAt == null) {
            throw new IllegalArgumentException("员工资料及两个业务时刻不能为空");
        }
        EmployeeSynchronizationMapper.WxIdentity.requireWxUserId(profile.wxUserId());
        var access = accesses.forSynchronization();
        if (sessions != null) access.bindMapperSession(sessions);
        var employees = sessions == null ? this.employees : sessions.getMapper(EmployeeSynchronizationMapper.class);
        var values = sessions == null ? this.values : sessions.getMapper(EmployeeAuxiliaryLinkMapper.class);
        access.requireAuditBeforeCommit();
        var before = employees.lockByWxUserId(access, profile.wxUserId());
        if (before != null) {
            if (!profile.wxUserId().equals(before.wxUserId())) {
                throw new IllegalStateException("员工企微身份不一致");
            }
            // 未核实历史不是明确无关联；此保护必须先于缺失／停用类型分支。
            if ("LEGACY_UNVERIFIED".equals(before.associationStatus())) {
                throw new IllegalStateException("员工历史关联尚未核实");
            }
        }
        long employeeId = before == null ? allocateId(employees, access) : before.employeeId();
        var type = values.lockEmployeeType(access);
        boolean valueQueried = type != null && type.enabled() == 1;
        String stableCode = EmployeeAuxiliaryLinkMapper.Identity.valueCode(employeeId);
        String state = valueQueried ? "VERIFIED" : type == null ? "PENDING_TYPE_MISSING" : "PENDING_TYPE_DISABLED";
        // 先构成合法最终行，字段失败不得发生在关联值已写入之后。
        var after = new EmployeeRow(employeeId, profile.wxUserId(), profile.realName(), profile.phone(), profile.email(),
            profile.departmentId(), profile.departmentName(), profile.positionName(), before == null ? null : before.userId(),
            before == null ? 1 : before.status(), synchronizedAt.toString(), state,
            valueQueried ? stableCode : before == null ? null : before.associationValueCode(), checkedAt.toString());
        EmployeeAuxiliaryLinkMapper.ValueFacts valueBefore = null;
        EmployeeAuxiliaryLinkMapper.ValueFacts valueAfter = null;
        if (valueQueried) {
            valueBefore = values.lockEmployeeValue(access, employeeId);
            boolean previouslyLinked = before != null && before.associationValueCode() != null;
            if (previouslyLinked != (valueBefore != null)
                || valueBefore != null && !stableCode.equals(valueBefore.valueCode())) {
                throw new IllegalStateException("员工稳定关联事实冲突");
            }
            if (valueBefore == null) {
                var change = new EmployeeAuxiliaryLinkMapper.Change(employeeId, after.realName(), after.status(), checkedAt.toString());
                requireValueCount(values.insertEmployeeValue(access, change));
                valueAfter = values.lockEmployeeValue(access, employeeId);
                verifyNewValue(valueAfter, change);
            } else {
                // 已有关联值的核算名称由辅助核算维护，普通同步仅更新员工主档。
                valueAfter = valueBefore;
            }
        }
        int count = before == null ? employees.insertEmployee(access, after) : employees.updateEmployee(access, after);
        if (before == null ? count != 1 : count < 0 || count > 1) {
            throw new IllegalStateException("员工保存数量不符合预期");
        }
        var stored = employees.lockById(access, employeeId);
        if (!after.equals(stored)) throw new IllegalStateException("员工保存后事实不一致");
        return new Result(access, before, stored, valueQueried, valueBefore, valueAfter);
    }

    private static long allocateId(EmployeeSynchronizationMapper employees, EmployeeSynchronizationAccessService.Access access) {
        Long maximum = employees.findMaximumId(access);
        if (maximum == null) return 1;
        if (maximum <= 0 || maximum == Long.MAX_VALUE) throw new IllegalStateException("员工编号无法安全分配");
        return Math.addExact(maximum, 1);
    }

    private void requireValueCount(int count) {
        if (count != 1) throw new IllegalStateException("员工关联值保存数量不符合预期");
    }

    private void verifyNewValue(EmployeeAuxiliaryLinkMapper.ValueFacts actual, EmployeeAuxiliaryLinkMapper.Change change) {
        if (actual == null || !actual.dimensionCode().equals("EMPLOYEE") || !actual.valueCode().equals(change.valueCode())
            || !actual.valueName().equals(change.valueName()) || actual.parentGroupId() != null
            || !Objects.equals(actual.enabled(), change.employeeStatus()) || !actual.remark().equals(change.newValueRemark())
            || !actual.usedByJson().matches("\\[\\s*\\]") || !actual.originalUpdatedAtIso().equals(change.updatedAtIso())) {
            throw new IllegalStateException("员工关联值保存后事实不一致");
        }
    }

    record Profile(String wxUserId, String realName, String phone, String email, Long departmentId,
        String departmentName, String positionName) {
        @Override public String toString() { return "员工同步资料命令"; }
    }

    /**
     * 真实同步完成后才构造的不可变结果，保留原事务用途能力。
     * valueQueried=false时，空值事实表示未查询，不能解释为值不存在或已删除。
     */
    static final class Result {
        private final EmployeeSynchronizationAccessService.Access access;
        private final EmployeeRow before;
        private final EmployeeRow after;
        private final boolean valueQueried;
        private final EmployeeAuxiliaryLinkMapper.ValueFacts valueBefore;
        private final EmployeeAuxiliaryLinkMapper.ValueFacts valueAfter;

        private Result(EmployeeSynchronizationAccessService.Access access, EmployeeRow before,
            EmployeeRow after, boolean valueQueried, EmployeeAuxiliaryLinkMapper.ValueFacts valueBefore,
            EmployeeAuxiliaryLinkMapper.ValueFacts valueAfter) {
            this.access = Objects.requireNonNull(access, "原同步能力不能为空");
            this.before = before;
            this.after = Objects.requireNonNull(after, "实际同步后事实不能为空");
            this.valueQueried = valueQueried;
            this.valueBefore = valueBefore;
            this.valueAfter = valueAfter;
        }

        EmployeeRow before() { return before; }
        EmployeeRow after() { return after; }
        boolean valueQueried() { return valueQueried; }
        EmployeeAuxiliaryLinkMapper.ValueFacts valueBefore() { return valueBefore; }
        EmployeeAuxiliaryLinkMapper.ValueFacts valueAfter() { return valueAfter; }

        /** 重核原核心、权限及固定用途；不能改取新能力补记历史成功。 */
        EmployeeSynchronizationAccessService.Access requireAuditAccess() {
            access.getLogicalTenantCode();
            return access;
        }

        @Override public String toString() { return "员工同步持久化结果（尚待同事务审计）"; }
    }
}
