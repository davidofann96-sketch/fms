package com.fms.auth;

import com.fms.tenant.TenantLifecycleFenceException;
import java.util.List;
import org.springframework.stereotype.Service;

/** 本人归属企业资料原事实读取。 */
@Service
public final class CurrentTenantUserFactsReader {
    private final CurrentTenantMemberReader members;
    private final TenantUserFactsMapper users;

    public CurrentTenantUserFactsReader(CurrentTenantMemberReader members, TenantUserFactsMapper users) {
        this.members = members;
        this.users = users;
    }

    public TenantUserFactsRow requireCurrentHomeUserFacts() {
        var scope = members.openHomeUserReadScope();
        try {
            return readCurrentHomeUserFacts(scope);
        } finally {
            scope.close();
        }
    }

    public TenantUserFactsRow requireCurrentPrintHomeUserFacts(org.mybatis.spring.SqlSessionTemplate sessions) {
        try (var scope = members.openPrintHomeUserReadScope(sessions)) {
            return readCurrentHomeUserFacts(scope, sessions.getMapper(TenantUserFactsMapper.class));
        }
    }

    TenantUserFactsRow readCurrentHomeUserFacts(CurrentTenantMemberReader.HomeUserReadScope scope) {
        return readCurrentHomeUserFacts(scope, users);
    }

    TenantUserFactsRow readCurrentHomeUserFacts(CurrentTenantMemberReader.HomeUserReadScope scope,
        TenantUserFactsMapper fixedUsers) {
        CurrentTenantMemberReader.HomeUserReadScope.require(scope);
        List<TenantUserFactsRow> rows;
        try {
            rows = fixedUsers.selectCurrentHome(CurrentTenantMemberReader.HomeUserReadScope.require(scope));
        } catch (RuntimeException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof TenantUserFactsRow.InvalidFactsException safeInner) {
                    // 构造异常包装可能含原事实；仅保留安全内因，并沿用既有服务故障语义。
                    throw new TenantLifecycleFenceException("企业用户原事实校验失败", safeInner);
                }
            }
            throw failure;
        }
        CurrentTenantMemberReader.HomeUserReadScope.require(scope);
        if (rows == null || rows.size() != 1 || rows.get(0) == null) {
            throw new TenantLifecycleFenceException("本人企业用户资料缺失或不唯一");
        }
        var row = rows.get(0);
        requireMatchingFacts(scope, row);
        return row;
    }

    static void requireMatchingFacts(CurrentTenantMemberReader.HomeUserReadScope scope, TenantUserFactsRow row) {
        var member = scope.member();
        if (!scope.getUserId().equals(row.getUserId()) || !member.getUsername().equals(row.getUsername())
            || !member.getEnabled().equals(row.getEnabled()) || !member.getDeleted().equals(row.getDeleted())) {
            throw new TenantLifecycleFenceException("本人企业用户资料与公共成员身份或准入状态不一致");
        }
        CurrentTenantMemberReader.HomeUserReadScope.require(scope);
    }
}
