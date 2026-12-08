package com.fms.employee;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantAuditEventRow;
import java.math.BigInteger;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 普通员工同步的固定成功审计，沿用员工写入的主事务。 */
@Component
class EmployeeSynchronizationAuditWriter {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final EmployeeAuditSubjectService subjects;
    private final EmployeeSynchronizationAuditMapper mapper;
    private final SqlSessionTemplate sessions;

    @Autowired
    EmployeeSynchronizationAuditWriter(EmployeeAuditSubjectService subjects, SqlSessionTemplate sessions) {
        this(subjects, null, Objects.requireNonNull(sessions));
    }

    EmployeeSynchronizationAuditWriter(EmployeeAuditSubjectService subjects, EmployeeSynchronizationAuditMapper mapper) {
        this(subjects, mapper, null);
    }

    private EmployeeSynchronizationAuditWriter(EmployeeAuditSubjectService subjects, EmployeeSynchronizationAuditMapper mapper,
        SqlSessionTemplate sessions) {
        this.subjects = subjects;
        this.mapper = mapper;
        this.sessions = sessions;
    }

    long append(EmployeeSynchronizationWriter.Result result) {
        if (result == null) throw new IllegalArgumentException("员工同步结果不能为空");
        var subject = subjects.capture(result);
        var access = subject.requireAuditAccess(result);
        if (sessions != null) access.bindMapperSession(sessions);
        var mapper = sessions == null ? this.mapper : sessions.getMapper(EmployeeSynchronizationAuditMapper.class);
        BigInteger allocated;
        try {
            allocated = mapper.allocateId(result, subject);
        } catch (RuntimeException failed) {
            throw new IllegalStateException("员工同步审计编号查询失败");
        }
        subject.requireAuditAccess(result);
        if (allocated == null || allocated.signum() <= 0 || allocated.bitLength() > 63) {
            throw new IllegalStateException("员工同步审计编号超出正长整型范围");
        }
        var after = result.after();
        String state = switch (after.associationStatus()) {
            case "VERIFIED" -> "已关联";
            case "PENDING_TYPE_MISSING" -> "类型缺失待关联";
            case "PENDING_TYPE_DISABLED" -> "类型停用待关联";
            default -> throw new IllegalStateException("员工同步审计结果尚未核实");
        };
        boolean created = result.before() == null;
        var row = new TenantAuditEventRow(allocated.longValueExact(), subject.tenantCode(), subject.tenantName(),
            "USER", subject.operatorUserId(), subject.operatorUsername(), subject.operatorRealName(), subject.clientIp(),
            "wecom", created ? "CREATE" : "UPDATE", "employee",
            EmployeeAuxiliaryLinkMapper.Identity.valueCode(after.employeeId()),
            (created ? "新建员工；" : "更新员工；") + state,
            snapshot(result.before(), result.valueQueried(), result.valueBefore()),
            snapshot(after, result.valueQueried(), result.valueAfter()), 0, null,
            Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        var command = new Command(result, subject, row);
        access.freezeAudit(command);
        try {
            access.confirmAuditIdentity(mapper.lockIdentity(command));
            access.completeAudit(command, mapper.append(command));
        } catch (RuntimeException failed) {
            throw new IllegalStateException("员工同步成功审计追加失败");
        }
        return row.eventId();
    }

    private static String snapshot(EmployeeRow employee, boolean queried, EmployeeAuxiliaryLinkMapper.ValueFacts value) {
        ObjectNode root = JSON.createObjectNode();
        if (employee == null) root.putNull("employee");
        else {
            ObjectNode facts = root.putObject("employee");
            putId(facts, "employeeId", employee.employeeId());
            facts.put("wxUserId", employee.wxUserId());
            facts.put("realName", employee.realName());
            facts.put("phone", employee.phone());
            facts.put("email", employee.email());
            putId(facts, "departmentId", employee.departmentId());
            facts.put("departmentName", employee.departmentName());
            facts.put("positionName", employee.positionName());
            putId(facts, "userId", employee.userId());
            facts.put("status", employee.status());
            facts.put("originalLastSyncAtIso", employee.originalLastSyncAtIso());
            facts.put("associationStatus", employee.associationStatus());
            facts.put("associationValueCode", employee.associationValueCode());
            facts.put("associationCheckedAtIso", employee.associationCheckedAtIso());
        }
        root.put("valueQueried", queried);
        if (value == null) root.putNull("auxiliaryValue");
        else {
            ObjectNode facts = root.putObject("auxiliaryValue");
            putId(facts, "valueId", value.valueId());
            facts.put("dimensionCode", value.dimensionCode());
            facts.put("valueCode", value.valueCode());
            facts.put("valueName", value.valueName());
            putId(facts, "parentGroupId", value.parentGroupId());
            facts.put("enabled", value.enabled());
            facts.put("remark", value.remark());
            facts.put("usedByJson", value.usedByJson());
            facts.put("originalUpdatedAtIso", value.originalUpdatedAtIso());
        }
        try {
            return JSON.writeValueAsString(root);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("员工同步审计快照构造失败");
        }
    }

    private static void putId(ObjectNode node, String name, Long value) {
        if (value == null) node.putNull(name);
        else node.put(name, value.toString());
    }

    /** 仅本生产者私有构造；不给调用方表名、JSON或替换能力的入口。 */
    static final class Command {
        private final EmployeeSynchronizationWriter.Result result;
        private final EmployeeAuditSubjectService.Subject subject;
        private final TenantAuditEventRow row;

        private Command(EmployeeSynchronizationWriter.Result result, EmployeeAuditSubjectService.Subject subject,
            TenantAuditEventRow row) {
            this.result = Objects.requireNonNull(result);
            this.subject = Objects.requireNonNull(subject);
            this.row = Objects.requireNonNull(row);
        }

        public TenantAuditEventRow getRow() { return row; }
        public EmployeeSynchronizationAccessService.Access requireAuditAccess() { return subject.requireAuditAccess(result); }
        @Override public String toString() { return "员工同步成功审计命令（事实不回显）"; }
    }
}

