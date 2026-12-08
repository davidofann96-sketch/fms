package com.fms.employee;

import com.fms.auth.CurrentTenantUserFactsReader;
import com.fms.auth.TenantUserFactsRow;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantDirectoryRow;
import com.fms.tenant.TenantLifecycleFenceException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 普通员工同步的审计主体采集准备，不创建事务，不接受请求方身份参数。
 *
 * <p>只访问当前home成员与企业用户的固定原事实，不读取完整认证对象或权限快照。
 * Servlet连接对端仍须在运行接入前核实代理及容器配置。</p>
 */
@Component
class EmployeeAuditSubjectService {
    private final CurrentTenantUserFactsReader userFacts;
    private final TenantDirectoryMapper directories;

    EmployeeAuditSubjectService(CurrentTenantUserFactsReader userFacts, TenantDirectoryMapper directories) {
        this.userFacts = userFacts;
        this.directories = directories;
    }

    Subject capture(EmployeeSynchronizationWriter.Result result) {
        if (result == null) throw new IllegalArgumentException("员工同步结果不能为空");
        var access = result.requireAuditAccess();
        String tenantCode = access.getLogicalTenantCode();
        try {
            TenantCodeValidator.requireValid(tenantCode);
        } catch (IllegalArgumentException invalid) {
            throw rejected();
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)
            || principal.userId() <= 0 || principal.username() == null || principal.username().isBlank()
            || !tenantCode.equals(principal.tenantCode()) || !tenantCode.equals(principal.homeTenantCode())
            || principal.isCrossTenant()) throw rejected();
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest() == null) throw rejected();
        HttpServletRequest request = attributes.getRequest();
        String peer = request.getRemoteAddr();
        requireText(peer, 128);

        TenantUserFactsRow user = findUserFacts();
        if (user == null || !Long.valueOf(principal.userId()).equals(user.getUserId()) || user.getUserId() <= 0
            || !principal.username().equals(user.getUsername()) || !Integer.valueOf(1).equals(user.getEnabled())
            || !Integer.valueOf(0).equals(user.getDeleted())) throw rejected();
        String username = user.getUsername();
        String realName = user.getRealName();
        TenantDirectoryRow directory = findDirectory(tenantCode);
        if (directory == null) throw rejected();
        try {
            directory.requireConsistent();
        } catch (TenantLifecycleFenceException invalid) {
            throw rejected();
        }
        if (!tenantCode.equals(directory.getTenantCode()) || !"enabled".equals(directory.getStatus())) {
            throw rejected();
        }
        String tenantName = directory.getTenantName();
        requireText(username, 1024);
        requireText(realName, 1024);
        requireText(tenantName, 128);
        var subject = new Subject(result, access, authentication, principal, attributes, request, tenantCode,
            tenantName, principal.userId(), username, realName, peer);
        subject.requireAuditAccess(result);
        return subject;
    }

    private TenantUserFactsRow findUserFacts() {
        try {
            return userFacts.requireCurrentHomeUserFacts();
        } catch (RuntimeException failed) {
            throw new IllegalStateException("员工同步审计用户查询失败");
        }
    }

    private TenantDirectoryRow findDirectory(String tenantCode) {
        try {
            return directories.findDirectory(tenantCode);
        } catch (TenantLifecycleFenceException failed) {
            throw rejected();
        } catch (RuntimeException failed) {
            throw new IllegalStateException("员工同步审计企业目录查询失败");
        }
    }

    private static void requireText(String value, int maximumCharacters) {
        if (value == null || value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
            || value.codePointCount(0, value.length()) > maximumCharacters) {
            throw new IllegalStateException("员工同步审计主体原文不符合字段要求");
        }
    }

    private static TenantLifecycleFenceException rejected() {
        return new TenantLifecycleFenceException("员工同步审计主体或上下文不一致");
    }

    static final class Subject {
        private final EmployeeSynchronizationWriter.Result result;
        private final EmployeeSynchronizationAccessService.Access access;
        private final Authentication authentication;
        private final JwtUserPrincipal principal;
        private final ServletRequestAttributes attributes;
        private final HttpServletRequest request;
        private final String tenantCode;
        private final String tenantName;
        private final long operatorUserId;
        private final String operatorUsername;
        private final String operatorRealName;
        private final String clientIp;

        private Subject(EmployeeSynchronizationWriter.Result result,
            EmployeeSynchronizationAccessService.Access access, Authentication authentication, JwtUserPrincipal principal,
            ServletRequestAttributes attributes, HttpServletRequest request, String tenantCode,
            String tenantName, long operatorUserId, String operatorUsername,
            String operatorRealName, String clientIp) {
            this.result = result;
            this.access = access;
            this.authentication = authentication;
            this.principal = principal;
            this.attributes = attributes;
            this.request = request;
            this.tenantCode = tenantCode;
            this.tenantName = tenantName;
            this.operatorUserId = operatorUserId;
            this.operatorUsername = operatorUsername;
            this.operatorRealName = operatorRealName;
            this.clientIp = clientIp;
        }

        String tenantCode() { return tenantCode; }
        String tenantName() { return tenantName; }
        long operatorUserId() { return operatorUserId; }
        String operatorUsername() { return operatorUsername; }
        String operatorRealName() { return operatorRealName; }
        String clientIp() { return clientIp; }

        EmployeeSynchronizationAccessService.Access requireAuditAccess(EmployeeSynchronizationWriter.Result expected) {
            if (expected != result || result.requireAuditAccess() != access
                || !tenantCode.equals(access.getLogicalTenantCode())) throw rejected();
            if (SecurityContextHolder.getContext().getAuthentication() != authentication
                || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal
                || RequestContextHolder.getRequestAttributes() != attributes
                || attributes.getRequest() != request || !clientIp.equals(request.getRemoteAddr())) {
                throw rejected();
            }
            return access;
        }

        @Override public String toString() { return "员工同步审计主体（事实不回显）"; }
    }
}
